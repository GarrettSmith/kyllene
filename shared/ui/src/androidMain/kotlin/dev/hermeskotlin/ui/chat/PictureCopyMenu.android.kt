package dev.hermeskotlin.ui.chat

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

    fun start() {
        if (mode != null) return
        mode = view.startActionMode(this, ActionMode.TYPE_FLOATING)
        if (mode == null) onDismiss()
    }

    fun move() {
        mode?.invalidateContentRect()
    }

    /** Ends the toolbar from our side; [onDismiss] is only for the platform or the user ending it. */
    fun finish() {
        val shown = mode ?: return
        mode = null
        shown.finish()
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
