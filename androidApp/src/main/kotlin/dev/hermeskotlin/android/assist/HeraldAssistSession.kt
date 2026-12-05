package dev.hermeskotlin.android.assist

import android.Manifest
import android.app.assist.AssistContent
import android.app.assist.AssistStructure
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.service.voice.VoiceInteractionSession
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
    private val windowManager get() = window.window!!.windowManager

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
        // Compose owns the navigation/IME safe area; the native window owns the transparent bars.
        window.window?.prepareAssistantWindow()
    }

    override fun onCreateContentView(): View = ComposeView(context).apply {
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
        // Read on every show: it may have just been allowed, which is why the panel came back.
        microphone.value = microphoneAllowed()
        if (args?.getBoolean(HeraldAssistService.EXTRA_RESUME) == true) {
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
        showEdge()
    }

    override fun onHide() {
        shown = false
        removeEdge()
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
        val parent = rememberCompositionContext()
        val currentContent by rememberUpdatedState(content)
        DisposableEffect(parent) {
            val view = ComposeView(window.context).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                setViewTreeLifecycleOwner(this@HeraldAssistSession)
                setViewTreeSavedStateRegistryOwner(this@HeraldAssistSession)
                setViewTreeViewModelStoreOwner(this@HeraldAssistSession)
                setParentCompositionContext(parent)
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnLifecycleDestroyed(this@HeraldAssistSession))
                setContent { currentContent() }
            }
            edgeView = view
            showEdge()
            onDispose {
                removeEdge()
                edgeView = null
                view.disposeComposition()
            }
        }
    }

    private fun showEdge() {
        val view = edgeView ?: return
        if (shown && !view.isAttachedToWindow) {
            windowManager.addView(view, assistantEdgeLayoutParams(window.window!!.attributes))
        }
    }

    private fun removeEdge() {
        edgeView?.let { view ->
            if (view.isAttachedToWindow) windowManager.removeViewImmediate(view)
            view.disposeComposition()
        }
    }

    override fun onDestroy() {
        shown = false
        removeEdge()
        get<AppVisibility>().assistantShown(false)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        model.close()
        work.cancel()
        store.clear()
        super.onDestroy()
    }

    private fun microphoneAllowed() =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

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

internal fun assistantEdgeLayoutParams(panel: WindowManager.LayoutParams) =
    WindowManager.LayoutParams().apply {
        // A sibling voice window, not an attached subwindow: only the card may translate.
        copyFrom(panel)
        width = WindowManager.LayoutParams.MATCH_PARENT
        height = WindowManager.LayoutParams.MATCH_PARENT
        format = android.graphics.PixelFormat.TRANSLUCENT
        flags = WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        windowAnimations = 0
        softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
        if (Build.VERSION.SDK_INT >= 30) setFitInsetsTypes(0)
        title = "Herald assistant edge"
    }

internal fun Window.prepareAssistantWindow() {
    WindowCompat.setDecorFitsSystemWindows(this, false)
    if (Build.VERSION.SDK_INT >= 29) isNavigationBarContrastEnforced = false
    // VoiceInteractionWindow explicitly clears DIM_BEHIND, overriding the theme.
    addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
    @Suppress("DEPRECATION")
    setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
}
