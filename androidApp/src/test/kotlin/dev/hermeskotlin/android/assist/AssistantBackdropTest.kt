package dev.hermeskotlin.android.assist

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class AssistantBackdropTest {
    @Test
    fun openingSweepsUpWithASoftFrontThenSettlesAtTwentyFourPercent() {
        val view = AssistantBackdropView(RuntimeEnvironment.getApplication())
        view.layout(0, 0, 100, 1000)
        fun alpha(y: Int): Int {
            val bitmap = Bitmap.createBitmap(100, 1000, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            return Color.alpha(bitmap.getPixel(50, y))
        }
        view.reveal = 0f
        assertEquals(0, alpha(999))
        view.reveal = 0.5f
        assertEquals(0, alpha(100))
        assertTrue(alpha(500) in 1..60)
        assertEquals(61, alpha(900))
        view.reveal = 1f
        assertEquals(61, alpha(0))
        assertEquals(61, alpha(999))
    }

    @Test
    fun interruptedOpeningDismissesUniformlyWithoutIncreasingItsDim() {
        val view = AssistantBackdropView(RuntimeEnvironment.getApplication())
        view.layout(0, 0, 100, 1000)
        view.reveal = 0.4f
        view.settleForExit()
        val bitmap = Bitmap.createBitmap(100, 1000, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        assertEquals(Color.alpha(bitmap.getPixel(50, 50)), Color.alpha(bitmap.getPixel(50, 950)))
        assertTrue(Color.alpha(bitmap.getPixel(50, 50)) in 1..60)
    }
}
