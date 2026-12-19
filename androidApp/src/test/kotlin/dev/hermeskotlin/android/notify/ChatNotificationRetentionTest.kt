package dev.hermeskotlin.android.notify

import android.app.Application
import android.app.NotificationManager
import dev.hermeskotlin.android.wear.WearCompanion
import dev.hermeskotlin.core.auth.AuthApi
import dev.hermeskotlin.core.bots.BotsApi
import dev.hermeskotlin.core.chat.AttentionTracker
import dev.hermeskotlin.core.chat.ChatHost
import dev.hermeskotlin.core.chat.InputRequest
import dev.hermeskotlin.core.chat.SessionWatcher
import dev.hermeskotlin.core.chat.WatchedChat
import dev.hermeskotlin.core.connection.GatewayConnection
import dev.hermeskotlin.core.gateway.GatewayRepository
import dev.hermeskotlin.core.gateway.GatewayUrl
import dev.hermeskotlin.core.auth.PersistentCookiesStorage
import dev.hermeskotlin.core.network.createHttpClient
import dev.hermeskotlin.core.rooms.RoomsApi
import dev.hermeskotlin.core.sessions.ActiveSessions
import dev.hermeskotlin.core.sessions.SessionsApi
import dev.hermeskotlin.core.settings.CallTarget
import dev.hermeskotlin.core.settings.SettingsStore
import dev.hermeskotlin.core.storage.InMemoryKeyValueStore
import io.ktor.client.engine.mock.MockEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class)
class ChatNotificationRetentionTest {
    @Test
    fun twoChatsRetainUnrelatedAlertsThroughForegroundNavigationAndResolution() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val app = RuntimeEnvironment.getApplication() as Application
        val cookies = PersistentCookiesStorage(InMemoryKeyValueStore())
        val client = createHttpClient(MockEngine { error("No gateway traffic expected") }, cookies)
        val connection = GatewayConnection(AuthApi(client, cookies), { _, _ -> error("No socket expected") }, backgroundScope)
        val settings = SettingsStore(InMemoryKeyValueStore(), backgroundScope)
        val sessions = SessionsApi(client)
        val host = ChatHost(connection, sessions, backgroundScope)
        val visibility = AppVisibility(app)
        val notifications = ChatNotifications(app)
        val active = ActiveSessions(connection, backgroundScope)
        val attention = AttentionTracker(connection, host, active, backgroundScope)
        val watcher = SessionWatcher(connection, host, active, attention, backgroundScope)
        val wear = object : WearCompanion {
            override val ringer: ChatNotifications.AlsoRings? = null
            override fun start() = Unit
            override suspend fun publishCallDisplay(gateway: String?, target: CallTarget?, picture: ByteArray?, pictureKnown: Boolean) = Unit
        }
        val bots = BotNotifier(app, BotsApi(connection), connection, visibility, host, sessions,
            GatewayRepository(InMemoryKeyValueStore()), settings, notifications, wear)
        val rooms = RoomNotifier(RoomsApi(connection), connection, visibility, settings, notifications, bots)
        val chatNotifier = ChatNotifier(ChatServiceKeeper(app), host, settings, visibility, notifications, connection, bots,
            LiveUpdateNotifier(settings, connection, attention, visibility, notifications, bots))
        val watchNotifier = WatchNotifier(watcher, host, active, settings, visibility, notifications, bots, rooms)
        @Suppress("UNCHECKED_CAST")
        val visible = AppVisibility::class.java.getDeclaredField("_visible").apply { isAccessible = true }
            .get(visibility) as MutableStateFlow<Boolean>
        val selectedChat = MutableStateFlow<String?>(null)
        backgroundScope.launch { notifications.followViewedChat(visible, MutableStateFlow(false), selectedChat) }
        val manager = app.getSystemService(NotificationManager::class.java)
        val unrelated = setOf("bot" to ChatNotifications.BOT_ID, "room" to ChatNotifications.ROOM_ID,
            "inbox" to ChatNotifications.INBOX_ID, "push" to ChatNotifications.PUSH_TEST_ID)
        fun alerts(): Set<Pair<String?, Int>> {
            val all = manager.activeNotifications.map { it.tag to it.id }.toSet()
            assertEquals(unrelated, all.filter { it.second in unrelated.map { notice -> notice.second } }.toSet())
            return all - unrelated
        }
        unrelated.forEach { (tag, id) -> manager.notify(tag, id,
            android.app.Notification.Builder(app, "bots").setSmallIcon(android.R.drawable.ic_dialog_info).build()) }
        val requestA = InputRequest.Clarify("request-a", emptyList())
        val requestB = InputRequest.Clarify("request-b", emptyList())
        // Controlled watcher state at the notifier boundary; no gateway or device acceptance is implied.
        @Suppress("UNCHECKED_CAST")
        val chats = SessionWatcher::class.java.getDeclaredField("_chats").apply { isAccessible = true }
            .get(watcher) as MutableStateFlow<Map<String, WatchedChat>>
        try {
            runCurrent()
            settings.update { it.copy(notifyRequests = true, notifyReplies = true, notifyOtherChatsInApp = false) }
            host.open(GatewayUrl.parse("https://fixture.test")!!, "restored-chat", "Restored chat")
            chatNotifier.start()
            watchNotifier.start()
            runCurrent()
            chats.value = mapOf(
                "chat-a" to WatchedChat("chat-a", "runtime-a", "Chat A", listOf(requestA)),
                "chat-b" to WatchedChat("chat-b", "runtime-b", "Chat B", listOf(requestB)),
            )
            runCurrent()
            notifications.postReply("chat-a", "Chat A", "Reply A", false)
            notifications.postReply("chat-b", "Chat B", "Reply B", false)
            val both = setOf("chat-a" to ChatNotifications.REPLY_ID, "chat-b" to ChatNotifications.REPLY_ID,
                "request-a" to ChatNotifications.REQUEST_ID, "request-b" to ChatNotifications.REQUEST_ID)
            assertEquals(both, alerts())

            // Launching the app preserves both; the old restored chat is not the notification destination.
            selectedChat.value = null
            host.open(GatewayUrl.parse("https://fixture.test")!!, "chat-a", "Chat A")
            visible.value = true
            runCurrent()
            assertEquals(both, alerts())
            val replyA = manager.activeNotifications.single { it.tag == "chat-a" }.notification
            val approvalA = manager.activeNotifications.single { it.tag == "request-a" }.notification
            host.open(GatewayUrl.parse("https://fixture.test")!!, "chat-b", "Chat B")
            selectedChat.value = "chat-b"
            runCurrent()
            assertEquals(setOf("chat-a" to ChatNotifications.REPLY_ID, "request-a" to ChatNotifications.REQUEST_ID), alerts())
            assertEquals(replyA, manager.activeNotifications.single { it.tag == "chat-a" }.notification)

            // Turning other-chat alerts on/off must neither replay nor cancel A's existing request.
            settings.update { it.copy(notifyOtherChatsInApp = true) }
            runCurrent()
            settings.update { it.copy(notifyOtherChatsInApp = false) }
            runCurrent()
            assertEquals(setOf("chat-a" to ChatNotifications.REPLY_ID, "request-a" to ChatNotifications.REQUEST_ID), alerts())
            assertEquals(approvalA, manager.activeNotifications.single { it.tag == "request-a" }.notification)
            visible.value = false
            runCurrent()
            visible.value = true
            runCurrent()
            assertEquals(setOf("chat-a" to ChatNotifications.REPLY_ID, "request-a" to ChatNotifications.REQUEST_ID), alerts())
            assertEquals(approvalA, manager.activeNotifications.single { it.tag == "request-a" }.notification)
            chats.value = chats.value.mapValues { (_, chat) -> chat.copy(requests = emptyList()) }
            runCurrent()
            assertEquals(setOf("chat-a" to ChatNotifications.REPLY_ID), alerts())
            host.open(GatewayUrl.parse("https://fixture.test")!!, "chat-a", "Chat A")
            selectedChat.value = "chat-a"
            runCurrent()
            assertEquals(emptySet<Pair<String, Int>>(), alerts())
            notifications.postReply("chat-b", "Chat B", "Reply B", false)
            notifications.postRequest("chat-b", "Chat B", requestB)
            host.invalidateOwner()
            runCurrent()
            assertEquals(emptySet<Pair<String, Int>>(), alerts())

            // The open-chat notifier posts A; the watcher must adopt it even when posting is off.
            visible.value = false
            chats.value = emptyMap()
            val openA = host.open(GatewayUrl.parse("https://fixture.test")!!, "chat-a", "Chat A")
            runCurrent()
            val laterRequest = InputRequest.Clarify("later-request-a", emptyList())
            @Suppress("UNCHECKED_CAST")
            val openState = openA.javaClass.getDeclaredField("_state").apply { isAccessible = true }
                .get(openA) as MutableStateFlow<dev.hermeskotlin.core.chat.ChatState>
            openState.value = openState.value.copy(inputRequests = listOf(laterRequest))
            runCurrent()
            assertEquals(false, visibility.visible.value)
            assertEquals(true, settings.settings.value?.notifyRequests)
            assertEquals(listOf(laterRequest), openA.state.value.inputRequests)
            assertEquals(setOf("later-request-a" to ChatNotifications.REQUEST_ID), alerts())
            settings.update { it.copy(notifyRequests = false) }
            host.open(GatewayUrl.parse("https://fixture.test")!!, "chat-b", "Chat B")
            selectedChat.value = "chat-b"
            visible.value = true
            chats.value = mapOf("chat-a" to WatchedChat("chat-a", "runtime-a", "Chat A", listOf(laterRequest)))
            runCurrent()
            assertEquals(setOf("later-request-a" to ChatNotifications.REQUEST_ID), alerts())
            chats.value = mapOf("chat-a" to WatchedChat("chat-a", "runtime-a", "Chat A"))
            runCurrent()
            assertEquals(emptySet<Pair<String, Int>>(), alerts())

            // A new session has no stored id until creation; its acquired id clears on resume too.
            visible.value = false
            selectedChat.value = null
            val created = host.open(GatewayUrl.parse("https://fixture.test")!!, null, "New chat")
            runCurrent()
            @Suppress("UNCHECKED_CAST")
            val createdState = created.javaClass.getDeclaredField("_state").apply { isAccessible = true }
                .get(created) as MutableStateFlow<dev.hermeskotlin.core.chat.ChatState>
            assertEquals(null, created.state.value.storedSessionId)
            backgroundScope.launch { created.state.collect { selectedChat.value = it.storedSessionId } }
            createdState.value = createdState.value.copy(storedSessionId = "created-chat")
            notifications.postReply("created-chat", "New chat", "New reply", false)
            notifications.postReply("unrelated-chat", "Other chat", "Other reply", false)
            runCurrent()
            assertEquals(setOf("created-chat" to ChatNotifications.REPLY_ID, "unrelated-chat" to ChatNotifications.REPLY_ID), alerts())
            visible.value = true
            runCurrent()
            assertEquals(setOf("unrelated-chat" to ChatNotifications.REPLY_ID), alerts())
        } finally {
            visible.value = false
            for (notifier in listOf(chatNotifier, watchNotifier)) {
                (notifier.javaClass.getDeclaredField("scope").apply { isAccessible = true }.get(notifier) as CoroutineScope).cancel()
            }
            host.close()
            client.close()
            Dispatchers.resetMain()
        }
    }
}
