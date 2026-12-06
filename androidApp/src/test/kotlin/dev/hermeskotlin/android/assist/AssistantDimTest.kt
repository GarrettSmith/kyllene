package dev.hermeskotlin.android.assist

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import java.time.Duration
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@org.robolectric.annotation.LooperMode(org.robolectric.annotation.LooperMode.Mode.PAUSED)
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class AssistantDimTest {
    private fun draw(view: AssistantBackdropView) =
        Bitmap.createBitmap(100, 1000, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }

    @Test
    fun openingSweepsUpWithASoftFrontThenSettlesAtTwentyFourPercent() {
        val view = AssistantBackdropView(RuntimeEnvironment.getApplication())
        view.layout(0, 0, 100, 1000)
        view.reveal = 0f
        assertEquals(0, Color.alpha(draw(view).getPixel(50, 999)))
        view.reveal = 0.5f
        val moving = draw(view)
        assertEquals(0, Color.alpha(moving.getPixel(50, 100)))
        assertTrue(Color.alpha(moving.getPixel(50, 500)) in 1..60)
        assertEquals(61, Color.alpha(moving.getPixel(50, 900)))
        view.reveal = 1f
        val settled = draw(view)
        assertEquals(61, Color.alpha(settled.getPixel(50, 0)))
        assertEquals(61, Color.alpha(settled.getPixel(50, 999)))
    }

    @Test
    fun backdropHasNoStationaryAccentAtRestOrDuringExit() {
        val view = AssistantBackdropView(RuntimeEnvironment.getApplication())
        view.layout(0, 0, 100, 1000)
        for (progress in listOf(0.25f, 0.5f, 0.75f, 1f)) {
            view.reveal = progress
            val bitmap = draw(view)
            assertTrue((0 until 1000).all { y ->
                val pixel = bitmap.getPixel(50, y)
                Color.red(pixel) == 0 && Color.green(pixel) == 0 && Color.blue(pixel) == 0
            }, "Only the rotating perimeter owns accent paint")
        }
        view.settleForExit()
        assertEquals(Color.argb(61, 0, 0, 0), draw(view).getPixel(50, 950))
    }

    @Test
    fun reducedMotionSettlesDimWithoutQueuedEntry() {
        val context = RuntimeEnvironment.getApplication()
        android.provider.Settings.Global.putFloat(context.contentResolver,
            android.provider.Settings.Global.WINDOW_ANIMATION_SCALE, 0f)
        val view = AssistantBackdropView(context)
        view.layout(0, 0, 100, 1000)
        view.open()
        val bitmap = draw(view)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        assertEquals(1f, view.reveal)
        assertEquals(Color.argb(61, 0, 0, 0), bitmap.getPixel(50, 416))
        assertEquals(Color.argb(61, 0, 0, 0), bitmap.getPixel(50, 950))
    }

    @Test
    fun interruptedOpeningDismissesUniformlyWithoutIncreasingItsDim() {
        val view = AssistantBackdropView(RuntimeEnvironment.getApplication())
        view.layout(0, 0, 100, 1000)
        view.reveal = 0.4f
        view.settleForExit()
        val bitmap = draw(view)
        assertEquals(Color.alpha(bitmap.getPixel(50, 50)), Color.alpha(bitmap.getPixel(50, 950)))
        assertTrue(Color.alpha(bitmap.getPixel(50, 50)) in 1..60)
    }
}
