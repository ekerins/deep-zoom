package com.ekerins.deepzoom.ui

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.mandatorySystemGestures
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.tappableElement
import androidx.compose.foundation.layout.union
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

val Accent = Color(0xFF4DD0C8)
val AccentWarm = Color(0xFFFFC46B)
val Background = Color(0xFF0B0F14)
val SurfaceColor = Color(0xFF151B23)
val SurfaceHigh = Color(0xFF1E2630)
val TextPrimary = Color(0xFFE8EEF2)
val TextSecondary = Color(0xFF9AA8B4)

private val colors = darkColorScheme(
    primary = Accent,
    onPrimary = Color(0xFF00201E),
    secondary = AccentWarm,
    onSecondary = Color(0xFF2A1800),
    background = Background,
    onBackground = TextPrimary,
    surface = SurfaceColor,
    onSurface = TextPrimary,
    surfaceVariant = SurfaceHigh,
    onSurfaceVariant = TextSecondary,
    surfaceContainer = SurfaceColor,
    surfaceContainerHigh = SurfaceHigh,
    surfaceContainerHighest = SurfaceHigh,
    error = Color(0xFFFF8A80),
)

@Composable
fun DeepZoomTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colors) {
        // Root surface sets light content colour for every screen, including full-screen ones.
        Surface(Modifier.fillMaxSize(), color = Background, contentColor = TextPrimary) {
            content()
        }
    }
}

/**
 * The bottom of the screen that buttons must stay clear of: the navigation bar,
 * a tablet's taskbar, or the gesture area, whichever is tallest. Some tablets
 * report their taskbar only as a tappable element or gesture area.
 */
val WindowInsets.Companion.safeBottom: WindowInsets
    @Composable get() = WindowInsets.navigationBars
        .union(WindowInsets.tappableElement)
        .union(WindowInsets.mandatorySystemGestures)
        .only(WindowInsetsSides.Bottom)
