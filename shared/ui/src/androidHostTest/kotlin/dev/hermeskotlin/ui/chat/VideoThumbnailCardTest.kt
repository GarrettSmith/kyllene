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
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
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
    @Suppress("DEPRECATION")
    fun decodedAspectIncludesPixelShapeAndDecodedOrientation() {
        assertEquals(2.5f, decodedVideoAspect(androidx.media3.common.VideoSize(720, 576, 0, 2f))!!, .001f)
        assertEquals(.4f, decodedVideoAspect(androidx.media3.common.VideoSize(576, 720, .5f))!!, .001f)
        assertEquals(9f / 16f, decodedVideoAspect(androidx.media3.common.VideoSize(360, 640))!!, .001f)
        assertEquals(null, decodedVideoAspect(androidx.media3.common.VideoSize.UNKNOWN))
        assertEquals(null, decodedVideoAspect(androidx.media3.common.VideoSize(100, 100, Float.NaN)))
    }

    @Test
    fun androidChatTapStartsInlineAndPortraitSurfaceKeepsItsAspect() {
        val media = PlayableMedia("inline", null, "Inline.mp4", MediaType.Video, byteArrayOf(1))
        val source = "/tmp/inline.mp4"
        val rows = ClipRows()
        val cache = VideoThumbnailCache().apply {
            this["reply|$source|first"] = Bitmap.createBitmap(90, 160, Bitmap.Config.ARGB_8888).asImageBitmap()
            this["reply|$source|second"] = null
        }
        val video = kotlinx.coroutines.flow.MutableStateFlow<ShownVideo?>(null)
        val state = kotlinx.coroutines.flow.MutableStateFlow(PlaybackState())
        var opens = 0
        var fileReads = 0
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
                val position = state.value.takeIf { it.key == media.key }?.positionMs ?: 12_345L
                state.value = PlaybackState(media.key, media, PlaybackPhase.Playing, positionMs = position, durationMs = 100_000, videoAspect = 9f / 16f)
            }
            override fun pause() { state.value = state.value.copy(phase = PlaybackPhase.Paused) }
            override fun resume() { state.value = state.value.copy(phase = PlaybackPhase.Playing) }
            override fun seekTo(key: String, positionMs: Long) {
                assertEquals("reply|$source|first", key)
                state.value = state.value.copy(positionMs = positionMs)
            }
            override fun showVideo(mode: VideoMode) { video.value = video.value.movedTo(mode) }
        }
        compose.setContent {
            HermesTheme(ColorScheme.Light) {
                CompositionLocalProvider(LocalVideoThumbnails provides cache, LocalChatMediaPlayer provides player,
                    LocalClipRows provides rows,
                    LocalMediaLoader provides { path -> assertEquals(source, path); fileReads++; null },
                    LocalMediaSources provides { PlaySource.Bytes(byteArrayOf(1)) }) {
                    Box(Modifier.width(360.dp).height(800.dp)) {
                    androidx.compose.foundation.layout.Column(Modifier.width(360.dp)) {
                        listOf("first", "second").forEach { message ->
                            CompositionLocalProvider(LocalMessageKey provides message) {
                                ReplyMediaList(listOf(dev.hermeskotlin.core.chat.ReplyMedia(source, media.name, isImage = false)))
                            }
                        }
                    }
                        VideoPopup(player, 0.dp, { true }, {}, rows)
                    }
                }
            }
        }
        compose.runOnIdle { assertEquals(0, opens) }
        val play = compose.onAllNodesWithContentDescription("Play ${media.name}", useUnmergedTree = true)[0]
        val preview = compose.onNodeWithContentDescription(media.name, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val progress = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress), useUnmergedTree = true)
        progress.assertDoesNotExist()
        val full = compose.onAllNodesWithContentDescription("Full screen", useUnmergedTree = true)[0]
        full.assertExists()
        assertTrue("Play is below the thumbnail", play.getUnclippedBoundsInRoot().top >= preview.bottom)
        play.performClick()
        compose.runOnIdle { assertEquals(1, opens) }
        compose.onAllNodesWithContentDescription(media.name, useUnmergedTree = true).assertCountEquals(1)
        compose.onNodeWithContentDescription("Play ${media.name}", useUnmergedTree = true).assertExists()
        val bounds = compose.onNodeWithContentDescription(media.name, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val width = (bounds.right - bounds.left).value
        val height = (bounds.bottom - bounds.top).value
        assertTrue("inline height $height", height <= 480f)
        assertEquals(9f / 16f, width / height, 0.01f)
        val pause = compose.onNodeWithContentDescription("Pause ${media.name}", useUnmergedTree = true)
        val footer = pause.getUnclippedBoundsInRoot()
        val label = compose.onAllNodesWithText(media.name, useUnmergedTree = true)[0].getUnclippedBoundsInRoot()
        assertTrue("Play/Pause is below the video, before its filename", footer.top >= bounds.bottom && footer.right <= label.left)
        val track = progress.getUnclippedBoundsInRoot()
        assertTrue("Progress is below the filename and to the right of Play/Pause", track.top >= label.bottom && track.left >= footer.right)
        assertEquals(.12345f, progress.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, .00001f)
        full.assertExists()
        compose.mainClock.autoAdvance = false
        compose.mainClock.advanceTimeBy(4_000)
        compose.waitForIdle()
        assertEquals(footer, pause.getUnclippedBoundsInRoot())
        full.assertExists()
        compose.mainClock.autoAdvance = true
        val pictureNode = compose.onNodeWithContentDescription(media.name, useUnmergedTree = true)
        pictureNode.performTouchInput { click() }
        compose.runOnIdle { assertEquals(PlaybackPhase.Paused, state.value.phase) }
        pictureNode.performTouchInput { click() }
        compose.runOnIdle { assertEquals(PlaybackPhase.Playing, state.value.phase) }
        val popup = compose.onNodeWithContentDescription("Play in a window", useUnmergedTree = true)
        full.assertExists()
        popup.assertDoesNotExist()
        compose.onNodeWithContentDescription("Close ${media.name}", useUnmergedTree = true).assertDoesNotExist()
        val fullBounds = full.getUnclippedBoundsInRoot()
        assertTrue("Fullscreen is beside the seek bar, below the picture", fullBounds.left >= track.right &&
            fullBounds.top >= bounds.bottom && fullBounds.top < track.bottom && fullBounds.bottom > track.top)
        val more = compose.onAllNodesWithContentDescription("Actions for ${media.name}", useUnmergedTree = true)[0]
        assertTrue("More follows Fullscreen", more.getUnclippedBoundsInRoot().left > fullBounds.right)
        compose.onNodeWithText("Download").assertDoesNotExist()
        compose.onNodeWithContentDescription("Save ${media.name}").assertDoesNotExist()
        compose.onNodeWithContentDescription("Share: ${media.name}").assertDoesNotExist()
        for (action in listOf("Download", "Share")) {
            more.performTouchInput { click() }
            compose.onNodeWithText("Download").assertExists()
            compose.onNodeWithText("Share").assertExists()
            compose.onNodeWithText(action).performClick()
            compose.onNodeWithText(action).assertDoesNotExist()
        }
        compose.runOnIdle { assertEquals(2, fileReads); assertEquals(1, opens); assertEquals(PlaybackPhase.Playing, state.value.phase) }
        full.performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(VideoMode.Full, video.value?.mode)
            player.showVideo(VideoMode.Inline)
        }
        compose.mainClock.autoAdvance = true
        pause.performClick()
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(PlaybackPhase.Paused, state.value.phase) }
        progress.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(.25f)) }
        assertEquals(.25f, progress.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current, 0f)
        compose.mainClock.autoAdvance = false
        compose.mainClock.advanceTimeBy(4_000)
        compose.waitForIdle()
        compose.onAllNodesWithContentDescription("Play ${media.name}", useUnmergedTree = true).assertCountEquals(2)
        full.assertExists()
        compose.runOnIdle {
            assertEquals(1, opens)
            assertEquals(25_000L, state.value.positionMs)
            assertEquals(PlaybackPhase.Paused, state.value.phase)
        }
        val pausedPlay = compose.onAllNodesWithContentDescription("Play ${media.name}", useUnmergedTree = true)[0]
        assertEquals(footer, pausedPlay.getUnclippedBoundsInRoot())
        pausedPlay.performClick()
        compose.mainClock.advanceTimeBy(64)
        compose.waitForIdle()
        full.assertExists()
        assertEquals(footer, pause.getUnclippedBoundsInRoot())
        compose.onNodeWithContentDescription("Play in a window", useUnmergedTree = true).assertDoesNotExist()
        compose.runOnIdle {
            rows.visibleMessages = setOf("first", "second")
            rows.viewport = androidx.compose.ui.geometry.Rect(0f, 2_000f, 720f, 3_000f)
            player.showVideo(requireNotNull(rows.nextVideoMode(video.value, state.value)))
        }
        compose.mainClock.advanceTimeBy(300)
        progress.assertDoesNotExist()
        val floating = compose.onNodeWithContentDescription("Video ${media.name}, in a window", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertEquals(9f / 16f, (floating.right - floating.left).value / (floating.bottom - floating.top).value, .01f)
        val fullscreenIcons = compose.onAllNodesWithContentDescription("Full screen", useUnmergedTree = true)
        val floatingFull = fullscreenIcons[fullscreenIcons.fetchSemanticsNodes().lastIndex].getUnclippedBoundsInRoot()
        assertTrue(compose.onNodeWithContentDescription("Close ${media.name}", useUnmergedTree = true).getUnclippedBoundsInRoot().left < floatingFull.left)
        compose.runOnIdle {
            assertEquals(2, opens)
            assertEquals(VideoMode.Detached, video.value?.mode)
            assertEquals(25_000L, state.value.positionMs)
        }
    }

    @Test
    fun androidFullscreenExitsWithoutManualPopout() {
        val media = PlayableMedia("full", null, "Full.mp4", MediaType.Video, byteArrayOf(1))
        val shown = kotlinx.coroutines.flow.MutableStateFlow<ShownVideo?>(ShownVideo(media, VideoMode.Full))
        val state = kotlinx.coroutines.flow.MutableStateFlow(PlaybackState(media.key, media, PlaybackPhase.Paused, positionMs = 12_345))
        val androidMode = androidx.compose.runtime.mutableStateOf(true)
        var closes = 0
        val player = object : ChatMediaPlayer by NoMediaPlayer {
            override val inlineVideo get() = androidMode.value
            override val video = shown
            override val state = state
            override fun showVideo(mode: VideoMode) { shown.value = shown.value.movedTo(mode) }
            override fun closeVideo() { closes++; shown.value = null }
        }
        compose.setContent {
            HermesTheme(ColorScheme.Light) {
                CompositionLocalProvider(LocalChatMediaPlayer provides player) { VideoViewer() }
            }
        }
        compose.onNodeWithContentDescription("Close").assertDoesNotExist()
        compose.onNodeWithContentDescription("Play in a window").assertDoesNotExist()
        compose.onNodeWithContentDescription("Exit full screen").performClick()
        compose.runOnIdle {
            assertEquals(VideoMode.Inline, shown.value?.mode)
            assertEquals(12_345L, state.value.positionMs)
            assertEquals(PlaybackPhase.Paused, state.value.phase)
            shown.value = ShownVideo(media, VideoMode.Full)
        }
        compose.waitForIdle()
        compose.runOnIdle {
            (org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed()
        }
        compose.runOnIdle {
            assertEquals(VideoMode.Inline, shown.value?.mode)
            assertEquals(0, closes)
            androidMode.value = false
            shown.value = ShownVideo(media, VideoMode.Full)
        }
        compose.onNodeWithContentDescription("Exit full screen").assertDoesNotExist()
        compose.onNodeWithContentDescription("Play in a window").assertExists()
        compose.onNodeWithContentDescription("Close").performClick()
        compose.runOnIdle { assertEquals(1, closes); assertEquals(null, shown.value) }
    }

    @Test
    fun fullscreenZoomGesturesKeepNativeControlsAndResetWithVideo() {
        val media = PlayableMedia("zoom", null, "Zoom.mp4", MediaType.Video, byteArrayOf(1))
        val shown = kotlinx.coroutines.flow.MutableStateFlow<ShownVideo?>(ShownVideo(media, VideoMode.Full))
        val player = object : ChatMediaPlayer by NoMediaPlayer {
            override val inlineVideo = true
            override val video = shown
        }
        compose.setContent {
            HermesTheme(ColorScheme.Light) {
                CompositionLocalProvider(LocalChatMediaPlayer provides player) { VideoViewer() }
            }
        }
        fun players(view: android.view.View): List<androidx.media3.ui.PlayerView> = when (view) {
            is androidx.media3.ui.PlayerView -> listOf(view)
            is android.view.ViewGroup -> (0 until view.childCount).flatMap { players(view.getChildAt(it)) }
            else -> emptyList()
        }
        fun current(): androidx.media3.ui.PlayerView = players(
            org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!.decorView,
        ).single()
        var gestureDownTime = 0L
        fun touch(view: android.view.View, action: Int, at: Long, vararg points: Pair<Float, Float>) {
            if (action == android.view.MotionEvent.ACTION_DOWN) gestureDownTime = at
            val properties = points.indices.map { android.view.MotionEvent.PointerProperties().apply { id = it; toolType = android.view.MotionEvent.TOOL_TYPE_FINGER } }.toTypedArray()
            val coords = points.map { (x, y) -> android.view.MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 1f; size = 1f } }.toTypedArray()
            android.view.MotionEvent.obtain(gestureDownTime, at, action, points.size, properties, coords, 0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0).let {
                view.dispatchTouchEvent(it); it.recycle()
            }
        }
        fun doubleTap(view: android.view.View, at: Long, x: Float, y: Float) {
            touch(view, 0, at, x to y); touch(view, 1, at + 30, x to y)
            touch(view, 0, at + 100, x to y); touch(view, 1, at + 130, x to y)
        }
        lateinit var first: androidx.media3.ui.PlayerView
        var native: androidx.media3.exoplayer.ExoPlayer? = null
        try {
            compose.runOnIdle {
                first = current()
                native = androidx.media3.exoplayer.ExoPlayer.Builder(first.context).build().also {
                    it.setMediaItem(androidx.media3.common.MediaItem.fromUri("file:///unused-without-prepare.mp4"))
                    it.seekTo(12_345L)
                    first.player = it
                }
                val content = first.findViewById<androidx.media3.ui.AspectRatioFrameLayout>(androidx.media3.ui.R.id.exo_content_frame)
                content.setAspectRatio(16f / 9f)
                first.measure(android.view.View.MeasureSpec.makeMeasureSpec(first.width, android.view.View.MeasureSpec.EXACTLY), android.view.View.MeasureSpec.makeMeasureSpec(first.height, android.view.View.MeasureSpec.EXACTLY))
                first.layout(first.left, first.top, first.right, first.bottom)
                first.hideController()
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500))
                assertTrue("native controls are hidden before dispatching zoom gestures", !first.isControllerFullyVisible)
                val t = android.os.SystemClock.uptimeMillis()
                doubleTap(first, t, first.width * .75f, first.height * .5f)
                assertEquals(2.5f, content.scaleX, .01f)
                assertEquals("zoom anchored at tap", -.375f * first.width, content.translationX, .5f)
                assertEquals(1f, first.findViewById<android.view.View>(androidx.media3.ui.R.id.exo_controller).scaleX, 0f)
                doubleTap(first, t + 600, first.width * .75f, first.height * .5f)
                assertEquals(1f, content.scaleX, 0f)
                assertEquals(0f, content.translationX, 0f)
                assertEquals("double tap does not seek", 12_345L, native!!.currentPosition)
                // A real two-pointer gesture, not direct assignment to zoom state.
                val x = first.width / 2f; val y = first.height / 2f
                touch(first, 0, t + 1200, (x - 60) to y)
                touch(first, 5 or (1 shl 8), t + 1210, (x - 60) to y, (x + 60) to y)
                for (i in 1..8) touch(first, 2, t + 1210 + i * 20L, (x - 60 - i * 25) to y, (x + 60 + i * 25) to y)
                touch(first, 6 or (1 shl 8), t + 1400, (x - 260) to y, (x + 260) to y)
                touch(first, 1, t + 1410, (x - 260) to y)
                assertTrue("pinch zoom", content.scaleX > 1f && content.scaleX <= 6f)
                touch(first, 0, t + 1800, first.width * .75f to first.height * .4f)
                touch(first, 2, t + 1900, -10_000f to -10_000f)
                touch(first, 1, t + 1910, -10_000f to -10_000f)
                assertEquals(-((content.width * content.scaleX - first.width) / 2f).coerceAtLeast(0f), content.translationX, 1f)
                assertEquals(-((content.height * content.scaleY - first.height) / 2f).coerceAtLeast(0f), content.translationY, 1f)
                val info = androidx.core.view.accessibility.AccessibilityNodeInfoCompat.wrap(first.createAccessibilityNodeInfo())
                val zoom = info.actionList.single { it.label == "Zoom in" }
                repeat(10) { assertTrue(androidx.core.view.ViewCompat.performAccessibilityAction(first, zoom.id, null)) }
                assertEquals(6f, content.scaleX, 0f)
                val reset = info.actionList.single { it.label == "Reset zoom" }
                assertTrue(androidx.core.view.ViewCompat.performAccessibilityAction(first, reset.id, null))
                assertEquals(1f, content.scaleX, 0f)
                touch(first, 0, t + 2200, first.width * .75f to first.height * .4f)
                touch(first, 1, t + 2230, first.width * .75f to first.height * .4f)
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(3000))
                assertTrue("single tap shows native controls", first.isControllerFullyVisible)
                touch(first, 0, t + 6000, x / 2 to y / 2)
                touch(first, 1, t + 6030, x / 2 to y / 2)
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(4000))
                assertTrue("single tap hides native controls", !first.isControllerFullyVisible)
                assertEquals("gestures do not seek", 12_345L, native!!.currentPosition)
                first.showController()
                val playPause = first.findViewById<android.view.View>(androidx.media3.ui.R.id.exo_play_pause)
                val stock = androidx.media3.ui.PlayerView(first.context)
                    .findViewById<android.view.View>(androidx.media3.ui.R.id.exo_play_pause)
                assertEquals("fullscreen uses the stock Play/Pause layout", (stock.parent as android.view.View).id, (playPause.parent as android.view.View).id)
                playPause.performClick()
                assertTrue("native Play still works", native!!.playWhenReady)
                playPause.performClick()
                assertTrue("native Pause still works", !native!!.playWhenReady)
                shown.value = ShownVideo(PlayableMedia("changed", null, "Changed.mp4", MediaType.Video, byteArrayOf(2)), VideoMode.Full)
            }
            compose.waitForIdle()
            compose.runOnIdle {
                assertTrue("new video resets view", first !== current())
                assertEquals(1f, current().findViewById<android.view.View>(androidx.media3.ui.R.id.exo_content_frame).scaleX, 0f)
                shown.value = null
            }
            compose.waitForIdle()
            compose.runOnIdle { shown.value = ShownVideo(media, VideoMode.Full) }
            compose.waitForIdle()
            compose.runOnIdle { assertEquals(1f, current().findViewById<android.view.View>(androidx.media3.ui.R.id.exo_content_frame).scaleX, 0f) }
        } finally {
            compose.runOnIdle { native?.let { first.player = null; it.release() } }
        }
    }

    @Test
    fun inlineAndPopupKeepTheSameLiveAndroidViewDuringReversal() {
        val media = PlayableMedia("motion", null, "Motion.mp4", MediaType.Video, byteArrayOf(1))
        val shown = kotlinx.coroutines.flow.MutableStateFlow<ShownVideo?>(ShownVideo(media, VideoMode.Inline))
        val state = kotlinx.coroutines.flow.MutableStateFlow(PlaybackState(media.key, media, PlaybackPhase.Paused, positionMs = 12_345, videoAspect = 16f / 9f))
        var scrolled = 0f
        val rows = ClipRows().apply {
            viewport = androidx.compose.ui.geometry.Rect(0f, 0f, 720f, 1440f)
            scrollState = androidx.compose.foundation.gestures.ScrollableState { delta -> scrolled += delta; delta }
        }
        val cache = VideoThumbnailCache().apply { this[media.key] = null }
        val player = object : ChatMediaPlayer by NoMediaPlayer {
            override val inlineVideo = true
            override val video = shown
            override val state = state
        }
        compose.setContent {
            HermesTheme(ColorScheme.Light) {
                CompositionLocalProvider(LocalChatMediaPlayer provides player, LocalClipRows provides rows, LocalVideoThumbnails provides cache) {
                    Box(Modifier.width(360.dp).height(720.dp)) {
                        MediaCard(media, null)
                        VideoPopup(player, 0.dp, { true }, {}, rows)
                    }
                }
            }
        }
        fun textures(view: android.view.View): List<android.view.TextureView> = when (view) {
            is android.view.TextureView -> listOf(view)
            is android.view.ViewGroup -> (0 until view.childCount).flatMap { textures(view.getChildAt(it)) }
            else -> emptyList()
        }
        lateinit var first: android.view.TextureView
        var inlineWidth = 0
        compose.runOnIdle { first = textures(compose.activity.window.decorView).single(); inlineWidth = first.width }
        compose.runOnIdle { shown.value = shown.value.movedTo(VideoMode.Full) }
        compose.runOnIdle {
            assertTrue("inline TextureView stays mounted under fullscreen", textures(compose.activity.window.decorView).singleOrNull() === first)
            shown.value = shown.value.movedTo(VideoMode.Inline)
        }
        compose.runOnIdle {
            assertTrue("fullscreen returns to the existing TextureView", textures(compose.activity.window.decorView).singleOrNull() === first)
            assertEquals(PlaybackPhase.Paused, state.value.phase)
            assertEquals(12_345L, state.value.positionMs)
        }
        compose.onNodeWithContentDescription(media.name, useUnmergedTree = true).performTouchInput { swipeUp() }
        compose.runOnIdle { assertTrue("swipe on inline video scrolls messages", scrolled > 0f) }
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { shown.value = shown.value.movedTo(VideoMode.Detached) }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(96)
        compose.waitForIdle()
        var midWidth = 0
        compose.runOnIdle {
            assertTrue("retained TextureView", first === textures(compose.activity.window.decorView).single())
            midWidth = first.width
            assertTrue("intermediate resize $midWidth < $inlineWidth", midWidth < inlineWidth)
            assertTrue("not already at popup", midWidth > 324)
            shown.value = shown.value.movedTo(VideoMode.Inline)
        }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(32)
        compose.waitForIdle()
        var reversalWidth = 0
        compose.runOnIdle { reversalWidth = first.width }
        compose.mainClock.advanceTimeBy(96)
        compose.waitForIdle()
        compose.runOnIdle {
            assertTrue("same view during reversal", first === textures(compose.activity.window.decorView).single())
            assertTrue("reversing toward inline: ${first.width} > $reversalWidth", first.width > reversalWidth)
        }
        compose.mainClock.advanceTimeBy(300)
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(inlineWidth, first.width)
            shown.value = shown.value.movedTo(VideoMode.Popup)
        }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(300)
        compose.waitForIdle()
        compose.runOnIdle {
            assertTrue("explicit popup retains surface", first === textures(compose.activity.window.decorView).single())
            assertEquals(324, first.width)
            assertEquals(12_345L, state.value.positionMs)
            assertEquals(PlaybackPhase.Paused, state.value.phase)
        }
    }

    @Test
    fun inlinePositionTracksPlacementWithoutAnAnimationFrameDelay() {
        val media = PlayableMedia("follow", null, "Follow.mp4", MediaType.Video, byteArrayOf(1))
        val token = Any()
        val rows = ClipRows().apply {
            viewport = androidx.compose.ui.geometry.Rect(0f, 0f, 720f, 1440f)
            visibleMessages = setOf("message")
            report(token, media.key, "message", androidx.compose.ui.geometry.Rect(40f, 200f, 640f, 600f))
            reportVideo(token, media.key, androidx.compose.ui.geometry.Rect(40f, 200f, 640f, 537.5f))
        }
        val player = object : ChatMediaPlayer by NoMediaPlayer {
            override val video = kotlinx.coroutines.flow.MutableStateFlow<ShownVideo?>(ShownVideo(media, VideoMode.Inline))
            override val state = kotlinx.coroutines.flow.MutableStateFlow(PlaybackState(media.key, media, PlaybackPhase.Paused, videoAspect = 16f / 9f))
        }
        compose.setContent { HermesTheme(ColorScheme.Light) { Box(Modifier.width(360.dp).height(720.dp)) { VideoPopup(player, 0.dp, { true }, {}, rows) } } }
        fun textures(view: android.view.View): List<android.view.TextureView> = when (view) {
            is android.view.TextureView -> listOf(view)
            is android.view.ViewGroup -> (0 until view.childCount).flatMap { textures(view.getChildAt(it)) }
            else -> emptyList()
        }
        lateinit var first: android.view.TextureView
        var size = 0 to 0
        compose.runOnIdle { first = textures(compose.activity.window.decorView).single(); size = first.width to first.height }
        compose.mainClock.autoAdvance = false
        for (top in listOf(180f, 150f, 120f, 200f)) {
            compose.runOnIdle { rows.reportVideo(token, media.key, androidx.compose.ui.geometry.Rect(40f, top, 640f, top + 337.5f)) }
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
            compose.runOnIdle {
                assertTrue(first === textures(compose.activity.window.decorView).single())
                assertEquals(size, first.width to first.height)
                val at = IntArray(2); first.getLocationInWindow(at)
                assertEquals(top.toInt(), at[1])
            }
        }
    }

    @Test
    fun floatingClipLeavesSameSizeBlackSlotUntilClosed() {
        val media = PlayableMedia("slot", null, "Slot.mp4", MediaType.Video, byteArrayOf(1))
        val other = PlayableMedia("other", null, "Other.mp4", MediaType.Video, byteArrayOf(1))
        val bitmap = Bitmap.createBitmap(240, 135, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.MAGENTA) }.asImageBitmap()
        val cache = VideoThumbnailCache().apply { this[media.key] = bitmap; this[other.key] = bitmap }
        val shown = kotlinx.coroutines.flow.MutableStateFlow<ShownVideo?>(null)
        val state = kotlinx.coroutines.flow.MutableStateFlow(PlaybackState())
        val rows = ClipRows()
        val player = object : ChatMediaPlayer by NoMediaPlayer {
            override val inlineVideo = true
            override val video = shown
            override val state = state
            override fun closeVideo() { shown.value = null; state.value = PlaybackState() }
        }
        compose.setContent {
            HermesTheme(ColorScheme.Light) {
                CompositionLocalProvider(LocalChatMediaPlayer provides player, LocalClipRows provides rows, LocalVideoThumbnails provides cache) {
                    androidx.compose.foundation.layout.Column(Modifier.width(360.dp)) {
                        MediaCard(media, null)
                        MediaCard(other, null)
                    }
                }
            }
        }
        val original = compose.onNodeWithContentDescription(media.name).fetchSemanticsNode().boundsInRoot
        for (mode in listOf(VideoMode.Popup, VideoMode.Detached, VideoMode.Inline)) {
            compose.runOnIdle {
                state.value = PlaybackState(media.key, media, PlaybackPhase.Playing, videoAspect = 16f / 9f)
                shown.value = ShownVideo(media, mode)
            }
            compose.onNodeWithContentDescription(media.name).assertDoesNotExist()
            val controls = compose.onNodeWithContentDescription("Pause ${media.name}")
            if (mode == VideoMode.Inline) controls.assertExists() else controls.assertDoesNotExist()
            compose.onNodeWithContentDescription(other.name).assertExists()
            compose.onNodeWithContentDescription("Play ${other.name}").assertExists()
            compose.runOnIdle {
                val slot = requireNotNull(rows.videoBoundsOf(media.key))
                assertEquals(original.width, slot.width, 1f)
                assertEquals(original.height, slot.height, 1f)
            }
        }
        compose.runOnIdle { player.closeVideo() }
        compose.onNodeWithContentDescription(media.name).assertExists()
        compose.onNodeWithContentDescription("Play ${media.name}").assertExists()
        val restored = compose.onNodeWithContentDescription(media.name).fetchSemanticsNode().boundsInRoot
        assertEquals(original, restored)
    }

    @Test
    fun inlineLoadingUsesTheFooterPlaySlot() {
        val media = PlayableMedia("loading", null, "Loading.mp4", MediaType.Video, byteArrayOf(1))
        val state = kotlinx.coroutines.flow.MutableStateFlow(PlaybackState(media.key, media, PlaybackPhase.Loading))
        val player = object : ChatMediaPlayer by NoMediaPlayer {
            override val inlineVideo = true
            override val video = kotlinx.coroutines.flow.MutableStateFlow<ShownVideo?>(ShownVideo(media, VideoMode.Inline))
            override val state = state
        }
        val rows = ClipRows()
        val cache = VideoThumbnailCache().apply { this[media.key] = null }
        compose.setContent {
            HermesTheme(ColorScheme.Light) {
                CompositionLocalProvider(LocalChatMediaPlayer provides player, LocalClipRows provides rows, LocalVideoThumbnails provides cache) {
                    MediaCard(media, null)
                }
            }
        }
        val spinner = compose.onNodeWithContentDescription("Loading…", useUnmergedTree = true)
        spinner.assertExists()
        val slot = spinner.getUnclippedBoundsInRoot()
        compose.onNodeWithContentDescription("Play ${media.name}", useUnmergedTree = true).assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(phase = PlaybackPhase.Playing, durationMs = 100_000) }
        spinner.assertDoesNotExist()
        assertEquals(slot, compose.onNodeWithContentDescription("Pause ${media.name}", useUnmergedTree = true).getUnclippedBoundsInRoot())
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
                            PlaybackState(media.key, media, PlaybackPhase.Playing), {}, {}, {})
                    }
                }
            }
            compose.mainClock.autoAdvance = false
            compose.mainClock.advanceTimeBy(5_000)
            compose.waitForIdle()
            compose.onNodeWithContentDescription("Full screen", useUnmergedTree = true).assertExists()
            compose.mainClock.autoAdvance = true
            compose.runOnIdle { Shadows.shadowOf(manager).setTouchExplorationEnabled(false) }
            compose.waitForIdle()
            compose.mainClock.autoAdvance = false
            compose.mainClock.advanceTimeBy(4_000)
            compose.waitForIdle()
            compose.onNodeWithContentDescription("Full screen", useUnmergedTree = true).assertDoesNotExist()
            compose.onNodeWithContentDescription(media.name, useUnmergedTree = true).performTouchInput { down(center) }
            compose.mainClock.advanceTimeBy(5_000)
            compose.waitForIdle()
            compose.onNodeWithContentDescription("Full screen", useUnmergedTree = true).assertExists()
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
