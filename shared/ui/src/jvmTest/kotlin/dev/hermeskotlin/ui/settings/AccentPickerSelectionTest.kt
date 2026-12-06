package dev.hermeskotlin.ui.settings

import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.hermeskotlin.designsystem.AccentPalette
import dev.hermeskotlin.designsystem.HermesTheme
import kotlin.test.Test
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class AccentPickerSelectionTest {
    @Test
    fun onlyTheSavedCustomColorIsSelectedAndPickerFitsAt360Dp() = runComposeUiTest {
        val custom = AccentPalette.named("#2F6BF5")
        setContent {
            HermesTheme {
                androidx.compose.foundation.layout.Box(Modifier.width(360.dp)) {
                    AccentPicker(custom, "#2F6BF5", {}, savedCustomAccent = custom)
                }
            }
        }

        onNodeWithContentDescription("Custom").assertIsSelected()
        val blue = onNodeWithContentDescription("Blue").getUnclippedBoundsInRoot()
        val customBounds = onNodeWithContentDescription("Custom").getUnclippedBoundsInRoot()
        onNodeWithContentDescription("Blue").assertIsNotSelected()
        assertTrue(blue.left < customBounds.left, "Custom should follow the presets")
    }
}
