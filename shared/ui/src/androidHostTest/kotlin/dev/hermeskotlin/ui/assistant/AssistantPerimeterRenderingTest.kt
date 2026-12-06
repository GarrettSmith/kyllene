package dev.hermeskotlin.ui.assistant

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.hermeskotlin.designsystem.AccentPalette
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AssistantPerimeterRenderingTest {
    private val size = Size(360f, 800f)
    private val resting = listOf(
        EdgeCorner(Offset(36f, 36f), 36f), EdgeCorner(Offset(324f, 36f), 36f),
        EdgeCorner(Offset(324f, 764f), 36f), EdgeCorner(Offset(36f, 764f), 36f),
    )
    private val accents = listOf(
        "blue-light" to AccentPalette.Blue.light.accent,
        "blue-dark" to AccentPalette.Blue.dark.accent,
        "violet-light" to AccentPalette.Violet.light.accent,
        "violet-dark" to AccentPalette.Violet.dark.accent,
    )

    @Test
    fun expandedCornerGapAndItsJoinAreSolidBaseAccentAtEverySweepOpacity() {
        for ((name, accent) in accents) for (opacity in listOf(0.18f, 0.7f, 1f)) {
            val corners = expandEdgeCorners(resting, size, 6f)
            val bitmap = raster(corners, 6f, accent, opacity)
            // Include every pixel outside the expanding arc, not only the old hardware corner.
            // Continue 5px inward across the clip into the opaque shoulder to catch a crescent/seam.
            for (corner in corners) {
                val left = if (corner.center.x < 180f) 0 else corner.center.x.toInt()
                val top = if (corner.center.y < 400f) 0 else corner.center.y.toInt()
                for (y in top until top + corner.radius.toInt()) for (x in left until left + corner.radius.toInt()) {
                    val distance = hypot(x + 0.5f - corner.center.x, y + 0.5f - corner.center.y)
                    if (distance >= corner.radius - 5f) {
                        assertEquals(accent.toArgb(), bitmap.getPixel(x, y),
                            "$name opacity=$opacity solid exterior/arc join at ($x,$y)")
                    }
                }
            }
            assertEquals(accent.toArgb(), bitmap.getPixel(180, 0), "Solid straight-edge shoulder")
            assertEquals(0, android.graphics.Color.alpha(bitmap.getPixel(180, 400)), "No backdrop wash")
            assertTrue(android.graphics.Color.alpha(bitmap.getPixel(50, 400)) in 1..254, "Retain the inward fade")
            assertEquals(0, android.graphics.Color.alpha(bitmap.getPixel(84, 400)), "Keep the 84px peak extent")
        }
    }

    @Test
    fun radialAndStraightPatchesJoinWithoutColorOrAlphaSeams() {
        for (reveal in listOf(1f, 2f, 3.5f, 6f)) {
            val corners = expandEdgeCorners(resting, size, reveal)
            val radius = corners[0].radius.toInt()
            val bitmap = raster(corners, reveal, AccentPalette.Violet.dark.accent, 0.18f)
            for (depth in 0..minOf(radius - 3, (reveal * 14f).toInt())) {
                for (right in listOf(false, true)) for (bottom in listOf(false, true)) {
                    fun x(value: Int) = if (right) 359 - value else value
                    fun y(value: Int) = if (bottom) 799 - value else value
                    assertNear(bitmap.getPixel(x(radius - 1), y(depth)), bitmap.getPixel(x(radius + 1), y(depth)),
                        "Horizontal join reveal=$reveal depth=$depth right=$right bottom=$bottom")
                    assertNear(bitmap.getPixel(x(depth), y(radius - 1)), bitmap.getPixel(x(depth), y(radius + 1)),
                        "Vertical join reveal=$reveal depth=$depth right=$right bottom=$bottom")
                }
            }
        }
    }

    @Test
    fun rotationChangesOnlyTheInwardMessengerNotTheSolidGap() {
        val accent = AccentPalette.Violet.dark.accent
        val corners = expandEdgeCorners(resting, size, 6f)
        val first = raster(corners, 6f, accent, 0.7f)
        val rotated = raster(corners, 6f, accent, 0.7f, phase = 90f)
        for ((x, y) in listOf(5 to 5, 20 to 20, 339 to 20, 20 to 779, 339 to 779)) {
            assertEquals(accent.toArgb(), first.getPixel(x, y))
            assertEquals(first.getPixel(x, y), rotated.getPixel(x, y), "The solid gap must not rotate")
        }
        assertTrue((200..600).any { first.getPixel(30, it) != rotated.getPixel(30, it) }, "The inward messenger still rotates")
    }

    @Test
    fun legacyAndGlowDisabledStrokesAlsoMeetAnOpaqueExterior() {
        val accent = AccentPalette.Violet.light.accent
        val corners = expandEdgeCorners(resting, size, 6f)
        val outline = edgeCornerOutline(corners)
        for (glow in listOf(false, true)) {
            val bitmap = Bitmap.createBitmap(360, 800, Bitmap.Config.ARGB_8888)
            CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(android.graphics.Canvas(bitmap)), size) {
                val brush = Brush.horizontalGradient(listOf(Color.White.copy(alpha = 0.18f), Color.White.copy(alpha = 0.18f)))
                val strokes = if (glow) listOf(28f to 0.18f, 12f to 0.4f, 4f to 1f) else listOf(4f to 1f)
                for ((width, alpha) in strokes) drawOutline(outline, brush, alpha, style = Stroke(width * 6f))
                drawEdgePerimeter(accent, outline, shoulderWidth = 12f)
            }
            for (depth in 0..4) {
                assertEquals(accent.toArgb(), bitmap.getPixel(180, depth), "Stepped shoulder glow=$glow depth=$depth")
                assertEquals(accent.toArgb(), bitmap.getPixel(depth, 180), "Stepped side shoulder glow=$glow depth=$depth")
            }
            assertEquals(accent.toArgb(), bitmap.getPixel(20, 20), "Cover the expanded corner gap glow=$glow")
            assertEquals(0, android.graphics.Color.alpha(bitmap.getPixel(180, 400)), "No wash glow=$glow")
        }
    }

    @Test
    fun nativeBeforeAfterComparisonKeepsInteriorTailAndRestGeometry() {
        for ((name, accent) in accents) for ((phase, reveal) in listOf("peak" to 6f, "rest" to 1f)) {
            val corners = expandEdgeCorners(resting, size, reveal)
            val before = raster(corners, reveal, accent, 0.18f, filled = false)
            val after = raster(corners, reveal, accent, 0.18f)
            save("$name-$phase-before", before)
            save("$name-$phase-after", after)
            assertEquals(0, android.graphics.Color.alpha(before.getPixel(5, 5)))
            assertEquals(accent.toArgb(), after.getPixel(5, 5))
            // The solid core changes, not the existing middle/outer tail, outline or extent.
            for (depth in (9f * reveal).toInt()..(14f * reveal).toInt() + 2) {
                assertEquals(before.getPixel(depth, 400), after.getPixel(depth, 400), "Unchanged tail $name $phase depth=$depth")
            }
        }
    }

    private fun raster(corners: List<EdgeCorner>, reveal: Float, accent: Color, opacity: Float, filled: Boolean = true, phase: Float = 0f): Bitmap {
        val bitmap = Bitmap.createBitmap(360, 800, Bitmap.Config.ARGB_8888)
        val outline = edgeCornerOutline(corners)
        val brush = Brush.sweepGradient(listOf(accent.copy(alpha = opacity), Color.White.copy(alpha = opacity), accent.copy(alpha = opacity))) as ShaderBrush
        brush.transform = Matrix().apply {
            translate(180f, 400f)
            rotateZ(phase)
            translate(-180f, -400f)
        }
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(android.graphics.Canvas(bitmap)), size) {
            drawEdgeFalloff(brush, outline, corners, reveal, reveal, if (filled) accent else null)
        }
        return bitmap
    }

    private fun assertNear(a: Int, b: Int, message: String) {
        val alphaA = a ushr 24
        val alphaB = b ushr 24
        assertTrue(abs(alphaA - alphaB) <= 8, "$message alpha")
        // Compare visible colors over both backgrounds, not unstable unpremultiplied RGB
        // on nearly transparent tail pixels.
        for (background in listOf(0, 255)) for (shift in listOf(0, 8, 16)) {
            fun composited(pixel: Int, alpha: Int) =
                ((pixel ushr shift and 255) * alpha + background * (255 - alpha)) / 255f
            assertTrue(abs(composited(a, alphaA) - composited(b, alphaB)) <= 8,
                "$message channel=$shift background=$background")
        }
    }

    private fun save(name: String, bitmap: Bitmap) {
        System.getenv("ASSISTANT_PERIMETER_EVIDENCE")?.let { directory ->
            val file = File(directory, "$name.png")
            file.parentFile?.mkdirs()
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
