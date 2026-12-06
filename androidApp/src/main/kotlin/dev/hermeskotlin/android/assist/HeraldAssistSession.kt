package dev.hermeskotlin.android.assist

import android.Manifest
import android.app.Dialog
import android.app.assist.AssistContent
import android.app.assist.AssistStructure
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.res.Configuration
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.service.voice.VoiceInteractionSession
import androidx.activity.ComponentDialog
import androidx.activity.OnBackPressedCallback
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.luminance
import com.composeunstyled.theme.Theme
import dev.hermeskotlin.designsystem.background
import dev.hermeskotlin.designsystem.colors
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import dev.hermeskotlin.android.HeraldActivity
import dev.hermeskotlin.android.R
import dev.hermeskotlin.android.notify.AppVisibility
import dev.hermeskotlin.android.notify.ChatNotifications
import dev.hermeskotlin.core.bots.BotsApi
import dev.hermeskotlin.core.profiles.ProfilesApi
import dev.hermeskotlin.core.settings.SettingsStore
import dev.hermeskotlin.core.voice.DeviceDictation
import dev.hermeskotlin.ui.assistant.AssistantPanel
import dev.hermeskotlin.ui.assistant.AssistantPanelModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.core.component.KoinComponent
import org.koin.core.component.get

/**
 * The assistant as the user sees it: [AssistantPanel] in the window Android gives the assistant, over the
 * app they were in. Android passes along that app's text and, when the user allows it in the assistant
 * settings, a screenshot; both go to the panel, which sends them with the first question.
 *
 * Compose needs the owners an activity would provide, so the session is its own lifecycle, saved-state
 * and view-model owner, alive from [onCreate] to [onDestroy] and resumed while shown.
 */
class HeraldAssistSession(context: Context) :
    VoiceInteractionSession(context),
    LifecycleOwner,
    SavedStateRegistryOwner,
    ViewModelStoreOwner,
    KoinComponent {

    init {
        // WindowManager owns both directions, including system hides after onHide has stopped Compose.
        // Native window transitions also follow Android's window animation scale (including off).
        setTheme(R.style.Theme_HeraldAssistant)
    }

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedState = SavedStateRegistryController.create(this)
    private val store = ViewModelStore()
    private val work = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var model: AssistantPanelModel
    private val microphone = mutableStateOf(false)
    private var shown = false
    private var edgeView: ComposeView? = null
    private var edgeWindow: Dialog? = null
    private var backdrop: AssistantBackdropView? = null
    private var panelWindow: Dialog? = null
    private var showGeneration = 0

    /** This call-up's screenshot at full size, to cut circled parts from. */
    @Volatile private var screenshot: Bitmap? = null

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedState.savedStateRegistry
    override val viewModelStore: ViewModelStore get() = store

    override fun onCreate() {
        super.onCreate()
        savedState.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        // Circled parts are cut from the full-size screenshot, not the smaller copy the panel shows.
        model = AssistantPanelModel(
            get(), get(), get(), get(), get(), get(), get(), get(), get(),
            settings = get<SettingsStore>(),
            deviceDictation = get<DeviceDictation>(),
            bots = get<BotsApi>(),
            profileRoster = get<ProfilesApi>(),
        ) { region ->
            screenshot?.let { shot -> withContext(Dispatchers.Default) { runCatching { ScreenReader.crop(shot, region) }.getOrNull() } }
        }
        work.launch(Dispatchers.Main.immediate) {
            model.circling.collect { circling -> if (circling) backdrop?.cancelOpeningScreenshot() }
        }
        // Compose owns the navigation/IME safe area; the native window owns the transparent bars.
        window.window?.prepareAssistantWindow()
    }

    override fun onCreateContentView(): View {
        val native = window.window!!
        val panelAttributes = WindowManager.LayoutParams().apply { copyFrom(native.attributes) }
        // DisplayPolicy lets every voice window overlapping the status bar replace its appearance,
        // even when translucent. Keep the voice token at the bottom; attached panels do not claim it.
        native.attributes = assistantAnchorLayoutParams(native.attributes)
        val edge = ComposeView(window.context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            setViewTreeLifecycleOwner(this@HeraldAssistSession)
            setViewTreeSavedStateRegistryOwner(this@HeraldAssistSession)
            setViewTreeViewModelStoreOwner(this@HeraldAssistSession)
        }
        edgeView = edge
        val dim = AssistantBackdropView(window.context)
        backdrop = dim
        edgeWindow = AssistantEdgeDialog(window.context, dim, ::removeEdge).apply {
            window!!.attributes = assistantEdgeLayoutParams(panelAttributes)
            setContentView(android.widget.FrameLayout(context).apply {
                setViewTreeLifecycleOwner(this@HeraldAssistSession)
                setViewTreeSavedStateRegistryOwner(this@HeraldAssistSession)
                setViewTreeViewModelStoreOwner(this@HeraldAssistSession)
                addView(dim, android.widget.FrameLayout.LayoutParams(-1, -1))
                addView(edge, android.widget.FrameLayout.LayoutParams(-1, -1))
            })
            window!!.attributes = assistantEdgeLayoutParams(window!!.attributes)
            // This sibling is visible before the sliding card. Its decor must neither paint
            // a legacy/contrast navigation scrim nor inset the backdrop away from navigation.
            WindowCompat.setDecorFitsSystemWindows(window!!, false)
            if (Build.VERSION.SDK_INT >= 29) window!!.isNavigationBarContrastEnforced = false
        }
        panelWindow = AssistantPanelDialog(window.context) { this@HeraldAssistSession.onBackPressed() }.apply {
            window!!.attributes = panelAttributes.apply {
                title = "Herald assistant card"
            }
            setContentView(createPanelView())
            window!!.prepareAssistantCardWindow()
            if (Build.VERSION.SDK_INT < 30) {
                // The public display frame is available after attachment and changes with system UI.
                window!!.decorView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                    window!!.fitAssistantCardFrame()
                }
            }
        }
        return android.widget.FrameLayout(window.context)
    }

    private fun createPanelView(): View = ComposeView(window.context).apply {
        setViewTreeLifecycleOwner(this@HeraldAssistSession)
        setViewTreeSavedStateRegistryOwner(this@HeraldAssistSession)
        setViewTreeViewModelStoreOwner(this@HeraldAssistSession)
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnLifecycleDestroyed(this@HeraldAssistSession))
        setContent {
            AssistantPanel(
                model = model,
                microphoneAllowed = microphone.value,
                onOpenHerald = ::openInHerald,
                onAllowMicrophone = ::askForMicrophone,
                onOpenScreenSettings = ::openScreenSettings,
                onClose = ::hide,
                edgeHost = { EdgeWindow(it) },
            )
        }
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        // Reopening starts a fresh entrance, never an old exit's cleanup.
        removeEdge()
        val generation = ++showGeneration
        val resume = args?.getBoolean(HeraldAssistService.EXTRA_RESUME) == true
        backdrop?.openingScreenshot?.begin(
            expected = showFlags and SHOW_WITH_SCREENSHOT != 0,
            resume = resume,
            safe = openingScreenshotSafe() && !model.circling.value,
            geometry = openingScreenGeometry(),
            now = SystemClock.uptimeMillis(),
        )
        backdrop?.boundOpeningScreenshot()
        // Read on every show: it may have just been allowed, which is why the panel came back.
        microphone.value = microphoneAllowed()
        if (resume) {
            model.resume()
        } else {
            screenshot = null
            model.begin(
                expectText = showFlags and SHOW_WITH_ASSIST != 0,
                expectScreenshot = showFlags and SHOW_WITH_SCREENSHOT != 0,
            )
        }
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        get<AppVisibility>().assistantShown(true)
        shown = true
        // onShow precedes the framework's first window.show(); wait for its child-window token.
        window.window!!.decorView.post {
            if (!shown || generation != showGeneration) return@post
            val token = window.window!!.decorView.windowToken
            edgeWindow?.window?.attributes = edgeWindow!!.window!!.attributes.apply { this.token = token }
            edgeWindow?.show()
            backdrop?.open()
            panelWindow?.window?.prepareAssistantCardWindow()
            panelWindow?.show()
            showEdge()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        backdrop?.cancelOpeningScreenshot()
        super.onConfigurationChanged(newConfig)
        panelWindow?.window?.prepareAssistantCardWindow()
    }

    override fun onHide() {
        backdrop?.cancelOpeningScreenshot()
        shown = false
        showGeneration++
        panelWindow?.hide()
        edgeWindow?.hide()
        super.onHide()
        get<AppVisibility>().assistantShown(false)
        model.voice.cancelDictation()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
    }

    // The one-structure form: Android calls it for the app in front on every version Herald runs on.
    @Deprecated("Superseded by onHandleAssist(AssistState) on API 29, which calls this for the app in front")
    override fun onHandleAssist(data: Bundle?, structure: AssistStructure?, content: AssistContent?) {
        // Taken now, on arrival: by the time the walk is done the user may have called the assistant up again.
        val callUp = model.callUp
        if (structure == null) {
            model.onScreenText(callUp, null, emptyList())
            return
        }
        // Walking the structure fetches it from the other app, which can take a moment.
        work.launch {
            val items = runCatching { ScreenReader.items(structure) }.getOrDefault(emptyList())
            model.onScreenText(callUp, ScreenReader.appName(structure, context.packageManager), items)
        }
    }

    override fun onHandleScreenshot(screenshot: Bitmap?) {
        // Visual admission is separate from the unchanged attachment/cropping path below.
        if (!shown || model.circling.value || !openingScreenshotSafe()) backdrop?.cancelOpeningScreenshot()
        backdrop?.openingScreenshot?.offer(screenshot, SystemClock.uptimeMillis())
        this.screenshot = screenshot
        val callUp = model.callUp
        if (screenshot == null) {
            model.onScreenshot(callUp, null)
            return
        }
        work.launch {
            val jpeg = runCatching { ScreenReader.jpeg(screenshot) }.getOrNull()
            model.onScreenshot(callUp, jpeg, screenshot.width, screenshot.height)
        }
    }

    /** Back leaves circling first, then closes the panel as usual. */
    override fun onBackPressed() {
        if (model.circling.value) model.cancelCircling() else super.onBackPressed()
    }

    @Composable
    private fun EdgeWindow(content: @Composable () -> Unit) {
        val lightNavigation = Theme[colors][background].luminance() > 0.5f
        SideEffect {
            val card = panelWindow?.window ?: return@SideEffect
            WindowCompat.getInsetsController(card, card.decorView).isAppearanceLightNavigationBars = lightNavigation
        }
        val parent = rememberCompositionContext()
        val currentContent by rememberUpdatedState(content)
        DisposableEffect(parent) {
            val view = checkNotNull(edgeView)
            view.setParentCompositionContext(parent)
            view.setContent { currentContent() }
            showEdge()
            onDispose {
                removeEdge()
                view.disposeComposition()
            }
        }
    }

    private fun showEdge() {
        val view = edgeView ?: return
        if (shown && view.isAttachedToWindow) view.createComposition()
    }

    private fun removeEdge() {
        edgeView?.disposeComposition()
    }
    override fun onDestroy() {
        shown = false
        showGeneration++
        backdrop?.cancelOpeningScreenshot()
        backdrop?.clearAnimation()
        backdrop = null
        removeEdge()
        panelWindow?.dismiss()
        panelWindow = null
        edgeWindow?.dismiss()
        edgeWindow = null
        edgeView = null
        get<AppVisibility>().assistantShown(false)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        model.close()
        work.cancel()
        store.clear()
        super.onDestroy()
    }

    private fun microphoneAllowed() =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    override fun onLockscreenShown() {
        backdrop?.cancelOpeningScreenshot()
        super.onLockscreenShown()
    }

    private fun openingScreenshotSafe(): Boolean =
        Build.VERSION.SDK_INT >= 30 && assistantWindowAnimationScale(context) == 1f &&
            android.animation.ValueAnimator.areAnimatorsEnabled() &&
            (disabledShowContext or userDisabledShowContext) and SHOW_WITH_SCREENSHOT == 0 &&
            Settings.Global.getFloat(context.contentResolver, Settings.Global.TRANSITION_ANIMATION_SCALE, 1f) > 0f &&
            !context.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked &&
            context.getSystemService(android.os.PowerManager::class.java).isInteractive &&
            (context.applicationContext as? dev.hermeskotlin.android.HermesApplication)?.appLock?.locked?.value == false

    @Suppress("DEPRECATION")
    private fun openingScreenGeometry(): OpeningScreenGeometry? {
        if (Build.VERSION.SDK_INT < 30) return null
        val manager = window.context.getSystemService(WindowManager::class.java)
        // onShow precedes the anchor's first attachment, so decorView.display can still be null.
        val display = manager.defaultDisplay
        if (display.displayId != android.view.Display.DEFAULT_DISPLAY) return null
        val bounds = manager.maximumWindowMetrics.bounds
        if (bounds.left != 0 || bounds.top != 0) return null
        return OpeningScreenGeometry(bounds.width(), bounds.height(), display.rotation)
    }

    /** Android's prompt opens below the assistant's window, so the panel steps aside; it comes back once allowed. */
    private fun askForMicrophone() {
        hide()
        context.startActivity(Intent(context, MicrophonePermissionActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** The digital assistant settings, where the screen switches let the screen through; Settings on a phone without them. */
    private fun openScreenSettings() {
        try {
            context.startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
            context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        hide()
    }

    /** Herald, on the panel's chat once it has one; also where the microphone is allowed. */
    private fun openInHerald(storedSessionId: String?) {
        val intent = Intent(context, HeraldActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        storedSessionId?.let { intent.putExtra(ChatNotifications.EXTRA_OPEN_SESSION, it) }
        context.startActivity(intent)
        hide()
    }
}

internal class AssistantPanelDialog(context: Context, onBack: () -> Unit = {}) : ComponentDialog(context, R.style.Theme_HeraldAssistant) {
    private var pending: Runnable? = null
    private var visible = false

    init {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = onBack()
        })
    }

    override fun show() {
        val opening = !visible
        super.show()
        visible = true
        if (!opening) return
        val decor = window!!.decorView
        // WindowManager runs the XML transition in the system process; Dialog has no public
        // completion callback. Bound the fallback to its resource duration and WM's 0..20 scale,
        // starting on the next frame rather than on the earlier session onShow callback.
        val scale = Settings.Global.getFloat(context.contentResolver, Settings.Global.WINDOW_ANIMATION_SCALE, 1f)
            .let { if (it.isFinite()) it.coerceIn(0f, 20f) else 1f }
        val duration = android.view.animation.AnimationUtils.loadAnimation(context, R.anim.assistant_enter).duration
        val feedback = Runnable {
            pending = null
            if (visible && decor.isAttachedToWindow && decor.isHapticFeedbackEnabled) {
                // No IGNORE flags: Android's system touch-feedback setting remains authoritative.
                decor.performHapticFeedback(if (Build.VERSION.SDK_INT >= 30) {
                    android.view.HapticFeedbackConstants.CONFIRM
                } else {
                    android.view.HapticFeedbackConstants.LONG_PRESS
                })
            }
        }
        val start = Runnable {
            pending = feedback
            decor.postDelayed(feedback, (duration * scale).toLong())
        }
        pending = start
        decor.postOnAnimation(start)
    }

    private fun cancelOpening() {
        pending?.let { window?.decorView?.removeCallbacks(it) }
        pending = null
    }

    override fun hide() {
        visible = false
        cancelOpening()
        super.hide()
    }

    override fun dismiss() {
        visible = false
        cancelOpening()
        super.dismiss()
    }
}

internal fun assistantAnchorLayoutParams(panel: WindowManager.LayoutParams) =
    WindowManager.LayoutParams().apply {
        copyFrom(panel)
        height = 1
        gravity = android.view.Gravity.BOTTOM
        flags = (flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) and WindowManager.LayoutParams.FLAG_DIM_BEHIND.inv()
        // The framework hides this parent before onHide. Its invisible native exit keeps child
        // surfaces eligible for their own exits, including the backdrop's settlement frame.
        windowAnimations = R.style.Animation_HeraldAssistantAnchor
        title = "Herald assistant anchor"
    }

internal fun assistantEdgeLayoutParams(panel: WindowManager.LayoutParams) =
    WindowManager.LayoutParams().apply {
        // Sibling panels share a stationary token parent; only the card may translate.
        copyFrom(panel)
        type = WindowManager.LayoutParams.TYPE_APPLICATION_PANEL
        width = WindowManager.LayoutParams.MATCH_PARENT
        height = WindowManager.LayoutParams.MATCH_PARENT
        format = android.graphics.PixelFormat.TRANSLUCENT
        flags = WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS
        windowAnimations = R.style.Animation_HeraldAssistantEdge
        softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
        if (Build.VERSION.SDK_INT >= 28) {
            layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30) {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        if (Build.VERSION.SDK_INT >= 30) setFitInsetsTypes(0)
        title = "Herald assistant edge"
    }

@Suppress("DEPRECATION")
internal fun Window.prepareAssistantCardWindow() {
    prepareAssistantWindow()
    addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
        WindowManager.LayoutParams.FLAG_LAYOUT_INSET_DECOR or WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
    fitAssistantCardFrame()
}

@Suppress("DEPRECATION")
internal fun Window.fitAssistantCardFrame() {
    // Voice windows ignore status fit-insets on edge-to-edge Android. Bound the native frame,
    // not its paint, so DisplayPolicy retains the app's status appearance and native exits still run.
    val manager = context.getSystemService(WindowManager::class.java)
    val height: Int
    val status: Int
    if (Build.VERSION.SDK_INT >= 30) {
        val metrics = manager.maximumWindowMetrics
        height = metrics.bounds.height()
        status = metrics.windowInsets.getInsetsIgnoringVisibility(android.view.WindowInsets.Type.statusBars()).top
    } else {
        val metrics = android.util.DisplayMetrics()
        manager.defaultDisplay.getRealMetrics(metrics)
        height = metrics.heightPixels
        val frame = android.graphics.Rect()
        decorView.getWindowVisibleDisplayFrame(frame)
        status = frame.top.coerceIn(0, height)
    }
    if (attributes.height == (height - status).coerceAtLeast(1) && attributes.gravity == android.view.Gravity.BOTTOM) return
    attributes = attributes.apply {
        this.height = (height - status).coerceAtLeast(1)
        gravity = android.view.Gravity.BOTTOM
    }
}

internal fun Window.prepareAssistantWindow() {
    setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
    WindowCompat.setDecorFitsSystemWindows(this, false)
    // VoiceInteractionSession's anchor can arrive without this theme flag too. Transparent
    // bar colours alone still select DecorView's black legacy navigation background.
    addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
    if (Build.VERSION.SDK_INT >= 29) isNavigationBarContrastEnforced = false
    // The stationary backdrop paints the sweep; native dim would darken the whole app at once.
    clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
    @Suppress("DEPRECATION")
    setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
}
