package dev.hermeskotlin.ui.settings

import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.hermeskotlin.designsystem.AccentPalette
import dev.hermeskotlin.designsystem.HermesTheme
import dev.hermeskotlin.ui.DesktopSystemAccent
import kotlin.test.Test
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class AccentPickerSelectionTest {
    @Test
    fun unavailableDesktopSystemAccentHidesTheChoice() = runComposeUiTest {
        DesktopSystemAccent.publish(null)
        setContent {
            HermesTheme {
                androidx.compose.foundation.layout.Box(Modifier.width(360.dp)) {
                    AccentPicker(AccentPalette.Blue, "System", {})
                }
            }
        }

        onNodeWithContentDescription("System").assertDoesNotExist()
    }

    @Test
    fun identicalSystemAndCustomColorsSelectOnlyTheStoredIdentityAndFitAt360Dp() = runComposeUiTest {
        val custom = AccentPalette.custom(Color(0xFF2F6BF5))
        setContent {
            HermesTheme {
                androidx.compose.foundation.layout.Box(Modifier.width(360.dp)) {
                    AccentPicker(custom, "System", {}, systemPaletteOverride = custom)
                }
            }
        }

        onNodeWithContentDescription("System").assertIsSelected()
        onNodeWithContentDescription("Custom").assertIsNotSelected()
        val system = onNodeWithContentDescription("System").getUnclippedBoundsInRoot()
        val blue = onNodeWithContentDescription("Blue").getUnclippedBoundsInRoot()
        val customBounds = onNodeWithContentDescription("Custom").getUnclippedBoundsInRoot()
        assertTrue(system.left < blue.left, "System should precede the presets")
        assertTrue(blue.left < customBounds.left, "Custom should follow the presets")
        assertTrue(system.right <= customBounds.left || system.bottom < customBounds.top, "Endpoint targets should not overlap")
    }
}
