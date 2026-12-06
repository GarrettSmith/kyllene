package dev.hermeskotlin.ui.assistant

/** The screenshot cropped to the panel's width and bottom, without stretching away the status area. */
internal class CircleViewport(displayWidth: Int, displayHeight: Int, width: Int, height: Int) {
    private val scale = maxOf(width.toFloat() / displayWidth, height.toFloat() / displayHeight)
    private val left = (displayWidth - width / scale) / 2f
    private val top = displayHeight - height / scale

    fun toDisplay(region: ScreenRegion) = ScreenRegion(
        region.left / scale + left, region.top / scale + top,
        region.right / scale + left, region.bottom / scale + top,
    )

    fun toOverlay(region: ScreenRegion) = ScreenRegion(
        (region.left - left) * scale, (region.top - top) * scale,
        (region.right - left) * scale, (region.bottom - top) * scale,
    )
}
