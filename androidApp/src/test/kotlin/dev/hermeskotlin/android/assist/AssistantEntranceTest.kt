package dev.hermeskotlin.android.assist

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.WindowManager
import android.view.animation.AnimationUtils
import dev.hermeskotlin.android.R
import java.time.Duration
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@org.robolectric.annotation.LooperMode(org.robolectric.annotation.LooperMode.Mode.PAUSED)
class AssistantEntranceTest {
    @Test
    fun voiceAnchorCannotReintroduceLegacyNavigationPaint() {
        val native = HeraldAssistSession(org.robolectric.RuntimeEnvironment.getApplication()).window.window!!
        native.clearFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        native.prepareAssistantWindow()
        val anchor = assistantAnchorLayoutParams(native.attributes)
        assertTrue(anchor.flags and WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS != 0)
        assertEquals(1, anchor.height)
    }

    @Test
    @Config(sdk = [28])
    @Suppress("DEPRECATION")
    fun edgePaintDoesNotReserveANavigationHoleOnLegacyAndroid() {
        val session = HeraldAssistSession(org.robolectric.RuntimeEnvironment.getApplication())
        session.onCreateContentView()
        val field = HeraldAssistSession::class.java.getDeclaredField("edgeWindow").apply { isAccessible = true }
        val edge = (field.get(session) as android.app.Dialog).window!!
        assertTrue(edge.decorView.systemUiVisibility and android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION != 0)
        assertEquals(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING, edge.attributes.softInputMode)
    }

    @Test
    fun edgeDoesNotAddNativeNavigationScrimBeforeTheCardArrives() {
        val session = HeraldAssistSession(org.robolectric.RuntimeEnvironment.getApplication())
        session.onCreateContentView()
        val field = HeraldAssistSession::class.java.getDeclaredField("edgeWindow").apply { isAccessible = true }
        val edge = (field.get(session) as android.app.Dialog).window!!
        assertEquals(false, edge.isNavigationBarContrastEnforced)
        @Suppress("DEPRECATION")
        assertEquals(Color.TRANSPARENT, edge.navigationBarColor)
        assertTrue(edge.attributes.flags and WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS != 0)
        assertEquals(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING, edge.attributes.softInputMode)
        assertTrue(edge.attributes.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0)
        assertTrue(edge.attributes.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0)
    }

    @Test
    @Config(sdk = [28])
    fun dimUsesPanelDurationAndEasingAfterItsFirstDrawableFrameWithoutThemeOrGeometry() {
        val activity = Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        android.provider.Settings.Global.putFloat(activity.contentResolver,
            android.provider.Settings.Global.WINDOW_ANIMATION_SCALE, 1f)
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val view = AssistantBackdropView(activity)
        val clock = Shadows.shadowOf(android.os.Looper.getMainLooper())
        view.open()
        repeat(40) { clock.idleFor(Duration.ofMillis(16)) }
        assertEquals(0f, view.reveal, "Cold composition must not consume entry")
        activity.setContentView(view)
        view.layout(0, 0, 100, 1000)
        view.draw(Canvas(Bitmap.createBitmap(100, 1000, Bitmap.Config.ARGB_8888)))
        // The first frame starts the clock; subsequent frames use the panel resource directly.
        clock.idleFor(Duration.ofMillis(16))
        val panel = AnimationUtils.loadAnimation(activity, R.anim.assistant_enter)
        repeat(9) { clock.idleFor(Duration.ofMillis(16)) }
        val expected = panel.interpolator.getInterpolation(144f / panel.duration)
        assertEquals(expected, view.reveal, 0.08f)
        repeat(12) { clock.idleFor(Duration.ofMillis(16)) }
        assertEquals(1f, view.reveal, "Settle with the panel, not four times later")
        view.open()
        view.draw(Canvas(Bitmap.createBitmap(100, 1000, Bitmap.Config.ARGB_8888)))
        repeat(6) { clock.idleFor(Duration.ofMillis(16)) }
        assertTrue(view.reveal > 0f && view.reveal < 1f)
        view.settleForExit()
        val exiting = view.reveal
        repeat(30) { clock.idleFor(Duration.ofMillis(16)) }
        assertEquals(exiting, view.reveal)
        view.open()
        view.clearAnimation()
        view.draw(Canvas(Bitmap.createBitmap(100, 1000, Bitmap.Config.ARGB_8888)))
        repeat(30) { clock.idleFor(Duration.ofMillis(16)) }
        assertEquals(0f, view.reveal, "Cancelled commit must not restart entry")
        view.open()
        view.draw(Canvas(Bitmap.createBitmap(100, 1000, Bitmap.Config.ARGB_8888)))
        repeat(6) { clock.idleFor(Duration.ofMillis(16)) }
        activity.setContentView(android.view.View(activity))
        val detached = view.reveal
        repeat(30) { clock.idleFor(Duration.ofMillis(16)) }
        assertEquals(detached, view.reveal, "Detach cancels the frame clock")
        activity.finish()
    }
}
