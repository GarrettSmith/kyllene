package dev.hermeskotlin.android.assist

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.View
import android.view.animation.AnimationUtils
import dev.hermeskotlin.android.R

/** Paint only: the edge window owns input policy and the native dismissal transition. */
internal class AssistantBackdropView(context: Context) : View(context) {
    private val paint = Paint()
    private val gradient = LinearGradient(0f, 0f, 0f, 1f,
        Color.TRANSPARENT, Color.argb(61, 0, 0, 0), Shader.TileMode.CLAMP)
    private val gradientMatrix = android.graphics.Matrix()
    private var glow: RadialGradient? = null
    private var accentColor: Int? = null
    private val glowMatrix = android.graphics.Matrix()
    private var panelTop: Float? = null
    private var glowEnabled = true
    private val easing = AnimationUtils.loadInterpolator(context, android.R.interpolator.fast_out_slow_in)
    private var awaitingDraw = false
    private var awaitingCommit = false
    private var startedAt = 0L
    private var entryDuration = 0L
    private val start = Runnable {
        if (awaitingCommit) {
            awaitingCommit = false
            startedAt = android.os.SystemClock.uptimeMillis()
            postOnAnimation(frame)
        }
    }
    private val frame = object : Runnable {
        override fun run() {
            val elapsed = android.os.SystemClock.uptimeMillis() - startedAt
            reveal = easing.getInterpolation((elapsed.toFloat() / entryDuration).coerceIn(0f, 1f))
            glowReveal = reveal
            if (reveal < 1f) postOnAnimation(this)
        }
    }
    private var exiting = false

    /** The panel supplies its resolved theme accent, including system and custom colours. */
    fun setAccent(color: Int, enabled: Boolean = true) {
        glowEnabled = enabled
        if (accentColor == color) {
            invalidate()
            return
        }
        accentColor = color
        val rgb = color and 0x00ffffff
        // A broad, bottom-anchored ellipse; no highlight travels with the dim front.
        glow = RadialGradient(0f, 0f, 1f,
            intArrayOf((82 shl 24) or rgb, (56 shl 24) or rgb, (18 shl 24) or rgb, rgb),
            floatArrayOf(0f, 0.4f, 0.75f, 1f), Shader.TileMode.CLAMP)
        invalidate()
    }

    /** Settled card top in this stationary window's coordinates, not its native entry translation. */
    fun setPanelTop(top: Float?) {
        panelTop = top?.takeIf { it.isFinite() }
        invalidate()
    }

    var glowReveal = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            invalidate()
        }

    var reveal = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            invalidate()
        }

    fun open() {
        clearAnimation()
        exiting = false
        reveal = 0f
        glowReveal = 0f
        val scale = assistantWindowAnimationScale(context)
        if (scale == 0f) {
            reveal = 1f
            glowReveal = 1f
            return
        }
        entryDuration = (AnimationUtils.loadAnimation(context, R.anim.assistant_enter).duration * 4 * scale).toLong().coerceAtLeast(1L)
        // onShow precedes attachment and cold Compose can delay the first painted frame.
        // A legacy Animation can finish before that frame; don't spend the sweep invisibly.
        awaitingDraw = true
    }

    fun settleForExit() {
        clearAnimation()
        exiting = true
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (awaitingDraw && accentColor != null) {
            awaitingDraw = false
            awaitingCommit = true
            // Start after this buffer reaches the renderer, not while the first window traversal
            // is still waiting for the panel's cold composition and surface synchronization.
            if (android.os.Build.VERSION.SDK_INT >= 29 && canvas.isHardwareAccelerated) {
                viewTreeObserver.registerFrameCommitCallback(start)
            } else {
                postOnAnimation(start)
            }
        }
        paint.alpha = 255
        val alpha = (255 * 0.24f).toInt()
        if (exiting || reveal >= 1f) {
            paint.shader = null
            paint.color = Color.argb(if (exiting) (alpha * reveal).toInt() else alpha, 0, 0, 0)
        } else {
            // The soft front begins below the display and finishes above it.
            val feather = height * 0.24f
            val front = height - (height + feather) * reveal
            paint.color = Color.BLACK
            gradientMatrix.setScale(1f, feather)
            gradientMatrix.postTranslate(0f, front)
            gradient.setLocalMatrix(gradientMatrix)
            paint.shader = gradient
        }
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        if (glowEnabled && glowReveal > 0f && width > 0) {
            val top = panelTop
            val shader = glow
            if (top != null && shader != null) {
                val cutoff = top - height * 0.25f
                glowMatrix.setScale(width * 0.85f, (height - cutoff).coerceAtLeast(1f))
                glowMatrix.postTranslate(width / 2f, height.toFloat())
                shader.setLocalMatrix(glowMatrix)
                paint.alpha = (255 * glowReveal).toInt()
                paint.shader = shader
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
            }
        }
    }

    override fun clearAnimation() {
        awaitingDraw = false
        awaitingCommit = false
        if (android.os.Build.VERSION.SDK_INT >= 29 && viewTreeObserver.isAlive) {
            viewTreeObserver.unregisterFrameCommitCallback(start)
        }
        removeCallbacks(start)
        removeCallbacks(frame)
        super.clearAnimation()
    }

    override fun onDetachedFromWindow() {
        clearAnimation()
        super.onDetachedFromWindow()
    }
}

internal fun assistantWindowAnimationScale(context: Context): Float =
    android.provider.Settings.Global.getFloat(context.contentResolver,
        android.provider.Settings.Global.WINDOW_ANIMATION_SCALE, 1f)
        .let { if (it.isFinite()) it.coerceIn(0f, 20f) else 1f }
