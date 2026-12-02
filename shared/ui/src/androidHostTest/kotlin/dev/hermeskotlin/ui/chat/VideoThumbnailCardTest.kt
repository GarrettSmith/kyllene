package dev.hermeskotlin.ui.chat

import android.content.ComponentName
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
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
