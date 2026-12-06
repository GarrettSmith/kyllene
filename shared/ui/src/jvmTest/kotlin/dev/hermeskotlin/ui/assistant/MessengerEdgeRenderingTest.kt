package dev.hermeskotlin.ui.assistant

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.hermeskotlin.designsystem.HermesTheme
import dev.hermeskotlin.designsystem.components.LocalGlow
import com.composeunstyled.theme.ColorScheme
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class MessengerEdgeRenderingTest {
    @Test
    fun peakRevealHasContinuousSpatialFalloffAcrossStraightAndRoundedEdges() = runComposeUiTest {
        mainClock.autoAdvance = false
        setContent {
            HermesTheme(ColorScheme.Dark) {
                CompositionLocalProvider(LocalGlow provides true, androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(1f)) {
                    Box(Modifier.size(360.dp).testTag("edge-surface")) {
                        Canvas(Modifier.matchParentSize()) { drawRect(Color(0xFF101010)) }
                        AssistantEdge(EdgeMood.Working, level = 0f, modifier = Modifier.matchParentSize())
                    }
                }
            }
        }
        fun capture(name: String): androidx.compose.ui.graphics.ImageBitmap {
            val image = onNodeWithTag("edge-surface").captureToImage()
            System.getenv("ASSISTANT_SPATIAL_EVIDENCE")?.let { dir ->
                File(dir).mkdirs()
                val pixelMap = image.toPixelMap()
                val bitmap = java.awt.image.BufferedImage(image.width, image.height, java.awt.image.BufferedImage.TYPE_INT_ARGB)
                for (y in 0 until image.height) for (x in 0 until image.width) bitmap.setRGB(x, y, pixelMap[x, y].toArgb())
                ImageIO.write(bitmap, "png", File(dir, "$name.png"))
            }
            return image
        }
        mainClock.advanceTimeBy(40, ignoreFrameDuration = true)
        capture("opening-040ms")
        mainClock.advanceTimeBy(100, ignoreFrameDuration = true)
        val image = capture("peak-spatial")
        val pixels = image.toPixelMap()
        // Sample through the complete 6x peak halo, including the zero-alpha end.
        val straight = (14..175).map { distance -> luminance(pixels[distance, 180]) }
        val corner = (14..175).map { distance ->
            val inward = distance / kotlin.math.sqrt(2f)
            luminance(pixels[(10.54f + inward).toInt(), (349.46f - inward).toInt()])
        }
        val straightJump = straight.zipWithNext().maxOf { (a, b) -> kotlin.math.abs(a - b) }
        val cornerJump = corner.zipWithNext().maxOf { (a, b) -> kotlin.math.abs(a - b) }
        assertTrue(luminance(pixels[50, 180]) > 0.08f, "The 6x peak must remain visible inside its 84px halo")
        assertTrue(kotlin.math.abs(luminance(pixels[100, 180]) - 16f / 255f) < 0.01f, "The halved peak must end before 100px")
        assertTrue(kotlin.math.abs(luminance(pixels[175, 180]) - 16f / 255f) < 0.01f, "Peak falloff must reach the backdrop")
        assertTrue(straight.max() - straight.min() > 0.08f, "Must sample a visible halo, not blank pixels: $straight")
        assertTrue(corner.max() - corner.min() > 0.025f, "Must sample a visible corner halo: $corner")
        assertTrue(straightJump < 0.055f, "Peak straight-edge spatial jump was $straightJump; profile=$straight")
        assertTrue(cornerJump < 0.055f, "Peak corner spatial jump was $cornerJump; profile=$corner")
        mainClock.advanceTimeBy(160, ignoreFrameDuration = true)
        capture("return-300ms")
        mainClock.advanceTimeBy(160, ignoreFrameDuration = true)
        val resting = capture("resting-460ms").toPixelMap()
        assertTrue(kotlin.math.abs(luminance(resting[30, 180]) - 16f / 255f) < 0.01f,
            "The halo must return to resting width on the unchanged 460ms schedule")
        mainClock.advanceTimeBy(500, ignoreFrameDuration = true)
        val spinning = capture("spinning-960ms").toPixelMap()
        assertTrue((40..320).any { y -> kotlin.math.abs(luminance(resting[1, y]) - luminance(spinning[1, y])) > 0.05f },
            "The highlight must keep rotating after the entrance settles")
    }

    @Test
    fun restingRimKeepsLegacyCoreAndIntegratedBrightnessAtEverySweepOpacity() {
        for (alpha in listOf(0.18f, 0.7f, 1f)) {
            val image = raster(alpha, 1f)
            val pixels = image.toPixelMap()
            val core = 1f - (1f - alpha) * (1f - 0.4f * alpha) * (1f - 0.18f * alpha)
            val middle = 1f - (1f - 0.4f * alpha) * (1f - 0.18f * alpha)
            val area = 2f * core + 4f * middle + 8f * 0.18f * alpha
            val actualArea = (0..20).sumOf { pixels[it, 180].alpha.toDouble() }.toFloat()
            assertTrue(kotlin.math.abs(pixels[0, 180].alpha - core) < 0.03f,
                "Core alpha=$alpha: actual=${pixels[0, 180].alpha} expected=$core")
            assertTrue(kotlin.math.abs(actualArea - area) < 0.06f,
                "Integrated alpha=$alpha: actual=$actualArea expected=$area")
        }
    }

    @Test
    fun reportedCornerOriginDoesNotIntroduceARadialToStraightSeam() {
        for (scale in listOf(1f, 6f)) for (onlyFirst in listOf(false, true)) {
            val pixels = raster(1f, scale, 4f, onlyFirst).toPixelMap()
            for (depth in 6..38) {
                assertTrue(kotlin.math.abs(pixels[39, depth].alpha - pixels[41, depth].alpha) < 0.025f,
                    "Offset corner seam scale=$scale depth=$depth: radial=${pixels[39, depth].alpha}, straight=${pixels[41, depth].alpha}")
                assertTrue(kotlin.math.abs(pixels[depth, 39].alpha - pixels[depth, 41].alpha) < 0.025f,
                    "Offset corner side seam scale=$scale depth=$depth")
            }
        }
    }

    private fun raster(alpha: Float, scale: Float, origin: Float = 0f, onlyFirst: Boolean = false): androidx.compose.ui.graphics.ImageBitmap {
        val image = androidx.compose.ui.graphics.ImageBitmap(360, 640)
        val corners = listOf(EdgeCorner(androidx.compose.ui.geometry.Offset(36f, 36f), 36f),
            EdgeCorner(androidx.compose.ui.geometry.Offset(324f, 36f), 36f),
            EdgeCorner(androidx.compose.ui.geometry.Offset(324f, 604f), 36f),
            EdgeCorner(androidx.compose.ui.geometry.Offset(36f, 604f), 36f)).mapIndexed { i, c ->
                if (!onlyFirst || i == 0) c.copy(center = c.center + androidx.compose.ui.geometry.Offset(origin, origin)) else c
            }
        val outline = androidx.compose.ui.graphics.Outline.Generic(androidx.compose.ui.graphics.Path().apply {
            corners.forEachIndexed { i, c ->
                arcTo(androidx.compose.ui.geometry.Rect(c.center - androidx.compose.ui.geometry.Offset(c.radius, c.radius),
                    androidx.compose.ui.geometry.Size(c.radius * 2f, c.radius * 2f)), 180f + i * 90f, 90f, i == 0)
            }
            close()
        })
        androidx.compose.ui.graphics.drawscope.CanvasDrawScope().draw(
            androidx.compose.ui.unit.Density(1f), androidx.compose.ui.unit.LayoutDirection.Ltr,
            androidx.compose.ui.graphics.Canvas(image), androidx.compose.ui.geometry.Size(360f, 640f)) {
            drawEdgeFalloff(androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(Color.White.copy(alpha = alpha), Color.White.copy(alpha = alpha))),
                outline, corners, scale)
        }
        return image
    }

    private fun luminance(color: Color): Float =
        (0.2126f * color.red + 0.7152f * color.green + 0.0722f * color.blue)
}
