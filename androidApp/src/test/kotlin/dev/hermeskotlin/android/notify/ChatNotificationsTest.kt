package dev.hermeskotlin.android.notify

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.graphics.Bitmap
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.os.BundleCompat
import dev.hermeskotlin.android.R
import dev.hermeskotlin.core.bots.Bot
import dev.hermeskotlin.core.chat.ReplyMedia
import dev.hermeskotlin.core.chat.TurnOutcome
import dev.hermeskotlin.core.gateway.GatewayUrl
import kotlinx.coroutines.CompletableDeferred
import dev.hermeskotlin.core.chat.WatchedTurnEnd
import dev.hermeskotlin.core.phone.CallOutcome
import dev.hermeskotlin.core.phone.CallReason
import dev.hermeskotlin.wearlink.WatchScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit
import kotlin.test.assertFailsWith

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class)
class ChatNotificationsTest {
    private val context = RuntimeEnvironment.getApplication()
    private val posted = context.getSystemService(NotificationManager::class.java)
    private val notifications = ChatNotifications(context)

    @Test
    fun noLiveUpdateChannelBeforeAndroid16() {
        assertEquals(null, posted.getNotificationChannel("live_update"))
        assertEquals(true, posted.getNotificationChannel("requests") != null)
    }

    @Test
    fun blankSilentAndMarkupOnlyCompletionsDoNotPost() {
        listOf("", "  ", "[SILENT]", "[](/document)").forEachIndexed { index, text ->
            notifications.postReply("chat-$index", "Bot chat", text, failed = false)
        }
        assertEquals(0, posted.activeNotifications.size)
    }

    @Test
    fun aReadableReplyPostsItsPreview() {
        notifications.postReply("chat", "Bot chat", "**Ready.**", failed = false)

        assertEquals("Ready.", preview())
    }

    @Test
    fun aReplyThatIsOnlyAPictureSaysItFinished() {
        notifications.postReply("chat", "Bot chat", "![](https://gateway.test/image.png)", failed = false)

        assertEquals(context.getString(R.string.notification_finished), preview())
    }

    @Test
    fun aBotMessageThatIsOnlyAPictureStillPosts() {
        notifications.postBotMessage(Bot("work"), picture = null, storedSessionId = "chat", text = "[](/document)")
        assertEquals(0, posted.activeNotifications.size)

        notifications.postBotMessage(Bot("work"), picture = null, storedSessionId = "chat", text = "![](https://gateway.test/image.png)")
        val messages = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(posted.activeNotifications.single().notification)
        assertEquals(context.getString(R.string.notification_finished), messages?.messages?.last()?.text?.toString())
    }

    @Test
    fun twoPicturesFromTwoPathsAreTwoMessages() {
        notifications.postBotMessage(Bot("work"), picture = null, storedSessionId = "chat", text = "![](https://gateway.test/a.png)")
        notifications.postBotMessage(Bot("work"), picture = null, storedSessionId = "chat", text = "![](https://gateway.test/b.png)", viaPush = true)
        val messages = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(posted.activeNotifications.single().notification)
        assertEquals(2, messages?.messages?.size)

        // The same picture over both paths is one message.
        notifications.postBotMessage(Bot("work"), picture = null, storedSessionId = "chat", text = "![](https://gateway.test/b.png)")
        val after = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(posted.activeNotifications.single().notification)
        assertEquals(2, after?.messages?.size)
    }

    @Test
    fun aFailureWithoutDetailsStillPosts() {
        notifications.postReply("chat", "Bot chat", "", failed = true)

        assertEquals(context.getString(R.string.notification_turn_failed_text), preview())
    }

    @Test
    fun aWatchedTurnWhoseReplyWasntAtHandSaysItFinished() {
        val end = WatchedTurnEnd("chat", "Bot chat", text = null, outcome = TurnOutcome.Complete, error = null)
        notifications.postReply("chat", "Bot chat", end.replyText(notifications.finished), failed = false)

        assertEquals(context.getString(R.string.notification_finished), preview())
    }

    @Test
    fun aWatchedTurnThatEndedInSilenceStaysUntold() {
        val end = WatchedTurnEnd("chat", "Bot chat", text = "", outcome = TurnOutcome.Complete, error = null)
        notifications.postReply("chat", "Bot chat", end.replyText(notifications.finished), failed = false)

        assertEquals(0, posted.activeNotifications.size)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aPickedUpCallCannotBeAnsweredAfterTheToolCancels() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val owner = WatchScope("https://fixture.test", "bot")
            val tool = launch { notifications.ringForAgent("chat", "Bot", CallReason("Question"), owner) }
            runCurrent()
            val ring = notifications.ringing.value.values.single()
            val agent = checkNotNull(notifications.pickUpScopedOnWatch(ring.id, "wrist", "chat", owner, mayClaim = true))
            tool.cancelAndJoin()

            assertFalse(agent.end(CallOutcome.Answered))
            assertFailsWith<CancellationException> { agent.outcome() }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aWatchClaimSilencesTheRingAndOnlyItsWatchCanSettleIt() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val owner = WatchScope("https://fixture.test", "bot")
            val tool = async { notifications.ringForAgent("chat", "Bot", CallReason("Question"), owner) }
            runCurrent()
            val ring = notifications.ringing.value.values.single()
            assertEquals(1, posted.activeNotifications.size)

            notifications.claimScopedOnWatch(ring.id, "wrist")
            assertTrue(notifications.ringing.value.isEmpty())
            assertEquals(0, posted.activeNotifications.size)
            assertFalse(tool.isCompleted)
            assertNull(notifications.pickUpScopedOnWatch(ring.id, "other", "chat", owner, mayClaim = true))
            assertNull(notifications.pickUpScopedOnWatch(ring.id, "wrist", "chat", owner.copy(profile = "other"), mayClaim = false))
            assertFalse(notifications.declineWatchClaim(ring.id, "other"))

            assertTrue(notifications.declineWatchClaim(ring.id, "wrist"))
            assertEquals(CallOutcome.Declined, tool.await())
            assertNull(notifications.pickUpScopedOnWatch(ring.id, "wrist", "chat", owner, mayClaim = false))
        } finally {
            Dispatchers.resetMain()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aWatchClaimKeepsTheOriginalRingDeadline() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val owner = WatchScope("https://fixture.test", "bot")
            val tool = async { notifications.ringForAgent("chat", "Bot", CallReason("Question"), owner) }
            runCurrent()
            val ring = notifications.ringing.value.values.single()
            val main = shadowOf(Looper.getMainLooper())
            main.idleFor(20, TimeUnit.SECONDS)

            notifications.claimScopedOnWatch(ring.id, "wrist")
            main.idleFor(25, TimeUnit.SECONDS)

            assertEquals(CallOutcome.NoAnswer, tool.await())
            assertNull(notifications.pickUpScopedOnWatch(ring.id, "wrist", "chat", owner, mayClaim = false))
        } finally {
            Dispatchers.resetMain()
        }
    }

    /** Each still asked for, answered when the test says so. */
    private class Stills {
        val asked = mutableListOf<Pair<ReplyMedia, ReplyOwner>>()
        val answers = mutableListOf<CompletableDeferred<Bitmap?>>()
        val cancelled = mutableListOf<Boolean>()

        val load: suspend (ReplyMedia, ReplyOwner) -> Bitmap? = { media, owner ->
            asked += media to owner
            val answer = CompletableDeferred<Bitmap?>().also { answers += it }
            val index = cancelled.size
            cancelled += false
            try {
                answer.await()
            } catch (e: CancellationException) {
                cancelled[index] = true
                throw e
            }
        }
    }

    private val owner = ReplyOwner(GatewayUrl.parse("https://gateway.test"), "work")
    private val stills = Stills()
    private val withPreviews = ChatNotifications(context, loadPreview = stills.load)
    private fun still() = Bitmap.createBitmap(4, 3, Bitmap.Config.ARGB_8888)
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun shown(): Notification = posted.activeNotifications.single().notification
    private fun Notification.picture(): Bitmap? = BundleCompat.getParcelable(extras, Notification.EXTRA_PICTURE, Bitmap::class.java)

    @Test
    fun aGatewayPictureShowsAfterItsTextWasPosted() {
        withPreviews.postReply("chat", "Bot chat", "Here it is.\n\nMEDIA:/opt/data/a.png", failed = false, owner = owner)

        // The text goes up at once, without the path, and without a picture yet.
        assertEquals("Here it is.", preview())
        assertNull(shown().picture())
        // The words-only post keeps the old lock screen treatment: private, the system's own redacted copy.
        assertEquals(Notification.VISIBILITY_PRIVATE, shown().visibility)
        assertNull(shown().publicVersion)
        assertEquals("/opt/data/a.png" to owner, stills.asked.single().let { it.first.source to it.second })

        stills.answers.single().complete(still())
        idle()

        val notification = shown()
        assertEquals(4, notification.picture()?.width)
        assertEquals(NotificationCompat.BigPictureStyle::class.java.name, notification.extras.getString(NotificationCompat.EXTRA_COMPAT_TEMPLATE))
        assertEquals("Here it is.", preview())
        // Same chat, same Reply, still private: the lock screen's public copy carries no picture or words.
        assertEquals(1, notification.actions.size)
        assertTrue(notification.contentIntent != null)
        assertEquals(Notification.VISIBILITY_PRIVATE, notification.visibility)
        val locked = notification.publicVersion
        assertNull(locked.picture())
        assertNull(locked.getLargeIcon())
        assertNull(locked.extras.getCharSequence(Notification.EXTRA_TEXT))
        assertNull(locked.extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
        assertNull(locked.extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT))
        // Generic title: neither the chat's name nor anything of the reply.
        assertEquals(context.getString(R.string.notification_hermes_replied), locked.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
        assertTrue(notification.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
    }

    @Test
    fun aClipOnItsOwnSaysItFinishedAndShowsAFrame() {
        withPreviews.postReply("chat", "Bot chat", "MEDIA:/opt/data/clip.mp4\nMEDIA:/opt/data/b.png", failed = false, owner = owner)

        assertEquals(context.getString(R.string.notification_finished), preview())
        // One preview per reply: the first eligible attachment.
        assertEquals(listOf("/opt/data/clip.mp4"), stills.asked.map { it.first.source })
        stills.answers.single().complete(still())
        idle()
        assertTrue(shown().picture() != null)
    }

    @Test
    fun onlyGatewayFilesOfAnOrdinaryReplyAreFetched() {
        withPreviews.postReply("a", null, "Plain words.", failed = false, owner = owner)
        withPreviews.postReply("b", null, "![](https://elsewhere.test/a.png) and ![](data:image/png;base64,AAAA)", failed = false, owner = owner)
        withPreviews.postReply("c", null, "MEDIA:/opt/data/notes.pdf", failed = false, owner = owner)
        withPreviews.postReply("d", null, "MEDIA:/opt/data/a.png", failed = true, owner = owner)
        // No gateway known for the reply (a Pebble's): its words only.
        withPreviews.postReply("e", null, "MEDIA:/opt/data/a.png", failed = false, owner = null)

        assertEquals(5, posted.activeNotifications.size)
        assertTrue(stills.asked.isEmpty())
    }

    @Test
    fun nothingIsFetchedWhenNotificationsAreOff() {
        shadowOf(posted).setNotificationsEnabled(false)
        withPreviews.postReply("chat", null, "MEDIA:/opt/data/a.png", failed = false, owner = owner)

        assertTrue(stills.asked.isEmpty())
    }

    @Test
    fun aPictureThatCantBeHadLeavesTheText() {
        withPreviews.postReply("chat", "Bot chat", "MEDIA:/opt/data/a.png", failed = false, owner = owner)
        stills.answers.single().complete(null)
        idle()
        assertNull(shown().picture())

        withPreviews.postReply("chat", "Bot chat", "MEDIA:/opt/data/b.png", failed = false, owner = owner)
        stills.answers.last().completeExceptionally(IllegalStateException("no codec"))
        idle()
        assertEquals(context.getString(R.string.notification_finished), preview())
        assertNull(shown().picture())
    }

    @Test
    fun aLatePictureDoesNotBringBackACancelledOrDismissedReply() {
        withPreviews.postReply("chat", "Bot chat", "MEDIA:/opt/data/a.png", failed = false, owner = owner)
        withPreviews.cancelReply("chat")
        idle()
        assertEquals(listOf(true), stills.cancelled)
        assertEquals(0, posted.activeNotifications.size)

        withPreviews.postReply("chat", "Bot chat", "MEDIA:/opt/data/a.png", failed = false, owner = owner)
        // Swiped away by the user.
        posted.cancel("chat", ChatNotifications.REPLY_ID)
        stills.answers.last().complete(still())
        idle()
        assertEquals(0, posted.activeNotifications.size)

        withPreviews.postReply("chat", "Bot chat", "MEDIA:/opt/data/a.png", failed = false, owner = owner)
        withPreviews.cancelChatAttention()
        stills.answers.last().complete(still())
        idle()
        assertEquals(0, posted.activeNotifications.size)
    }

    @Test
    fun aLatePictureDoesNotReplaceANewerReplyOrAnotherNotice() {
        withPreviews.postReply("chat", "Bot chat", "MEDIA:/opt/data/old.png", failed = false, owner = owner)
        val old = stills.answers.single()
        withPreviews.postReply("chat", "Bot chat", "Newer words.", failed = false, owner = owner)
        idle()
        assertEquals(listOf(true), stills.cancelled)
        old.complete(still())
        idle()
        assertEquals("Newer words.", preview())
        assertNull(shown().picture())

        // An inline reply's failure takes the reply's place under the same tag: the picture leaves it be.
        withPreviews.postReply("other", "Bot chat", "MEDIA:/opt/data/a.png", failed = false, owner = owner)
        withPreviews.postFailure("other", ChatNotifications.REPLY_ID, "Couldn't send.")
        stills.answers.last().complete(still())
        idle()
        val failure = posted.activeNotifications.single { it.tag == "other" }.notification
        assertEquals("Couldn't send.", failure.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())
        assertNull(failure.picture())
    }

    private fun preview(): String? =
        posted.activeNotifications.single().notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
}
