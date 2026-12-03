package dev.hermeskotlin.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import com.composeunstyled.Text
import com.composeunstyled.UnstyledSlider
import com.composeunstyled.theme.Theme
import dev.hermeskotlin.designsystem.AccentPalette
import dev.hermeskotlin.designsystem.accent
import dev.hermeskotlin.designsystem.background
import dev.hermeskotlin.designsystem.bodySmall
import dev.hermeskotlin.designsystem.colors
import dev.hermeskotlin.designsystem.components.Button
import dev.hermeskotlin.designsystem.components.ButtonSize
import dev.hermeskotlin.designsystem.components.ButtonVariant
import dev.hermeskotlin.designsystem.components.Dialog
import dev.hermeskotlin.designsystem.components.MinTouchTarget
import dev.hermeskotlin.designsystem.label
import dev.hermeskotlin.designsystem.radii
import dev.hermeskotlin.designsystem.radiusMedium
import dev.hermeskotlin.designsystem.surface3
import dev.hermeskotlin.designsystem.textSecondary
import dev.hermeskotlin.designsystem.textTertiary
import dev.hermeskotlin.designsystem.typography
import dev.hermeskotlin.ui.resources.*
import kotlin.math.roundToInt
import org.jetbrains.compose.resources.stringResource

/**
 * Picks a custom accent with a red, green and blue slider, previewed as the current scheme would draw it. Nothing
 * is stored until Save hands [onSave] the palette; Cancel and the scrim leave the accent as it was. Each open starts
 * from [initial], the colour in use.
 */
@Composable
internal fun CustomAccentDialog(visible: Boolean, initial: Color, onDismiss: () -> Unit, onSave: (AccentPalette) -> Unit) {
    var draft by remember { mutableStateOf(initial) }
    // On every open, so a cancelled edit doesn't come back.
    LaunchedEffect(visible, initial) { if (visible) draft = initial }
    // Adapting walks the contrast steps, so only when the colour changes, not on every frame of a drag.
    val palette = remember(draft) { AccentPalette.custom(draft) }
    val dark = Theme[colors][background].luminance() < 0.5f
    val shown = if (dark) palette.dark else palette.light
    val adapted = palette.light.accent != palette.seed || palette.dark.accent != palette.seed
    Dialog(
        visible = visible,
        onDismissRequest = onDismiss,
        title = stringResource(Res.string.accent_custom_title),
        actions = {
            Button(stringResource(Res.string.common_cancel), onClick = onDismiss, variant = ButtonVariant.Ghost, size = ButtonSize.Small)
            Button(stringResource(Res.string.app_save), onClick = { onSave(palette) }, size = ButtonSize.Small)
        },
    ) {
        // The preview: the accent as a fill with its own text, then as text on the dialog's ground.
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.background(shown.accent, RoundedCornerShape(Theme[radii][radiusMedium])).padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Text(palette.name, style = Theme[typography][label], color = shown.onAccent)
            }
            Text(stringResource(Res.string.settings_accent_detail), style = Theme[typography][bodySmall], color = shown.text, modifier = Modifier.weight(1f))
        }
        if (adapted) {
            Text(stringResource(Res.string.accent_custom_adjusted), style = Theme[typography][bodySmall], color = Theme[colors][textTertiary])
        }
        val channels = channelsOf(draft)
        ChannelSlider(stringResource(Res.string.accent_channel_red), channels[0]) { draft = Color(it, channels[1], channels[2]) }
        ChannelSlider(stringResource(Res.string.accent_channel_green), channels[1]) { draft = Color(channels[0], it, channels[2]) }
        ChannelSlider(stringResource(Res.string.accent_channel_blue), channels[2]) { draft = Color(channels[0], channels[1], it) }
    }
}

private fun channelsOf(color: Color) = listOf(color.red, color.green, color.blue).map { (it * 255).roundToInt() }

/**
 * One colour channel, 0 to 255, with its name before the track and its number after. Screen readers hear the
 * number itself rather than a percentage, and a keyboard steps it one at a time with the arrows.
 */
@Composable
private fun ChannelSlider(name: String, value: Int, onChange: (Int) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(name, style = Theme[typography][label], color = Theme[colors][textSecondary], modifier = Modifier.width(56.dp).clearAndSetSemantics { })
        UnstyledSlider(
            value = value.toFloat(),
            onValueChange = { onChange(it.roundToInt()) },
            valueRange = 0f..255f,
            steps = 254,
            modifier = Modifier
                .weight(1f)
                .height(MinTouchTarget)
                .semantics {
                    contentDescription = name
                    stateDescription = value.toString()
                },
            track = { state ->
                Box(Modifier.fillMaxWidth().height(4.dp).background(Theme[colors][surface3], CircleShape)) {
                    Box(Modifier.fillMaxWidth(state.fraction).height(4.dp).background(Theme[colors][accent], CircleShape))
                }
            },
            thumb = { state ->
                Box(
                    Modifier
                        .size(SLIDER_THUMB)
                        .dropShadow(CircleShape, Shadow(radius = 8.dp, color = Color.Black.copy(alpha = 0.35f), offset = DpOffset(0.dp, 2.dp)))
                        .background(Color.White, CircleShape)
                        // The keyboard's focus shows as a ring in the accent, as the text size slider's does.
                        .then(if (state.isFocused) Modifier.border(2.dp, Theme[colors][accent], CircleShape) else Modifier),
                )
            },
        )
        Text(value.toString(), style = Theme[typography][label], color = Theme[colors][textSecondary], modifier = Modifier.width(32.dp).clearAndSetSemantics { })
    }
}
