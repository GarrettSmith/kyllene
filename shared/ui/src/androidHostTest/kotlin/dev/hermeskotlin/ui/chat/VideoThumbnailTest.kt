package dev.hermeskotlin.ui.chat

import android.graphics.Bitmap
import android.graphics.Color
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.hermeskotlin.core.auth.WebSession
import dev.hermeskotlin.core.chat.ReplyMedia
import dev.hermeskotlin.core.gateway.GatewayUrl
import dev.hermeskotlin.core.media.MediaApi
import dev.hermeskotlin.core.media.MediaSources
import dev.hermeskotlin.core.media.PlaySource
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VideoThumbnailTest {
    @Test
    fun rangedReadsKeepAuthenticationAtTheExactGatewayAndStopOnClose() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val ranges = mutableListOf<String>()
        val cookies = mutableListOf<String?>()
        server.createContext("/clip") { exchange ->
            ranges += exchange.requestHeaders.getFirst("Range")
            cookies += exchange.requestHeaders.getFirst("Cookie")
            val start = ranges.last().substringAfter('=').substringBefore('-').toInt()
            val bytes = ByteArray(262144) { ((start + it) % 251).toByte() }
            exchange.responseHeaders.add("Content-Range", "bytes $start-${start + bytes.size - 1}/8388608")
            exchange.sendResponseHeaders(206, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val input = ThumbnailDataSource()
            input.open(PlaySource.Gateway("http://127.0.0.1:${server.address.port}/clip", mapOf("Cookie" to "access=test")))
            val bytes = ByteArray(4)
            assertEquals(4, input.readAt(262144, bytes, 0, 4))
            assertArrayEquals(ByteArray(4) { ((262144 + it) % 251).toByte() }, bytes)
            assertEquals(8388608L, input.getSize())
            assertEquals(listOf("bytes=0-262143", "bytes=262144-524287"), ranges)
            assertEquals(listOf("access=test", "access=test"), cookies)
            // Exhaust the fixed transfer allowance, even when the server advertises a much larger file.
            for (i in 2..15) input.readAt(i * 262144L, bytes, 0, 4)
            assertThrows(IOException::class.java) { input.readAt(16 * 262144L, bytes, 0, 4) }
            assertEquals(16, ranges.size)
            input.close()
            assertThrows(IOException::class.java) { input.readAt(0, bytes, 0, 4) }
        } finally { server.stop(0) }
    }

    @Test
    fun redirectsAndServersIgnoringRangeNeverBecomeDownloads() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var redirected = false
        server.createContext("/redirect") { exchange ->
            exchange.responseHeaders.add("Location", "/target")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        server.createContext("/target") { exchange -> redirected = true; exchange.sendResponseHeaders(200, -1); exchange.close() }
        server.start()
        try {
            for (path in listOf("redirect", "target")) {
                val input = ThumbnailDataSource()
                assertThrows(IOException::class.java) {
                    input.open(PlaySource.Gateway("http://127.0.0.1:${server.address.port}/$path", mapOf("Cookie" to "private")))
                }
                if (path == "redirect") assertFalse(redirected)
                input.close()
            }
        } finally { server.stop(0) }
    }

    @Test
    fun existingBytesAreReadWithoutNetworkAndInvalidReadsFail() {
        val input = ThumbnailDataSource(OkHttpClient())
        input.open(PlaySource.Bytes(byteArrayOf(1, 2, 3)))
        val output = ByteArray(4)
        assertEquals(2, input.readAt(1, output, 1, 3))
        assertArrayEquals(byteArrayOf(0, 2, 3, 0), output)
        assertEquals(-1, input.readAt(3, output, 0, 1))
        assertThrows(IOException::class.java) { input.readAt(-1, output, 0, 1) }
        input.close()
    }
}

/**
 * A reply notification's still, through the production loader ([replyStill]) against a gateway that answers as
 * Hermes does: its stream route serves audio and video only (415 for a picture), and its download route serves any
 * file through the profile asked for.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GatewayStillTest {
    private class FakeHermes(private val files: Map<String, ByteArray>, private val sayLength: Boolean = true) {
        /** Each request: route, path, profile, Range. */
        val asked = mutableListOf<List<String?>>()
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val gateway get() = GatewayUrl.parse("http://127.0.0.1:${server.address.port}")

        private fun HttpExchange.query(): Map<String, String> = requestURI.rawQuery.orEmpty().split('&').filter { '=' in it }
            .associate { URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8") }

        init {
            server.createContext("/api/files/stream") { exchange ->
                val query = exchange.query()
                val path = query["path"].orEmpty()
                asked += listOf("stream", path, query["profile"], exchange.requestHeaders.getFirst("Range"))
                val file = files[path]
                if (path.substringAfterLast('.').lowercase() !in STREAMABLE || file == null) {
                    exchange.sendResponseHeaders(if (file == null) 404 else 415, -1)
                    exchange.close()
                    return@createContext
                }
                val range = exchange.requestHeaders.getFirst("Range")
                val start = range.substringAfter('=').substringBefore('-').toInt()
                val end = minOf(range.substringAfter('-').toInt(), file.size - 1)
                exchange.responseHeaders.add("Content-Range", "bytes $start-$end/${file.size}")
                exchange.sendResponseHeaders(206, (end - start + 1).toLong())
                exchange.responseBody.use { it.write(file, start, end - start + 1) }
            }
            server.createContext("/api/fs/download") { exchange ->
                val query = exchange.query()
                val path = query["path"].orEmpty()
                asked += listOf("download", path, query["profile"], exchange.requestHeaders.getFirst("Range"))
                // The file is only in the "work" profile's backend, and only for a signed-in caller.
                val file = files[path]?.takeIf { query["profile"] == "work" && exchange.requestHeaders.getFirst("Cookie") == "hermes_session_at=t" }
                if (file == null) {
                    exchange.sendResponseHeaders(404, -1)
                    exchange.close()
                    return@createContext
                }
                // 0: chunked, with no Content-Length, as a profile's SSH backend streams it.
                exchange.sendResponseHeaders(200, if (sayLength) file.size.toLong() else 0)
                exchange.responseBody.use { it.write(file) }
            }
            server.start()
        }

        fun stop() = server.stop(0)

        companion object {
            /** hermes_cli/web_routers/files.py `_STREAMABLE_MEDIA_EXTENSIONS`. */
            val STREAMABLE = setOf("avi", "flac", "m4a", "mkv", "mov", "mp3", "mp4", "ogg", "opus", "wav", "webm")
        }
    }

    private val sources = MediaSources(MediaApi(HttpClient(MockEngine { error("A preview makes no API call") }))) { _, _ ->
        WebSession(listOf("hermes_session_at=t; Path=/"), emptyMap(), null)
    }

    private fun encoded(format: Bitmap.CompressFormat, width: Int = 1200, height: Int = 800): ByteArray =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
            .let { bitmap -> ByteArrayOutputStream().also { bitmap.compress(format, 90, it) }.toByteArray() }

    private fun still(gateway: FakeHermes, media: ReplyMedia, profile: String? = "work") =
        runBlocking { replyStill(sources, media, gateway.gateway, profile, maxSize = 512, maxPixels = 120_000) }

    private fun assertSmallRed(still: Bitmap?) {
        checkNotNull(still)
        assertTrue(still.width <= 512 && still.height <= 512)
        assertTrue(still.width * still.height <= 120_000)
        assertEquals(3.0 / 2, still.width.toDouble() / still.height, 0.02)
        val middle = still.getPixel(still.width / 2, still.height / 2)
        assertTrue(Color.red(middle) > 200 && Color.green(middle) < 60 && Color.blue(middle) < 60)
    }

    @Test
    fun aPngComesFromTheProfilesDownloadRouteNotTheStreamThatRefusesIt() {
        val gateway = FakeHermes(mapOf("/opt/data/a.png" to encoded(Bitmap.CompressFormat.PNG)))
        try {
            assertSmallRed(still(gateway, ReplyMedia("/opt/data/a.png", "a.png", isImage = true)))
            assertEquals(listOf(listOf("download", "/opt/data/a.png", "work", null)), gateway.asked)
        } finally { gateway.stop() }
    }

    @Test
    fun aJpegSentWithoutALengthIsReadAndDecoded() {
        val gateway = FakeHermes(mapOf("/opt/data/b.jpg" to encoded(Bitmap.CompressFormat.JPEG)), sayLength = false)
        try {
            assertSmallRed(still(gateway, ReplyMedia("file:///opt/data/b.jpg", "b.jpg", isImage = true)))
            assertEquals(listOf(listOf("download", "/opt/data/b.jpg", "work", null)), gateway.asked)
        } finally { gateway.stop() }
    }

    @Test
    fun aPictureInAnotherProfileIsNotLookedForElsewhere() {
        val gateway = FakeHermes(mapOf("/opt/data/a.png" to encoded(Bitmap.CompressFormat.PNG)))
        try {
            assertNull(still(gateway, ReplyMedia("/opt/data/a.png", "a.png", isImage = true), profile = null))
            assertEquals(listOf(listOf("download", "/opt/data/a.png", null, null)), gateway.asked)
        } finally { gateway.stop() }
    }

    @Test
    fun aPictureOverTheCapIsLeftWhetherOrNotItSaysItsLength() {
        // Noise doesn't compress, so this PNG is well over 3 MiB.
        val random = java.util.Random(1)
        val big = Bitmap.createBitmap(1100, 1100, Bitmap.Config.ARGB_8888)
            .apply { setPixels(IntArray(1100 * 1100) { random.nextInt() or 0xFF000000.toInt() }, 0, 1100, 0, 0, 1100, 1100) }
            .let { bitmap -> ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray() }
        assertTrue(big.size > 3 * 1024 * 1024)
        for (sayLength in listOf(true, false)) {
            val gateway = FakeHermes(mapOf("/opt/data/big.png" to big), sayLength)
            try {
                assertNull(still(gateway, ReplyMedia("/opt/data/big.png", "big.png", isImage = true)))
                assertEquals(1, gateway.asked.size)
            } finally { gateway.stop() }
        }
    }

    @Test
    fun cancellingStopsAReadMidBodyAndGivesBothSlotsBack() {
        val picture = encoded(Bitmap.CompressFormat.PNG)
        val inBody = CountDownLatch(2)
        val gate = CountDownLatch(1)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        // Each slow read holds a server thread while it waits, so the quick one needs its own.
        val pool = Executors.newCachedThreadPool()
        server.executor = pool
        server.createContext("/api/fs/download") { exchange ->
            if (exchange.requestURI.rawQuery.orEmpty().contains("slow")) {
                // A body that starts and then stalls: only closing the call can end this read before its timeouts.
                exchange.sendResponseHeaders(200, 1_000_000)
                exchange.responseBody.write(ByteArray(1_000))
                exchange.responseBody.flush()
                inBody.countDown()
                gate.await(30, TimeUnit.SECONDS)
                exchange.close()
            } else {
                exchange.sendResponseHeaders(200, picture.size.toLong())
                exchange.responseBody.use { it.write(picture) }
            }
        }
        server.start()
        val gateway = GatewayUrl.parse("http://127.0.0.1:${server.address.port}")
        suspend fun load(path: String) =
            replyStill(sources, ReplyMedia(path, path.substringAfterLast('/'), isImage = true), gateway, "work", maxSize = 512, maxPixels = 120_000)
        try {
            runBlocking {
                // Both of the shared extraction slots, each stalled inside a body.
                val slow = List(2) { launch(Dispatchers.IO) { load("/opt/data/slow$it.png") } }
                assertTrue(withContext(Dispatchers.IO) { inBody.await(5, TimeUnit.SECONDS) })
                val started = System.nanoTime()
                slow.forEach { it.cancel() }
                slow.joinAll()
                // Well under the 3 s call timeout: the cancellation closed the reads, not a timeout.
                assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 1_500)
                assertTrue(slow.all { it.isCancelled })
                // Both slots are free again (a held one would make this wait past the timeout), and a normal picture
                // still loads within its limits.
                assertSmallRed(withTimeout(2_000) { withContext(Dispatchers.IO) { load("/opt/data/a.png") } })
            }
        } finally {
            gate.countDown()
            server.stop(0)
            pool.shutdownNow()
        }
    }

    @Test
    fun aClipIsReadInRangesFromTheStreamRouteOnly() {
        val gateway = FakeHermes(mapOf("/opt/data/clip.mp4" to ByteArray(600 * 1024) { (it % 251).toByte() }))
        try {
            // Robolectric can't decode a frame, so only the route is checked here: ranged, profile-bearing, never a download.
            still(gateway, ReplyMedia("/opt/data/clip.mp4", "clip.mp4", isImage = false))
            assertEquals(listOf("stream", "/opt/data/clip.mp4", "work", "bytes=0-262143"), gateway.asked.first())
            assertTrue(gateway.asked.all { it[0] == "stream" && it[2] == "work" && it[3] != null })
        } finally { gateway.stop() }
    }
}
