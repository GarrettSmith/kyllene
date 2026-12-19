package dev.hermeskotlin.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import dev.hermeskotlin.core.inbox.InboxLinks
import dev.hermeskotlin.core.rooms.RoomLinks
import dev.hermeskotlin.ui.rooms.RoomsViewModel
import kotlinx.coroutines.flow.Flow

/** The Home content boundary, not the outer route: rooms and pages can hide its selected chat. */
@Composable
fun ViewedChatEffect(
    chat: Flow<String?>,
    rooms: RoomsViewModel,
    roomLinks: RoomLinks,
    inboxLinks: InboxLinks,
    covered: Boolean,
    onViewed: (String) -> Unit,
) {
    val owner = LocalLifecycleOwner.current
    val lifecycle by owner.lifecycle.currentStateAsState()
    val id by chat.collectAsStateWithLifecycle(null)
    val room by rooms.opened.collectAsStateWithLifecycle()
    val roomLink by roomLinks.pending.collectAsStateWithLifecycle()
    val inboxLink by inboxLinks.pending.collectAsStateWithLifecycle()
    val viewed by rememberUpdatedState(onViewed)
    LaunchedEffect(lifecycle, id, room, roomLink, inboxLink, covered) {
        // Recheck intent/model state: resume can precede the composition that displays its destination.
        if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && !covered &&
            rooms.opened.value == null && roomLinks.pending.value == null && inboxLinks.pending.value == null) {
            id?.let(viewed)
        }
    }
}
