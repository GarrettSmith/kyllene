package dev.hermeskotlin.ui.assistant

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import java.io.File
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AssistantCornerRenderingTest {
    private val size = Size(360f, 800f)
    private val resting = listOf(
        EdgeCorner(Offset(36f, 36f), 36f), EdgeCorner(Offset(324f, 36f), 36f),
        EdgeCorner(Offset(324f, 764f), 36f), EdgeCorner(Offset(36f, 764f), 36f),
    )

    @Test
    fun peakAndRestRenderAnchoredCornersWithContinuousJoins() {
        for ((name, reveal) in listOf("peak" to 6f, "rest" to 1f)) {
            val corners = expandEdgeCorners(resting, size, reveal)
            val radius = if (reveal == 6f) 144 else 36
            assertEquals(radius.toFloat(), corners[0].radius)
            val bitmap = raster(corners, reveal)
            save(name, bitmap)
            assertEquals(0, alpha(bitmap, 5, 5), "The corner must follow its rounded clip")
            assertTrue(alpha(bitmap, radius + 2, 1) > 200, "Top edge stays at y=0")
            assertTrue(alpha(bitmap, 1, radius + 2) > 200, "Left edge stays at x=0")
            // Both sides of every radial/straight tangent, at visible depths inside the halo.
            for (depth in 1..minOf(radius - 3, (reveal * 9f).toInt())) {
                for (right in listOf(false, true)) for (bottom in listOf(false, true)) {
                    fun x(value: Int) = if (right) 359 - value else value
                    fun y(value: Int) = if (bottom) 799 - value else value
                    assertTrue(abs(alpha(bitmap, x(radius - 1), y(depth)) - alpha(bitmap, x(radius + 1), y(depth))) <= 8,
                        "$name horizontal seam at depth=$depth right=$right bottom=$bottom")
                    assertTrue(abs(alpha(bitmap, x(depth), y(radius - 1)) - alpha(bitmap, x(depth), y(radius + 1))) <= 8,
                        "$name vertical seam at depth=$depth right=$right bottom=$bottom")
                }
            }
        }
    }

    @Test
    fun settledPixelsAreExactlyTheOriginalHardwareFallback() {
        val settled = raster(expandEdgeCorners(resting, size, 1f), 1f)
        val legacy = raster(resting, 1f, assistantEdgeOutline(null, Offset.Zero, size, 36f))
        val a = IntArray(360 * 800)
        val b = IntArray(a.size)
        settled.getPixels(a, 0, 360, 0, 0, 360, 800)
        legacy.getPixels(b, 0, 360, 0, 0, 360, 800)
        assertTrue(a.contentEquals(b), "Rest must be pixel-identical to the existing outline and falloff")
    }

    private fun raster(corners: List<EdgeCorner>, reveal: Float, outline: Outline = edgeCornerOutline(corners)): Bitmap {
        val bitmap = Bitmap.createBitmap(360, 800, Bitmap.Config.ARGB_8888)
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(android.graphics.Canvas(bitmap)), size) {
            drawEdgeFalloff(Brush.horizontalGradient(listOf(Color.White, Color.White)), outline, corners, reveal, reveal)
        }
        return bitmap
    }

    private fun alpha(bitmap: Bitmap, x: Int, y: Int): Int = android.graphics.Color.alpha(bitmap.getPixel(x, y))

    private fun save(name: String, bitmap: Bitmap) {
        System.getenv("ASSISTANT_RADIUS_EVIDENCE")?.let { directory ->
            val file = File(directory, "$name.png")
            file.parentFile?.mkdirs()
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
