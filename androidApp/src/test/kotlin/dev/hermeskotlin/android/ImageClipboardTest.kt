package dev.hermeskotlin.android

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import android.content.ClipboardManager
import android.os.Looper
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
    private val picture = ByteArrayOutputStream().also { output ->
        Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.RED)
            compress(Bitmap.CompressFormat.PNG, 100, output)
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

    private fun clipped(): Pair<String, ByteArray> {
        val clip = clipboard.primaryClip!!
        val uri = clip.getItemAt(0).uri
        return clip.description.getMimeType(0) to app.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
    }

    // One test per Android version: FileProvider keeps the folders it found per process, and Robolectric gives each
    // test a new cache folder in the same process, so a second test on the same version would see the first one's.
    @Test
    @Config(sdk = [35])
    fun theClipIsTheFilesOwnBytesAtTheAttachmentsProvidersAddressAndOnlyTheLatestIsKept() {
        val actions = mediaActions()
        val said = runBlocking { actions.copyImage(picture, "chart.png") }

        // Android 13 and later show their own confirmation.
        assertNull(said)
        val uri = clipboard.primaryClip!!.getItemAt(0).uri
        assertEquals("content", uri.scheme)
        assertEquals("${app.packageName}.attachments", uri.authority)
        val (type, bytes) = clipped()
        assertEquals("image/png", type)
        assertContentEquals(picture, bytes)

        val unavailableProvider = object : ContextWrapper(app) {
            override fun getPackageName() = "dev.hermeskotlin.missingprovider"
        }
        val failingActions = mediaActions(unavailableProvider)
        assertEquals(true, runBlocking { failingActions.copyImage(picture, "failed.png") } != null)
        assertEquals(uri, clipboard.primaryClip!!.getItemAt(0).uri)
        assertContentEquals(picture, app.contentResolver.openInputStream(uri)!!.use { it.readBytes() })

        runBlocking { actions.copyImage(picture, "second.png") }

        val folder = File(app.cacheDir, "shared/clipboard")
        assertEquals(listOf("image.png"), folder.walkTopDown().filter { it.isFile }.map { it.name }.toList())

        // Markdown alt text can contain dots, path separators or exceed a filesystem's name limit.
        assertNull(runBlocking { actions.copyImage(picture, "Q3. " + "revenue/".repeat(60)) })
        assertEquals("image/png", clipped().first)
        assertContentEquals(picture, clipped().second)
    }

    @Test
    @Config(sdk = [30])
    fun beforeAndroid13TheAppSaysItCopied() {
        val said = runBlocking { mediaActions().copyImage(picture, "chart.png") }

        assertContentEquals(picture, clipped().second)
        assertEquals("Copied", said)
    }
}
