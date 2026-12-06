package dev.hermeskotlin.ui.assistant

import android.os.Build
import android.view.RoundedCorner
import android.view.WindowInsets
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

internal actual fun supportsSmoothEdgeFalloff(): Boolean = Build.VERSION.SDK_INT >= 28

@Composable
internal actual fun assistantEdgeShape(): Shape {
    val view = LocalView.current
    return remember(view) {
        object : EdgeCornerShape {
            override fun edgeCorners(size: Size, density: Density): List<EdgeCorner> {
                val location = IntArray(2)
                view.getLocationInWindow(location)
                return assistantEdgeCorners(view.rootWindowInsets, Offset(location[0].toFloat(), location[1].toFloat()), size, with(density) { 36.dp.toPx() })
            }

            override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
                val location = IntArray(2)
                view.getLocationInWindow(location)
                // The edge Canvas fills this native view. RoundedCorner centers are window pixels,
                // not dp or display pixels; remove the view origin, never the status/nav inset twice.
                return assistantEdgeOutline(view.rootWindowInsets, Offset(location[0].toFloat(), location[1].toFloat()), size, with(density) { 36.dp.toPx() })
            }
        }
    }
}

internal fun assistantEdgeOutline(insets: WindowInsets?, origin: Offset, size: Size, fallback: Float): Outline {
    val path = Path()
    for ((i, corner) in assistantEdgeCorners(insets, origin, size, fallback).withIndex()) {
        val (center, radius) = corner
        if (radius == 0f) path.lineTo(center.x, center.y)
        else path.arcTo(Rect(center - Offset(radius, radius), Size(radius * 2, radius * 2)), 180f + i * 90f, 90f, i == 0)
    }
    path.close()
    return Outline.Generic(path)
}

private fun assistantEdgeCorners(insets: WindowInsets?, origin: Offset, size: Size, fallback: Float): List<EdgeCorner> {
    val positions = intArrayOf(RoundedCorner.POSITION_TOP_LEFT, RoundedCorner.POSITION_TOP_RIGHT,
        RoundedCorner.POSITION_BOTTOM_RIGHT, RoundedCorner.POSITION_BOTTOM_LEFT)
    val defaults = listOf(
        Offset(fallback, fallback), Offset(size.width - fallback, fallback),
        Offset(size.width - fallback, size.height - fallback), Offset(fallback, size.height - fallback),
    )
    return positions.indices.map { i ->
        val corner = if (Build.VERSION.SDK_INT >= 31) insets?.getRoundedCorner(positions[i]) else null
        val radius = corner?.radius?.toFloat() ?: fallback
        val center = corner?.center?.let { Offset(it.x.toFloat(), it.y.toFloat()) - origin } ?: defaults[i]
        EdgeCorner(center, radius)
    }
}
