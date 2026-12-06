package dev.hermeskotlin.designsystem

import kotlin.test.Test
import kotlin.test.assertSame

class HermesThemeAccentTest {

    @Test
    fun aCustomAccentGetsOneThemeForAsLongAsItIsPicked() {
        val a = AccentPalette.named("#12AB9C")
        assertSame(hermesTheme(a), hermesTheme(AccentPalette.named("#12AB9C")))
        // Another colour (a new pick) builds its own, and the presets keep theirs.
        hermesTheme(AccentPalette.named("#12AB9D"))
        assertSame(hermesTheme(AccentPalette.Teal), hermesTheme(AccentPalette.named("Teal")))
        assertSame(HermesTheme, hermesTheme(AccentPalette.Blue))
    }
}
