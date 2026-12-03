package dev.hermeskotlin.ui.chat

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import dev.hermeskotlin.core.media.MediaType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class MediaWindowsTest {

    private val song = PlayableMedia(key = "song", source = "song.mp3", name = "song.mp3", type = MediaType.Audio)
    private val film = PlayableMedia(key = "film", source = "film.mp4", name = "film.mp4", type = MediaType.Video)

    private fun held(media: PlayableMedia, phase: PlaybackPhase) = PlaybackState(key = media.key, media = media, phase = phase)

    @Test
    fun theBarStandsInForAnAudioRowOutOfSight() {
        assertTrue(miniPlayerShows(held(song, PlaybackPhase.Playing), rowInView = false))
        assertTrue(miniPlayerShows(held(song, PlaybackPhase.Paused), rowInView = false))
        assertTrue(miniPlayerShows(held(song, PlaybackPhase.Loading), rowInView = false))
        // At the end it stays, offering to play again.
        assertTrue(miniPlayerShows(held(song, PlaybackPhase.Ended), rowInView = false))
        // Never two controls on screen for one clip.
        assertFalse(miniPlayerShows(held(song, PlaybackPhase.Playing), rowInView = true))
    }

    @Test
    fun theBarKeepsAwayFromVideoFailuresAndAnEmptyPlayer() {
        assertFalse(miniPlayerShows(held(film, PlaybackPhase.Playing), rowInView = false))
        assertFalse(miniPlayerShows(held(song, PlaybackPhase.Failed), rowInView = false))
        assertFalse(miniPlayerShows(PlaybackState(), rowInView = false))
    }

    @Test
    fun aRowCountsAsSeenWhileHalfOfItShows() {
        val list = Rect(0f, 100f, 400f, 900f)
        assertTrue(rowInView(Rect(0f, 300f, 400f, 380f), list))
        assertTrue(rowInView(Rect(0f, 860f, 400f, 940f), list))
        assertFalse(rowInView(Rect(0f, 870f, 400f, 950f), list))
        assertFalse(rowInView(Rect(0f, 20f, 400f, 100f), list))
        assertFalse(rowInView(Rect(0f, 1000f, 400f, 1080f), list))
        assertFalse(rowInView(Rect(0f, 300f, 400f, 300f), list))
    }

    @Test
    fun rowsReportWhereTheyAreAndForgetWhenGone() {
        val rows = ClipRows()
        val row = Any()
        assertFalse(rows.inView("song"))
        rows.report(row, "song", "m1", Rect(0f, 200f, 400f, 280f))
        // Not known to be in sight until the list says where it shows.
        assertFalse(rows.inView("song"))
        rows.viewport = Rect(0f, 0f, 400f, 800f)
        assertTrue(rows.inView("song"))
        assertFalse(rows.inView("other"))
        rows.report(row, "song", "m1", Rect(0f, 900f, 400f, 980f))
        assertFalse(rows.inView("song"))
        rows.report(row, "song", "m1", Rect(0f, 200f, 400f, 280f))
        rows.forget(row)
        assertFalse(rows.inView("song"))
        assertNull(rows.boundsOf("song"))
    }

    @Test
    fun theBarGoesBackToTheMessageItLastSawTheClipIn() {
        val rows = ClipRows()
        assertFalse(rows.show("song"))
        assertNull(rows.goTo)
        rows.report(Any(), "song", "m7", Rect(0f, 0f, 10f, 10f))
        assertTrue(rows.show("song"))
        assertEquals("song", rows.goTo)
        assertEquals("m7", rows.messageOf("song"))
    }

    @Test
    fun inlineVideoFloatsAtHalfVideoOcclusionNotHalfTheMessage() {
        val rows = ClipRows()
        val row = Any()
        val inline = ShownVideo(film, VideoMode.Inline)
        rows.viewport = Rect(0f, 100f, 400f, 800f)
        rows.report(row, film.key, "message", Rect(0f, 0f, 400f, 3000f))
        rows.visibleMessages = setOf("message")
        rows.reportVideo(row, film.key, Rect(0f, 51f, 400f, 151f))
        assertFalse(rows.shouldFloat(inline, held(film, PlaybackPhase.Playing)))
        rows.reportVideo(row, film.key, Rect(0f, 50f, 400f, 150f))
        assertTrue(rows.shouldFloat(inline, held(film, PlaybackPhase.Playing)))
        assertFalse(rows.shouldFloat(null, held(film, PlaybackPhase.Playing)))
        assertFalse(rows.shouldFloat(inline.movedTo(VideoMode.Full), held(film, PlaybackPhase.Playing)))
        assertFalse(rows.shouldFloat(inline.movedTo(VideoMode.Popup), held(film, PlaybackPhase.Playing)))
        rows.forget(row)
        assertFalse(rows.shouldFloat(inline, held(film, PlaybackPhase.Playing))) // Disposal in a visible message isn't scrolling.
        rows.visibleMessages = setOf("other")
        assertTrue(rows.shouldFloat(inline, held(film, PlaybackPhase.Playing))) // Also supports instant list jumps.
        rows.visibleMessages = null
        assertFalse(rows.shouldFloat(inline, held(film, PlaybackPhase.Playing)))
        rows.viewport = null
        assertFalse(rows.shouldFloat(inline, held(film, PlaybackPhase.Playing)))
    }

    @Test
    fun autoDetachedVideoReturnsAt65PercentWithHysteresis() {
        val rows = ClipRows()
        val row = Any()
        rows.viewport = Rect(0f, 100f, 400f, 800f)
        rows.visibleMessages = setOf("message")
        rows.report(row, film.key, "message", Rect(0f, 0f, 400f, 3000f))
        val inline = ShownVideo(film, VideoMode.Inline)
        val detached = inline.movedTo(VideoMode.Detached)
        rows.reportVideo(row, film.key, Rect(0f, 700f, 400f, 900f))
        assertEquals(VideoMode.Detached, rows.nextVideoMode(inline, held(film, PlaybackPhase.Playing))) // Exactly 50% visible.
        rows.reportVideo(row, film.key, Rect(0f, 672f, 400f, 872f))
        assertNull(rows.nextVideoMode(detached, held(film, PlaybackPhase.Playing))) // 64% visible.
        assertNull(rows.nextVideoMode(inline, held(film, PlaybackPhase.Playing))) // Dead band preserves current presentation.
        rows.reportVideo(row, film.key, Rect(0f, 670f, 400f, 870f))
        assertEquals(VideoMode.Inline, rows.nextVideoMode(detached, held(film, PlaybackPhase.Playing)))
        val popup = inline.movedTo(VideoMode.Popup)
        val full = inline.movedTo(VideoMode.Full)
        assertNull(rows.nextVideoMode(popup, held(film, PlaybackPhase.Playing)))
        assertNull(rows.nextVideoMode(full, held(film, PlaybackPhase.Playing)))
        assertEquals(popup, popup.movedTo(VideoMode.Inline)) // Drag intent still wins.
        assertEquals(full, full.movedTo(VideoMode.Detached))
        val exited = full.movedTo(VideoMode.Inline)
        assertEquals(inline, exited)
        assertNull(rows.nextVideoMode(exited, held(film, PlaybackPhase.Playing)))
        rows.reportVideo(row, film.key, Rect(0f, 800f, 400f, 1000f))
        assertEquals(VideoMode.Detached, rows.nextVideoMode(exited, held(film, PlaybackPhase.Playing)))
        rows.visibleMessages = null
        assertNull(rows.nextVideoMode(detached, held(film, PlaybackPhase.Playing)))
        rows.forget(row)
        rows.visibleMessages = setOf("other")
        assertNull(rows.nextVideoMode(detached, held(film, PlaybackPhase.Playing)))
        assertEquals(VideoMode.Detached, rows.nextVideoMode(inline, held(film, PlaybackPhase.Playing)))
        assertNull(rows.nextVideoMode(null, held(film, PlaybackPhase.Playing)))
    }

    @Test
    fun automaticDetachRequiresMatchingPlayingVideoAndRechecksStalePhase() {
        val rows = ClipRows()
        val row = Any()
        rows.viewport = Rect(0f, 0f, 400f, 800f)
        rows.visibleMessages = setOf("message")
        rows.report(row, film.key, "message", Rect(0f, 600f, 400f, 1200f))
        rows.reportVideo(row, film.key, Rect(0f, 600f, 400f, 1000f))
        val inline = ShownVideo(film, VideoMode.Inline)
        val playing = held(film, PlaybackPhase.Playing).copy(positionMs = 12_345)
        assertEquals(VideoMode.Detached, rows.nextVideoMode(inline, playing))
        for (phase in PlaybackPhase.entries.filter { it != PlaybackPhase.Playing }) {
            assertNull(rows.nextVideoMode(inline, playing.copy(phase = phase)), "$phase must stay inline")
        }
        assertNull(rows.nextVideoMode(inline, held(song, PlaybackPhase.Playing)))
        assertNull(rows.nextVideoMode(inline, PlaybackState()))
        // Same shown video, but paused or switched after the original Playing observation.
        val observed = rows.nextVideoMode(inline, playing)
        assertEquals(VideoMode.Detached, observed)
        assertNull(rows.nextVideoMode(inline, playing.copy(phase = PlaybackPhase.Paused)))
        assertNull(rows.nextVideoMode(inline, playing.copy(key = song.key)))
        // Pause never dismisses an existing float or prevents its visibility-based return.
        val paused = playing.copy(phase = PlaybackPhase.Paused)
        val detached = inline.movedTo(VideoMode.Detached)
        assertNull(rows.nextVideoMode(detached, paused))
        rows.reportVideo(row, film.key, Rect(0f, 540f, 400f, 940f)) // 65% visible.
        assertEquals(VideoMode.Inline, rows.nextVideoMode(detached, paused))
        assertNull(rows.nextVideoMode(detached, paused.copy(key = song.key)))
        assertEquals(12_345L, paused.positionMs)
    }

    @Test
    fun popupUsesDecodedAspectAndFitsTheAvailableArea() {
        val area = Size(720f, 900f)
        val portrait = popupVideoSize(324f, area, 24f, 9f / 16f)
        assertEquals(9f / 16f, portrait.width / portrait.height, .001f)
        assertEquals(576f, portrait.height, .01f)
        val short = popupVideoSize(324f, Size(720f, 260f), 24f, 9f / 16f)
        assertTrue(short.height <= 212f)
        assertEquals(9f / 16f, short.width / short.height, .001f)
        val anamorphic = popupVideoSize(324f, area, 24f, (720f * 2f) / 576f)
        assertEquals(2.5f, anamorphic.width / anamorphic.height, .001f)
        assertEquals(16f / 9f, popupVideoSize(324f, area, 24f, Float.NaN).let { it.width / it.height }, .001f)
        assertEquals(Size.Zero, popupVideoSize(324f, Size.Zero, 24f, null))
    }

    @Test
    fun theWindowSitsInEachCornerInsideTheMargin() {
        val area = Rect(0f, 0f, 1000f, 2000f)
        val window = Size(450f, 253f)
        assertEquals(Offset(24f, 24f), cornerOffset(PopupCorner.TopStart, area, window, 24f))
        assertEquals(Offset(526f, 24f), cornerOffset(PopupCorner.TopEnd, area, window, 24f))
        assertEquals(Offset(24f, 1723f), cornerOffset(PopupCorner.BottomStart, area, window, 24f))
        assertEquals(Offset(526f, 1723f), cornerOffset(PopupCorner.BottomEnd, area, window, 24f))
    }

    @Test
    fun aShortAreaKeepsTheWindowUnderTheTopBar() {
        // The keyboard up on a small phone leaves less room than the window needs.
        val area = Rect(0f, 0f, 1000f, 200f)
        val window = Size(450f, 253f)
        assertEquals(24f, cornerOffset(PopupCorner.BottomEnd, area, window, 24f).y)
        assertEquals(24f, cornerOffset(PopupCorner.TopStart, area, window, 24f).y)
    }

    @Test
    fun aDroppedWindowSettlesInTheNearestCorner() {
        val area = Rect(0f, 0f, 1000f, 2000f)
        val window = Size(400f, 200f)
        assertEquals(PopupCorner.TopStart, nearestCorner(Offset(10f, 10f), area, window))
        assertEquals(PopupCorner.TopEnd, nearestCorner(Offset(400f, 700f), area, window))
        assertEquals(PopupCorner.BottomStart, nearestCorner(Offset(50f, 1000f), area, window))
        assertEquals(PopupCorner.BottomEnd, nearestCorner(Offset(700f, 1700f), area, window))
    }

    @Test
    fun theVideoMovesBetweenTheWindowAndFullScreen() {
        val popup = ShownVideo(film, VideoMode.Popup)
        val full = popup.movedTo(VideoMode.Full)
        assertEquals(ShownVideo(film, VideoMode.Full), full)
        assertEquals(popup, full.movedTo(VideoMode.Popup))
        // Closed, there's nothing to move.
        assertNull((null as ShownVideo?).movedTo(VideoMode.Full))
    }

    @Test
    fun anotherClipTakesTheVideosPlace() {
        val full = ShownVideo(film, VideoMode.Full)
        // Playing on (from the card or the window) keeps it where it is.
        assertEquals(full, full.afterPlay("film"))
        // One player: audio starting stops the video, and another video replaces it.
        assertNull(full.afterPlay("song"))
        assertNull(full.afterPlay("other-film"))
        assertNull((null as ShownVideo?).afterPlay("film"))
    }

    @Test
    fun thePictureGoesToTheViewForTheModeShown() {
        val surfaces = SurfaceOwners<String>()
        assertNull(surfaces.owner(VideoMode.Popup))
        val window = "window"
        val full = "full"
        surfaces.add(window, VideoMode.Popup)
        assertSame(window, surfaces.owner(VideoMode.Popup))
        surfaces.add(full, VideoMode.Full)
        assertSame(full, surfaces.owner(VideoMode.Full))
        // The window kept under full screen takes the picture back only once the video is in it again.
        assertSame(window, surfaces.owner(VideoMode.Popup))
        // A rebuilt screen laying the window out after full screen doesn't steal it.
        val window2 = "window2"
        surfaces.remove(window)
        surfaces.add(window2, VideoMode.Popup)
        assertSame(full, surfaces.owner(VideoMode.Full))
        surfaces.remove(full)
        assertSame(window2, surfaces.owner(VideoMode.Full))
        surfaces.add(window2, VideoMode.Popup)
        assertEquals(listOf(window2), surfaces.all())
        surfaces.add(window2, VideoMode.Inline)
        surfaces.add(full, VideoMode.Full)
        assertSame(window2, surfaces.owner(VideoMode.Inline)) // Same live view updates its mode without re-mounting.
    }
}
