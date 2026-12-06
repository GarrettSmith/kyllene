package dev.hermeskotlin.ui.assistant

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import dev.hermeskotlin.designsystem.AccentPalette
import dev.hermeskotlin.designsystem.LocalAccentPalette
import dev.hermeskotlin.designsystem.components.LocalGlow
import com.composeunstyled.theme.Theme
import dev.hermeskotlin.designsystem.accent
import dev.hermeskotlin.designsystem.colors
import dev.hermeskotlin.core.chat.ChatState
import kotlinx.coroutines.flow.emptyFlow

internal fun edgeRevealWidth(width: Float, progress: Float): Float = width * progress.coerceIn(0f, 6f)

/** What the edge is saying: the assistant is here, hearing you, at work, or done. */
internal enum class EdgeMood { Idle, Listening, Working, Answered }

internal fun edgeMood(recording: Boolean, transcribing: Boolean, running: Boolean, answered: Boolean): EdgeMood = when {
    recording -> EdgeMood.Listening
    transcribing || running -> EdgeMood.Working
    answered -> EdgeMood.Answered
    else -> EdgeMood.Idle
}

/**
 * How lit the edge is at [t] (0..1 around it) with messengers at [heads]: a runner's bright head and a
 * fading trail [tail] long behind it, the way Hermes carries a message round. 0 is the unlit edge.
 */
internal fun trailIntensity(t: Float, heads: List<Float>, tail: Float): Float {
    var lit = 0f
    for (head in heads) {
        val behind = ((head - t) % 1f + 1f) % 1f
        val ahead = 1f - behind
        // A short leading shoulder avoids a bright-to-dark cliff between adjacent sweep stops.
        val fade = when {
            behind < tail -> 1f - behind / tail
            ahead < tail / 8f -> 1f - ahead / (tail / 8f)
            else -> 0f
        }
        lit = maxOf(lit, fade * fade)
    }
    return lit
}

/**
 * Herald's answer to the assistant glow: light in the accent color running round the screen's edge. It strolls
 * while the panel waits, swells with your voice while listening, races while Hermes works, and settles
 * to a still rim once the answer is in. Drawn over the app behind; it takes no touches.
 */
@Composable
internal fun MessengerEdge(model: AssistantPanelModel, modifier: Modifier = Modifier) {
    val dictation by model.voice.dictation.collectAsState()
    val session by model.session.collectAsState()
    val state by (session?.state ?: remember { emptyFlow() }).collectAsState(ChatState())
    val mood = edgeMood(dictation.recording, dictation.transcribing, state.running, state.hasConversation && !state.running)
    AssistantEdge(mood, dictation.level, modifier, assistantEdgeShape())
}

@Composable
internal fun AssistantEdge(mood: EdgeMood, level: Float, modifier: Modifier = Modifier, shape: Shape = RoundedCornerShape(CORNER)) {
    val reveal = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        reveal.animateTo(6f, tween(280))
        reveal.animateTo(1f, tween(640))
    }

    // Laps per second; the brightness of the trail; how much of the unlit rim still shows.
    val speed by animateFloatAsState(
        when (mood) {
            EdgeMood.Idle -> 0.12f
            EdgeMood.Listening -> 0.2f
            EdgeMood.Working -> 0.55f
            EdgeMood.Answered -> 0.04f
        },
        tween(600),
    )
    val voice by animateFloatAsState(if (mood == EdgeMood.Listening) level else 0f, tween(120))
    val glow by animateFloatAsState(
        when (mood) {
            EdgeMood.Idle -> 0.7f
            EdgeMood.Listening -> 0.6f + 0.4f * voice
            EdgeMood.Working -> 1f
            EdgeMood.Answered -> 0.35f
        },
        tween(400),
    )
    val rim by animateFloatAsState(if (mood == EdgeMood.Answered) 0.45f else 0.18f, tween(600))

    val phase = remember { mutableFloatStateOf(0f) }
    val currentSpeed by rememberUpdatedState(speed)
    LaunchedEffect(Unit) {
        val motionScale = coroutineContext[MotionDurationScale]
        var last = withFrameNanos { it }
        while (true) {
            withFrameNanos { now ->
                if ((motionScale?.scaleFactor ?: 1f) > 0f) {
                    phase.floatValue = (phase.floatValue + (now - last) / 1e9f * currentSpeed) % 1f
                }
                last = now
            }
        }
    }

    val edge = LocalAccentPalette.current.edge
    val perimeterColor = Theme[colors][accent]
    // With the Glow setting off, only the crisp line: the edge still tells what Hermes is doing.
    val glowEnabled = LocalGlow.current
    val smoothFalloff = supportsSmoothEdgeFalloff()
    // Keep the profile fixed and rotate its shader, not sampled heads through a fixed angular grid.
    // Re-sampling a sharp head at 72 stops made it jump between those stops during rotation.
    val brush = remember(edge.deep, edge.bright, edge.head, glow, rim) {
        val heads = listOf(0f, 0.5f)
        val stops = Array(STOPS + 1) { i ->
            val t = i / STOPS.toFloat()
            val lit = trailIntensity(t, heads, TAIL) * glow
            val color = edgeColor(edge, lit)
            t to color.copy(alpha = (rim + (1f - rim) * lit).coerceIn(0f, 1f))
        }
        Brush.sweepGradient(*stops) as ShaderBrush
    }
    Canvas(modifier) {
        brush.transform = Matrix().apply {
            translate(center.x, center.y)
            rotateZ(phase.floatValue * 360f)
            translate(-center.x, -center.y)
        }
        val hardwareCorners = (shape as? EdgeCornerShape)?.edgeCorners(size, this)
            ?.let { expandEdgeCorners(it, size, reveal.value) }
        val outline = if (hardwareCorners != null) edgeCornerOutline(hardwareCorners)
            else shape.createOutline(size, layoutDirection, this)
        val scale = reveal.value * (1f + 0.6f * voice)
        if (glowEnabled) {
            val corners = hardwareCorners ?: run {
                val r = (outline as? androidx.compose.ui.graphics.Outline.Rounded)?.roundRect
                if (r == null) emptyList() else listOf(
                    EdgeCorner(androidx.compose.ui.geometry.Offset(r.left + r.topLeftCornerRadius.x, r.top + r.topLeftCornerRadius.y), r.topLeftCornerRadius.x),
                    EdgeCorner(androidx.compose.ui.geometry.Offset(r.right - r.topRightCornerRadius.x, r.top + r.topRightCornerRadius.y), r.topRightCornerRadius.x),
                    EdgeCorner(androidx.compose.ui.geometry.Offset(r.right - r.bottomRightCornerRadius.x, r.bottom - r.bottomRightCornerRadius.y), r.bottomRightCornerRadius.x),
                    EdgeCorner(androidx.compose.ui.geometry.Offset(r.left + r.bottomLeftCornerRadius.x, r.bottom - r.bottomLeftCornerRadius.y), r.bottomLeftCornerRadius.x),
                )
            }
            if (smoothFalloff) drawEdgeFalloff(brush, outline, corners, scale, reveal.value, perimeterColor)
            else {
                // Android 8's hardware renderer cannot nest ComposeShaders.
                for ((width, alpha) in listOf(28.dp to 0.18f, 12.dp to 0.4f, 4.dp to 1f)) {
                    val w = width.toPx() * scale
                    if (w > 0f) drawOutline(outline, brush, alpha = alpha, style = Stroke(w))
                }
            }
        } else {
            val w = edgeRevealWidth(4.dp.toPx() * (1f + 0.6f * voice), reveal.value)
            if (w > 0f) drawOutline(outline, brush, style = Stroke(w))
        }
        // Fill last so the legacy/crisp centered strokes cannot tint the solid exterior.
        if (scale > 0f && !(glowEnabled && smoothFalloff)) {
            drawEdgePerimeter(perimeterColor, outline, shoulderWidth = 2.dp.toPx() * scale)
        }
    }
}

@Composable
internal expect fun assistantEdgeShape(): Shape

internal expect fun supportsSmoothEdgeFalloff(): Boolean

private fun edgeColor(edge: EdgeColors, lit: Float): Color =
    if (lit > 0.6f) lerp(edge.bright, edge.head, (lit - 0.6f) / 0.4f) else lerp(edge.deep, edge.bright, lit / 0.6f)

/**
 * The edge in the chosen accent: [deep] on the unlit rim, the trail in [bright] and its near-white [head].
 * The circling stroke is drawn in the same light. In Blue these are Herald blue #2F6BF5, #7AA5FF and about #E4EDFF.
 */
internal class EdgeColors(val deep: Color, val bright: Color, val head: Color)

// The accent's text shade is the light one on dark, so the trail stands out from the rim even where the fill is one blue.
internal val AccentPalette.edge: EdgeColors
    get() = EdgeColors(light.accent, dark.text, lerp(Color.White, dark.text, 0.22f))
private const val STOPS = 72
private const val TAIL = 0.32f
private val CORNER = 36.dp
