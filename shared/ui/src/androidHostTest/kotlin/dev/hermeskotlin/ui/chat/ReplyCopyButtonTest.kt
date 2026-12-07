package dev.hermeskotlin.ui.chat

import android.graphics.Color
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.composeunstyled.theme.ColorScheme
import dev.hermeskotlin.core.chat.ChatMessage
import dev.hermeskotlin.designsystem.AccentPalette
import dev.hermeskotlin.designsystem.hermesTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ReplyCopyButtonTest : ImageCopyHarness() {
    private val secondPng by lazy { pngFixture(300, 200, Color.BLUE) }

    @Test
    fun outsideTapElsewhereDoesNotCopyAndNextTapWorks() {
        showAssistantReply("Words.\n\n![Chart](/fixture/chart.png)")
        awaitImage("chart.png").performTouchInput { longClick() }
        assertNotNull(nativeCopyAction())
        val bounds = copyButton().fetchSemanticsNode().boundsInRoot
        dispatchTap(compose.activity.window.decorView, bounds.center.x, bounds.center.y + windowTop())
        assertNull(nativeCopyAction())
        compose.onNodeWithText("Copy text").assertDoesNotExist()
        assertFalse(clipboard.hasPrimaryClip())
        dispatchTap(compose.activity.window.decorView, bounds.center.x, bounds.center.y + windowTop())
        compose.onNodeWithText("Copy text").assertExists()
    }

    @Test
    fun copyUnderATextOnlyReplyCopiesItsTextAtOnce() {
        val requests = showAssistantReply("Here is the answer.")

        copyButton().performClick()
        compose.waitUntil(5_000) { clipboard.hasPrimaryClip() }
        assertEquals("Here is the answer.", clipboard.primaryClip!!.getItemAt(0).text.toString())
        compose.onNodeWithText("Copy text").assertDoesNotExist()
        assertEquals(emptyList(), requests)
    }

    @Test
    fun copyUnderAPictureOnlyReplyCopiesThePicturesOwnFileAtOnce() {
        showAssistantReply("![Chart](/fixture/chart.png)")
        awaitImage("chart.png")

        copyButton().performClick()
        assertCopiedImage()
        compose.onNodeWithText("Copy image").assertDoesNotExist()
    }

    @Test
    fun copyUnderTextAndAPictureAsksWhichAndCopiesOnlyThePick() {
        showAssistantReply("Here it is.\n\n![Chart](/fixture/chart.png)")
        awaitImage("chart.png")

        copyButton().performClick()
        compose.onNodeWithText("Copy text").assertExists()
        compose.onNodeWithText("Copy image").assertExists()
        assertFalse(clipboard.hasPrimaryClip(), "opening the menu copied")

        compose.onNodeWithText("Copy image").performClick()
        assertCopiedImage()

        copyButton().performClick()
        compose.onNodeWithText("Copy text").performClick()
        compose.waitUntil(5_000) { clipboard.primaryClip?.getItemAt(0)?.text != null }
        // The picture's Markdown was taken out of the text, so only the words are copied.
        assertEquals("Here it is.", clipboard.primaryClip!!.getItemAt(0).text.toString())
    }

    @Test
    fun newerTextChoiceCancelsAPendingImageCopy() {
        val copying = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val requests = showAssistantReply("Keep this text.\n\n![Chart](/fixture/chart.png)", beforeMedia = { request ->
            if (request > 1) {
                copying.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    cancelled.complete(Unit)
                }
            }
        })
        awaitImage("chart.png")
        assertEquals(1, requests.size)
        copyButton().performClick()
        compose.onNodeWithText("Copy image").performClick()
        compose.waitUntil(5_000) { copying.isCompleted }
        copyButton().performClick()
        compose.onNodeWithText("Copy text").performClick()
        compose.waitUntil(5_000) { clipboard.hasPrimaryClip() && cancelled.isCompleted }
        val clip = clipboard.primaryClip!!.getItemAt(0)
        assertEquals("Keep this text.", clip.text.toString())
        assertNull(clip.uri)
    }

    @Test
    fun copyUnderSeveralPicturesOffersEachByThumbnailAndCopiesThePickedSource() {
        showAssistantReply("Two takes.\n\n![First](/one/chart.png)\n\n![Second](/two/chart.png)")
        copyButton().performClick()
        compose.onNodeWithText("Copy text").assertExists()
        // Both pictures are called chart.png; their place in the reply (and their thumbnail) tells them apart.
        compose.onNodeWithContentDescription("Copy image 1: chart.png").assertExists()
        compose.onNodeWithContentDescription("Copy image 2: chart.png").assertExists()
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag(REPLY_COPY_THUMBNAIL_TAG), useUnmergedTree = true).fetchSemanticsNodes().size == 2 }
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasTestTag(REPLY_COPY_LOADED_THUMBNAIL_TAG), useUnmergedTree = true).fetchSemanticsNodes().size == 2
        }
        assertFalse(clipboard.hasPrimaryClip(), "opening the menu copied")
        assertEquals(2, compose.onAllNodes(androidx.compose.ui.test.hasText("Copy chart.png")).fetchSemanticsNodes().size)
        compose.onNodeWithText("Copy image 1: chart.png").assertDoesNotExist()
        val textBounds = compose.onNodeWithText("Copy text", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val imageBounds = compose.onAllNodes(androidx.compose.ui.test.hasText("Copy chart.png"), useUnmergedTree = true).fetchSemanticsNodes()
        imageBounds.forEach { assertEquals(textBounds.left, it.boundsInRoot.left, "menu text leading edges") }

        compose.onNodeWithContentDescription("Copy image 2: chart.png").performClick()
        assertCopiedImage(secondPng)
    }

    @Test
    fun aBlockedWebPictureIsNotFetchedForTheMenuAndCopyingItAsksFirst() {
        var opened: ViewerImage? = null
        val requests = showAssistantReply("Look.\n\n![Pic](https://pictures.example/pic.png)") { opened = it }
        compose.onNodeWithText("Picture from pictures.example").assertExists()

        copyButton().performClick()
        compose.onNodeWithText("Copy image").assertExists()
        compose.waitForIdle()
        assertEquals(emptyList(), requests, "the menu fetched a picture the user hasn't allowed")

        compose.onNodeWithText("Copy image").performClick()
        compose.waitForIdle()
        assertEquals(emptyList(), requests, "copying fetched a picture the user hasn't allowed")
        assertFalse(clipboard.hasPrimaryClip())
        // It opens the picture where the user can allow it, the reply's own consent.
        val gallery = assertNotNull(opened?.gallery)
        assertEquals(WEB_PICTURE, opened?.source)
        assertEquals(WEB_PICTURE, gallery.selected.source)
        assertFalse(gallery.canLoad(gallery.selected))

        // Allowed in the reply, it copies from the same state.
        compose.onNodeWithText("Picture from pictures.example").performClick()
        copyButton().performClick()
        compose.onNodeWithText("Copy image").performClick()
        assertCopiedImage()
    }

    @Test
    fun openingASeveralPictureMenuDoesNotFetchABlockedWebThumbnail() {
        val requests = showAssistantReply("Two pictures.\n\n![Local](/fixture/chart.png)\n\n![Web]($WEB_PICTURE)")
        copyButton().performClick()
        compose.onNodeWithContentDescription("Copy image 1: chart.png").assertExists()
        compose.onNodeWithContentDescription("Copy image 2: pic.png").assertExists()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasTestTag(REPLY_COPY_THUMBNAIL_TAG), useUnmergedTree = true).fetchSemanticsNodes().size == 2
        }
        compose.waitForIdle()
        assertFalse(WEB_PICTURE in requests, "the menu thumbnail fetched a blocked web picture")
        assertFalse(clipboard.hasPrimaryClip())
    }

    @Test
    fun aStreamingReplyHasNoCopy() {
        showAssistantReply("Here it is.\n\n![Chart](/fixture/chart.png)", streaming = true)
        compose.waitForIdle()
        compose.onNode(copyMatcher).assertDoesNotExist()
    }

    private val copyMatcher = hasContentDescription("Copy") and hasClickAction()

    private fun copyButton() = compose.onNode(copyMatcher)

    /** Shows a finished reply as the chat does; returns the sources asked of the loader. */
    private fun showAssistantReply(
        text: String,
        streaming: Boolean = false,
        beforeMedia: suspend (Int) -> Unit = {},
        onOpen: (ViewerImage) -> Unit = {},
    ): List<String> {
        val requests = java.util.Collections.synchronizedList(mutableListOf<String>())
        val bytes = mapOf("/fixture/chart.png" to png, "/one/chart.png" to png, "/two/chart.png" to secondPng, WEB_PICTURE to png)
        compose.setContent {
            hermesTheme(AccentPalette.Blue)(ColorScheme.Dark) {
                CompositionLocalProvider(
                    LocalMediaLoader provides { source ->
                        requests += source
                        beforeMedia(requests.size)
                        bytes[source]
                    },
                    LocalOpenImage provides onOpen,
                ) {
                    AssistantReply(
                        ChatMessage.Assistant(key = "reply", text = text, streaming = streaming),
                        onBranch = null,
                        onRegenerate = null,
                        last = true,
                    )
                }
            }
        }
        compose.waitForIdle()
        return requests
    }

    private companion object {
        const val WEB_PICTURE = "https://pictures.example/pic.png"
    }
}
