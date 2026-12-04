package dev.hermeskotlin.ui.chat

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.os.ParcelFileDescriptor
import org.robolectric.shadows.ShadowContentResolver
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import android.graphics.Canvas
import android.view.inspector.WindowInspector
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.core.content.FileProvider
import com.composeunstyled.theme.ColorScheme
import dev.hermeskotlin.core.chat.ReplyMedia
import dev.hermeskotlin.designsystem.AccentPalette
import dev.hermeskotlin.designsystem.hermesTheme
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowToast
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertContentEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/**
 * A long press on a picture opens its menu and leaves the clipboard alone; only Copy puts the picture's own file
 * (not the address, not the downscaled preview) on the clipboard.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    qualifiers = "w360dp-h720dp-mdpi",
    shadows = [ShadowAttachmentsProvider::class],
    instrumentedPackages = ["androidx.core.content"],
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImageCopyTest {
    private val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val rules: TestRule = RuleChain.outerRule(TestRule { base, _ ->
        object : Statement() {
            override fun evaluate() {
                val app = RuntimeEnvironment.getApplication()
                Shadows.shadowOf(app.packageManager)
                    .addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
                base.evaluate()
            }
        }
    }).around(compose)

    private val app get() = RuntimeEnvironment.getApplication()
    private val clipboard get() = app.getSystemService(ClipboardManager::class.java)

    /** Wider than the inline preview's 1280 px edge, so a copy of the preview wouldn't match. */
    private val png: ByteArray = Bitmap.createBitmap(2000, 1200, Bitmap.Config.ARGB_8888)
        .apply { eraseColor(android.graphics.Color.RED) }
        .let { bitmap -> ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray() }

    @Test
    fun aLongPressOnAReplyPictureOpensItsMenuAndOnlyCopyFillsTheClipboard() {
        showReply()
        compose.waitUntilExactlyOneExists(hasContentDescription(PREVIEW), 5_000)

        compose.onNodeWithContentDescription(PREVIEW).performTouchInput { longClick() }
        compose.onNodeWithText("Copy image").assertExists()
        assertFalse(clipboard.hasPrimaryClip(), "a long press alone copied")
        captureMenu("inline-copy-image-menu.png")
        // The long press didn't also open the viewer.
        compose.onNodeWithContentDescription(VIEWER).assertDoesNotExist()

        compose.onNodeWithText("Copy image").performClick()
        compose.waitUntil(5_000) { clipboard.hasPrimaryClip() }
        assertContentEquals(png, clippedBytes())
        // Android 13 and later confirm a copy themselves.
        assertNull(ShadowToast.getLatestToast())
    }

    @Test
    fun aLongPressInTheViewerOpensItsMenuAndOnlyCopyFillsTheClipboard() {
        showReply()
        compose.waitUntilExactlyOneExists(hasContentDescription(PREVIEW), 5_000)
        compose.onNodeWithContentDescription(PREVIEW).performClick()
        compose.waitUntilExactlyOneExists(hasContentDescription(VIEWER), 5_000)

        compose.onNodeWithContentDescription(VIEWER).performTouchInput { longClick() }
        compose.onNodeWithText("Copy image").assertExists()
        assertFalse(clipboard.hasPrimaryClip(), "a long press alone copied")
        captureMenu("viewer-copy-image-menu.png")

        compose.onNodeWithText("Copy image").performClick()
        compose.waitUntil(5_000) { clipboard.hasPrimaryClip() }
        assertContentEquals(png, clippedBytes())
        // The viewer stays open on its picture, and assistive input can open the same menu.
        compose.onNodeWithContentDescription(VIEWER).assertExists()
        val copiedUri = clipboard.primaryClip!!.getItemAt(0).uri
        compose.onNodeWithContentDescription(VIEWER).performSemanticsAction(SemanticsActions.OnLongClick) { it() }
        compose.onNodeWithText("Copy image").assertExists()
        assertEquals(copiedUri, clipboard.primaryClip!!.getItemAt(0).uri)
    }

    @Test
    fun theViewersSaveTellsItsResultInANativeToast() {
        showReply()
        compose.waitUntilExactlyOneExists(hasContentDescription(PREVIEW), 5_000)
        compose.onNodeWithContentDescription(PREVIEW).performClick()
        compose.waitUntilExactlyOneExists(hasContentDescription(VIEWER), 5_000)

        var publish = true
        var refuse = false
        val savedFile = File(app.cacheDir, "explicit-image-save.png")
        val savedUri = Uri.parse("content://media/external_primary/images/media/1")
        val provider = object : ContentProvider() {
            override fun onCreate() = true
            override fun getType(uri: Uri) = "image/png"
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
            override fun insert(uri: Uri, values: ContentValues?): Uri {
                check(!refuse) { "storage refused" }
                return savedUri
            }
            override fun openFile(uri: Uri, mode: String) = ParcelFileDescriptor.open(
                savedFile, ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE or ParcelFileDescriptor.MODE_WRITE_ONLY,
            )
            override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = if (publish) 1 else 0
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
                savedFile.delete()
                return 1
            }
        }
        provider.attachInfo(app, android.content.pm.ProviderInfo().apply { authority = "media" })
        ShadowContentResolver.registerProviderInternal("media", provider)
        assertNull(ShadowToast.getLatestToast(), "background preview loading must not toast")
        compose.onNodeWithContentDescription("Save").performClick()
        compose.waitUntil(5_000) { ShadowToast.getTextOfLatestToast() != null }
        assertEquals("Saved to Pictures/Kyllene", ShadowToast.getTextOfLatestToast())
        assertContentEquals(png, savedFile.readBytes())
        compose.onNodeWithText("Saved to Pictures/Kyllene").assertDoesNotExist()

        // Writing bytes without publishing the pending row is a failure, not a successful download.
        publish = false
        compose.onNodeWithContentDescription("Save").performClick()
        compose.waitUntil(5_000) { ShadowToast.getTextOfLatestToast() == "Couldn’t save Chart viewer.png." }
        assertFalse(savedFile.exists())
        compose.onNodeWithText("Couldn’t save Chart viewer.png.").assertDoesNotExist()

        refuse = true
        ShadowToast.reset()
        compose.onNodeWithContentDescription("Save").performClick()
        compose.waitUntil(5_000) { ShadowToast.getTextOfLatestToast() == "Couldn’t save Chart viewer.png." }
    }

    private fun captureMenu(name: String) {
        System.getProperty("rtl.geometry")?.let { directory ->
            val file = File(directory, name).apply { parentFile!!.mkdirs() }
            compose.waitForIdle()
            compose.runOnIdle {
                val views = WindowInspector.getGlobalWindowViews()
                val bitmap = Bitmap.createBitmap(360, 720, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                views.forEach { view ->
                    val location = IntArray(2).also(view::getLocationOnScreen)
                    canvas.save()
                    canvas.translate(location[0].toFloat(), location[1].toFloat())
                    view.draw(canvas)
                    canvas.restore()
                }
                file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bitmap.recycle()
            }
        }
    }

    private fun clippedBytes(): ByteArray {
        val uri = clipboard.primaryClip!!.getItemAt(0).uri
        return app.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
    }

    private fun showReply() {
        compose.setContent {
            hermesTheme(AccentPalette.Blue)(ColorScheme.Dark) {
                var viewer by remember { mutableStateOf<ViewerImage?>(null) }
                CompositionLocalProvider(
                    LocalMediaLoader provides { png },
                    LocalOpenImage provides { viewer = ViewerImage(VIEWER, source = it.source) },
                ) {
                    ReplyMediaList(listOf(ReplyMedia("/fixture/chart.png", PREVIEW, isImage = true)))
                    viewer?.let { ImageViewer(it) { viewer = null } }
                }
            }
        }
    }

    private companion object {
        const val PREVIEW = "Chart preview"
        const val VIEWER = "Chart viewer"
    }
}

/**
 * The app's manifest declares the attachments provider and its folders, which this library's tests don't have; a
 * plain file address stands in for its content address (androidApp's ImageClipboardTest covers the real one).
 */
@Implements(FileProvider::class)
class ShadowAttachmentsProvider {
    companion object {
        @JvmStatic
        @Implementation
        fun getUriForFile(@Suppress("UNUSED_PARAMETER") context: Context, @Suppress("UNUSED_PARAMETER") authority: String, file: File): Uri =
            Uri.fromFile(file)
    }
}
