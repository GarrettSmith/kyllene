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
import androidx.compose.ui.graphics.asAndroidBitmap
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
    private var motionScale = 1f
    private val compose = createAndroidComposeRule<ComponentActivity>(object : androidx.compose.ui.MotionDurationScale {
        override val scaleFactor: Float get() = motionScale
    })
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
    fun spinningProfileGrowsQuicklyThenSettlesWithoutAStaticPulse() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            HermesTheme(ColorScheme.Light) {
                Box(Modifier.size(240.dp, 360.dp).background(Color.Black).testTag("rim")) {
                    AssistantEdge(EdgeMood.Idle, 0f, Modifier.fillMaxSize())
                }
            }
        }
        fun frame(after: Long): androidx.compose.ui.graphics.PixelMap {
            compose.mainClock.advanceTimeBy(after)
            compose.waitForIdle()
            return compose.onNodeWithTag("rim").captureToImage().toPixelMap()
        }
        fun width(image: androidx.compose.ui.graphics.PixelMap): Int =
            (0 until 180).count { x -> (image.height / 4 until image.height * 3 / 4).any { y -> image[x, y].blue > 0.01f } }
        fun profile(image: androidx.compose.ui.graphics.PixelMap): List<Float> =
            (image.height / 4 until image.height * 3 / 4).map { y -> image[36, y].luminance() }
        val initial = frame(0)
        val growing = frame(96)
        val peak = frame(224)
        val returning = frame(320)
        val settled = frame(320)
        assertEquals(0, width(initial), "No zero-width hairline")
        assertTrue(width(growing) > 0, "Visible growth from the edge")
        assertTrue(profile(growing).let { it.max() - it.min() } > 0.04f, "First visible entry uses the spinning highlight, not a uniform pulse")
        assertTrue(profile(peak).let { it.max() - it.min() } > 0.04f, "Peak retains the spinning profile")
        assertTrue(width(peak) > width(settled) * 2.8f, "Expanded peak reached within 320ms: ${width(growing)}, ${width(peak)}, ${width(returning)}, ${width(settled)}")
        assertTrue(width(returning) in (width(settled) + 1) until width(peak), "Smooth return through intermediate widths")
        val before = frame(32)
        val after = frame(160)
        assertTrue(profile(before) != profile(after), "Rotation continues through settling")
    }

    @Test
    fun solidPerimeterMatchesRasterizedSweepBrightStopAcrossThemesAndAccents() {
        val palettes = listOf(dev.hermeskotlin.designsystem.AccentPalette.Blue, dev.hermeskotlin.designsystem.AccentPalette.Violet)
        val cases = palettes.flatMap { palette ->
            listOf(ColorScheme.Light, ColorScheme.Dark).flatMap { scheme ->
                listOf(false, true).flatMap { glow ->
                    listOf(EdgeMood.Idle, EdgeMood.Working, EdgeMood.Answered).map { mood ->
                        Triple(palette, scheme, glow to mood)
                    }
                }
            }
        }
        val selected = androidx.compose.runtime.mutableStateOf(cases.first())
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val (palette, scheme, state) = selected.value
            androidx.compose.runtime.key(selected.value) {
                dev.hermeskotlin.designsystem.hermesTheme(palette)(scheme) {
                    androidx.compose.runtime.CompositionLocalProvider(
                        androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(1f),
                        dev.hermeskotlin.designsystem.components.LocalGlow provides state.first,
                        dev.hermeskotlin.designsystem.LocalAccentPalette provides palette,
                    ) {
                        Box(Modifier.size(360.dp, 600.dp).background(Color.Black).testTag("bright-rim")) {
                            AssistantEdge(state.second, 0f, Modifier.fillMaxSize(), assistantEdgeShape())
                        }
                    }
                }
            }
        }
        for (case in cases) {
            compose.runOnIdle { selected.value = case }
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(320)
            compose.waitForIdle()
            val (palette, scheme, state) = case
            val lit = when (state.second) {
                EdgeMood.Working -> 1f
                EdgeMood.Answered -> 0.35f
                else -> 0.7f
            }
            val edge = palette.edge
            // Independent reference: rasterize the existing sweep's bright stop, opaque,
            // through the native compositor rather than comparing float Color values.
            val head = if (lit > 0.6f) androidx.compose.ui.graphics.lerp(edge.bright, edge.head, (lit - 0.6f) / 0.4f)
                else androidx.compose.ui.graphics.lerp(edge.deep, edge.bright, lit / 0.6f)
            val reference = android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888)
            androidx.compose.ui.graphics.drawscope.CanvasDrawScope().draw(
                androidx.compose.ui.unit.Density(1f), androidx.compose.ui.unit.LayoutDirection.Ltr,
                androidx.compose.ui.graphics.Canvas(android.graphics.Canvas(reference)), androidx.compose.ui.geometry.Size(1f, 1f),
            ) {
                drawRect(androidx.compose.ui.graphics.Brush.sweepGradient(
                    listOf(head, edge.deep, head), center = androidx.compose.ui.geometry.Offset(-1f, 0.5f),
                ))
            }
            val bitmap = compose.onNodeWithTag("bright-rim").captureToImage().asAndroidBitmap()
            // The host window's status bar covers the top of the captured node.
            for ((x, y) in listOf(5 to 594, 354 to 594, 180 to 599, 0 to 300, 359 to 300)) {
                assertEquals(reference.getPixel(0, 0), bitmap.getPixel(x, y),
                    "Opaque bright-stop equivalence ${palette.name} $scheme $state at $x,$y (${bitmap.width}x${bitmap.height})")
            }
            assertEquals(android.graphics.Color.BLACK, bitmap.getPixel(180, 300), "No backdrop wash")
        }
    }

    @Test
    fun androidPerimeterCornersExpandWithTheOutlineAndReturnToHardwareRadius() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            HermesTheme(ColorScheme.Dark) {
                androidx.compose.runtime.CompositionLocalProvider(
                    androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(1f),
                    dev.hermeskotlin.designsystem.components.LocalGlow provides true,
                ) {
                    Box(Modifier.size(360.dp, 600.dp).background(Color.Black).testTag("hardware-rim")) {
                        AssistantEdge(EdgeMood.Working, 0f, Modifier.fillMaxSize(), assistantEdgeShape())
                    }
                }
            }
        }
        fun frame(name: String, after: Long): androidx.compose.ui.graphics.PixelMap {
            compose.mainClock.advanceTimeBy(after)
            compose.waitForIdle()
            val image = compose.onNodeWithTag("hardware-rim").captureToImage()
            System.getenv("ASSISTANT_RADIUS_EVIDENCE")?.let { directory ->
                val bitmap = image.asAndroidBitmap()
                val file = java.io.File(directory, "composed-$name.png")
                file.parentFile?.mkdirs()
                file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            }
            return image.toPixelMap()
        }
        val peak = frame("peak-320ms", 320)
        val returning = frame("return-640ms", 320)
        val rest = frame("rest-960ms", 320)
        val head = dev.hermeskotlin.designsystem.AccentPalette.Blue.edge.head
        assertEquals(head, peak[12, 588], "Fill the gap outside the expanded corner with the sweep head")
        assertTrue(peak[180, 598].luminance() > 0.01f, "The bottom edge must remain anchored")
        assertTrue(returning[12, 588].luminance() > rest[12, 588].luminance(), "The solid gap shrinks as corner radius settles")
        assertTrue(rest[12, 588].luminance() > 0.01f, "Restore the exact hardware-matched resting corner")
    }

    @Test
    fun reducedMotionKeepsTheHardwareRadiusWithoutExpansionOrRotation() {
        motionScale = 0f
        compose.mainClock.autoAdvance = false
        compose.setContent {
            HermesTheme(ColorScheme.Dark) {
                androidx.compose.runtime.CompositionLocalProvider(
                    androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(1f),
                    dev.hermeskotlin.designsystem.components.LocalGlow provides true,
                ) {
                    Box(Modifier.size(360.dp, 600.dp).background(Color.Black).testTag("still-rim")) {
                        AssistantEdge(EdgeMood.Working, 0f, Modifier.fillMaxSize(), assistantEdgeShape())
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(32)
        compose.waitForIdle()
        val initial = compose.onNodeWithTag("still-rim").captureToImage().toPixelMap()
        assertTrue(initial[12, 588].luminance() > 0.01f, "Reduced motion starts at the resting hardware radius")
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        val later = compose.onNodeWithTag("still-rim").captureToImage().toPixelMap()
        for (y in 100 until 600) for (x in 0 until 360) {
            assertEquals(initial[x, y], later[x, y], "Reduced-motion rim stays still at $x,$y")
        }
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
