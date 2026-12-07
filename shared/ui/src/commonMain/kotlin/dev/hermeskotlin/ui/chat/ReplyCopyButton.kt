package dev.hermeskotlin.ui.chat

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.composables.icons.lucide.Check
import com.composables.icons.lucide.Copy
import com.composables.icons.lucide.FileText
import com.composables.icons.lucide.Image
import com.composables.icons.lucide.Lucide
import com.composeunstyled.UnstyledIcon
import com.composeunstyled.theme.Theme
import dev.hermeskotlin.core.chat.ReplyMedia
import dev.hermeskotlin.designsystem.LocalDesignWords
import dev.hermeskotlin.designsystem.LocalDesktopLayout
import dev.hermeskotlin.designsystem.colors
import dev.hermeskotlin.designsystem.components.Button
import dev.hermeskotlin.designsystem.components.ButtonSize
import dev.hermeskotlin.designsystem.components.ButtonVariant
import dev.hermeskotlin.designsystem.components.ContextMenu
import dev.hermeskotlin.designsystem.components.CopyButton
import dev.hermeskotlin.designsystem.components.IconButton
import dev.hermeskotlin.designsystem.components.MenuRow
import dev.hermeskotlin.designsystem.components.MinTouchTarget
import dev.hermeskotlin.designsystem.components.labelledIconWidth
import dev.hermeskotlin.designsystem.components.plainTextClipEntry
import dev.hermeskotlin.designsystem.surface3
import dev.hermeskotlin.designsystem.textSecondary
import dev.hermeskotlin.designsystem.textTertiary
import dev.hermeskotlin.ui.resources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.stringResource

internal const val REPLY_COPY_THUMBNAIL_TAG = "ReplyCopyThumbnail"
internal const val REPLY_COPY_LOADED_THUMBNAIL_TAG = "ReplyCopyLoadedThumbnail"

/**
 * Copy under a reply, for what the reply holds: its text alone is copied at once, as is a lone picture; text and
 * pictures together, or several pictures, ask which first. [images] are the reply's gallery, so a picture is the
 * same source, and the same consent, as the one shown above.
 */
@Composable
internal fun ReplyCopyButton(
    text: String,
    images: List<ReplyMedia>,
    imageState: ReplyImageGalleryState,
    label: String,
    labelled: Boolean,
    modifier: Modifier = Modifier,
) {
    if (images.isEmpty()) {
        if (labelled) CopyButton(text, visibleLabel = label) else CopyButton(text, modifier = modifier, label = label)
        return
    }
    val clipboard = LocalClipboard.current
    val load = LocalMediaLoader.current
    val openImage = LocalOpenImage.current
    val notify = LocalNotice.current
    val actions = rememberMediaActions()
    val scope = rememberCoroutineScope()
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1_500)
            copied = false
        }
    }
    var menuAnchor by remember { mutableStateOf<Rect?>(null) }
    var pendingCopy by remember { mutableStateOf<Job?>(null) }
    // A platform write already in progress must finish before a later choice writes.
    val clipboardWrite = remember { Mutex() }
    val button = remember { arrayOfNulls<LayoutCoordinates>(1) }

    fun canLoad(item: ReplyMedia) = replyImageWebHost(item) == null || imageState.isAllowed(item.source)

    fun copyText() {
        pendingCopy?.cancel()
        pendingCopy = scope.launch {
            clipboardWrite.withLock { clipboard.setClipEntry(plainTextClipEntry(text)) }
            copied = true
        }
    }

    fun copyImage(item: ReplyMedia) {
        pendingCopy?.cancel()
        // A web picture the user hasn't allowed isn't fetched behind their back: it opens where they can allow it.
        if (!canLoad(item)) {
            val gallery = ViewerGallery(images, imageState).also { it.select(item) }
            openImage(ViewerImage(item.name, source = item.source, gallery = gallery))
            return
        }
        pendingCopy = scope.launch {
            val bytes = try {
                withTimeoutOrNull(INLINE_IMAGE_LOAD_TIMEOUT) { load(item.source) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            clipboardWrite.withLock { actions.copyImageWithFeedback(bytes, item.name, notify) }
        }
    }

    val onClick = {
        if (text.isBlank() && images.size == 1) copyImage(images.single())
        else menuAnchor = button[0]?.takeIf { it.isAttached }?.boundsInWindow() ?: Rect.Zero
    }
    val words = LocalDesignWords.current
    Box(Modifier.onGloballyPositioned { button[0] = it }) {
        if (labelled) {
            val size = ButtonSize.Small
            val width = maxOf(size.labelledIconWidth(label), size.labelledIconWidth(words.copied))
            Button(
                text = if (copied) words.copied else label,
                onClick = onClick,
                modifier = Modifier.widthIn(min = width).then(if (LocalDesktopLayout.current) Modifier else Modifier.heightIn(min = MinTouchTarget)),
                variant = ButtonVariant.Ghost,
                size = size,
                leadingIcon = if (copied) Lucide.Check else Lucide.Copy,
                accessibleLabel = if (copied) words.copied else label,
            )
        } else {
            IconButton(
                icon = if (copied) Lucide.Check else Lucide.Copy,
                contentDescription = if (copied) words.copied else label,
                onClick = onClick,
                modifier = modifier.size(32.dp),
                tint = Theme[colors][textTertiary],
                iconSize = 16.dp,
            )
        }
    }
    ContextMenu(menuAnchor != null, onDismiss = { menuAnchor = null }, anchor = menuAnchor) {
        val thumbnailSlot = remember { Semaphore(1) }
        if (text.isNotBlank()) {
            MenuRow(stringResource(Res.string.chat_copy_text), Lucide.FileText, leading = if (images.size > 1) ({
                Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
                    UnstyledIcon(Lucide.FileText, contentDescription = null, tint = Theme[colors][textSecondary], modifier = Modifier.size(16.dp))
                }
            }) else null, onClick = {
                menuAnchor = null
                copyText()
            })
        }
        if (images.size == 1) {
            MenuRow(stringResource(Res.string.chat_copy_image), Lucide.Image, onClick = {
                menuAnchor = null
                copyImage(images.single())
            })
        } else {
            images.forEachIndexed { index, item ->
                MenuRow(
                    stringResource(Res.string.chat_copy_image_named, item.name),
                    accessibleLabel = stringResource(Res.string.chat_copy_image_numbered, index + 1, item.name),
                    icon = null,
                    onClick = {
                        menuAnchor = null
                        copyImage(item)
                    },
                    leading = { key(item.source) { CopyThumbnail(item, canLoad(item), thumbnailSlot) } },
                )
            }
        }
    }
}

/** Tells pictures apart in the menu; a web picture not yet allowed shows only a placeholder, unfetched. */
@Composable
private fun CopyThumbnail(item: ReplyMedia, canLoad: Boolean, thumbnailSlot: Semaphore, size: Dp = 28.dp) {
    val load = LocalMediaLoader.current
    var visible by remember { mutableStateOf(false) }
    val bitmap by produceState<ImageBitmap?>(null, item.source, canLoad, visible) {
        if (!canLoad) value = null
        if (!canLoad || !visible || value != null) return@produceState
        value = try {
            // Don't read an offscreen row or keep a menu's worth of original files in memory.
            thumbnailSlot.withPermit {
                val bytes = withTimeoutOrNull(INLINE_IMAGE_LOAD_TIMEOUT) { load(item.source) }
                bytes?.let { withContext(Dispatchers.Default) { decodeImageBitmap(it, maxEdge = 96) } }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }
    val shape = RoundedCornerShape(4.dp)
    Box(
        Modifier.size(size).onGloballyPositioned { visible = !it.boundsInWindow().isEmpty }
            .clip(shape).background(Theme[colors][surface3]).testTag(REPLY_COPY_THUMBNAIL_TAG),
        contentAlignment = Alignment.Center,
    ) {
        val image = bitmap.takeIf { canLoad }
        if (image != null) Image(image, null, Modifier.fillMaxSize().testTag(REPLY_COPY_LOADED_THUMBNAIL_TAG), contentScale = ContentScale.Crop)
        else UnstyledIcon(Lucide.Image, contentDescription = null, tint = Theme[colors][textTertiary], modifier = Modifier.size(16.dp))
    }
}
