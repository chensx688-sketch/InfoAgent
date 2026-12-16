package com.infoagent.ui.design

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.infoagent.ui.theme.WorkspaceTopDark

@Composable
fun FrostedBackground(content: @Composable () -> Unit) {
    val base = MaterialTheme.colorScheme.background
    val top = if (base.luminance() < 0.5f) WorkspaceTopDark else Color(0xFFEDF3FB)
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
        0f to top, 0.4f to base, 1f to base,
    ))) { content() }
}
