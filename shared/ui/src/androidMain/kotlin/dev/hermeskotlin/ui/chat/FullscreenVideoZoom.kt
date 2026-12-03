package dev.hermeskotlin.ui.chat

import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import androidx.annotation.OptIn
import androidx.core.view.ViewCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView

/** Fullscreen only: transform the picture, never Media3's sibling controller or its hit targets. */
@OptIn(UnstableApi::class)
internal class FullscreenVideoZoom(view: PlayerView, zoomLabel: String, resetLabel: String) {
    private val picture = view.findViewById<View>(androidx.media3.ui.R.id.exo_content_frame)
    private var scale = 1f
    private var x = 0f
    private var y = 0f

    init {
        fun render() {
            val maxX = ((picture.width * scale - view.width) / 2f).coerceAtLeast(0f)
            val maxY = ((picture.height * scale - view.height) / 2f).coerceAtLeast(0f)
            x = x.coerceIn(-maxX, maxX)
            y = y.coerceIn(-maxY, maxY)
            picture.scaleX = scale
            picture.scaleY = scale
            picture.translationX = x
            picture.translationY = y
        }
        // Same focal-point calculation as the PDF viewer; bounds use the fitted video's actual dimensions.
        fun zoom(factor: Float, atX: Float, atY: Float, panX: Float = 0f, panY: Float = 0f) {
            if (!factor.isFinite() || factor <= 0f) return
            val next = (scale * factor).coerceIn(1f, 6f)
            val ratio = next / scale
            val focusX = atX - view.width / 2f
            val focusY = atY - view.height / 2f
            x = focusX + panX - (focusX - x) * ratio
            y = focusY + panY - (focusY - y) * ratio
            scale = next
            render()
        }
        var multiple = false
        var focusX = 0f
        var focusY = 0f
        val pinch = ScaleGestureDetector(view.context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                focusX = detector.focusX
                focusY = detector.focusY
                return true
            }
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                zoom(detector.scaleFactor, focusX, focusY, detector.focusX - focusX, detector.focusY - focusY)
                focusX = detector.focusX
                focusY = detector.focusY
                return true
            }
        }).apply { isQuickScaleEnabled = false }
        val taps = GestureDetector(view.context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(event: MotionEvent) = true
            override fun onSingleTapConfirmed(event: MotionEvent): Boolean {
                if (!multiple) view.performClick() // Keep the native controls toggle and accessibility click behavior.
                return true
            }
            override fun onDoubleTap(event: MotionEvent): Boolean {
                zoom((if (scale > 1f) 1f else 2.5f) / scale, event.x, event.y)
                return true
            }
            override fun onScroll(first: MotionEvent?, event: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
                if (!multiple && scale > 1f) zoom(1f, view.width / 2f, view.height / 2f, -distanceX, -distanceY)
                return true
            }
        })
        // Only unhandled background touches arrive here. Buttons and the time bar keep native dispatch.
        view.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) multiple = false
            if (event.pointerCount > 1) multiple = true
            pinch.onTouchEvent(event)
            taps.onTouchEvent(event)
            true
        }
        picture.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> render() }
        view.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> render() }
        ViewCompat.addAccessibilityAction(view, zoomLabel) { _, _ ->
            zoom(1.5f, view.width / 2f, view.height / 2f)
            true
        }
        ViewCompat.addAccessibilityAction(view, resetLabel) { _, _ ->
            zoom(1f / scale, view.width / 2f, view.height / 2f)
            true
        }
    }
}
