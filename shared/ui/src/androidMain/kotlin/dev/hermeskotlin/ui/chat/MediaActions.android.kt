package dev.hermeskotlin.ui.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import dev.hermeskotlin.ui.resources.*
import org.jetbrains.compose.resources.getString
import java.io.File

@Composable
actual fun rememberMediaActions(): MediaActions {
    val context = LocalContext.current
    return remember(context) { AndroidMediaActions(context) }
}

private class AndroidMediaActions(private val context: Context) : MediaActions {

    override suspend fun save(bytes: ByteArray, name: String): String = withContext(Dispatchers.IO) {
        // MediaStore renames a file whose extension doesn't match its type (todo.md as text/plain became
        // todo.md.txt), so take the type from Android's own table; unknown types keep the name as is.
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
            ?: "application/octet-stream"
        val image = mime.startsWith("image/")
        // Before Android 10 this needs a storage permission; sharing to Files covers those phones.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return@withContext getString(Res.string.android_save_needs_android_10)
        val collection = if (image) {
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }
        val folder = (if (image) Environment.DIRECTORY_PICTURES else Environment.DIRECTORY_DOWNLOADS) + "/Kyllene"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(collection, values) ?: return@withContext getString(Res.string.android_save_failed, name)
        val saved = try {
            resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error("no stream")
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            true
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            false
        }
        if (saved) getString(Res.string.android_saved_to, folder) else getString(Res.string.android_save_failed, name)
    }

    override fun share(bytes: ByteArray, name: String) {
        // A fresh folder per share keeps the original file name, which the receiving app shows.
        val dir = File(context.cacheDir, "$SHARE_DIR/${System.currentTimeMillis()}").apply { mkdirs() }
        val file = File(dir, name.replace('/', '_')).apply { writeBytes(bytes) }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.attachments", file)
        val send = Intent(Intent.ACTION_SEND)
            .setType(mimeTypeOf(name))
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    override suspend fun copyImage(bytes: ByteArray, name: String): String? = clipboardLock.withLock {
        val root = File(context.cacheDir, "$SHARE_DIR/$CLIPBOARD_DIR")
        val dir = File(root, java.util.UUID.randomUUID().toString())
        val copied = withContext(Dispatchers.IO) {
            try {
                // The display name may be Markdown alt text; the provider needs a short image extension.
                val mime = clipboardImageMime(bytes) ?: return@withContext false
                val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: error("unknown image type")
                dir.mkdirs()
                val file = File(dir, "image.$extension").apply { writeBytes(bytes) }
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.attachments", file)
                // The clipboard grants the app that pastes read access to the address (the provider allows grants).
                val clip = ClipData.newUri(context.contentResolver, name, uri)
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
                // Keep the previous clip readable until its replacement has succeeded.
                runCatching { root.listFiles()?.filter { it != dir }?.forEach { it.deleteRecursively() } }
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                dir.deleteRecursively()
                false
            }
        }
        when {
            !copied -> getString(Res.string.chat_copy_image_failed)
            // Android 13 shows its own confirmation of anything put on the clipboard.
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> null
            else -> getString(Res.string.app_copied)
        }
    }

    override fun announceImageCopy(text: String): Boolean {
        Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
        return true
    }

    private companion object {
        const val SHARE_DIR = "shared"
        const val CLIPBOARD_DIR = "clipboard"

        /** Copies from any picture share the folder, so one doesn't empty it while another writes. */
        val clipboardLock = Mutex()
    }
}

/** Check decodability before staging anything. The decoded pixels are never put on the clipboard. */
private fun clipboardImageMime(bytes: ByteArray): String? {
    if (isTiff(bytes)) return decodeTiff(bytes, maxEdge = 64)?.let { "image/tiff" }
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    val mime = options.outMimeType?.takeIf { it.startsWith("image/") } ?: return null
    if (options.outWidth <= 0 || options.outHeight <= 0) return null
    options.inSampleSize = Integer.highestOneBit((maxOf(options.outWidth, options.outHeight) / 64).coerceAtLeast(1))
    options.inJustDecodeBounds = false
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.recycle() ?: return null
    return mime
}
