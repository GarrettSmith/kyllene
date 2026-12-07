package dev.hermeskotlin.android

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import android.content.ClipboardManager
import android.net.Uri
import android.os.Looper
import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import dev.hermeskotlin.ui.chat.MediaActions
import dev.hermeskotlin.ui.chat.rememberMediaActions
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Copying a chat picture puts the file itself on the clipboard, through the app's attachments provider. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImageClipboardTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val clipboard get() = app.getSystemService(ClipboardManager::class.java)
    private val picture = bitmapBytes(Bitmap.CompressFormat.PNG)

    private fun bitmapBytes(format: Bitmap.CompressFormat) = ByteArrayOutputStream().also { output ->
        Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.RED)
            compress(format, 100, output)
            recycle()
        }
    }.toByteArray()

    private fun mediaActions(context: Context? = null): MediaActions {
        lateinit var actions: MediaActions
        Robolectric.buildActivity(ComponentActivity::class.java).setup().get().setContent {
            CompositionLocalProvider(LocalContext provides (context ?: LocalContext.current)) {
                actions = rememberMediaActions()
            }
        }
        shadowOf(Looper.getMainLooper()).idle()
        return actions
    }

    private val clipUri get() = clipboard.primaryClip!!.getItemAt(0).uri

    private fun assertClip(type: String, bytes: ByteArray): Uri = clipUri.also { uri ->
        assertEquals("content", uri.scheme)
        assertEquals("${app.packageName}.attachments", uri.authority)
        assertEquals(type, clipboard.primaryClip!!.description.getMimeType(0))
        assertContentEquals(bytes, app.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
    }

    // One test per Android version: FileProvider keeps the folders it found per process, and Robolectric gives each
    // test a new cache folder in the same process, so a second test on the same version would see the first one's.
    @Test
    @Config(sdk = [35])
    fun theClipIsTheFilesOwnBytesAtTheAttachmentsProvidersAddressAndOnlyTheLatestIsKept() {
        val actions = mediaActions()
        // Android 13 and later show their own confirmation.
        assertNull(runBlocking { actions.copyImage(picture, "chart.png") })
        val uri = assertClip("image/png", picture)
        val folder = File(app.cacheDir, "shared/clipboard")
        val original = folder.listFiles()!!.single()
        val shared = File(folder.parentFile, "share-sentinel").apply { writeText("keep") }
        fun assertRejected(payload: ByteArray, name: String, copier: MediaActions = actions) {
            val failure = runBlocking { copier.copyImage(payload, name) }
            assertEquals(uri, clipUri)
            assertClip("image/png", picture)
            assertEquals("Couldn’t copy the image to the clipboard.", failure)
            assertEquals(listOf(original), folder.listFiles()!!.toList())
        }
        assertRejected("not an image".encodeToByteArray(), "broken.png")
        assertRejected(picture.copyOf(24), "truncated.png")
        assertRejected(byteArrayOf(0x49, 0x49, 0x2a, 0), "broken.tif")

        val unavailableProvider = object : ContextWrapper(app) {
            override fun getPackageName() = "dev.hermeskotlin.missingprovider"
        }
        assertRejected(picture, "failed.png", mediaActions(unavailableProvider))

        // Markdown alt text can contain dots, path separators or exceed a filesystem's name limit.
        assertNull(runBlocking { actions.copyImage(picture, "Q3. " + "revenue/".repeat(60)) })
        assertClip("image/png", picture)
        assertEquals(false, original.exists())
        assertEquals(listOf("image.png"), folder.listFiles()!!.single().list()!!.toList())
        assertEquals("keep", shared.readText())

        // A 5x4 uncompressed RGB TIFF, the same synthetic fixture used by TiffTest (rgb-none.tif).
        val tiff = Base64.decode(
            "SUkqAAgAAAAKAAABBAABAAAABQAAAAEBBAABAAAABAAAAAIBAwADAAAAhgAAAAMBAwABAAAAAQAAAAYBAwABAAAAAgAAABEBBAAB" +
                "AAAAjAAAABUBAwABAAAAAwAAABYBBAABAAAABAAAABcBBAABAAAAPAAAABwBAwABAAAAAQAAAAAAAAAIAAgACAAAAP88ANd4AK+0" +
                "AIfwAF8AUP88UNd4UK+0UIfwUF8AoP88oNd4oK+0oIfwoF8A8P888Nd48K+08Ifw8F8=", Base64.DEFAULT,
        )
        val gif = Base64.decode("R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7", Base64.DEFAULT)
        for ((type, bytes) in listOf(
            "image/jpeg" to bitmapBytes(Bitmap.CompressFormat.JPEG),
            "image/webp" to bitmapBytes(Bitmap.CompressFormat.WEBP_LOSSLESS),
            "image/gif" to gif,
            "image/tiff" to tiff,
        )) {
            assertNull(runBlocking { actions.copyImage(bytes, "misleading.png") }, type)
            assertClip(type, bytes)
        }
    }

    @Test
    @Config(sdk = [30])
    fun beforeAndroid13TheAppSaysItCopied() {
        val said = runBlocking { mediaActions().copyImage(picture, "chart.png") }

        assertClip("image/png", picture)
        assertEquals("Copied", said)
    }
}
