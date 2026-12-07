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
import java.time.Duration
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class AssistantOpeningReadinessTest {
    private fun exercise(firstPaint: Long, ready: Long, cancel: Boolean = false) {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = controller.get()
            Settings.Global.putFloat(activity.contentResolver, Settings.Global.WINDOW_ANIMATION_SCALE, 0.5f)
            Settings.Global.putFloat(activity.contentResolver, Settings.Global.TRANSITION_ANIMATION_SCALE, 0.5f)
            Settings.Global.putFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
            activity.window.setDecorFitsSystemWindows(false)
            val view = AssistantBackdropView(activity)
            activity.setContentView(view)
            val clock = Shadows.shadowOf(Looper.getMainLooper())
            clock.idleFor(Duration.ofMillis(20))
            view.layout(0, 0, 100, 200)
            view.dispatchApplyWindowInsets(WindowInsets.Builder().build())
            val source = Bitmap.createBitmap(100, 200, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
            val began = SystemClock.uptimeMillis()
            fun advanceTo(elapsed: Long) {
                clock.idleFor(Duration.ofMillis((began + elapsed - SystemClock.uptimeMillis()).coerceAtLeast(0)))
            }
            fun draw(): Bitmap {
                view.layout(0, 0, 100, 200)
                return Bitmap.createBitmap(100, 200, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
            }
            view.openingScreenshot.begin(true, false, true,
                OpeningScreenGeometry(100, 200, view.display.rotation), began, 0.5f)
            view.boundOpeningScreenshot()
            advanceTo(3)
            view.openingScreenshot.offer(source, SystemClock.uptimeMillis())
            view.open()
            advanceTo(firstPaint)
            assertEquals(Color.RED, draw().getPixel(0, 100), "Timely callback survives delayed first paint at identity")
            assertTrue(view.openingScreenshot.hasImage)
            // Model a delayed hardware commit explicitly. Host software fallback would otherwise
            // report readiness on the next animation frame; this is not GPU presentation proof.
            val start = AssistantBackdropView::class.java.getDeclaredField("start").let {
                it.isAccessible = true
                it.get(view) as Runnable
            }
            view.removeCallbacks(start)
            advanceTo(ready - 1)
            val waiting = draw()
            if (ready < 300) {
                assertEquals(Color.RED, waiting.getPixel(0, 100), "Waiting for commit must not consume the 90 ms clock")
            } else {
                assertFalse(view.openingScreenshot.hasImage, "Deadline releases even before readiness")
            }
            if (cancel) view.settleForExit()
            advanceTo(ready)
            start.run()
            if (cancel || ready >= 300) {
                advanceTo(ready + 23)
                draw()
                assertFalse(view.openingScreenshot.hasImage, "Cancellation/deadline cannot replay at readiness")
                if (cancel) assertEquals(0f, view.reveal, "Stale readiness cannot restart entry")
            } else {
                advanceTo(ready + 23)
                val contracted = draw()
                assertEquals(0, Color.red(contracted.getPixel(0, 100)), "Clock starts at readiness, not first paint")
                assertTrue(Color.red(contracted.getPixel(50, 100)) > 0)
                advanceTo(ready + 90)
                assertTrue(Color.red(draw().getPixel(0, 100)) > 0, "Skipped tail paints identity")
                assertFalse(view.openingScreenshot.hasImage)
            }
            advanceTo(301)
            assertFalse(view.openingScreenshot.hasImage)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun timelyThreeMillisCallbackSurvivesFormer145MillisFirstPaintRejection() = exercise(145, 180)

    @Test fun halfScaleNinetyMillisClockIsNotConsumedBetweenFirstPaintAndReadiness() = exercise(45, 117)

    @Test fun lateCommitCannotExtendHardThreeHundredMillisDeadline() = exercise(145, 317)

    @Test fun exitWhileAwaitingReadinessCannotRestartContraction() = exercise(45, 117, cancel = true)
}
