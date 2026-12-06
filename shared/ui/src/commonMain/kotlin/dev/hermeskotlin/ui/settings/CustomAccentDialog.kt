package dev.hermeskotlin.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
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
import dev.hermeskotlin.designsystem.components.TextField
import dev.hermeskotlin.designsystem.label
import dev.hermeskotlin.designsystem.radii
import dev.hermeskotlin.designsystem.radiusMedium
import dev.hermeskotlin.designsystem.textSecondary
import dev.hermeskotlin.designsystem.textTertiary
import dev.hermeskotlin.designsystem.typography
import dev.hermeskotlin.ui.resources.*
import kotlin.math.roundToInt
import org.jetbrains.compose.resources.stringResource

/**
 * Picks a custom accent on a saturation and brightness square and a hue strip, or as `#RRGGBB`, previewed as the
 * current scheme would draw it. The square is for touch and the mouse; the hue, saturation and brightness sliders
 * under it do the same from a keyboard or a screen reader. Nothing is stored until Save hands [onSave] the palette;
 * Cancel and the scrim leave the accent as it was. Each open starts from [initial], the colour in use.
 */
@Composable
internal fun CustomAccentDialog(visible: Boolean, initial: Color, onDismiss: () -> Unit, onSave: (AccentPalette) -> Unit) {
    var draft by remember { mutableStateOf(Hsv.of(initial)) }
    val hex = remember { TextFieldState(hexOf(initial)) }
    // On every open, so a cancelled edit doesn't come back. Not on a change of [initial] while open: a preset's
    // starting colour follows the light or dark scheme, and switching it mustn't throw away what's being picked.
    LaunchedEffect(visible) {
        if (visible) {
            draft = Hsv.of(initial)
            hex.setTextAndPlaceCursorAtEnd(hexOf(initial))
        }
    }
    val typed = parseHex(hex.text)
    // A colour typed in moves the controls, keeping the hue of a grey. Control edits write their colour to the field.
    LaunchedEffect(typed) {
        // The field as it is now: a drag handled since this composition may have written a newer colour to both.
        val now = parseHex(hex.text)
        if (now != null && now != draft.color) draft = Hsv.of(now, keep = draft)
    }
    val pick = { next: Hsv ->
        draft = next
        hex.setTextAndPlaceCursorAtEnd(hexOf(next.color))
    }
    // While the field doesn't hold a colour, the preview stays on the last one it did.
    val color = typed ?: draft.color
    // Adapting walks the contrast steps, so only when the colour changes, not on every frame of a drag.
    val palette = remember(color) { AccentPalette.custom(color) }
    val dark = Theme[colors][background].luminance() < 0.5f
    val shown = if (dark) palette.dark else palette.light
    val adapted = palette.light.accent != palette.seed || palette.dark.accent != palette.seed
    Dialog(
        visible = visible,
        onDismissRequest = onDismiss,
        title = stringResource(Res.string.accent_custom_title),
        actions = {
            Button(stringResource(Res.string.common_cancel), onClick = onDismiss, variant = ButtonVariant.Ghost, size = ButtonSize.Small)
            // The field as it is at the click, which an edit in the same frame may have changed since this composition.
            Button(
                stringResource(Res.string.app_save),
                onClick = { parseHex(hex.text)?.let { onSave(if (it == palette.seed) palette else AccentPalette.custom(it)) } },
                size = ButtonSize.Small,
                enabled = typed != null,
            )
        },
    ) {
        // Scrolls in a short landscape window, keeping Save and Cancel in sight under it.
        Column(
            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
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
            SaturationBrightnessSquare(draft, pick)
            val fullHue = Color.hsv(draft.hue, 1f, 1f)
            PickerSlider(
                stringResource(Res.string.accent_hue),
                draft.hue,
                0f..360f,
                // One degree a key press.
                steps = 359,
                reading = "${draft.hue.roundToInt()}°",
                track = Brush.horizontalGradient(Rainbow),
                thumb = fullHue,
            ) { pick(draft.copy(hue = it)) }
            PickerSlider(
                stringResource(Res.string.accent_saturation),
                draft.saturation * 100f,
                0f..100f,
                // Continuous, so a drag reaches every colour #RRGGBB can hold; a key press steps 1%.
                steps = 0,
                reading = "${(draft.saturation * 100f).roundToInt()}%",
                track = Brush.horizontalGradient(listOf(Color.hsv(draft.hue, 0f, draft.value), Color.hsv(draft.hue, 1f, draft.value))),
                thumb = draft.color,
            ) { pick(draft.copy(saturation = it / 100f)) }
            PickerSlider(
                stringResource(Res.string.accent_brightness),
                draft.value * 100f,
                0f..100f,
                steps = 0,
                reading = "${(draft.value * 100f).roundToInt()}%",
                track = Brush.horizontalGradient(listOf(Color.Black, Color.hsv(draft.hue, draft.saturation, 1f))),
                thumb = draft.color,
            ) { pick(draft.copy(value = it / 100f)) }
            TextField(
                state = hex,
                label = stringResource(Res.string.accent_hex),
                error = if (typed == null) stringResource(Res.string.accent_hex_invalid) else null,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Characters,
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Ascii,
                    imeAction = ImeAction.Done,
                ),
            )
        }
    }
}

/**
 * A colour as [hue] (0 to 360), [saturation] and [value] (0 to 1). The picker keeps this rather than the RGB it
 * makes, so a grey keeps the hue picked before it, and black the saturation too.
 */
internal data class Hsv(val hue: Float, val saturation: Float, val value: Float) {
    // Rounded to what #RRGGBB holds, so the preview is the colour Save stores.
    val color: Color get() = Color(Color.hsv(hue, saturation, value).toArgb())

    companion object {
        /** [color] as HSV; where it's grey the hue is [keep]'s, and where it's black the saturation too. */
        fun of(color: Color, keep: Hsv? = null): Hsv {
            val max = maxOf(color.red, color.green, color.blue)
            val delta = max - minOf(color.red, color.green, color.blue)
            val hue = when {
                delta == 0f -> keep?.hue ?: 0f
                max == color.red -> 60f * ((color.green - color.blue) / delta).mod(6f)
                max == color.green -> 60f * ((color.blue - color.red) / delta + 2f)
                else -> 60f * ((color.red - color.green) / delta + 4f)
            }
            val saturation = if (max == 0f) keep?.saturation ?: 0f else delta / max
            return Hsv(hue, saturation, max)
        }
    }
}

private fun hexOf(color: Color) = "#" + (color.toArgb() and 0xFFFFFF).toString(16).padStart(6, '0').uppercase()

// The '#' is optional and case doesn't matter, so a colour pasted from elsewhere reads as it is.
private fun parseHex(text: CharSequence): Color? {
    val digits = text.trim().removePrefix("#").toString()
    if (digits.length != 6 || !digits.all { it in '0'..'9' || it.lowercaseChar() in 'a'..'f' }) return null
    return Color(0xFF000000 or digits.toLong(16))
}

private val Rainbow = (0..6).map { Color.hsv(it * 60f % 360f, 1f, 1f) }

private val SquareHeight = 156.dp
private val HandleRadius = 11.dp

/**
 * Saturation across, brightness up, in the draft's hue. A press picks where it lands and a drag follows the finger;
 * it takes the gesture from the dialog's scroll. Its handle is ringed white over a dark edge, so it shows on white
 * and on black alike.
 */
@Composable
private fun SaturationBrightnessSquare(hsv: Hsv, onPick: (Hsv) -> Unit) {
    val description = stringResource(Res.string.accent_saturation_brightness)
    // The gesture outlives a recomposition; it reads the latest of each.
    val current by rememberUpdatedState(hsv)
    val pick by rememberUpdatedState(onPick)
    val corner = Theme[radii][radiusMedium]
    Box(
        Modifier
            .fillMaxWidth()
            .height(SquareHeight)
            // The sliders under it say and set the same two values, so it only says what it is.
            .semantics { contentDescription = description }
            .pointerInput(Unit) {
                fun at(position: Offset) = pick(
                    current.copy(
                        saturation = (position.x / size.width).coerceIn(0f, 1f),
                        value = 1f - (position.y / size.height).coerceIn(0f, 1f),
                    ),
                )
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    at(down.position)
                    drag(down.id) { change ->
                        change.consume()
                        at(change.position)
                    }
                }
            }
            .drawBehind {
                val radius = CornerRadius(corner.toPx())
                drawRoundRect(Brush.horizontalGradient(listOf(Color.White, Color.hsv(hsv.hue, 1f, 1f))), cornerRadius = radius)
                drawRoundRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black)), cornerRadius = radius)
                val center = Offset(hsv.saturation * size.width, (1f - hsv.value) * size.height)
                drawCircle(Color.Black.copy(alpha = 0.4f), HandleRadius.toPx() + 1.dp.toPx(), center)
                drawCircle(Color.White, HandleRadius.toPx(), center)
                drawCircle(hsv.color, HandleRadius.toPx() - 3.dp.toPx(), center)
            },
    )
}

/**
 * One of hue, saturation or brightness: its name before the [track], which draws what it picks from, and [reading]
 * after. Screen readers hear [reading] (degrees or a percentage) rather than a fraction of the range, and a keyboard
 * steps it with the arrows.
 */
@Composable
private fun PickerSlider(
    name: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    reading: String,
    track: Brush,
    thumb: Color,
    onChange: (Float) -> Unit,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(name, style = Theme[typography][label], color = Theme[colors][textSecondary], modifier = Modifier.width(84.dp).clearAndSetSemantics { })
        UnstyledSlider(
            value = value,
            onValueChange = onChange,
            valueRange = range,
            steps = steps,
            modifier = Modifier
                .weight(1f)
                .height(MinTouchTarget)
                .semantics {
                    contentDescription = name
                    stateDescription = reading
                },
            track = { Box(Modifier.fillMaxWidth().height(10.dp).background(track, CircleShape)) },
            thumb = { state ->
                Box(
                    Modifier
                        .size(SLIDER_THUMB)
                        .dropShadow(CircleShape, Shadow(radius = 8.dp, color = Color.Black.copy(alpha = 0.35f), offset = DpOffset(0.dp, 2.dp)))
                        .background(Color.White, CircleShape)
                        // A dark edge keeps the white ring apart from a light track; the keyboard's focus shows as
                        // a ring in the accent, as the text size slider's does.
                        .border(
                            if (state.isFocused) 2.dp else 1.dp,
                            if (state.isFocused) Theme[colors][accent] else Color.Black.copy(alpha = 0.3f),
                            CircleShape,
                        )
                        .padding(4.dp)
                        .background(thumb, CircleShape),
                )
            },
        )
        Text(reading, style = Theme[typography][label], color = Theme[colors][textSecondary], modifier = Modifier.width(40.dp).clearAndSetSemantics { })
    }
}
