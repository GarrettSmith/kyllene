package dev.hermeskotlin.android.assist

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import androidx.core.graphics.withClip

internal data class OpeningScreenGeometry(val width: Int, val height: Int, val rotation: Int)

/** Borrows only this opening's OS bitmap; never copies, recycles, encodes or sends it. Main thread only. */
internal class AssistantOpeningScreenshot {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val identity = android.graphics.Matrix()
    private var image: Bitmap? = null
    private var geometry: OpeningScreenGeometry? = null
    private var openedAt = 0L
    private var pending = false
    private var ambiguous = false
    var joinWindowMillis = 100L
        private set
    var durationMillis = 180L
        private set
    var accepting = false
        private set
    val hasImage: Boolean get() = image != null

    fun begin(expected: Boolean, resume: Boolean, safe: Boolean, geometry: OpeningScreenGeometry?, now: Long,
        windowScale: Float = 1f) {
        cancel()
        // Screenshot callbacks have no invocation id. Never attribute an unresolved older request
        // to a new show, even after a timeout or a null callback. Ambiguity lasts for this session.
        if (pending) ambiguous = true
        pending = expected
        this.geometry = geometry
        openedAt = now
        // Follow faster native card entries, but never extend screenshot admission or retention
        // for slow animations. Arrival has at most 100 ms; motion gets at most 180 ms after
        // first-frame readiness, always truncated by the independent 300 ms retention cap.
        joinWindowMillis = (100 * windowScale).toLong().coerceIn(1L, 100L)
        durationMillis = (180 * windowScale).toLong().coerceIn(1L, 180L)
        accepting = expected && !resume && safe && windowScale.isFinite() && windowScale > 0f &&
            !ambiguous && geometry != null &&
            geometry.width > 0 && geometry.height > 0 &&
            geometry.width.toLong() * geometry.height * 4 <= MAX_BYTES
    }

    fun offer(bitmap: Bitmap?, now: Long) {
        val expected = pending
        pending = false
        if (!expected || !accepting || now - openedAt !in 0..joinWindowMillis) {
            cancel()
            return
        }
        accepting = false
        val size = geometry ?: return
        if (bitmap == null || bitmap.isRecycled || bitmap.width != size.width || bitmap.height != size.height ||
            runCatching { bitmap.allocationByteCount.toLong() > MAX_BYTES }.getOrDefault(true)) return
        image = bitmap
    }

    fun draw(canvas: Canvas, current: OpeningScreenGeometry?, screenX: Int, screenY: Int,
        content: Rect, progress: Float, now: Long) {
        accepting = false // No screenshot may appear after the first backdrop paint.
        val bitmap = image ?: return
        if (current == null || current != geometry || screenX != 0 || screenY != 0 || content.isEmpty ||
            canvas.width != current.width || canvas.height != current.height ||
            bitmap.isRecycled || !progress.isFinite() || now - openedAt !in 0..300 ||
            (bitmap.config == Bitmap.Config.HARDWARE && !canvas.isHardwareAccelerated)) {
            cancel()
            return
        }
        // Contract briefly, then ease to exact identity before removing the borrowed image.
        // The card, dim and edge are separate paint above this, never part of the transform.
        val contraction = when {
            progress < 0.25f -> smooth(progress / 0.25f)
            progress < 0.9f -> 1f - smooth((progress - 0.25f) / 0.65f)
            else -> 0f
        }
        val scale = 1f - 0.04f * contraction
        canvas.withClip(content) {
            scale(scale, scale, current.width / 2f, current.height / 2f)
            // The matrix overload ignores bitmap/canvas density; screen pixels must stay 1:1.
            drawBitmap(bitmap, identity, paint)
        }
        // A missed tail frame must still paint identity, not drop a contracted buffer outright.
        if (progress >= 1f) cancel()
    }

    fun cancel() {
        accepting = false
        image = null
    }

    fun expire() = cancel()

    private fun smooth(value: Float): Float = value.coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }

    private companion object {
        const val MAX_BYTES = 16L * 1024 * 1024
    }
}
