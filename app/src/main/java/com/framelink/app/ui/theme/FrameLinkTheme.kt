package com.framelink.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val BgDeep = Color(0xFF080C16)
val BgMid = Color(0xFF0F172A)
val SurfaceCard = Color(0xFF141C2E)
val SurfaceElevated = Color(0xFF1B253A)
val BorderSubtle = Color(0xFF2D3A52)
val BrandOrangeLight = Color(0xFFFF9A7A)
val BrandOrange = Color(0xFFFF5A2A)
val AccentCyan = Color(0xFF38BDF8)
val AccentCyanDim = Color(0xFF132C3B)
val AccentIndigo = Color(0xFF6366F1)
val StatusGreen = Color(0xFF22C55E)
val StatusAmber = Color(0xFFF59E0B)
val StatusRed = Color(0xFFEF4444)
val TextPrimary = Color(0xFFF1F5F9)
val TextSecondary = Color(0xFF94A3B8)

private val FrameLinkColorScheme = darkColorScheme(
    primary = AccentCyan,
    onPrimary = Color(0xFF04131C),
    secondary = StatusGreen,
    onSecondary = Color(0xFF041A0C),
    background = BgDeep,
    onBackground = TextPrimary,
    surface = SurfaceCard,
    onSurface = TextPrimary,
    surfaceVariant = SurfaceElevated,
    onSurfaceVariant = TextSecondary,
    outline = BorderSubtle,
    error = StatusRed,
    onError = Color.White
)

@Composable
fun FrameLinkTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = FrameLinkColorScheme,
        content = content
    )
}
