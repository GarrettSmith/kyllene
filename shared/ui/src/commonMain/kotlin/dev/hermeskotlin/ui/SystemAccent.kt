package dev.hermeskotlin.ui

import androidx.compose.runtime.Composable
import dev.hermeskotlin.designsystem.AccentPalette

internal const val SYSTEM_ACCENT_SETTING = "System"

/** Resolves the symbolic System choice on platforms that provide Android's dynamic accent. */
@Composable
internal expect fun resolveAccentPalette(name: String?): AccentPalette

@Composable
internal expect fun systemAccentPaletteOrNull(): AccentPalette?

internal fun resolveAccentPalette(name: String?, systemPalette: AccentPalette?): AccentPalette =
    if (name == SYSTEM_ACCENT_SETTING) systemPalette ?: AccentPalette.Blue else AccentPalette.named(name)
