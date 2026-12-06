package dev.hermeskotlin.android.assist

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.WindowInsets
import android.view.animation.AnimationUtils
import dev.hermeskotlin.android.R
import java.time.Duration
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class AssistantOpeningScaleTest {
    // These writes affect only Robolectric's in-memory settings, never an adb device.
    private fun scales(window: Float, transition: Float = window) {
        val resolver = RuntimeEnvironment.getApplication().contentResolver
        Settings.Global.putFloat(resolver, Settings.Global.WINDOW_ANIMATION_SCALE, window)
        Settings.Global.putFloat(resolver, Settings.Global.TRANSITION_ANIMATION_SCALE, transition)
        Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
    }

    @Test fun positiveScalesPassMotionGateAndOpenWithoutDroppingTheBorrowedImage() {
        val context = RuntimeEnvironment.getApplication()
        for (scale in listOf(0.1f, 0.5f, 1f, 2f, 20f)) {
            scales(scale)
            assertTrue(assistantOpeningMotionEnabled(context), "scale=$scale")
            val view = AssistantBackdropView(context)
            val effect = view.openingScreenshot
            effect.begin(true, false, true, OpeningScreenGeometry(100, 200, 0), 0, scale)
            effect.offer(Bitmap.createBitmap(100, 200, Bitmap.Config.ARGB_8888), 1)
            view.boundOpeningScreenshot()
            view.open()
            assertTrue(effect.hasImage, "Opening at $scale must not cancel an admitted image")
            assertEquals((100 * scale).toLong().coerceIn(1, 100), effect.joinWindowMillis)
            assertEquals((180 * scale).toLong().coerceIn(1, 180), effect.durationMillis)
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(301))
            assertFalse(effect.hasImage, "Slow scales cannot extend the hard privacy deadline")
        }
    }

    @Test fun zeroAndInvalidScalesRemainExcludedInEitherSetting() {
        val context = RuntimeEnvironment.getApplication()
        for (scale in listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY)) {
            scales(scale, 1f)
            assertFalse(assistantOpeningMotionEnabled(context))
            scales(1f, scale)
            assertFalse(assistantOpeningMotionEnabled(context))
        }
        scales(0.5f)
        android.animation.ValueAnimator::class.java.getDeclaredMethod("setDurationScale", Float::class.javaPrimitiveType)
            .invoke(null, 0f)
        assertFalse(assistantOpeningMotionEnabled(context))
    }

    @Test fun halfScaleAdmissionClosesAtFiftyMillisAndStillRejectsFirstPaintLateCallbacks() {
        val geometry = OpeningScreenGeometry(100, 200, 0)
        val bitmap = Bitmap.createBitmap(100, 200, Bitmap.Config.ARGB_8888)
        for (arrival in listOf(50L, 51L)) {
            val effect = AssistantOpeningScreenshot()
            effect.begin(true, false, true, geometry, 0, 0.5f)
            effect.offer(bitmap, arrival)
            assertEquals(arrival == 50L, effect.hasImage)
        }
        val effect = AssistantOpeningScreenshot()
        effect.begin(true, false, true, geometry, 0, 0.5f)
        effect.draw(Canvas(bitmap), geometry, 0, 0, android.graphics.Rect(0, 0, 100, 200), 0f, 10)
        effect.offer(bitmap, 11)
        assertFalse(effect.hasImage)
    }

    @Test fun halfScaleBackdropClockContractsThenPaintsIdentityBeforeTheCardSettles() {
        scales(0.5f)
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(Duration.ofMillis(5))
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        activity.window.setDecorFitsSystemWindows(false)
        val view = AssistantBackdropView(activity)
        activity.setContentView(view)
        val clock = Shadows.shadowOf(Looper.getMainLooper())
        clock.idleFor(Duration.ofMillis(20))
        view.layout(0, 0, 100, 200)
        view.dispatchApplyWindowInsets(WindowInsets.Builder().build())
        val source = Bitmap.createBitmap(100, 200, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val now = SystemClock.uptimeMillis()
        view.openingScreenshot.begin(true, false, true,
            OpeningScreenGeometry(100, 200, view.display.rotation), now, 0.5f)
        view.openingScreenshot.offer(source, now)
        view.boundOpeningScreenshot()
        view.open()
        fun draw(): Bitmap {
            view.layout(0, 0, 100, 200)
            return Bitmap.createBitmap(100, 200, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        assertEquals(Color.RED, draw().getPixel(0, 100))
        repeat(5) { clock.idleFor(Duration.ofMillis(5)) }
        val peak = draw()
        assertEquals(0, Color.red(peak.getPixel(0, 100)), "The real backdrop draw contracts the screen")
        assertTrue(Color.red(peak.getPixel(50, 100)) > 0)
        repeat(14) { clock.idleFor(Duration.ofMillis(5)) }
        val aligned = draw()
        assertTrue(Color.red(aligned.getPixel(0, 100)) > 0, "Skipped tail still paints identity")
        assertFalse(view.openingScreenshot.hasImage, "90 ms screenshot clock releases the reference")
        val panel = AnimationUtils.loadAnimation(activity, R.anim.assistant_enter)
        val expected = panel.interpolator.getInterpolation((90f / (panel.duration * 0.5f)).coerceIn(0f, 1f))
        assertEquals(expected, view.reveal, 0.1f, "Dim uses the native card's scaled 150 ms duration")
        repeat(15) { clock.idleFor(Duration.ofMillis(5)) }
        assertEquals(1f, view.reveal)
        controller.pause().stop().destroy()
    }
}
