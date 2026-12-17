package dev.hermeskotlin.ui.chat

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import dev.hermeskotlin.core.chat.ReplyMedia
import dev.hermeskotlin.core.gateway.GatewayUrl
import dev.hermeskotlin.core.gateway.appGatewayOkHttp
import dev.hermeskotlin.core.media.MediaSources
import dev.hermeskotlin.core.media.PlaySource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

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
                    withContext(Dispatchers.IO) { value = input.firstFrame(source, 1280)?.asImageBitmap() }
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

/** [source]'s first frame, at most [maxSize] px a side; blocking. */
@RequiresApi(27)
private fun ThumbnailDataSource.firstFrame(source: PlaySource?, maxSize: Int): Bitmap? {
    open(source)
    val retriever = MediaMetadataRetriever()
    try {
        retriever.setDataSource(this)
        return retriever.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, maxSize, maxSize)
    } finally {
        retriever.release()
    }
}

/**
 * A reply attachment's still for its notification, from [gateway] through [profile] only (see [gatewayStill]). The
 * stream route refuses pictures, so a picture comes from the profile's download route and a clip from the stream.
 */
suspend fun replyStill(sources: MediaSources, media: ReplyMedia, gateway: GatewayUrl, profile: String?, maxSize: Int, maxPixels: Int): Bitmap? {
    val source = if (media.isImage) sources.pictureThumbnail(media.source, gateway, profile) else sources.thumbnail(media.source, gateway, profile)
    return (source as? PlaySource.Gateway)?.let { gatewayStill(it, video = !media.isImage, maxSize = maxSize, maxPixels = maxPixels) }
}

/**
 * A still for a notification, at most [maxSize] px a side and [maxPixels] in all, so it stays small enough to hand to
 * the system: a clip's first frame read in ranges from the stream route, or a picture read whole (up to 3 MiB) from
 * the download route. Sharing the chat's two extraction slots; null when it can't be had.
 */
internal suspend fun gatewayStill(source: PlaySource.Gateway, video: Boolean, maxSize: Int, maxPixels: Int): Bitmap? {
    val input = ThumbnailDataSource()
    return try {
        thumbnailSlots.withPermit {
            coroutineScope {
                // The blocking read below doesn't see cancellation, so closing the source is what stops it mid-body.
                // withContext still waits for that read to give up, so the slot is held until the native work drains.
                val closer = launch(start = CoroutineStart.UNDISPATCHED) {
                    try { awaitCancellation() } finally { input.close() }
                }
                try {
                    withContext(Dispatchers.IO) {
                        val still = when {
                            !video -> input.picture(source, maxSize)
                            Build.VERSION.SDK_INT >= 27 -> input.firstFrame(source, maxSize)
                            else -> null
                        }
                        still?.fitWithin(maxSize, maxPixels)
                    }
                } finally {
                    closer.cancel()
                }
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    } finally {
        input.close()
    }
}

/**
 * A picture read whole, decoded at the smallest power-of-two sample that still covers [maxSize], so even a small file
 * of huge dimensions decodes small. Null for a format this Android can't decode.
 */
internal fun ThumbnailDataSource.picture(source: PlaySource.Gateway, maxSize: Int): Bitmap? {
    val bytes = fetch(source, MAX_PICTURE_BYTES)
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSize) sample *= 2
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
}

/** Scaled down, never up, to [maxSize] a side and [maxPixels] in all. */
internal fun Bitmap.fitWithin(maxSize: Int, maxPixels: Int): Bitmap {
    val scale = minOf(1.0, maxSize.toDouble() / maxOf(width, height), sqrt(maxPixels.toDouble() / (width.toLong() * height)))
    if (scale >= 1.0) return this
    return Bitmap.createScaledBitmap(this, maxOf(1, (width * scale).toInt()), maxOf(1, (height * scale).toInt()), true)
        .also { if (it !== this) recycle() }
}

/** The download route has no cap of its own; a notification's picture needs no more than this. */
private const val MAX_PICTURE_BYTES = 3 * 1024 * 1024

/**
 * Random-access reads, or one capped whole read for a picture ([fetch]): no redirect, download fallback or unbounded
 * native network access.
 */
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

    /**
     * [source]'s whole body in one GET, refused past [maxBytes] whether or not the gateway says its length up front:
     * a download has no size cap of its own. Blocking; [close] cancels it.
     */
    fun fetch(source: PlaySource.Gateway, maxBytes: Int): ByteArray {
        deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        val request = Request.Builder().url(source.url).apply {
            source.headers.forEach { (key, value) -> header(key, value) }
            // Counted as sent: a compressed body could inflate past the cap before it's checked.
            header("Accept-Encoding", "identity")
        }.build()
        val pending = client.newCall(request)
        call = pending
        // Installed before checking: a close() that ran first is seen here, one after finds the call and cancels it.
        if (closed) {
            call = null
            throw IOException("Preview stopped")
        }
        try {
            pending.execute().use { response ->
                if (response.code != 200) throw IOException("Not served")
                val body = response.body ?: throw IOException("No body")
                if (body.contentLength() > maxBytes) throw IOException("Too large")
                val out = ByteArrayOutputStream()
                val chunk = ByteArray(64 * 1024)
                body.byteStream().use { stream ->
                    while (true) {
                        if (closed || System.nanoTime() > deadline) throw IOException("Preview stopped")
                        val n = stream.read(chunk, 0, minOf(chunk.size, maxBytes + 1 - out.size()))
                        if (n < 0) break
                        out.write(chunk, 0, n)
                        if (out.size() > maxBytes) throw IOException("Too large")
                    }
                }
                return out.toByteArray()
            }
        } finally {
            call = null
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
            if (closed) {
                call = null
                throw IOException("Preview stopped")
            }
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
