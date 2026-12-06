package dev.hermeskotlin.ui.assistant

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

internal actual fun supportsSmoothEdgeFalloff(): Boolean = true

@Composable
internal actual fun assistantEdgeShape(): Shape = RoundedCornerShape(36.dp)
