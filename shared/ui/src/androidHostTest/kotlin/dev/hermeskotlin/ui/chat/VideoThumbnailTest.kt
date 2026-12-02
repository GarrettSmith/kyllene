package dev.hermeskotlin.ui.chat

import com.sun.net.httpserver.HttpServer
import dev.hermeskotlin.core.media.PlaySource
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.InetSocketAddress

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
