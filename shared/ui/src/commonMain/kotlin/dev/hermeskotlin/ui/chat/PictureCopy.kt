package dev.hermeskotlin.ui.chat

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import dev.hermeskotlin.ui.resources.*
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

/** The anchor is in window pixels. Android shows a floating toolbar; desktop uses the app menu. */
@Composable
internal expect fun PictureCopyMenu(anchor: Rect?, label: String, onDismiss: () -> Unit, onCopy: () -> Unit)

internal class PictureCopy(val label: String, private val haptics: HapticFeedback, private val onCopy: () -> Unit) {
    var anchor by mutableStateOf<Rect?>(null)
        private set
    private var localPress: Rect? = null

    fun open(at: Rect, origin: Offset? = null) {
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        localPress = origin?.let { at.translate(-it) }
        anchor = at
    }

    /** Keeps the offer beside its picture as it scrolls, without following it over other UI. */
    fun follow(frame: Rect, origin: Offset) {
        if (anchor == null) return
        val visible = localPress?.translate(origin)?.intersect(frame) ?: frame
        if (visible.isEmpty) dismiss() else anchor = visible
    }

    fun dismiss() { anchor = null }

    @Composable
    fun Menu() = PictureCopyMenu(anchor, stringResource(Res.string.chat_copy), ::dismiss, onCopy)
}

@Composable
internal fun rememberPictureCopy(image: ViewerImage, bytes: ByteArray?, notify: (String) -> Unit): PictureCopy? {
    if (bytes == null) return null
    val label = stringResource(Res.string.chat_copy_image)
    val haptics = LocalHapticFeedback.current
    val actions = rememberMediaActions()
    val scope = rememberCoroutineScope()
    val copy by rememberUpdatedState<() -> Unit>({ scope.launch { actions.copyImageWithFeedback(bytes, image.name, notify) } })
    return remember(image, label, haptics) { PictureCopy(label, haptics) { copy() } }
}

internal suspend fun MediaActions.copyImageWithFeedback(bytes: ByteArray?, name: String, notify: (String) -> Unit) {
    val message = if (bytes == null) getString(Res.string.chat_copy_image_failed) else copyImage(bytes, name.withImageExtension(bytes))
    if (message != null && !announceImageCopy(message)) notify(message)
}

/** Listens to the existing click detector's press, so tap, long-press and scroll arbitrate together. */
@Composable
internal fun Modifier.pictureClick(copy: PictureCopy?, enabled: Boolean, onClick: () -> Unit): Modifier {
    if (copy == null) return clickable(enabled = enabled, onClick = onClick)
    var frame by remember { mutableStateOf(Rect.Zero) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    var press by remember { mutableStateOf<Offset?>(null) }
    val presses = remember { MutableInteractionSource() }
    val reach = with(LocalDensity.current) { 24.dp.toPx() }
    LaunchedEffect(presses) {
        presses.interactions.collect {
            when (it) {
                is PressInteraction.Press -> press = it.pressPosition.takeIf { at -> at.isSpecified }
                is PressInteraction.Release, is PressInteraction.Cancel -> press = null
            }
        }
    }
    return onGloballyPositioned {
        frame = it.boundsInWindow()
        origin = it.localToWindow(Offset.Zero)
        copy.follow(frame, origin)
    }.combinedClickable(
        interactionSource = presses, indication = LocalIndication.current, enabled = enabled,
        hapticFeedbackEnabled = false, // PictureCopy also handles viewer and accessibility feedback.
        onLongClickLabel = copy.label,
        onLongClick = {
            val at = press
            if (at == null) copy.open(frame) else copy.open(Rect(origin + at, reach), origin)
        },
        onClick = { copy.dismiss(); onClick() },
    )
}

/** The fitted image after zoom and pan, excluding the viewer's black bars. */
internal fun fittedPictureBounds(area: Rect, picture: Size, scale: Float, offset: Offset): Rect {
    if (!picture.isSpecified || picture.width <= 0f || picture.height <= 0f) return area
    val fit = minOf(area.width / picture.width, area.height / picture.height) * scale
    val shown = Size(picture.width * fit, picture.height * fit)
    val bounds = Rect(area.center + offset - Offset(shown.width / 2, shown.height / 2), shown).intersect(area)
    return if (bounds.isEmpty) area else bounds
}
