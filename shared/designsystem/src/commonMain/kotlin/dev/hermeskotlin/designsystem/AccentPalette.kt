package dev.hermeskotlin.designsystem

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import com.composeunstyled.theme.ThemeToken
import kotlin.math.max
import kotlin.math.min

/** The accent the app is drawn in, for colors outside the theme's tokens (the assistant's edge light). */
val LocalAccentPalette = staticCompositionLocalOf { AccentPalette.Blue }

/**
 * The colors one accent gives a scheme: [accent] as a fill with [onAccent] on it, [text] for the accent as
 * text or an icon, the [soft] tint, and the user's bubble, which is filled with the accent.
 */
class AccentColors(
    val accent: Color,
    val onAccent: Color,
    val text: Color,
    val soft: Color,
    val bubble: Color = accent,
    val bubbleStroke: Color = accent,
)

/**
 * An accent the user can pick in Settings. [Blue] is Herald blue #2F6BF5: one fill with white on it in both
 * schemes, and a lighter blue for text on dark. The others use their accent as fill and text alike, so a preset
 * only needs a light and a dark accent. Light accents carry white text and dark accents near-black text, each
 * at 4.5:1 or more, and every accent's text reads at 4.5:1 on its background (AccentPaletteTest).
 *
 * A [custom] accent is named by its colour, `#RRGGBB`, and holds to the same contrast: the picked [seed] is
 * darkened for light and lightened for dark only as far as it takes to read.
 */
class AccentPalette private constructor(
    val name: String,
    val light: AccentColors,
    val dark: AccentColors,
    val black: AccentColors,
    /** The colour picked for a custom accent, before it's adapted to each scheme; null for a preset. */
    val seed: Color? = null,
) {
    // By name, so the same stored colour read again is the same accent: a CompositionLocal providing it, or the
    // theme cache keyed on it, doesn't see a change on every recomposition.
    override fun equals(other: Any?) = other is AccentPalette && other.name == name

    override fun hashCode() = name.hashCode()

    companion object {
        private val DarkText = Color(0xFF0A0A0C)

        private val HeraldBlue = Color(0xFF2F6BF5)

        val Blue = AccentPalette(
            "Blue",
            light = AccentColors(HeraldBlue, Color.White, text = Color(0xFF1F56D6), soft = HeraldBlue.copy(alpha = 0.10f)),
            dark = AccentColors(HeraldBlue, Color.White, text = Color(0xFF7AA5FF), soft = Color(0xFF4A84FE).copy(alpha = 0.14f)),
            black = AccentColors(HeraldBlue, Color.White, text = Color(0xFF7AA5FF), soft = Color(0xFF4A84FE).copy(alpha = 0.14f)),
        )
        val Violet = mixed("Violet", light = Color(0xFF7C3AED), dark = Color(0xFFA78BFA))
        val Green = mixed("Green", light = Color(0xFF137538), dark = Color(0xFF3FB950))
        val Orange = mixed("Orange", light = Color(0xFFB04700), dark = Color(0xFFF0883E))
        val Pink = mixed("Pink", light = Color(0xFFB0327E), dark = Color(0xFFF778BA))
        val Teal = mixed("Teal", light = Color(0xFF0C6A84), dark = Color(0xFF22D3EE))

        val all: List<AccentPalette> = listOf(Blue, Violet, Green, Orange, Pink, Teal)

        private val HexName = Regex("#[0-9A-Fa-f]{6}")

        // The custom accent read last, so reading the setting again on a recomposition doesn't adapt it again.
        private var lastCustom: AccentPalette? = null

        /** The preset called [name], the custom colour it spells (`#RRGGBB`), or [Blue] for anything else. */
        fun named(name: String?): AccentPalette {
            all.firstOrNull { it.name == name }?.let { return it }
            if (name == null || !HexName.matches(name)) return Blue
            lastCustom?.takeIf { it.name == name.uppercase() }?.let { return it }
            return custom(Color(0xFF000000 or name.substring(1).toLong(16))).also { lastCustom = it }
        }

        /** An accent in the user's own [seed] colour, adapted per scheme as far as its text needs to read. */
        fun custom(seed: Color): AccentPalette {
            val picked = seed.copy(alpha = 1f)
            val light = readable(picked, toward = Color.Black, ::lightAccent) { listOf(lightColors(it)) }
            // Pure black's grounds are darker than dark's, but its sheet and tint differ, so both are checked.
            val dark = readable(picked, toward = Color.White, ::darkAccent) { listOf(darkColors(it), pureBlackColors(it)) }
            val hex = "#" + (picked.toArgb() and 0xFFFFFF).toString(16).padStart(6, '0').uppercase()
            return AccentPalette(hex, light, dark, dark, seed = picked)
        }

        private const val STEPS = 50

        /**
         * The first step from [seed] toward [toward] (black or white, which always reads) whose fill and text read in
         * every scheme [schemes] builds from it. A bounded walk: at most [STEPS] tries.
         */
        private fun readable(
            seed: Color,
            toward: Color,
            colorsOf: (Color) -> AccentColors,
            schemes: (AccentColors) -> List<Map<ThemeToken<Color>, Color>>,
        ): AccentColors {
            for (step in 0..STEPS) {
                // The seed as it is first, not through lerp, whose colour-space round trip can nudge it.
                val colors = colorsOf(if (step == 0) seed else lerp(seed, toward, step / STEPS.toFloat()))
                if (schemes(colors).all(::accentReads)) return colors
            }
            return colorsOf(toward)
        }

        // The same 4.5:1 AccentPaletteTest holds the presets to: on-accent on the fill, and accent text on every
        // ground it sits on, the soft tint over a card included.
        private fun accentReads(scheme: Map<ThemeToken<Color>, Color>): Boolean {
            val text = scheme.getValue(accentText)
            val grounds = listOf(background, surface, surface2, surface3, surfaceElevated).map(scheme::getValue) +
                scheme.getValue(accentSoft).compositeOver(scheme.getValue(surface))
            return contrast(scheme.getValue(onAccent), scheme.getValue(accent)) >= 4.5f && grounds.all { contrast(text, it) >= 4.5f }
        }

        private fun contrast(a: Color, b: Color): Float {
            val la = a.luminance()
            val lb = b.luminance()
            return (max(la, lb) + 0.05f) / (min(la, lb) + 0.05f)
        }

        private fun lightAccent(color: Color) = AccentColors(color, Color.White, text = color, soft = color.copy(alpha = 0.10f))

        private fun darkAccent(color: Color) = AccentColors(color, DarkText, text = color, soft = color.copy(alpha = 0.14f))

        // The tints sit at Blue's alphas.
        private fun mixed(name: String, light: Color, dark: Color): AccentPalette {
            val darkColors = darkAccent(dark)
            return AccentPalette(name, light = lightAccent(light), dark = darkColors, black = darkColors)
        }
    }
}
