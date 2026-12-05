package dev.hermeskotlin.ui.assistant

import android.content.ComponentName
import android.view.View
import android.view.WindowInsets
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.composeunstyled.theme.ColorScheme
import com.composeunstyled.theme.Theme
import dev.hermeskotlin.core.chat.InputRequest
import dev.hermeskotlin.designsystem.HermesTheme
import dev.hermeskotlin.designsystem.accent
import dev.hermeskotlin.designsystem.background
import dev.hermeskotlin.designsystem.colors
import kotlinx.serialization.json.JsonObject
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h720dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AssistantInsetsTest {
    private val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule
    val rules: TestRule = RuleChain.outerRule(RegisterHostActivity()).around(compose)

    @Test
    fun pageReachesBottomWhileControlsClearNavigationAndIme() {
        lateinit var view: View
        var page = androidx.compose.ui.graphics.Color.Unspecified
        compose.setContent {
            HermesTheme(ColorScheme.Light) {
                page = Theme[colors][background]
                val currentView = LocalView.current
                SideEffect { view = currentView }
                Box(Modifier.fillMaxSize().testTag("screen"), contentAlignment = Alignment.BottomCenter) {
                    AssistantCard(
                        AssistantCardState(AssistantPhase.SignedOut), NoActions, false,
                        {}, {}, {}, {}, {},
                    )
                }
            }
        }
        compose.waitForIdle()
        fun inset(nav: Int, ime: Int = 0) {
            compose.runOnIdle {
                view.dispatchApplyWindowInsets(WindowInsets.Builder()
                    .setInsets(WindowInsets.Type.navigationBars(), android.graphics.Insets.of(0, 0, 0, nav))
                    .setVisible(WindowInsets.Type.navigationBars(), true)
                    .setInsets(WindowInsets.Type.ime(), android.graphics.Insets.of(0, 0, 0, ime))
                    .setVisible(WindowInsets.Type.ime(), ime > 0)
                    .build())
            }
            compose.mainClock.advanceTimeBy(2_000)
            compose.waitForIdle()
        }
        for (nav in listOf(72, 144)) {
            inset(nav)
            val image = compose.onNodeWithTag("screen").captureToImage().toPixelMap()
            assertEquals(page, image[image.width / 2, image.height - 5], "Card paint must extend behind navigation ($nav)")
            val closed = compose.onNodeWithText("Open Kyllene").fetchSemanticsNode().boundsInRoot
            assertTrue(closed.bottom <= image.height - nav, "Controls must clear navigation: $closed")
            inset(nav, 600)
            val open = compose.onNodeWithText("Open Kyllene").fetchSemanticsNode().boundsInRoot
            assertTrue(open.bottom <= image.height - 600, "Controls must clear IME: $open")
            assertEquals((600 - nav).toFloat(), closed.bottom - open.bottom, "IME consumes navigation overlap exactly once")
            inset(nav)
            assertEquals(closed, compose.onNodeWithText("Open Kyllene").fetchSemanticsNode().boundsInRoot)
        }
    }

    @Test
    fun fullRimPulsesToTripleWidthBeforeSettlingAndRotating() {
        compose.mainClock.autoAdvance = false
        var primary = Color.Unspecified
        compose.setContent {
            HermesTheme(ColorScheme.Light) {
                primary = matchEdgeLuminance(Theme[colors][accent], androidx.compose.ui.graphics.lerp(
                    dev.hermeskotlin.designsystem.AccentPalette.Blue.edge.bright,
                    dev.hermeskotlin.designsystem.AccentPalette.Blue.edge.head, 0.25f,
                ))
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(240.dp, 360.dp).background(Color.Black).testTag("rim")) {
                        AssistantEdge(EdgeMood.Idle, 0f, Modifier.fillMaxSize())
                    }
                }
            }
        }
        fun frame(after: Long): androidx.compose.ui.graphics.PixelMap {
            compose.mainClock.advanceTimeBy(after)
            compose.waitForIdle()
            return compose.onNodeWithTag("rim").captureToImage().toPixelMap()
        }
        val initial = frame(0)
        val peak = frame(224)
        val settled = frame(512)
        val fade = (2 until 110).map { peak[it, peak.height / 2] }
        assertTrue(fade.map { it.blue }.toSet().size > 40, "Smooth inward fade, not three hard bands")
        assertTrue(fade.zipWithNext().all { (a, b) -> a.blue >= b.blue }, "Fade recedes to transparent")
        for (pixel in fade.filter { it.blue > 0.1f }) {
            assertEquals(primary.red / primary.blue, pixel.red / pixel.blue, 0.04f, "Pulse uses primary, not near-white trail head")
            assertEquals(primary.green / primary.blue, pixel.green / pixel.blue, 0.04f)
        }
        fun widths(image: androidx.compose.ui.graphics.PixelMap): List<Int> {
            fun lit(x: Int, y: Int): Boolean = image[x, y].let { maxOf(it.red, it.green, it.blue) > 0.01f }
            return listOf(
                (0 until 120).count { lit(it, image.height / 2) },
                (0 until 120).count { lit(image.width - 1 - it, image.height / 2) },
                (0 until 120).count { lit(image.width / 2, it) },
                (0 until 120).count { lit(image.width / 2, image.height - 1 - it) },
            )
        }
        assertTrue(widths(initial).all { it == 0 }, "No hairline before entry: ${widths(initial)}, center=${initial[initial.width / 2, initial.height / 2]}, edge=${initial[0, initial.height / 2]}, clock=${compose.mainClock.currentTime}")
        val full = widths(peak)
        val resting = widths(settled)
        for (i in full.indices) {
            assertTrue(full[i] > resting[i] * 2.8f, "Whole rim pulses to three times resting width: $full / $resting")
            assertTrue(resting[i] > 0)
        }
        assertEquals(1, full.toSet().size, "Every edge lights simultaneously, not a rotating reveal")
        val before = frame(300)
        val after = frame(1_000)
        assertTrue((0 until before.height).any { before[2, it] != after[2, it] }, "Rotation starts after the pulse")
    }

    @Test
    fun broadPeakMatchesSpinningHighlightWithoutADimHandoff() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            HermesTheme(ColorScheme.Light) {
                Box(Modifier.size(240.dp, 360.dp).background(Color.Black).testTag("rim")) {
                    AssistantEdge(EdgeMood.Idle, 0f, Modifier.fillMaxSize())
                }
            }
        }
        fun peak(after: Long): Float {
            compose.mainClock.advanceTimeBy(after)
            compose.waitForIdle()
            val image = compose.onNodeWithTag("rim").captureToImage().toPixelMap()
            return (image.height / 4 until image.height * 3 / 4).maxOf { y ->
                maxOf(image[1, y].luminance(), image[image.width - 2, y].luminance())
            }
        }
        peak(0)
        val broad = peak(224)
        val handoff = List(20) { peak(16) }
        val spinning = List(20) { peak(32) }.max()
        println("Native luminance broad=$broad handoff=$handoff spinning=$spinning clock=${compose.mainClock.currentTime}")
        assertTrue(spinning > 0.2f, "Spinning highlight must actually render: $spinning (broad $broad)")
        assertEquals(spinning, broad, 0.015f, "Broad peak must match the native spinning highlight")
        assertTrue(handoff.min() >= minOf(broad, spinning) - 0.025f, "No composite dim dip: $broad / $handoff / $spinning")
    }

    private object NoActions : AssistantActions {
        override val composer = TextFieldState()
        override fun send() {}
        override fun stop() {}
        override fun answer(request: InputRequest, result: JsonObject) {}
        override fun toggleDictation() {}
        override fun setIncludeScreen(include: Boolean) {}
        override fun startCircling() {}
        override fun dropCircled() {}
    }

    private class RegisterHostActivity : TestRule {
        override fun apply(base: Statement, description: Description) = object : Statement() {
            override fun evaluate() {
                val app = RuntimeEnvironment.getApplication()
                Shadows.shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app.packageName, ComponentActivity::class.java.name))
                base.evaluate()
            }
        }
    }
}
