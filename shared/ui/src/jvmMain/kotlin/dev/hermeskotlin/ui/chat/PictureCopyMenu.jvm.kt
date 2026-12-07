package dev.hermeskotlin.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Rect
import com.composables.icons.lucide.Copy
import com.composables.icons.lucide.Lucide
import dev.hermeskotlin.ui.sessions.RowContextMenu
import dev.hermeskotlin.ui.sessions.RowMenuItem

@Composable
internal actual fun PictureCopyMenu(anchor: Rect?, label: String, onDismiss: () -> Unit, onCopy: () -> Unit) {
    RowContextMenu(anchor != null, onDismiss) { listOf(RowMenuItem(label, Lucide.Copy, run = onCopy)) }
}
