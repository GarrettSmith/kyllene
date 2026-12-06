package dev.hermeskotlin.android.assist

import android.app.Application
import android.graphics.Color
import android.graphics.Matrix
import android.os.Build
import android.view.WindowManager
import android.view.animation.AnimationUtils
import android.view.animation.Transformation
import androidx.lifecycle.findViewTreeLifecycleOwner
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30, 35], application = Application::class)
class AssistantWindowTest {
    @Test
    fun stationaryCompositionRootHasTheSessionOwnersBeforeAttachment() {
        val session = HeraldAssistSession(RuntimeEnvironment.getApplication())
        session.onCreateContentView()
        val field = HeraldAssistSession::class.java.getDeclaredField("edgeWindow").apply { isAccessible = true }
        val dialog = field.get(session) as android.app.Dialog
        val content = dialog.findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0)
        assertEquals(session, content.findViewTreeLifecycleOwner())
    }

    @Test
    @Config(sdk = [28, 33, 35])
    fun dialogBackDispatcherUsesTheSessionActionAcrossRepeatedShows() {
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        var circling = true
        var closes = 0
        val dialog = AssistantPanelDialog(activity) { if (circling) circling = false else closes++ }
        try {
            dialog.show()
            dialog.onBackPressedDispatcher.onBackPressed()
            assertEquals(false, circling)
            assertEquals(0, closes)
            dialog.onBackPressedDispatcher.onBackPressed()
            assertEquals(1, closes)
            dialog.hide()
            dialog.show()
            dialog.onBackPressedDispatcher.onBackPressed()
            assertEquals(2, closes)
        } finally {
            dialog.dismiss()
        }
    }

    @Test
    @Config(sdk = [26, 27, 28, 29])
    @Suppress("DEPRECATION")
    fun legacyCardFrameUsesThePublicDisplayFrameWithoutReservingNavigationTwice() {
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val dialog = AssistantPanelDialog(activity)
        try {
            dialog.show()
            val window = dialog.window!!
            val frame = android.graphics.Rect()
            window.decorView.getWindowVisibleDisplayFrame(frame)
            val metrics = android.util.DisplayMetrics()
            activity.windowManager.defaultDisplay.getRealMetrics(metrics)
            window.prepareAssistantCardWindow()
            assertEquals((metrics.heightPixels - frame.top).coerceAtLeast(1), window.attributes.height)
            val height = window.attributes.height
            window.fitAssistantCardFrame()
            assertEquals(height, window.attributes.height)
        } finally {
            dialog.dismiss()
        }
    }

    @Test
    @Config(sdk = [26, 27, 28, 29])
    fun edgeWindowUsesOnlyCutoutApisAvailableOnTheDevice() {
        val glow = assistantEdgeLayoutParams(WindowManager.LayoutParams())
        if (Build.VERSION.SDK_INT >= 28) {
            assertEquals(WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES, glow.layoutInDisplayCutoutMode)
        }
        assertEquals(WindowManager.LayoutParams.MATCH_PARENT, glow.height)
    }

    @Test
    @Config(sdk = [28])
    fun hiddenLegacyDialogGivesFeedbackOnEveryOpening() {
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val dialog = AssistantPanelDialog(activity)
        val decor = dialog.window!!.decorView
        val clock = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        try {
            repeat(2) {
                decor.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
                dialog.show()
                clock.idleFor(java.time.Duration.ofMillis(1000))
                assertEquals(android.view.HapticFeedbackConstants.LONG_PRESS,
                    org.robolectric.Shadows.shadowOf(decor).lastHapticFeedbackPerformed())
                dialog.hide()
            }
        } finally {
            dialog.dismiss()
        }
    }

    private val window get() = HeraldAssistSession(RuntimeEnvironment.getApplication()).window.window!!.apply {
        prepareAssistantWindow()
    }

    @Test
    @Suppress("DEPRECATION") // These are the window's compatibility values, including on API 30.
    fun theWindowLeavesDimToTheBackdropAndKeepsTransparentSystemBars() {
        val window = window
        assertEquals(WindowManager.LayoutParams.MATCH_PARENT, window.attributes.width)
        assertEquals(WindowManager.LayoutParams.MATCH_PARENT, window.attributes.height)
        assertEquals(0, window.attributes.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        assertEquals(Color.TRANSPARENT, window.navigationBarColor)
        assertEquals(Color.TRANSPARENT, window.statusBarColor)
        if (Build.VERSION.SDK_INT >= 29) assertEquals(false, window.isNavigationBarContrastEnforced)
        assertEquals(
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE,
            window.attributes.softInputMode and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST,
        )
    }

    @Test
    fun cardDialogKeepsDisplayWidthAndExcludesOnlyStatusFromItsNativeFrame() {
        val native = window
        val dialog = android.app.Dialog(native.context, dev.hermeskotlin.android.R.style.Theme_HeraldAssistant)
        dialog.window!!.attributes = WindowManager.LayoutParams().apply { copyFrom(native.attributes) }
        dialog.setContentView(android.widget.FrameLayout(native.context))
        dialog.window!!.prepareAssistantCardWindow()
        assertEquals(WindowManager.LayoutParams.MATCH_PARENT, dialog.window!!.attributes.width)
        val metrics = native.context.getSystemService(WindowManager::class.java).maximumWindowMetrics
        val status = metrics.windowInsets.getInsetsIgnoringVisibility(android.view.WindowInsets.Type.statusBars()).top
        assertEquals((metrics.bounds.height() - status).coerceAtLeast(1), dialog.window!!.attributes.height)
        assertEquals(android.view.Gravity.BOTTOM, dialog.window!!.attributes.gravity)
        assertEquals(native.attributes.type, dialog.window!!.attributes.type)
        assertEquals(0, dialog.window!!.attributes.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND)
    }

    @Test
    fun voiceAnchorCannotOverlapStatusBarOrTranslateItsChildren() {
        val anchor = assistantAnchorLayoutParams(window.attributes)
        assertEquals(1, anchor.height)
        assertEquals(android.view.Gravity.BOTTOM, anchor.gravity)
        assertTrue(anchor.windowAnimations != 0, "The token parent must survive its children's native exit")
        assertTrue(anchor.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0)
        assertTrue(anchor.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0)
        assertEquals(0, anchor.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND)
    }

    @Test
    fun glowHasItsOwnNonInteractiveUntranslatedWindow() {
        val panel = window
        val glow = assistantEdgeLayoutParams(panel.attributes)
        assertEquals(WindowManager.LayoutParams.TYPE_APPLICATION_PANEL, glow.type)
        assertEquals(panel.attributes.token, glow.token)
        assertEquals(WindowManager.LayoutParams.MATCH_PARENT, glow.width)
        assertEquals(WindowManager.LayoutParams.MATCH_PARENT, glow.height)
        assertTrue(glow.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0)
        assertTrue(glow.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0)
        assertTrue(glow.flags and WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM != 0)
        assertEquals(android.graphics.PixelFormat.TRANSLUCENT, glow.format)
        assertEquals(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING, glow.softInputMode)
        assertEquals(0, glow.fitInsetsTypes)
        assertEquals(WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS, glow.layoutInDisplayCutoutMode)
        assertEquals(0, glow.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        assertTrue(glow.windowAnimations != 0, "The noninteractive glow needs its own native exit")
    }

    @Test
    fun openingConfirmsOnlyAfterSettlementAndCancelsHiddenOpenings() {
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val dialog = AssistantPanelDialog(activity)
        dialog.setContentView(android.widget.FrameLayout(dialog.context))
        val decor = dialog.window!!.decorView
        val shadow = org.robolectric.Shadows.shadowOf(decor)
        val clock = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        fun advance(ms: Long) = clock.idleFor(java.time.Duration.ofMillis(ms))
        fun marker() { decor.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS) }
        fun assertMarker() = assertEquals(android.view.HapticFeedbackConstants.LONG_PRESS, shadow.lastHapticFeedbackPerformed())
        try {
            android.provider.Settings.Global.putFloat(activity.contentResolver, android.provider.Settings.Global.WINDOW_ANIMATION_SCALE, 2f)
            marker()
            dialog.show()
            advance(300)
            assertMarker()
            dialog.show() // Must not restart or duplicate the pending receipt.
            advance(350)
            assertEquals(android.view.HapticFeedbackConstants.CONFIRM, shadow.lastHapticFeedbackPerformed())
            marker()
            dialog.show()
            advance(1000)
            assertMarker()
            dialog.hide()
            dialog.show()
            advance(100)
            dialog.hide()
            advance(1000)
            assertMarker()
            dialog.show()
            advance(300)
            assertMarker() // Old opening cannot complete this new opening early.
            advance(350)
            assertEquals(android.view.HapticFeedbackConstants.CONFIRM, shadow.lastHapticFeedbackPerformed())
            dialog.hide()
            android.provider.Settings.Global.putFloat(activity.contentResolver, android.provider.Settings.Global.WINDOW_ANIMATION_SCALE, 0f)
            marker()
            dialog.show()
            advance(32)
            assertEquals(android.view.HapticFeedbackConstants.CONFIRM, shadow.lastHapticFeedbackPerformed())
            marker()
            advance(1000)
            assertMarker()
            dialog.hide()
            dialog.show()
            dialog.hide() // Cancel before even the first frame callback runs.
            dialog.show()
            decor.isHapticFeedbackEnabled = false
            marker()
            advance(1000)
            assertMarker()
            dialog.hide()
            decor.isHapticFeedbackEnabled = true
            dialog.show()
            dialog.dismiss()
            marker()
            advance(1000)
            assertMarker()
        } finally {
            dialog.dismiss()
        }
    }

    @Test
    fun cardUsesTheInAppBottomSheetTweenWithoutOvershoot() {
        val context = window.context
        for (enter in listOf(true, false)) {
            val animation = AnimationUtils.loadAnimation(context, if (enter) {
                dev.hermeskotlin.android.R.anim.assistant_enter
            } else {
                dev.hermeskotlin.android.R.anim.assistant_exit
            })
            animation.initialize(400, 800, 400, 800)
            val transform = Transformation()
            val ys = (0..100).map { step ->
                animation.getTransformation(animation.duration * step / 100, transform)
                FloatArray(9).also { transform.matrix.getValues(it) }[Matrix.MTRANS_Y]
            }
            assertTrue(ys.all { it in 0f..800f }, "The card must not overshoot its resting position")
            assertTrue(ys.zipWithNext().all { (a, b) -> if (enter) b <= a else b >= a })
            // PhoneSheet uses compose-unstyled's default tween(): 300ms, FastOutSlowInEasing.
            assertEquals(300L, animation.duration)
            ys.forEachIndexed { step, y ->
                val eased = androidx.compose.animation.core.FastOutSlowInEasing.transform(step / 100f)
                // Native PathInterpolator samples the cubic; allow 0.25% of the travel for that approximation.
                assertEquals(800f * (if (enter) 1f - eased else eased), y, 2f)
            }
        }
    }

    @Test
    fun everyWindowShowAndHideSlidesThroughAnIntermediatePosition() {
        val window = window
        val attributes = window.context.obtainStyledAttributes(
            window.attributes.windowAnimations,
            intArrayOf(
                android.R.attr.windowEnterAnimation, android.R.attr.windowExitAnimation,
                android.R.attr.windowShowAnimation, android.R.attr.windowHideAnimation,
            ),
        )
        try {
            for (index in 0..3) {
                val enter = index % 2 == 0
                val resource = attributes.getResourceId(index, 0)
                assertTrue(resource != 0, "Both add/remove and visibility show/hide need a transition (index $index)")
                val animation = AnimationUtils.loadAnimation(window.context, resource)
                animation.initialize(400, 800, 400, 800)
                assertTrue(animation.duration in 1..300, "A short, nonzero native window transition")
                val transform = Transformation()
                fun y(time: Long): Float {
                    animation.getTransformation(time, transform)
                    val values = FloatArray(9)
                    transform.matrix.getValues(values)
                    return values[Matrix.MTRANS_Y]
                }
                val start = y(0)
                val middle = y(animation.duration / 2)
                val end = y(animation.duration)
                assertEquals(if (enter) 800f else 0f, start)
                assertTrue(middle > 0f && middle < 800f, "The card must actually move between endpoints")
                assertEquals(if (enter) 0f else 800f, end)
            }
        } finally {
            attributes.recycle()
        }
    }
}