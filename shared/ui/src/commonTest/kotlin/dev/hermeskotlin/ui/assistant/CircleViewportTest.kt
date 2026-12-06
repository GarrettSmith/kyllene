package dev.hermeskotlin.ui.assistant

import kotlin.test.Test
import kotlin.test.assertEquals

class CircleViewportTest {
    @Test
    fun excludingStatusKeepsScreenshotPixelsAtTheirOriginalScreenPosition() {
        val viewport = CircleViewport(1080, 2400, 1080, 2328)
        assertEquals(ScreenRegion(0f, 72f, 1080f, 2400f),
            viewport.toDisplay(ScreenRegion(0f, 0f, 1080f, 2328f)))
        val text = ScreenRegion(100f, 200f, 400f, 240f)
        assertEquals(ScreenRegion(100f, 128f, 400f, 168f), viewport.toOverlay(text))
        assertEquals(text, viewport.toDisplay(viewport.toOverlay(text)))
    }

    @Test
    fun fullDisplayAndChangedAspectRatiosUseTheSameInverseForTapsAndCrops() {
        val full = CircleViewport(1080, 2400, 1080, 2400)
        val region = ScreenRegion(20f, 30f, 100f, 120f)
        assertEquals(region, full.toOverlay(region))
        for (viewport in listOf(CircleViewport(2400, 1080, 1080, 2328), CircleViewport(1080, 2400, 2328, 1080))) {
            val actual = viewport.toOverlay(viewport.toDisplay(region))
            assertEquals(region.left, actual.left, 0.001f)
            assertEquals(region.top, actual.top, 0.001f)
            assertEquals(region.right, actual.right, 0.001f)
            assertEquals(region.bottom, actual.bottom, 0.001f)
        }
    }
}
