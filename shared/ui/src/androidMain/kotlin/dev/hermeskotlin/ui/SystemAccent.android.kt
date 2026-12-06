package dev.hermeskotlin.ui

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import dev.hermeskotlin.designsystem.AccentPalette

@Composable
internal actual fun resolveAccentPalette(name: String?): AccentPalette =
    resolveAccentPalette(name, systemAccentPaletteOrNull())

@Composable
internal actual fun systemAccentPaletteOrNull(): AccentPalette? {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    return remember(context, configuration) {
        if (Build.VERSION.SDK_INT < 31) null else runCatching {
            AccentPalette.custom(Color(context.getColor(android.R.color.system_accent1_300)))
        }.getOrNull()
    }
}
