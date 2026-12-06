package dev.hermeskotlin.ui.assistant

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EdgeCornerExpansionTest {
    private val size = Size(360f, 800f)
    private val corners = listOf(
        EdgeCorner(Offset(20f, 20f), 20f),
        EdgeCorner(Offset(330f, 30f), 30f),
        EdgeCorner(Offset(320f, 760f), 40f),
        EdgeCorner(Offset(10f, 790f), 10f),
    )

    @Test
    fun revealReachesFourTimesEachHardwareRadiusAndReturnsExactly() {
        for (reveal in listOf(0f, 0.5f, 1f, 1.001f, 2f, 3.5f, 5f, 6f, 7f)) {
            val expanded = expandEdgeCorners(corners, size, reveal)
            val progress = ((reveal - 1f) / 5f).coerceIn(0f, 1f)
            val blend = progress * progress * (3f - 2f * progress)
            corners.zip(expanded).forEachIndexed { i, (rest, current) ->
                assertEquals(rest.radius * (1f + 3f * blend), current.radius, 0.0001f)
                assertEquals(rest.center.x + (if (i == 0 || i == 3) -rest.radius else rest.radius),
                    current.center.x + (if (i == 0 || i == 3) -current.radius else current.radius), 0.0001f)
                assertEquals(rest.center.y + (if (i < 2) -rest.radius else rest.radius),
                    current.center.y + (if (i < 2) -current.radius else current.radius), 0.0001f)
            }
            if (reveal <= 1f) assertEquals(corners, expanded)
        }
        assertEquals(corners, expandEdgeCorners(corners, size, 1f))
    }

    @Test
    fun onlyDisplayBoundsLimitGrowthAndPreserveIndependentRadii() {
        val peak = expandEdgeCorners(corners, Size(360f, 800f), 6f)
        assertEquals(listOf(80f, 120f, 160f, 40f), peak.map { it.radius })
        val narrow = listOf(
            EdgeCorner(Offset(30f, 30f), 30f), EdgeCorner(Offset(60f, 40f), 40f),
            EdgeCorner(Offset(80f, 480f), 20f), EdgeCorner(Offset(10f, 490f), 10f),
        )
        val constrained = expandEdgeCorners(narrow, Size(100f, 500f), 6f)
        assertEquals(100f, constrained[0].radius + constrained[1].radius, 0.0001f)
        narrow.zip(constrained).forEach { (a, b) -> assertEquals(constrained[0].radius / 30f, b.radius / a.radius, 0.0001f) }
        assertTrue(constrained[0].center.x <= constrained[1].center.x + 0.0001f)
        assertEquals(narrow, expandEdgeCorners(narrow, Size(100f, 500f), 1f))
    }

    @Test
    fun shiftedHardwareEdgesAndSquareCornersRemainAnchored() {
        val shifted = corners.map { it.copy(center = it.center + Offset(4f, 7f)) }
        val expanded = expandEdgeCorners(shifted, size, 6f)
        assertEquals(Offset(84f, 87f), expanded[0].center)
        val square = corners.map { it.copy(radius = 0f) }
        assertEquals(square, expandEdgeCorners(square, size, 6f))
    }
}
