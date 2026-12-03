package dev.hermeskotlin.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.composeunstyled.theme.ColorScheme
import dev.hermeskotlin.core.settings.AppSettings
import dev.hermeskotlin.designsystem.HermesTheme
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

@OptIn(ExperimentalTestApi::class)
class CustomAccentSettingsTest {

    private var scheme by mutableStateOf(ColorScheme.Light)

    private fun ComposeUiTest.showSettings(initial: AppSettings = AppSettings()): () -> AppSettings {
        var settings by mutableStateOf(initial)
        setContent {
            HermesTheme(scheme) {
                SettingsView(settings, GatewayInfo(), "https://fixture.example", { settings = it(settings) }, {}, {}, {})
            }
        }
        return { settings }
    }

    private fun ComposeUiTest.openCustom() {
        onNodeWithContentDescription("Custom").performScrollTo().performClick()
        onNodeWithText("Custom accent").assertExists()
    }

    // The presets have names too; the picker's controls are the ones that are sliders.
    private fun ComposeUiTest.slider(name: String) =
        onNode(hasContentDescription(name) and SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo))

    private fun ComposeUiTest.setSlider(name: String, value: Float) {
        slider(name).performSemanticsAction(SemanticsActions.SetProgress) { it(value) }
    }

    private fun ComposeUiTest.reading(name: String): Float =
        slider(name).fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current

    private fun ComposeUiTest.square() = onNodeWithContentDescription("Saturation and brightness")

    // Settings has a search field too; the hex one is labelled.
    private fun ComposeUiTest.hexField() = onNode(hasSetTextAction() and hasContentDescription("Hex"))

    private fun ComposeUiTest.hex(): String =
        hexField().fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    private fun ComposeUiTest.save() = onNodeWithText("Save")

    @Test
    fun itOpensOnTheAccentInUseWithoutSavingAnything() = runComposeUiTest {
        val settings = showSettings()
        // The label is visible independently of the swatch's accessible radio name.
        onNodeWithText("Custom").assertExists()
        onNodeWithContentDescription("Custom").assertIsNotSelected()
        openCustom()
        // Herald blue, #2F6BF5: hue 222°, saturation 81%, brightness 96%.
        assertEquals("#2F6BF5", hex())
        assertEquals(222f, reading("Hue"), 0.5f)
        assertEquals(81f, reading("Saturation"), 0.5f)
        assertEquals(96f, reading("Brightness"), 0.5f)
        // Read out as degrees and percentages of their own scales.
        slider("Hue").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "222°"))
        slider("Saturation").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "81%"))
        slider("Brightness").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "96%"))
        assertEquals("Blue", settings().accent)
    }

    @Test
    fun touchingTheSquarePicksSaturationAndBrightness() = runComposeUiTest {
        showSettings()
        openCustom()
        val hue = reading("Hue")
        // A press, then a drag: right is more saturated, up is brighter.
        square().performTouchInput {
            down(Offset(width * 0.2f, height * 0.8f))
            moveTo(Offset(width * 0.5f, height * 0.5f))
            moveTo(Offset(width * 0.75f, height * 0.25f))
            up()
        }

        assertEquals(75f, reading("Saturation"), 1.5f)
        assertEquals(75f, reading("Brightness"), 1.5f)
        assertEquals(hue, reading("Hue"))
        assertNotEquals("#2F6BF5", hex())
    }

    @Test
    fun touchingTheHueStripPicksAHue() = runComposeUiTest {
        showSettings()
        openCustom()
        val saturation = reading("Saturation")
        slider("Hue").performTouchInput {
            down(centerLeft)
            moveTo(center)
            up()
        }

        // Mid-strip is mid-range, give or take the slider keeping its thumb inside the track.
        assertEquals(180f, reading("Hue"), 20f)
        assertEquals(saturation, reading("Saturation"))
        assertNotEquals("#2F6BF5", hex())
    }

    @Test
    fun aTypedHexIsSavedExactly() = runComposeUiTest {
        val settings = showSettings()
        openCustom()
        hexField().performTextReplacement("1a7f3c")

        // The controls follow the typed colour: hue 140°.
        assertEquals(140f, reading("Hue"), 0.5f)
        save().assertIsEnabled().performClick()

        assertEquals("#1A7F3C", settings().accent)
        onNodeWithText("Custom accent").assertDoesNotExist()
        onNodeWithContentDescription("Custom").assertIsSelected()

        openCustom()
        assertEquals("#1A7F3C", hex())
    }

    @Test
    fun theControlsSaveTheColourTheyShow() = runComposeUiTest {
        val settings = showSettings()
        openCustom()
        setSlider("Hue", 0f)
        setSlider("Saturation", 100f)
        setSlider("Brightness", 100f)
        assertEquals("#FF0000", hex())
        save().performClick()

        assertEquals("#FF0000", settings().accent)
    }

    @Test
    fun anInvalidHexShowsWhyAndCannotBeSaved() = runComposeUiTest {
        val settings = showSettings()
        openCustom()
        hexField().performTextReplacement("#12G45")

        onNodeWithText("Enter a color as #RRGGBB.").assertExists()
        save().assertIsNotEnabled()
        // The preview and controls stay on the last colour that parsed.
        assertEquals(222f, reading("Hue"), 0.5f)

        hexField().performTextReplacement("#123456")
        onNodeWithText("Enter a color as #RRGGBB.").assertDoesNotExist()
        save().assertIsEnabled().performClick()
        assertEquals("#123456", settings().accent)
    }

    @Test
    fun cancelLeavesTheAccentAsItWasAndReopeningStartsAfresh() = runComposeUiTest {
        val settings = showSettings()
        openCustom()
        hexField().performTextReplacement("#ABCDEF")
        setSlider("Hue", 10f)
        onNodeWithText("Cancel").performClick()

        onNodeWithText("Custom accent").assertDoesNotExist()
        assertEquals("Blue", settings().accent)

        openCustom()
        assertEquals("#2F6BF5", hex())
        assertEquals(222f, reading("Hue"), 0.5f)
    }

    @Test
    fun theArrowKeysStepTheFocusedControl() = runComposeUiTest {
        showSettings()
        openCustom()
        setSlider("Hue", 100f)
        slider("Hue").performSemanticsAction(SemanticsActions.RequestFocus)
        slider("Hue").performKeyInput { pressKey(Key.DirectionRight) }
        assertEquals(101f, reading("Hue"), 0.01f)

        setSlider("Brightness", 50f)
        slider("Brightness").performSemanticsAction(SemanticsActions.RequestFocus)
        slider("Brightness").performKeyInput { pressKey(Key.DirectionLeft) }
        assertEquals(49f, reading("Brightness"), 0.01f)
    }

    @Test
    fun greyAndBlackKeepTheHueAndSaturation() = runComposeUiTest {
        showSettings()
        openCustom()
        setSlider("Hue", 120f)
        setSlider("Saturation", 0f)
        assertEquals(120f, reading("Hue"))

        setSlider("Saturation", 100f)
        setSlider("Brightness", 0f)
        assertEquals("#000000", hex())
        assertEquals(120f, reading("Hue"))
        assertEquals(100f, reading("Saturation"))

        setSlider("Brightness", 100f)
        assertEquals("#00FF00", hex())

        // A grey typed in has no hue of its own, so the one picked stays.
        hexField().performTextReplacement("#808080")
        assertEquals(120f, reading("Hue"))
        assertEquals(0f, reading("Saturation"))
        // Out of grey through the square: still green.
        square().performTouchInput { click(Offset(width - 1f, 0f)) }
        assertEquals(120f, reading("Hue"))
        assertEquals(100f, reading("Saturation"), 1f)
    }

    @Test
    fun switchingLightAndDarkKeepsTheOpenDraft() = runComposeUiTest {
        // A preset starts the picker where its light or dark swatch is; Teal's differ, so the starting colour
        // changes with the scheme. (Blue's are the same and wouldn't show a reset.)
        showSettings(AppSettings(accent = "Teal"))
        openCustom()
        hexField().performTextReplacement("#1A7F3C")
        setSlider("Brightness", 40f)
        val picked = hex()

        scheme = ColorScheme.Dark
        waitForIdle()

        assertEquals(picked, hex())
        assertEquals(140f, reading("Hue"), 0.5f)
        assertEquals(40f, reading("Brightness"), 0.01f)
    }

    @Test
    fun aColourTooFaintToReadIsShownAdapted() = runComposeUiTest {
        showSettings()
        openCustom()
        hexField().performTextReplacement("#FFFF00")

        onNodeWithText("Adjusted in light or dark mode so text stays readable.").assertExists()
    }

    @Test
    fun aPresetStillReplacesACustomColour() = runComposeUiTest {
        val settings = showSettings(AppSettings(accent = "#C81000"))
        onNodeWithContentDescription("Teal").performScrollTo().performClick()

        assertEquals("Teal", settings().accent)
        onNodeWithContentDescription("Custom").assertIsNotSelected()
        onNodeWithContentDescription("Teal").assertIsSelected()
    }

    @Test
    fun everyHexComesBackFromItsHueSaturationAndBrightness() {
        for (r in 0..255 step 5) for (g in 0..255 step 3) for (b in 0..255 step 7) {
            val color = Color(r, g, b)
            assertEquals(color, Hsv.of(color).color, "#%02X%02X%02X".format(r, g, b))
        }
    }

    /**
     * Not a check: with `KYLLENE_ACCENT_CAPTURE` set to a directory, writes the open picker in each scheme on a 360dp
     * phone and in a short landscape window, to look at.
     */
    @Test
    fun captureThePicker() {
        val dir = System.getenv("KYLLENE_ACCENT_CAPTURE") ?: return
        File(dir).mkdirs()
        for ((name, size) in listOf("phone" to (360 to 780), "landscape" to (780 to 360))) {
            for (theme in listOf(ColorScheme.Light, ColorScheme.Dark)) {
                runDesktopComposeUiTest(width = size.first, height = size.second) {
                    scheme = theme
                    showSettings()
                    openCustom()
                    if (name == "phone" && theme == ColorScheme.Dark) hexField().performTextReplacement("#12G45")
                    waitForIdle()
                    val root = onNode(isRoot() and hasAnyDescendant(hasText("Custom accent")))
                    ImageIO.write(root.captureToImage().toAwtImage(), "png", File(dir, "accent-$name-$theme.png"))
                    if (name == "landscape") {
                        hexField().performScrollTo()
                        waitForIdle()
                        ImageIO.write(root.captureToImage().toAwtImage(), "png", File(dir, "accent-$name-$theme-scrolled.png"))
                    }
                }
            }
        }
    }
}
