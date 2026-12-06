package dev.hermeskotlin.android.assist

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.view.View
import android.view.animation.Animation
import android.view.animation.Transformation
import android.view.animation.AnimationUtils
import dev.hermeskotlin.android.R

/** Paint only: the edge window owns input policy and the native dismissal transition. */
internal class AssistantBackdropView(context: Context) : View(context) {
    private val paint = Paint()
    private val gradient = LinearGradient(0f, 0f, 0f, 1f,
        Color.TRANSPARENT, Color.argb(61, 0, 0, 0), Shader.TileMode.CLAMP)
    private val gradientMatrix = android.graphics.Matrix()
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
        if (scale == 0f) {
            reveal = 1f
            return
        }
        startAnimation(object : Animation() {
            override fun applyTransformation(interpolatedTime: Float, t: Transformation) {
                reveal = interpolatedTime
            }
        }.apply {
            duration = (AnimationUtils.loadAnimation(context, R.anim.assistant_enter).duration * scale).toLong()
            interpolator = AnimationUtils.loadInterpolator(context, android.R.interpolator.fast_out_slow_in)
            fillAfter = true
        })
    }

    fun settleForExit() {
        clearAnimation()
        exiting = true
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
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

    override fun onDetachedFromWindow() {
        clearAnimation()
        super.onDetachedFromWindow()
    }
}

internal fun assistantWindowAnimationScale(context: Context): Float =
    android.provider.Settings.Global.getFloat(context.contentResolver,
        android.provider.Settings.Global.WINDOW_ANIMATION_SCALE, 1f)
        .let { if (it.isFinite()) it.coerceIn(0f, 20f) else 1f }
