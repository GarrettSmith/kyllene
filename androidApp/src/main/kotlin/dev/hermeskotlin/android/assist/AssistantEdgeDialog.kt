package dev.hermeskotlin.android.assist

import android.app.Dialog
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.animation.AnimationUtils
import dev.hermeskotlin.android.R

/** Retains only paint during exit; this window never receives focus or touches. */
internal class AssistantEdgeDialog(
    context: Context,
    private val backdrop: AssistantBackdropView,
    private val release: () -> Unit,
) : Dialog(context, R.style.Theme_HeraldAssistant) {
    private val handler = Handler(Looper.getMainLooper())
    private var pending: Runnable? = null
    private var deadline: Runnable? = null
    private var visible = false

    override fun show() {
        cancelPending()
        window?.setWindowAnimations(R.style.Animation_HeraldAssistantEdge)
        // Dialog reuses its decor after dismiss; hide() left that decor GONE.
        window?.decorView?.visibility = android.view.View.VISIBLE
        super.show()
        visible = true
    }

    override fun hide() {
        if (!visible) return
        visible = false
        backdrop.settleForExit()
        val scale = assistantWindowAnimationScale(context)
        if (scale == 0f) {
            finishExit()
            return
        }
        val decor = window!!.decorView
        // A hidden token parent may stop delivering frames. Never let that retain paint or
        // its composition indefinitely; the handler deadline does not depend on a draw callback.
        val timeout = Runnable {
            cancelPending()
            finishExit()
        }
        deadline = timeout
        handler.postDelayed(timeout,
            (AnimationUtils.loadAnimation(context, R.anim.assistant_edge_exit).duration * scale).toLong() + 100L)
        // Allow settlement to reach a rendered frame before WM retains the exit surface. Both
        // this window and its token parent remain noninteractive throughout these two frames.
        val hide = Runnable {
            super.hide()
            val cleanup = Runnable {
                pending = null
                finishExit()
            }
            pending = cleanup
            handler.postDelayed(cleanup,
                (AnimationUtils.loadAnimation(context, R.anim.assistant_edge_exit).duration * scale).toLong())
        }
        val frame = Runnable {
            pending = hide
            decor.postOnAnimation(hide)
        }
        pending = frame
        decor.postOnAnimation(frame)
    }

    private fun cancelPending() {
        deadline?.let(handler::removeCallbacks)
        deadline = null
        pending?.let {
            handler.removeCallbacks(it)
            window?.decorView?.removeCallbacks(it)
        }
        pending = null
    }

    private fun finishExit() {
        deadline?.let(handler::removeCallbacks)
        deadline = null
        // A hidden child can otherwise retain a surface under its already-hidden token parent.
        // Remove it outright after the exit, without starting another removal animation.
        window?.setWindowAnimations(0)
        super.dismiss()
        release()
    }

    override fun dismiss() {
        visible = false
        cancelPending()
        backdrop.clearAnimation()
        // Forced destruction must not retain another animated surface.
        window?.setWindowAnimations(0)
        super.dismiss()
    }
}
