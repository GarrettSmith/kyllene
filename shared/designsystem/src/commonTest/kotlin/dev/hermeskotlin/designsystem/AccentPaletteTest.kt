package dev.hermeskotlin.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import kotlin.math.max
import kotlin.math.min
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AccentPaletteTest {

    private fun contrast(a: Color, b: Color): Float {
        val la = a.luminance()
        val lb = b.luminance()
        return (max(la, lb) + 0.05f) / (min(la, lb) + 0.05f)
    }

    private fun schemes(palette: AccentPalette) = listOf(
        "light" to lightColors(palette.light),
        "dark" to darkColors(palette.dark),
        "black" to pureBlackColors(palette.black),
    )

    // The corners and edges of the RGB cube, where a picked colour is least readable as it is.
    private val extremes = listOf(
        0xFF000000, 0xFFFFFFFF, 0xFFFF0000, 0xFF00FF00, 0xFF0000FF, 0xFFFFFF00, 0xFF00FFFF, 0xFFFF00FF,
        0xFF808080, 0xFF767676, 0xFF0A0A0C, 0xFFF7F7F9, 0xFF2F6BF5,
    ).map { AccentPalette.custom(Color(it)) }

    @Test
    fun textOnEveryAccentIsReadable() {
        for (palette in AccentPalette.all + extremes) {
            for ((scheme, colors) in listOf("light" to palette.light, "dark" to palette.dark, "black" to palette.black)) {
                val ratio = contrast(colors.onAccent, colors.accent)
                assertTrue(ratio >= 4.5f, "${palette.name} $scheme: on-accent text is $ratio:1")
            }
        }
    }

    @Test
    fun accentTextReadsOnEveryGroundItSitsOn() {
        for (palette in AccentPalette.all + extremes) {
            for ((scheme, colors) in schemes(palette)) {
                val text = colors.getValue(accentText)
                val grounds = listOf(background, surface, surface2, surface3, surfaceElevated).map { colors.getValue(it) }
                // Selected chips, rows and secondary buttons: the soft tint over a card.
                val tinted = colors.getValue(accentSoft).compositeOver(colors.getValue(surface))
                for (ground in grounds + tinted) {
                    val ratio = contrast(text, ground)
                    assertTrue(ratio >= 4.5f, "${palette.name} $scheme: accent text on $ground is $ratio:1")
                }
            }
        }
    }

    @Test
    fun anUnknownOrMissingNameIsBlue() {
        assertEquals(AccentPalette.Blue, AccentPalette.named("Neon"))
        assertEquals(AccentPalette.Blue, AccentPalette.named(null))
        assertEquals(AccentPalette.Teal, AccentPalette.named("Teal"))
    }

    @Test
    fun aCustomColourIsStoredAsItsHexAndReadBack() {
        val custom = AccentPalette.custom(Color(0xFF12AB9C))
        assertEquals("#12AB9C", custom.name)
        assertEquals(Color(0xFF12AB9C), custom.seed)
        assertEquals(custom, AccentPalette.named("#12AB9C"))
        // Lower case is the same colour, saved again in its canonical form.
        assertEquals("#12AB9C", AccentPalette.named("#12ab9c").name)
        assertNull(AccentPalette.Teal.seed)
    }

    @Test
    fun aMalformedCustomColourIsBlue() {
        for (bad in listOf("", "#", "12AB9C", "#12AB9", "#12AB9C0", "#12AB9G", " #12AB9C", "#12AB9C ", "0x12AB9C")) {
            assertEquals(AccentPalette.Blue, AccentPalette.named(bad), "'$bad'")
        }
    }

    @Test
    fun aReadableCustomColourIsKeptAsPicked() {
        // Deep enough for white text in light, light enough for dark text in dark: nothing to adapt.
        val light = AccentPalette.custom(Color(0xFF1F56D6))
        assertEquals(Color(0xFF1F56D6), light.light.accent)
        val dark = AccentPalette.custom(Color(0xFF7AA5FF))
        assertEquals(Color(0xFF7AA5FF), dark.dark.accent)
        assertEquals(Color(0xFF7AA5FF), dark.black.accent)
    }

    @Test
    fun theSameCustomColourIsEqualSoItsProviderDoesNotRecompose() {
        val a = AccentPalette.named("#12AB9C")
        val b = AccentPalette.named("#12AB9C")
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertNotEquals(a, AccentPalette.named("#12AB9D"))
        assertNotEquals(AccentPalette.Blue, AccentPalette.named("#2F6BF5"))
    }

    @Test
    fun namesAreUnique() {
        assertEquals(AccentPalette.all.size, AccentPalette.all.map { it.name }.toSet().size)
    }
}
