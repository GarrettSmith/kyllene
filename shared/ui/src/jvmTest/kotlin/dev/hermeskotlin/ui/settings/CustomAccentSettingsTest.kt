package dev.hermeskotlin.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.runComposeUiTest
import com.composeunstyled.theme.ColorScheme
import dev.hermeskotlin.core.settings.AppSettings
import dev.hermeskotlin.designsystem.HermesTheme
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class CustomAccentSettingsTest {

    private fun ComposeUiTest.showSettings(initial: AppSettings = AppSettings()): () -> AppSettings {
        var settings by mutableStateOf(initial)
        setContent {
            HermesTheme(ColorScheme.Light) {
                SettingsView(settings, GatewayInfo(), "https://fixture.example", { settings = it(settings) }, {}, {}, {})
            }
        }
        return { settings }
    }

    private fun ComposeUiTest.openCustom() {
        onNodeWithContentDescription("Custom").performScrollTo().performClick()
        onNodeWithText("Custom accent").assertExists()
    }

    // The presets have a Blue and a Green too; the channels are the ones that are sliders.
    private fun ComposeUiTest.slider(name: String) =
        onNode(hasContentDescription(name) and SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo))

    private fun ComposeUiTest.setChannel(name: String, value: Int) {
        slider(name).performSemanticsAction(SemanticsActions.SetProgress) { it(value.toFloat()) }
    }

    private fun ComposeUiTest.channel(name: String): Float =
        slider(name).fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current

    @Test
    fun movingASliderPreviewsTheColourWithoutSavingIt() = runComposeUiTest {
        val settings = showSettings()
        openCustom()
        // It starts from the accent in use: Herald blue.
        onNodeWithText("#2F6BF5").assertExists()
        assertEquals(47f, channel("Red"))

        setChannel("Red", 200)

        onNodeWithText("#C86BF5").assertExists()
        // Read out as the number, not a percentage of 255.
        slider("Red").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "200"))
        assertEquals("Blue", settings().accent)
    }

    @Test
    fun cancelLeavesTheAccentAsItWas() = runComposeUiTest {
        val settings = showSettings()
        openCustom()
        setChannel("Green", 10)
        onNodeWithText("Cancel").performClick()

        onNodeWithText("Custom accent").assertDoesNotExist()
        assertEquals("Blue", settings().accent)
    }

    @Test
    fun saveStoresTheColourAndReopeningShowsIt() = runComposeUiTest {
        val settings = showSettings()
        openCustom()
        setChannel("Red", 200)
        setChannel("Green", 16)
        setChannel("Blue", 0)
        onNodeWithText("Save").performClick()

        assertEquals("#C81000", settings().accent)
        onNodeWithText("Custom accent").assertDoesNotExist()
        onNodeWithContentDescription("Custom").assertIsSelected()

        openCustom()
        assertEquals(200f, channel("Red"))
        assertEquals(16f, channel("Green"))
        assertEquals(0f, channel("Blue"))
        onNodeWithText("#C81000").assertExists()
    }

    @Test
    fun aColourTooFaintToReadIsShownAdapted() = runComposeUiTest {
        showSettings()
        openCustom()
        setChannel("Red", 255)
        setChannel("Green", 255)
        setChannel("Blue", 0)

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
}
