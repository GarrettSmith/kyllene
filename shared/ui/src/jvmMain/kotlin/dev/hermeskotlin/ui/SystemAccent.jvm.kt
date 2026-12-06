package dev.hermeskotlin.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.hermeskotlin.designsystem.AccentPalette
import dev.hermeskotlin.designsystem.AccentPalette.Companion.custom
import androidx.compose.ui.graphics.Color

/** Published by the desktop host after reading the native preference off the UI thread. */
object DesktopSystemAccent {
    private var seed by mutableStateOf<Color?>(null)
    var palette: AccentPalette? by mutableStateOf(null)
        private set

    fun publish(argb: Int?) {
        val next = argb?.let(::Color)
        if (next != seed) {
            seed = next
            palette = next?.let(::custom)
        }
    }
}

@Composable
internal actual fun resolveAccentPalette(name: String?): AccentPalette = resolveAccentPalette(name, null)

@Composable
internal actual fun systemAccentPaletteOrNull(): AccentPalette? = DesktopSystemAccent.palette
