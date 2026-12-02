package dev.hermeskotlin.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.ImageBitmap

// ponytail: desktop keeps the play card; add native extraction when desktop previews are needed.
@Composable
internal actual fun rememberVideoThumbnail(media: PlayableMedia): ImageBitmap? = null
