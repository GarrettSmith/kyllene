package dev.hermeskotlin.ui.chat

import android.app.Activity
import android.content.ContextWrapper
import android.view.MotionEvent
import android.view.Window
import androidx.compose.ui.window.DialogWindowProvider
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalView
import kotlin.math.ceil
import kotlin.math.floor

/**
 * The platform's floating toolbar, the one selected text gets. Compose's `TextToolbar` only offers fixed text
 * actions (its Copy is labelled for text), so this starts the toolbar itself with the one Copy image item.
 */
@Composable
internal actual fun PictureCopyMenu(anchor: Rect?, label: String, onDismiss: () -> Unit, onCopy: () -> Unit) {
    val view = LocalView.current
    val latestAnchor by rememberUpdatedState(anchor)
    val latestLabel by rememberUpdatedState(label)
    val latestCopy by rememberUpdatedState(onCopy)
    val latestDismiss by rememberUpdatedState(onDismiss)
    val bar = remember(view) {
        FloatingCopyBar(view, { latestLabel }, { latestAnchor }, { latestCopy() }, { latestDismiss() })
    }
    val open = anchor != null
    DisposableEffect(bar) { onDispose { bar.dispose() } }
    DisposableEffect(bar, open) {
        if (open) bar.start()
        onDispose { bar.finish() }
    }
    LaunchedEffect(bar, anchor) { bar.move() }
    // The toolbar never takes focus, so Back reaches the screen; it ends the toolbar before it leaves the screen.
    BackHandler(open) { onDismiss() }
}

private class FloatingCopyBar(
    private val view: View,
    private val label: () -> String,
    private val anchor: () -> Rect?,
    private val onCopy: () -> Unit,
    private val onDismiss: () -> Unit,
) : ActionMode.Callback2() {
    private var mode: ActionMode? = null
    private val window = generateSequence(view.parent) { it.parent }
        .filterIsInstance<DialogWindowProvider>().firstOrNull()?.window
        ?: generateSequence(view.context) { (it as? ContextWrapper)?.baseContext }
            .filterIsInstance<Activity>().firstOrNull()?.window
    private val touchCallback get() = window?.callback as? OutsideTouch

    fun start() {
        if (mode != null) return
        mode = view.startActionMode(this, ActionMode.TYPE_FLOATING)
        if (mode == null) {
            onDismiss()
            return
        }
        val owner = window ?: return
        // Even another picture's toolbar must reuse an interceptor still swallowing a gesture.
        val interceptor = touchCallback ?: OutsideTouch(owner, owner.callback ?: return).also { owner.callback = it }
        interceptor.bar = this
    }

    private class OutsideTouch(private val window: Window, private val previous: Window.Callback) : Window.Callback by previous {
        var bar: FloatingCopyBar? = null
        private var swallowing = false

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            // Only outside touches arrive here, before they reach Compose. The toolbar is a separate window.
            val action = event.actionMasked
            if (action == MotionEvent.ACTION_DOWN && bar?.mode != null) swallowing = true
            if (!swallowing) return previous.dispatchTouchEvent(event)
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                swallowing = false
                val active = bar
                if (action == MotionEvent.ACTION_UP && active?.mode != null) {
                    active.finish()
                    active.onDismiss()
                } else if (active?.mode == null) restore()
                // CANCEL with an active toolbar keeps its BackHandler enabled.
            }
            return true
        }

        fun ended(owner: FloatingCopyBar, disposed: Boolean = false) {
            if (bar === owner && (!swallowing || disposed)) restore()
        }

        private fun restore() {
            if (window.callback === this) window.callback = previous
            bar = null
        }
    }

    fun move() {
        mode?.invalidateContentRect()
    }

    /** Ends the toolbar from our side; [onDismiss] is only for the platform or the user ending it. */
    fun finish() {
        val shown = mode
        mode = null
        shown?.finish()
        touchCallback?.ended(this)
    }

    fun dispose() {
        finish()
        touchCallback?.ended(this, disposed = true)
    }

    override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
        menu.add(Menu.NONE, COPY_IMAGE, Menu.NONE, label())
        return true
    }

    override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean = false

    override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
        if (item.itemId != COPY_IMAGE) return false
        onCopy()
        mode.finish()
        return true
    }

    override fun onDestroyActionMode(mode: ActionMode) {
        if (this.mode !== mode) return
        this.mode = null
        touchCallback?.ended(this)
        onDismiss()
    }

    override fun onGetContentRect(mode: ActionMode, view: View, outRect: android.graphics.Rect) {
        val bounds = anchor() ?: return super.onGetContentRect(mode, view, outRect)
        // The anchor is in window pixels; the platform wants the originating view's own.
        val origin = IntArray(2).also(view::getLocationInWindow)
        outRect.set(
            floor(bounds.left).toInt() - origin[0],
            floor(bounds.top).toInt() - origin[1],
            ceil(bounds.right).toInt() - origin[0],
            ceil(bounds.bottom).toInt() - origin[1],
        )
    }

    private companion object {
        const val COPY_IMAGE = 1
    }
}
