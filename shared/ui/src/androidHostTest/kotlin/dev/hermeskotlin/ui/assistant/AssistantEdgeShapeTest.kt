package dev.hermeskotlin.ui.assistant

import android.graphics.Region
import android.view.RoundedCorner
import android.view.WindowInsets
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.asAndroidPath
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AssistantEdgeShapeTest {
    @Test
    @Config(sdk = [26, 27, 28, 29, 35])
    fun smoothFalloffRequiresNestedHardwareShaderSupport() {
        assertEquals(android.os.Build.VERSION.SDK_INT >= 28, supportsSmoothEdgeFalloff())
        checkContour(null, Offset.Zero, FloatArray(8) { 36f })
    }

    @Test
    fun hardwareCornersKeepIndependentPixelRadiiAndRemoveTheViewOrigin() {
        val insets = WindowInsets.Builder()
        val radii = intArrayOf(20, 40, 60, 80)
        for (position in 0..3) {
            val radius = radii[position]
            val x = if (position == RoundedCorner.POSITION_TOP_LEFT || position == RoundedCorner.POSITION_BOTTOM_LEFT) radius else 300 - radius
            val y = if (position == RoundedCorner.POSITION_TOP_LEFT || position == RoundedCorner.POSITION_TOP_RIGHT) radius else 500 - radius
            insets.setRoundedCorner(position, RoundedCorner(position, radius, x + 11, y + 29))
        }
        checkContour(insets.build(), Offset(11f, 29f), floatArrayOf(20f, 20f, 40f, 40f, 60f, 60f, 80f, 80f))
    }

    @Test
    fun absentHardwareCornersKeepTheExistingFallback() {
        checkContour(null, Offset(11f, 29f), FloatArray(8) { 36f })
    }

    private fun checkContour(insets: WindowInsets?, origin: Offset, radii: FloatArray) {
        val outline = assistantEdgeOutline(insets, origin, Size(300f, 500f), 36f) as Outline.Generic
        val expected = android.graphics.Path().apply {
            addRoundRect(android.graphics.RectF(0f, 0f, 300f, 500f), radii, android.graphics.Path.Direction.CW)
        }
        val clip = Region(-100, -100, 400, 600)
        val actualRegion = Region().apply { setPath(outline.path.asAndroidPath(), clip) }
        val expectedRegion = Region().apply { setPath(expected, clip) }
        for (y in 0..500 step 5) for (x in 0..300 step 5) {
            assertEquals(expectedRegion.contains(x, y), actualRegion.contains(x, y), "Corner coverage at $x,$y")
        }
    }
}
