package dev.hermeskotlin.android.assist

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.view.View
import android.view.animation.AnimationUtils
import dev.hermeskotlin.android.R

/** Paint only: the edge window owns input policy and the native dismissal transition. */
internal class AssistantBackdropView(context: Context) : View(context) {
    val openingScreenshot = AssistantOpeningScreenshot()
    private val screenLocation = IntArray(2)
    private val screenContent = android.graphics.Rect()
    private var screenGeometry: OpeningScreenGeometry? = null
    private var screenshotStartedAt: Long? = null
    private val screenshotHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val expireScreenshot = Runnable { openingScreenshot.expire(); invalidate() }

    fun boundOpeningScreenshot() {
        screenshotHandler.removeCallbacks(expireScreenshot)
        screenshotStartedAt = null
        // Also release the borrowed reference when no frames are delivered.
        screenshotHandler.postDelayed(expireScreenshot, 300L)
    }

    fun cancelOpeningScreenshot() {
        screenshotHandler.removeCallbacks(expireScreenshot)
        screenshotStartedAt = null
        openingScreenshot.cancel()
        invalidate()
    }
    private val paint = Paint()
    private val gradient = LinearGradient(0f, 0f, 0f, 1f,
        Color.TRANSPARENT, Color.argb(61, 0, 0, 0), Shader.TileMode.CLAMP)
    private val gradientMatrix = android.graphics.Matrix()
    private val panelEntry = AnimationUtils.loadAnimation(context, R.anim.assistant_enter)
    private var awaitingDraw = false
    private var awaitingCommit = false
    private var startedAt = 0L
    private var entryDuration = 0L
    private val start = Runnable {
        if (awaitingCommit) {
            awaitingCommit = false
            startedAt = android.os.SystemClock.uptimeMillis()
            // The first buffer contains the admitted bitmap at identity. Do not consume its
            // contraction while that buffer is waiting for renderer/surface readiness.
            if (openingScreenshot.hasImage) screenshotStartedAt = startedAt
            postOnAnimation(frame)
        }
    }
    private val frame = object : Runnable {
        override fun run() {
            val elapsed = android.os.SystemClock.uptimeMillis() - startedAt
            reveal = panelEntry.interpolator.getInterpolation((elapsed.toFloat() / entryDuration).coerceIn(0f, 1f))
            if (reveal < 1f || openingScreenshot.hasImage) postOnAnimation(this)
        }
    }
    private var exiting = false

    var reveal = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            invalidate()
        }

    fun open() {
        clearAnimation()
        exiting = false
        reveal = 0f
        val scale = assistantWindowAnimationScale(context)
        if (!assistantOpeningMotionEnabled(context)) cancelOpeningScreenshot()
        if (scale == 0f) {
            reveal = 1f
            return
        }
        entryDuration = (panelEntry.duration * scale).toLong().coerceAtLeast(1L)
        // onShow precedes attachment and cold Compose can delay the first painted frame.
        // A legacy Animation can finish before that frame; don't spend the sweep invisibly.
        awaitingDraw = true
    }

    fun settleForExit() {
        cancelOpeningScreenshot()
        clearAnimation()
        exiting = true
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (openingScreenshot.hasImage || openingScreenshot.accepting) {
            val now = android.os.SystemClock.uptimeMillis()
            // Admission is decided by callback arrival, not by cold first-frame latency.
            // draw closes admission even without an image; readiness never admits a late one.
            getLocationOnScreen(screenLocation)
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                val insets = rootWindowInsets?.getInsetsIgnoringVisibility(
                    android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
                if (insets == null || display?.displayId != android.view.Display.DEFAULT_DISPLAY ||
                    display?.rotation != screenGeometry?.rotation) {
                    cancelOpeningScreenshot()
                } else {
                    screenContent.set(insets.left, insets.top, width - insets.right, height - insets.bottom)
                    openingScreenshot.draw(canvas, screenGeometry,
                        screenLocation[0], screenLocation[1], screenContent,
                        screenshotStartedAt?.let { (now - it).toFloat() / openingScreenshot.durationMillis } ?: 0f, now)
                }
            } else {
                cancelOpeningScreenshot()
            }
        }
        if (awaitingDraw) {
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
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        screenGeometry = OpeningScreenGeometry(w, h, display?.rotation ?: -1)
    }

    override fun clearAnimation() {
        awaitingDraw = false
        awaitingCommit = false
        screenshotStartedAt = null
        if (android.os.Build.VERSION.SDK_INT >= 29 && viewTreeObserver.isAlive) {
            viewTreeObserver.unregisterFrameCommitCallback(start)
        }
        removeCallbacks(start)
        removeCallbacks(frame)
        super.clearAnimation()
    }

    override fun onDetachedFromWindow() {
        cancelOpeningScreenshot()
        clearAnimation()
        super.onDetachedFromWindow()
    }
}

internal fun assistantWindowAnimationScale(context: Context): Float =
    android.provider.Settings.Global.getFloat(context.contentResolver,
        android.provider.Settings.Global.WINDOW_ANIMATION_SCALE, 1f)
        .let { if (it.isFinite()) it.coerceIn(0f, 20f) else 1f }

internal fun assistantOpeningMotionEnabled(context: Context): Boolean =
    android.animation.ValueAnimator.areAnimatorsEnabled() &&
        listOf(android.provider.Settings.Global.WINDOW_ANIMATION_SCALE,
            android.provider.Settings.Global.TRANSITION_ANIMATION_SCALE).all { setting ->
            android.provider.Settings.Global.getFloat(context.contentResolver, setting, 1f)
                .let { it.isFinite() && it > 0f }
        }
