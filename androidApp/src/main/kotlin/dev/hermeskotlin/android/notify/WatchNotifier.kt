package dev.hermeskotlin.android.notify

import dev.hermeskotlin.core.chat.ChatHost
import dev.hermeskotlin.core.chat.SessionWatcher
import dev.hermeskotlin.core.chat.TurnOutcome
import dev.hermeskotlin.core.chat.WatchedTurnEnd
import dev.hermeskotlin.core.phone.ringsForAnswers
import dev.hermeskotlin.core.sessions.ActiveSessions
import dev.hermeskotlin.core.settings.AppSettings
import dev.hermeskotlin.core.settings.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch

/**
 * Notifies for the chats [SessionWatcher] follows: those running on the gateway that aren't open here,
 * turns started on Desktop or the CLI included. Same rules as [ChatNotifier] for the open chat: a heads-up
 * for each approval or question, the reply when a turn ends, posted only while the app is out of sight (or,
 * with "Notify for other chats while Kyllene is open", in sight too) and only as the settings allow. The open chat and bot chats are left to their own notifiers.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WatchNotifier(
    private val watcher: SessionWatcher,
    private val host: ChatHost,
    private val active: ActiveSessions,
    private val settings: SettingsStore,
    private val visibility: AppVisibility,
    private val notifications: ChatNotifications,
    private val bots: BotNotifier,
    private val rooms: RoomNotifier,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    fun start() {
        scope.launch {
            visibility.visible.collect { visible -> active.inBackground = !visible }
        }
        scope.launch {
            // Attaching keeps a chat loaded on the gateway until the socket closes, so only while something here
            // would notify for it, and only once Kyllene has stayed out of sight a while: a quick switch to another
            // app attaches nothing. A request asked meanwhile still comes with the attach. Read again on each
            // change, so permission granted in system settings counts on the way back.
            // In sight with notifications for other chats on, they're attached at once: the user is there to see them.
            combine(visibility.visible, settings.settings) { visible, prefs ->
                val wants = prefs ?: AppSettings()
                val on = (!visible || wants.notifyOtherChatsInApp) && (wants.notifyRequests || wants.notifyReplies) && notifications.canPost
                on to visible
            }.transformLatest { (on, visible) ->
                if (on && !visible) delay(FOLLOW_AFTER_MS)
                emit(on)
            }.collect(watcher::follow)
        }
        scope.launch {
            // A new turn there makes the last reply old news, as ChatNotifier does for the open chat.
            watcher.turnStarts.collect(notifications::cancelReply)
        }
        scope.launch {
            // Only what was actually posted counts, as in ChatNotifier.
            val notified = mutableSetOf<String>()
            combine(watcher.chats, visibility.visible, settings.settings) { chats, visible, prefs -> Triple(chats, visible, prefs ?: AppSettings()) }
                .collect { (chats, visible, prefs) ->
                    val open = openChat()
                    val side = host.sideChats.value
                    val waiting = chats.values.filter { it.storedId != open && it.storedId !in side && bots.botWithChat(it.storedId) == null }
                    // Adopt existing alerts even when preferences forbid posting new ones.
                    chats.values.forEach { chat ->
                        chat.requests.filter { notifications.hasRequest(it.id) }.forEach { notified.add(it.id) }
                    }
                    if ((!visible || prefs.notifyOtherChatsInApp) && prefs.notifyRequests) {
                        for (chat in waiting) {
                            for (request in chat.requests) {
                                if (request.id !in notified && (notifications.hasRequest(request.id) || notifications.postRequest(chat.storedId, chat.title.ifBlank { null }, request, prefs.ringsForAnswers, prefs.phoneRingsTalk))) notified.add(request.id)
                            }
                        }
                    }
                    // Answered (here or elsewhere), withdrawn, or the turn is over: its notification goes.
                    // Opening a chat is not an answer; only resolved or withdrawn requests go.
                    val stillOpen = chats.values.flatMapTo(HashSet()) { chat -> chat.requests.map { it.id } }
                    notified.filter { it !in stillOpen }.forEach {
                        notified.remove(it)
                        notifications.cancelRequest(it)
                    }
                }
        }
        scope.launch {
            watcher.turnEnds.collect { end ->
                val prefs = settings.settings.value ?: AppSettings()
                if (visibility.visible.value && !prefs.notifyOtherChatsInApp || !prefs.notifyReplies) return@collect
                if (end.outcome == TurnOutcome.Interrupted || end.storedId == openChat() || end.storedId in host.sideChats.value) return@collect
                if (bots.botWithChat(end.storedId) != null) return@collect
                // A room member's turn: its reply is the room's line, which RoomNotifier tells.
                if (rooms.isRoomTurn(end.title)) return@collect
                val owner = end.gateway?.let { ReplyOwner(it, end.profile) }
                notifications.postReply(end.storedId, end.title.ifBlank { null }, end.replyText(notifications.finished), end.failed, owner)
            }
        }
    }

    private fun openChat(): String? = host.session.value?.state?.value?.storedSessionId

    private companion object {
        /** How long Kyllene stays out of sight before running chats are attached. */
        const val FOLLOW_AFTER_MS = 15_000L
    }
}

private val WatchedTurnEnd.failed: Boolean get() = outcome == TurnOutcome.Error

/**
 * What a watched turn's notification says. A turn that ended before the attach has words that weren't at hand: it's
 * told as [finished]. An empty reply that was at hand is a silence or tool steps, which postReply leaves untold.
 */
internal fun WatchedTurnEnd.replyText(finished: String): String = if (failed) error ?: text.orEmpty() else text ?: finished
