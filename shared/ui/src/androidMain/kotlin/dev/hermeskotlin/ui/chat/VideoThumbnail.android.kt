package dev.hermeskotlin.ui.chat

import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import dev.hermeskotlin.core.gateway.appGatewayOkHttp
import dev.hermeskotlin.core.media.PlaySource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

private val thumbnailSlots = Semaphore(2)
private val fallbackThumbnailClient = OkHttpClient()

@Composable
internal actual fun rememberVideoThumbnail(media: PlayableMedia): ImageBitmap? {
    val resolve = LocalMediaThumbnailSources.current
    if (Build.VERSION.SDK_INT < 27) return null
    val cache = LocalVideoThumbnails.current
    return key(media, resolve, cache) {
        val input = remember(media, resolve) { ThumbnailDataSource() }
        DisposableEffect(input) { onDispose { input.close() } }
        val bitmap by produceState<ImageBitmap?>(cache?.get(media.key), input) {
            if (cache?.contains(media.key) == true) return@produceState
            try {
                thumbnailSlots.withPermit {
                    val source = if (media.bytes != null) PlaySource.Bytes(media.bytes) else media.source?.let { resolve?.invoke(it) }
                    withContext(Dispatchers.IO) {
                        input.open(source)
                        val retriever = MediaMetadataRetriever()
                        try {
                            retriever.setDataSource(input)
                            value = retriever.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 1280, 1280)?.asImageBitmap()
                        } finally {
                            retriever.release()
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Unsupported codecs, unavailable streams and exhausted preview budgets keep the playable card.
            } finally {
                input.close()
            }
            currentCoroutineContext().ensureActive()
            // ponytail: four recent previews per chat; evicted cards may extract again on a later scroll.
            if (cache != null) cache[media.key] = value
        }
        bitmap
    }
}

/** Random-access reads only: no redirect, download fallback or unbounded native network access. */
internal class ThumbnailDataSource(private val client: OkHttpClient = (appGatewayOkHttp() ?: fallbackThumbnailClient).newBuilder()
    .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
    .callTimeout(3, TimeUnit.SECONDS).build()) : MediaDataSource() {
    @Volatile private var closed = false
    @Volatile private var call: Call? = null
    private var source: PlaySource? = null
    private var length = -1L
    private var remaining = 4 * 1024 * 1024
    private var requests = 32
    private var deadline = 0L
    private var start = 0L
    private var block = byteArrayOf()

    fun open(source: PlaySource?) {
        this.source = source
        deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        when (source) {
            is PlaySource.Bytes -> length = source.bytes.size.toLong()
            is PlaySource.Gateway -> readAt(0, ByteArray(1), 0, 1)
            else -> throw IOException("No preview source")
        }
    }

    override fun getSize(): Long = length

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (closed || System.nanoTime() > deadline) throw IOException("Preview stopped")
        if (position < 0 || offset < 0 || size < 0 || offset > buffer.size - size) throw IOException("Invalid read")
        if (size == 0) return 0
        if (length >= 0 && position >= length) return -1
        (source as? PlaySource.Bytes)?.let {
            val count = minOf(size.toLong(), length - position).toInt()
            it.bytes.copyInto(buffer, offset, position.toInt(), position.toInt() + count)
            return count
        }
        if (position < start || position >= start + block.size) {
            val gateway = source as? PlaySource.Gateway ?: throw IOException("No stream")
            val count = minOf(256 * 1024L, if (length < 0) 256 * 1024L else length - position).toInt()
            if (remaining < count || requests-- <= 0) throw IOException("Preview budget exhausted")
            remaining -= count
            val request = Request.Builder().url(gateway.url).apply {
                gateway.headers.forEach { (key, value) -> header(key, value) }
                header("Range", "bytes=$position-${position + count - 1}")
                header("Accept-Encoding", "identity")
            }.build()
            val pending = client.newCall(request)
            call = pending
            if (closed) pending.cancel()
            try {
                pending.execute().use { response ->
                    if (response.code != 206) throw IOException("Range required")
                    val range = Regex("bytes (\\d+)-(\\d+)/(\\d+)").matchEntire(response.header("Content-Range").orEmpty())
                        ?: throw IOException("Invalid range")
                    val (from, to, total) = range.destructured.toList().map { it.toLong() }
                    if (from != position || to < from || to - from >= count || total <= to || length >= 0 && total != length) throw IOException("Invalid range")
                    length = total
                    val body = response.body ?: throw IOException("No body")
                    val wanted = (to - from + 1).toInt()
                    val bytes = ByteArray(wanted)
                    body.byteStream().use { stream ->
                        var read = 0
                        while (read < wanted) {
                            if (closed || System.nanoTime() > deadline) throw IOException("Preview stopped")
                            val n = stream.read(bytes, read, wanted - read)
                            if (n <= 0) throw IOException("Short range")
                            read += n
                        }
                    }
                    start = position
                    block = bytes
                }
            } finally {
                call = null
            }
        }
        val from = (position - start).toInt()
        val count = minOf(size, block.size - from)
        block.copyInto(buffer, offset, from, from + count)
        return count
    }

    override fun close() {
        closed = true
        call?.cancel()
    }
}
