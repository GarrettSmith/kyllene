package dev.hermeskotlin.ui

import dev.hermeskotlin.designsystem.AccentPalette
import kotlin.test.Test
import kotlin.test.assertEquals

class SystemAccentTest {
    @Test
    fun systemChoiceResolvesToProvidedPaletteAndKeepsSymbolicSetting() {
        val systemPalette = AccentPalette.custom(androidx.compose.ui.graphics.Color(0xFF6750A4))

        assertEquals(systemPalette, resolveAccentPalette("System", systemPalette))
        assertEquals("System", SYSTEM_ACCENT_SETTING) // Stored as a symbolic preference, not the resolved hex.
    }

    @Test
    fun missingSystemPaletteFallsBackToBlueAndOtherChoicesRemainUntouched() {
        assertEquals(AccentPalette.Blue, resolveAccentPalette("System", null))
        assertEquals(AccentPalette.Teal, resolveAccentPalette("Teal", null))
        assertEquals(AccentPalette.Blue, resolveAccentPalette("#invalid", null))
    }
}
