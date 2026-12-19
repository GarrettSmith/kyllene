package dev.hermeskotlin.android.notify

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.hermeskotlin.core.auth.AuthApi
import dev.hermeskotlin.core.auth.PersistentCookiesStorage
import dev.hermeskotlin.core.connection.GatewayConnection
import dev.hermeskotlin.core.inbox.InboxLinks
import dev.hermeskotlin.core.network.createHttpClient
import dev.hermeskotlin.core.rooms.RoomLinks
import dev.hermeskotlin.core.rooms.RoomSeenStore
import dev.hermeskotlin.core.rooms.RoomsApi
import dev.hermeskotlin.core.storage.InMemoryKeyValueStore
import dev.hermeskotlin.ui.ViewedChatEffect
import dev.hermeskotlin.ui.rooms.RoomsViewModel
import io.ktor.client.engine.mock.MockEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class)
class RoomResumeNotificationTest {
    private val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule
    val rules: TestRule = RuleChain.outerRule(TestRule { base, _ -> object : Statement() {
        override fun evaluate() {
            val app = RuntimeEnvironment.getApplication()
            Shadows.shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
            base.evaluate()
        }
    } }).around(compose)

    @Test
    fun resumeInHostedRoomRetainsHiddenChatAndUnrelatedAlertsUntilChatIsShown() {
        val app = RuntimeEnvironment.getApplication() as Application
        val cookies = PersistentCookiesStorage(InMemoryKeyValueStore())
        val client = createHttpClient(MockEngine { error("No gateway traffic expected") }, cookies)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val connection = GatewayConnection(AuthApi(client, cookies), { _, _ -> error("No socket expected") }, scope)
        val rooms = RoomsViewModel(RoomsApi(connection), connection, RoomSeenStore(InMemoryKeyValueStore()))
        val roomLinks = RoomLinks()
        val inboxLinks = InboxLinks()
        val notifications = ChatNotifications(app)
        val manager = app.getSystemService(NotificationManager::class.java)
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }
        val covered = mutableStateOf(false)
        val unrelated = setOf("bot" to ChatNotifications.BOT_ID, "room" to ChatNotifications.ROOM_ID,
            "inbox" to ChatNotifications.INBOX_ID, "push" to ChatNotifications.PUSH_TEST_ID)
        val replies = setOf("chat-a" to ChatNotifications.REPLY_ID, "chat-b" to ChatNotifications.REPLY_ID,
            "request-a" to ChatNotifications.REQUEST_ID)
        fun alerts() = manager.activeNotifications.map { it.tag to it.id }.toSet()
        fun post() {
            notifications.postReply("chat-a", "Chat A", "Reply A", false)
            notifications.postReply("chat-b", "Chat B", "Reply B", false)
            notifications.postRequest("chat-a", "Chat A", dev.hermeskotlin.core.chat.InputRequest.Clarify("request-a", emptyList()))
        }
        try {
            compose.runOnUiThread {
                owner.registry.currentState = Lifecycle.State.STARTED
                rooms.openById("hosted-room", "Room")
                post()
                unrelated.forEach { (tag, id) -> manager.notify(tag, id,
                    Notification.Builder(app, "bots").setSmallIcon(android.R.drawable.ic_dialog_info).build()) }
            }
            // The settled outer route still selects A. Real RoomsViewModel state hides it in Home's effect.
            val settledChat = flowOf("chat-a")
            compose.setContent {
                CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                    ViewedChatEffect(settledChat, rooms, roomLinks, inboxLinks, covered.value, notifications::cancelViewedChat)
                }
            }
            compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
            compose.waitForIdle()
            assertEquals(unrelated + replies, alerts())
            compose.runOnIdle { owner.registry.currentState = Lifecycle.State.STARTED }
            compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
            compose.waitForIdle()
            assertEquals(unrelated + replies, alerts())

            // Explicitly showing A, not merely resuming the room, clears only A.
            compose.runOnIdle { rooms.close() }
            compose.waitForIdle()
            assertEquals(unrelated + setOf("chat-b" to ChatNotifications.REPLY_ID), alerts())

            // A room intent arrives before resume, before Home has opened the room.
            compose.runOnIdle {
                owner.registry.currentState = Lifecycle.State.STARTED
                post()
                roomLinks.open("next-room", "Next room")
            }
            compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
            compose.waitForIdle()
            assertEquals(unrelated + replies, alerts())
            compose.runOnIdle {
                rooms.openById("next-room", "Next room")
                roomLinks.consume(roomLinks.pending.value!!)
            }
            compose.waitForIdle()
            assertEquals(unrelated + replies, alerts())

            // Inbox consumes its intent only after its covering drawer/page is up.
            compose.runOnIdle {
                inboxLinks.open("run")
                rooms.close()
            }
            compose.waitForIdle()
            assertEquals(unrelated + replies, alerts())
            compose.runOnIdle {
                covered.value = true
                inboxLinks.consume(inboxLinks.pending.value!!)
            }
            compose.waitForIdle()
            assertEquals(unrelated + replies, alerts())
            compose.runOnIdle { covered.value = false }
            compose.waitForIdle()
            assertEquals(unrelated + setOf("chat-b" to ChatNotifications.REPLY_ID), alerts())
        } finally {
            compose.runOnUiThread {
                owner.registry.currentState = Lifecycle.State.DESTROYED
                rooms.close()
            }
            scope.cancel()
            client.close()
        }
    }
}
