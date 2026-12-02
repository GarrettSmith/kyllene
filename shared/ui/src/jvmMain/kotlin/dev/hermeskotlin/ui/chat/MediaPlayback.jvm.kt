package dev.hermeskotlin.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Play
import com.composables.icons.lucide.Pause

/**
 * No player in the desktop app yet: audio and video keep their file card, whose Save opens the file in the
 * computer's own player.
 */
@Composable
internal actual fun rememberChatMediaPlayer(): ChatMediaPlayer = NoMediaPlayer

@Composable
internal actual fun videoPlayIcon(playing: Boolean): ImageVector = if (playing) Lucide.Pause else Lucide.Play

@Composable
internal actual fun rememberVideoTouchExploration(): Boolean = false

/** Never shown: with [NoMediaPlayer] no video opens. */
@Composable
internal actual fun VideoSurface(player: ChatMediaPlayer, modifier: Modifier, controls: Boolean) = Unit
