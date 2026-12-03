package dev.hermeskotlin.ui

import androidx.compose.runtime.Composable
import dev.hermeskotlin.designsystem.AccentPalette

@Composable
internal actual fun resolveAccentPalette(name: String?): AccentPalette = resolveAccentPalette(name, null)

@Composable
internal actual fun systemAccentPaletteOrNull(): AccentPalette? = null
