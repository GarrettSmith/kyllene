package dev.hermeskotlin.ui.chat

import android.content.ComponentName
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composeunstyled.theme.ColorScheme
import dev.hermeskotlin.core.media.MediaType
import dev.hermeskotlin.core.media.PlaySource
import dev.hermeskotlin.designsystem.HermesTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VideoThumbnailCardTest {
    private val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val rules: TestRule = RuleChain.outerRule(object : TestRule {
        override fun apply(base: Statement, description: Description) = object : Statement() {
            override fun evaluate() {
                val app = RuntimeEnvironment.getApplication()
                Shadows.shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app.packageName, ComponentActivity::class.java.name))
                base.evaluate()
            }
        }
    }).around(compose)

    @Test
    fun androidChatTapStartsInlineAndPortraitSurfaceKeepsItsAspect() {
        val media = PlayableMedia("inline", null, "Inline.mp4", MediaType.Video, byteArrayOf(1))
        val source = "/tmp/inline.mp4"
        val cache = VideoThumbnailCache().apply {
            this["reply|$source|first"] = null
            this["reply|$source|second"] = null
        }
        val video = kotlinx.coroutines.flow.MutableStateFlow<ShownVideo?>(null)
        val state = kotlinx.coroutines.flow.MutableStateFlow(PlaybackState())
        var opens = 0
        val player = object : ChatMediaPlayer by NoMediaPlayer {
            override val available = true
            override val inlineVideo = true
            override val video = video
            override val state = state
            override fun openVideo(media: PlayableMedia, resolve: (suspend () -> PlaySource)?, mode: VideoMode) {
                opens++
                assertEquals(VideoMode.Inline, mode)
                assertEquals("reply|$source|first", media.key)
                video.value = ShownVideo(media, mode)
                state.value = PlaybackState(media.key, media, PlaybackPhase.Playing, positionMs = 12_345, videoAspect = 9f / 16f)
            }
            override fun pause() { state.value = state.value.copy(phase = PlaybackPhase.Paused) }
            override fun showVideo(mode: VideoMode) { video.value = video.value.movedTo(mode) }
        }
        compose.setContent {
            HermesTheme(ColorScheme.Light) {
                CompositionLocalProvider(LocalVideoThumbnails provides cache, LocalChatMediaPlayer provides player,
                    LocalClipRows provides androidx.compose.runtime.remember { ClipRows() },
                    LocalMediaSources provides { PlaySource.Bytes(byteArrayOf(1)) }) {
                    androidx.compose.foundation.layout.Column(Modifier.width(360.dp)) {
                        listOf("first", "second").forEach { message ->
                            CompositionLocalProvider(LocalMessageKey provides message) {
                                ReplyMediaList(listOf(dev.hermeskotlin.core.chat.ReplyMedia(source, media.name, isImage = false)))
                            }
                        }
                    }
                }
            }
        }
        compose.runOnIdle { assertEquals(0, opens) }
        compose.onAllNodesWithContentDescription("Play ${media.name}", useUnmergedTree = true)[0].performClick()
        compose.runOnIdle { assertEquals(1, opens) }
        compose.onAllNodesWithContentDescription(media.name, useUnmergedTree = true).assertCountEquals(1)
        compose.onNodeWithContentDescription("Play ${media.name}", useUnmergedTree = true).assertExists()
        val bounds = compose.onNodeWithContentDescription(media.name, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val width = (bounds.right - bounds.left).value
        val height = (bounds.bottom - bounds.top).value
        assertTrue("inline height $height", height <= 480f)
        assertEquals(9f / 16f, width / height, 0.01f)
        compose.onNodeWithContentDescription("Full screen", useUnmergedTree = true).assertDoesNotExist()
        compose.mainClock.autoAdvance = false
        compose.mainClock.advanceTimeBy(4_000)
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Pause ${media.name}", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("Full screen", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithContentDescription(media.name, useUnmergedTree = true).performTouchInput { click() }
        compose.mainClock.advanceTimeBy(500)
        val full = compose.onNodeWithContentDescription("Full screen", useUnmergedTree = true)
        val popup = compose.onNodeWithContentDescription("Play in a window", useUnmergedTree = true)
        full.assertExists()
        popup.assertExists()
        compose.onNodeWithContentDescription("Close ${media.name}", useUnmergedTree = true).assertDoesNotExist()
        assertTrue(full.getUnclippedBoundsInRoot().left < bounds.left + (bounds.right - bounds.left) / 2)
        assertTrue(popup.getUnclippedBoundsInRoot().left > bounds.left + (bounds.right - bounds.left) / 2)
        compose.runOnIdle { assertEquals(1, opens); assertEquals(PlaybackPhase.Playing, state.value.phase) }
        compose.onNodeWithContentDescription("Pause ${media.name}", useUnmergedTree = true).performClick()
        compose.mainClock.advanceTimeBy(4_000)
        compose.waitForIdle()
        compose.onAllNodesWithContentDescription("Play ${media.name}", useUnmergedTree = true).assertCountEquals(2)
        compose.onNodeWithContentDescription("Full screen", useUnmergedTree = true).assertExists()
        compose.runOnIdle {
            assertEquals(1, opens)
            assertEquals(12_345L, state.value.positionMs)
            assertEquals(PlaybackPhase.Paused, state.value.phase)
        }
        compose.onAllNodesWithContentDescription("Play ${media.name}", useUnmergedTree = true)[0].performClick()
        compose.mainClock.advanceTimeBy(64) // Allow flow collection + rendering, still below the 300ms fade and 3s timeout.
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Full screen", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("Pause ${media.name}", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithContentDescription(media.name, useUnmergedTree = true).performClick()
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithContentDescription("Play in a window", useUnmergedTree = true).performClick()
        compose.runOnIdle {
            assertEquals(2, opens)
            assertEquals(VideoMode.Popup, video.value?.mode)
            assertEquals(12_345L, state.value.positionMs)
        }
    }

    @Test
    fun loadingStaysInTheHiddenPlaySlotAndNeverOffersPlay() {
        val media = PlayableMedia("loading", null, "Loading.mp4", MediaType.Video)
        val state = kotlinx.coroutines.flow.MutableStateFlow(PlaybackState(media.key, media, PlaybackPhase.Loading))
        compose.setContent {
            HermesTheme(ColorScheme.Light) {
                val current = state.collectAsStateWithLifecycle().value
                Box(Modifier.width(320.dp).height(180.dp)) {
                    VideoControls(Modifier.matchParentSize(), media.name, media, current, {}, {}, {}, onPopOut = {})
                }
            }
        }
        compose.onNodeWithContentDescription("Full screen", useUnmergedTree = true).assertDoesNotExist()
        val spinner = compose.onNodeWithContentDescription("Loading…", useUnmergedTree = true)
        spinner.assertExists()
        val slot = spinner.getUnclippedBoundsInRoot()
        val surface = compose.onNodeWithContentDescription(media.name, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertEquals((surface.left + surface.right).value / 2, (slot.left + slot.right).value / 2, 0.1f)
        assertEquals((surface.top + surface.bottom).value / 2, (slot.top + slot.bottom).value / 2, 0.1f)
        compose.onNodeWithContentDescription("Play ${media.name}", useUnmergedTree = true).assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(phase = PlaybackPhase.Playing, durationMs = 100_000) }
        spinner.assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(phase = PlaybackPhase.Loading, positionMs = 12_345) }
        spinner.assertExists() // Buffering with a known duration is still loading.
        compose.onNodeWithContentDescription("Play ${media.name}", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun playingControlsStayReachableDuringTouchExplorationAndHoldingTheSurface() {
        val manager = compose.activity.getSystemService(android.content.Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager
        Shadows.shadowOf(manager).setTouchExplorationEnabled(true)
        val media = PlayableMedia("controls", null, "Controls.mp4", MediaType.Video)
        try {
            compose.setContent {
                HermesTheme(ColorScheme.Light) {
                    Box(Modifier.width(320.dp).height(180.dp)) {
                        VideoControls(Modifier.matchParentSize(), media.name, media,
                            PlaybackState(media.key, media, PlaybackPhase.Playing), {}, {}, {}, onPopOut = {})
                    }
                }
            }
            compose.mainClock.autoAdvance = false
            compose.mainClock.advanceTimeBy(5_000)
            compose.waitForIdle()
            compose.onNodeWithContentDescription("Pause ${media.name}", useUnmergedTree = true).assertExists()
            compose.mainClock.autoAdvance = true
            compose.runOnIdle { Shadows.shadowOf(manager).setTouchExplorationEnabled(false) }
            compose.waitForIdle()
            compose.mainClock.autoAdvance = false
            compose.mainClock.advanceTimeBy(4_000)
            compose.waitForIdle()
            compose.onNodeWithContentDescription("Pause ${media.name}", useUnmergedTree = true).assertDoesNotExist()
            compose.onNodeWithContentDescription(media.name, useUnmergedTree = true).performTouchInput { down(center) }
            compose.mainClock.advanceTimeBy(5_000)
            compose.waitForIdle()
            compose.onNodeWithContentDescription("Pause ${media.name}", useUnmergedTree = true).assertExists()
            compose.onNodeWithContentDescription(media.name, useUnmergedTree = true).performTouchInput { up() }
        } finally {
            Shadows.shadowOf(manager).setTouchExplorationEnabled(false)
        }
    }

    @Test
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun switchingWhileResolutionSuspendsCannotBorrowThePreviousClipsPosition() {
        val player = AndroidChatMediaPlayer.get(compose.activity)
        var position = 0L
        val starts = mutableListOf<Long>()
        val exo = java.lang.reflect.Proxy.newProxyInstance(
            androidx.media3.exoplayer.ExoPlayer::class.java.classLoader,
            arrayOf(androidx.media3.exoplayer.ExoPlayer::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getCurrentPosition" -> position
                "getDuration" -> androidx.media3.common.C.TIME_UNSET
                "getPlaybackState" -> androidx.media3.common.Player.STATE_IDLE
                "isPlaying", "getPlayWhenReady" -> false
                "getVideoSize" -> androidx.media3.common.VideoSize.UNKNOWN
                "setMediaSource" -> { position = args!![1] as Long; starts += position; null }
                "seekTo" -> { position = args!!.last() as Long; null }
                else -> null
            }
        } as androidx.media3.exoplayer.ExoPlayer
        val first = PlayableMedia("first", null, "First.mp4", MediaType.Video, byteArrayOf(1))
        val second = PlayableMedia("second", "/second.mp4", "Second.mp4", MediaType.Video)
        val source = kotlinx.coroutines.CompletableDeferred<PlaySource>()
        try {
            compose.runOnIdle {
                player.bindChat(Any())
                org.robolectric.util.ReflectionHelpers.setField(player, "exoPlayer", exo)
                player.openVideo(first, null, VideoMode.Inline)
            }
            compose.runOnIdle {
                assertEquals(listOf(0L), starts)
                player.seekTo(first.key, 30_000)
                assertEquals(30_000L, player.state.value.positionMs)
                player.openVideo(second, { source.await() }, VideoMode.Inline)
                val listener = org.robolectric.util.ReflectionHelpers.getField<androidx.media3.common.Player.Listener>(player, "listener")
                // Media3 stop retains the old source's position and may post onEvents during resolution.
                listener.onEvents(exo, androidx.media3.common.Player.Events(androidx.media3.common.FlagSet.Builder().build()))
                assertEquals(0L, player.state.value.positionMs)
                player.pause()
                source.complete(PlaySource.Bytes(byteArrayOf(1)))
                player.resume()
            }
            compose.runOnIdle {
                assertEquals(listOf(0L, 0L), starts)
                player.closeVideo()
                assertEquals(null, player.video.value)
                org.robolectric.util.ReflectionHelpers.setField(player, "exoPlayer", exo)
                player.openVideo(first, null, VideoMode.Inline)
            }
            compose.runOnIdle {
                assertEquals(30_000L, starts.last())
                val pending = kotlinx.coroutines.CompletableDeferred<PlaySource>()
                player.openVideo(second, { pending.await() }, VideoMode.Inline)
                player.pause()
                player.closeVideo()
                assertEquals(null, player.video.value)
                assertEquals(null, player.state.value.key)
            }
        } finally {
            compose.runOnIdle { player.bindChat(Any()) }
        }
    }

    @Test
    fun portraitPreviewIsBoundedAndTappingStillOpensTheExistingPopupPlayer() {
        val media = PlayableMedia("portrait", null, "Portrait video.mp4", MediaType.Video, byteArrayOf(1))
        val cache = VideoThumbnailCache()
        val frame = Bitmap.createBitmap(180, 320, Bitmap.Config.ARGB_8888).apply { eraseColor(0xff368c70.toInt()) }
        cache[media.key] = frame.asImageBitmap()
        var opened: PlayableMedia? = null
        val player = object : ChatMediaPlayer by NoMediaPlayer {
            override fun openVideo(media: PlayableMedia, resolve: (suspend () -> PlaySource)?, mode: VideoMode) {
                assertEquals(VideoMode.Popup, mode)
                opened = media
            }
        }
        compose.setContent {
            HermesTheme(ColorScheme.Light) {
                CompositionLocalProvider(LocalVideoThumbnails provides cache, LocalChatMediaPlayer provides player) {
                    Box(Modifier.width(360.dp)) { MediaCard(media, save = null) }
                }
            }
        }
        compose.waitForIdle()
        val image = compose.onNodeWithContentDescription(media.name, useUnmergedTree = true)
        val bounds = image.getUnclippedBoundsInRoot()
        val height = bounds.bottom - bounds.top
        val width = bounds.right - bounds.left
        assertTrue("preview height $height", height <= 480.dp)
        assertTrue("portrait aspect", width < height)
        image.performTouchInput { click() }
        compose.runOnIdle { assertEquals(media, opened) }
        System.getProperty("rtl.geometry")?.let { directory ->
            val file = File(directory, "video-thumbnail-portrait.png").apply { parentFile.mkdirs() }
            file.outputStream().use { compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
