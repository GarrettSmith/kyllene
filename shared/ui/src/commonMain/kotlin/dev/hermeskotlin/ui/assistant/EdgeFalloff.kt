package dev.hermeskotlin.ui.assistant

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp

internal data class EdgeCorner(val center: Offset, val radius: Float)

internal interface EdgeCornerShape : Shape {
    fun edgeCorners(size: Size, density: Density): List<EdgeCorner>
}

internal fun edgeExpansionBlend(reveal: Float): Float {
    val expansion = ((reveal - 1f) / 5f).coerceIn(0f, 1f)
    return expansion * expansion * (3f - 2f * expansion)
}

/** Grow each hardware corner inward, keeping its two outer tangent edges stationary. */
internal fun expandEdgeCorners(corners: List<EdgeCorner>, size: Size, reveal: Float): List<EdgeCorner> {
    val blend = edgeExpansionBlend(reveal)
    if (blend == 0f || corners.size != 4) return corners
    var multiplier = 1f + 3f * blend
    // Adjacent arcs may meet, but must not cross. Preserve independent radii with one common factor.
    for (i in corners.indices) {
        val a = corners[i]
        val b = corners[(i + 1) % 4]
        val sum = a.radius + b.radius
        if (sum <= 0f) continue
        val gap = when (i) {
            0 -> b.center.x - a.center.x
            1 -> b.center.y - a.center.y
            2 -> a.center.x - b.center.x
            else -> a.center.y - b.center.y
        }
        val extent = if (i % 2 == 0) size.width else size.height
        multiplier = minOf(multiplier, (minOf(extent, gap + sum) / sum).coerceAtLeast(1f))
    }
    return corners.mapIndexed { i, corner ->
        val radius = corner.radius * multiplier
        val delta = radius - corner.radius
        corner.copy(center = corner.center + Offset(
            if (i == 0 || i == 3) delta else -delta,
            if (i < 2) delta else -delta,
        ), radius = radius)
    }
}

internal fun edgeCornerOutline(corners: List<EdgeCorner>): Outline = Outline.Generic(Path().apply {
    corners.forEachIndexed { i, (center, radius) ->
        if (radius == 0f) lineTo(center.x, center.y)
        else arcTo(Rect(center - Offset(radius, radius), Size(radius * 2f, radius * 2f)), 180f + i * 90f, 90f, i == 0)
    }
    close()
})

// Each column integrates to the original core/middle/outer zone's 2/4/8 dp.
// Interpolating their already-composited colors preserves brightness even on the translucent rim.
private val DEPTHS = listOf(0f, 1f, 3f, 6f, 9f, 14f)
private val WEIGHTS = listOf(listOf(1f, 1f, 0f, 0f, 0f, 0f), listOf(0f, 0f, 1f, 0.5f, 0f, 0f), listOf(0f, 0f, 1f, 1f, 0.625f, 0f))
// Hold the core farther inward during the entrance, then drop into a lighter outer tail.
// Both profiles use the same continuous gradients and the same 14dp extent.
private val EXPANDED_WEIGHTS = listOf(listOf(1f, 1f, 1f, 0.65f, 0f, 0f), listOf(0f, 0f, 0f, 0.35f, 0f, 0f), listOf(0f, 0f, 0f, 0f, 0.3f, 0f))

/** Paint up to the display bounds, not just the increasingly rounded entrance outline. */
internal fun DrawScope.drawEdgePerimeter(color: Color, outline: Outline, shoulderWidth: Float = 0f) {
    val opaque = color.copy(alpha = 1f)
    // Legacy/crisp paths use a stepped shoulder without requiring a nested shader.
    if (shoulderWidth > 0f) drawOutline(outline, opaque, style = Stroke(shoulderWidth))
    val canvas = drawContext.canvas
    canvas.save()
    canvas.clipPath(outline.edgePath(), ClipOp.Difference)
    drawRect(opaque)
    canvas.restore()
}

private fun Outline.edgePath(): Path = when (this) {
    is Outline.Rounded -> Path().apply { addRoundRect(roundRect) }
    is Outline.Rectangle -> Path().apply { addRect(rect) }
    is Outline.Generic -> path
}

internal fun DrawScope.drawEdgeFalloff(brush: Brush, outline: Outline, corners: List<EdgeCorner>, scale: Float, reveal: Float = 1f, perimeterColor: Color? = null) {
    if (scale <= 0f) return
    perimeterColor?.let { drawEdgePerimeter(it, outline) }
    // Voice still changes width, not the entrance profile. Smoothstep rejoins the exact old rim
    // with zero profile velocity as the unchanged 6x -> 1x reveal finishes.
    val blend = edgeExpansionBlend(reveal)
    val profile = if (blend == 0f) WEIGHTS else WEIGHTS.zip(EXPANDED_WEIGHTS).map { (resting, expanded) ->
        resting.zip(expanded).map { (a, b) -> a + (b - a) * blend }
    }
    val unit = 1.dp.toPx() * scale
    val canvas = drawContext.canvas
    val paint = Paint().apply { isAntiAlias = false }
    brush.applyTo(size, paint, 1f)
    // Retain the sweep's applied local matrix when nesting it in native composite shaders.
    val sweep = ShaderBrush(checkNotNull(paint.shader))
    fun scaled(alpha: Float) = Brush.composite(sweep,
        Brush.horizontalGradient(listOf(Color.White.copy(alpha = alpha), Color.White.copy(alpha = alpha))), BlendMode.DstIn)
    val outer = scaled(0.18f)
    val middle = Brush.composite(outer, scaled(0.4f), BlendMode.SrcOver)
    val core = Brush.composite(middle, sweep, BlendMode.SrcOver)
    // Start at the same opaque base as the exterior, then rejoin the existing messenger
    // colors by 3dp. At rest only the first 1dp changes; the rotating core and tail remain.
    val baseWeights = listOf(1f, blend, 0f, 0f, 0f, 0f)
    val zones = if (perimeterColor == null) listOf(core, middle, outer) else
        listOf(SolidColor(perimeterColor.copy(alpha = 1f)), core, middle, outer)
    val joinedProfile = if (perimeterColor == null) profile else listOf(baseWeights) + profile.map { weights ->
        weights.zip(baseWeights).map { (weight, base) -> weight * (1f - base) }
    }
    fun gradient(shader: (List<Float>) -> Brush): Brush = zones.zip(joinedProfile).map { (zone, weights) ->
        Brush.composite(zone, shader(weights), BlendMode.DstIn)
    }.reduce { a, b -> Brush.composite(a, b, BlendMode.Plus) }
    val bounds = when (outline) {
        is Outline.Rounded -> outline.roundRect.let { Rect(it.left, it.top, it.right, it.bottom) }
        is Outline.Rectangle -> outline.rect
        is Outline.Generic -> outline.path.getBounds()
    }
    val path = outline.edgePath()
    val w = bounds.width
    val h = bounds.height
    val o = bounds.topLeft
    val half = minOf(w, h) / 2f
    val tl = o + Offset(half, half)
    val tr = o + Offset(w - half, half)
    val br = o + Offset(w - half, h - half)
    val bl = o + Offset(half, h - half)
    val cornerRects = corners.mapIndexed { i, c -> Rect(
        if (i == 0 || i == 3) bounds.left else c.center.x,
        if (i < 2) bounds.top else c.center.y,
        if (i == 0 || i == 3) c.center.x else bounds.right,
        if (i < 2) c.center.y else bounds.bottom) }
    fun patch(points: List<Offset>, start: Offset, end: Offset, edgeIndex: Int) {
        val p = Path().apply {
            moveTo(points.first().x, points.first().y)
            for (point in points.drop(1)) lineTo(point.x, point.y)
            close()
        }
        var gradientStart = start
        var gradientEnd = end
        if (corners.size == 4) {
            fun tangent(c: EdgeCorner): Offset = c.center + when (edgeIndex) {
                0 -> Offset(0f, -c.radius)
                1 -> Offset(c.radius, 0f)
                2 -> Offset(0f, c.radius)
                else -> Offset(-c.radius, 0f)
            }
            val a = tangent(corners[edgeIndex])
            val delta = tangent(corners[(edgeIndex + 1) % 4]) - a
            if (delta.getDistance() > 0f) {
                gradientStart = a
                gradientEnd = a + Offset(-delta.y, delta.x) / delta.getDistance() * (14f * unit)
            }
        }
        gradient { weights -> Brush.linearGradient(*DEPTHS.zip(weights).map { (d, a) ->
            d / 14f to Color.White.copy(alpha = a)
        }.toTypedArray(), start = gradientStart, end = gradientEnd) }.applyTo(size, paint, 1f)
        canvas.drawPath(p, paint)
    }
    canvas.save()
    // The filled radial shader clamps to the opaque base outside its arc. Let it paint that
    // gap too: complementary antialiased SrcOver clips alone leave a translucent crescent.
    if (perimeterColor == null) canvas.clipPath(path)
    canvas.save()
    cornerRects.forEachIndexed { i, rect -> if (corners[i].radius > 0f) canvas.clipRect(rect, ClipOp.Difference) }
    patch(listOf(bounds.topLeft, bounds.topRight, tr, tl), o, o + Offset(0f, 14f * unit), 0)
    patch(listOf(bounds.topRight, bounds.bottomRight, br, tr), bounds.topRight, bounds.topRight - Offset(14f * unit, 0f), 1)
    patch(listOf(bounds.bottomRight, bounds.bottomLeft, bl, br), bounds.bottomLeft, bounds.bottomLeft - Offset(0f, 14f * unit), 2)
    patch(listOf(bounds.bottomLeft, bounds.topLeft, tl, bl), o, o + Offset(14f * unit, 0f), 3)
    canvas.restore()
    corners.forEachIndexed { i, corner ->
        val r = corner.radius
        if (r <= 0f) return@forEachIndexed
        gradient { weights ->
            val depth = r / unit
            val segment = DEPTHS.zipWithNext().indexOfFirst { (_, b) -> depth <= b }
            val centerAlpha = if (segment < 0) 0f else {
                val t = ((depth - DEPTHS[segment]) / (DEPTHS[segment + 1] - DEPTHS[segment])).coerceIn(0f, 1f)
                weights[segment] + (weights[segment + 1] - weights[segment]) * t
            }
            val stops = listOf(0f to Color.White.copy(alpha = centerAlpha)) + DEPTHS.zip(weights).asReversed().mapNotNull { (d, a) ->
                val position = 1f - d * unit / r
                if (position > 0f) position to Color.White.copy(alpha = a) else null
            }
            Brush.radialGradient(*stops.toTypedArray(), center = corner.center, radius = r)
        }.applyTo(size, paint, 1f)
        canvas.drawRect(cornerRects[i], paint)
    }
    canvas.restore()
}
