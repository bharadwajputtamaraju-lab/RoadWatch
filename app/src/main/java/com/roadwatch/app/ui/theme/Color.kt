package com.roadwatch.app.ui.theme

import androidx.compose.ui.graphics.Color

// Dark Mode — True OLED Pitch Black + High-Contrast Emerald Green
val TrueBlack = Color(0xFF000000)
val DarkSurface = Color(0xFF0A0D12)
val DarkSurfaceElevated = Color(0xFF121720)
val DarkBorder = Color(0xFF1F2733)

val SignalGreen = Color(0xFF00E676)
val SignalGreenSoft = Color(0xFF092A1B)
val DarkTextPrimary = Color(0xFFF5F8FC)
val DarkTextSecondary = Color(0xFF94A3B8)
val TextOnGreen = Color(0xFF03140A)

// Light Mode — Clean Modern Blue Primary + White-on-Blue
val RoadBlue = Color(0xFF1D63ED)
val RoadBlueContainer = Color(0xFFDBEAFE)
val RoadBlueOnContainer = Color(0xFF1E3A8A)
val RoadBlueSecondary = Color(0xFF0284C7)

val LightBg = Color(0xFFF6F8FC)
val PureWhite = Color(0xFFFFFFFF)
val LightSurfaceVariant = Color(0xFFEAF0F8)
val LightBorder = Color(0xFFD5DFEC)
val LightTextPrimary = Color(0xFF0F172A)
val LightTextSecondary = Color(0xFF475569)

// Shared semantic accents
val AlertCrimson = Color(0xFFFF3B30)
val AlertCrimsonDarkContainer = Color(0xFF3A0F0D)
val AlertCrimsonLightContainer = Color(0xFFFEE2E2)
val WarningAmber = Color(0xFFF59E0B)
val InfoCyanDark = Color(0xFF38BDF8)

// Backwards-compatible aliases used by HUD overlays over live camera video
val ObsidianBg = TrueBlack
val SlateSurface = DarkSurface
val SlateSurfaceVariant = DarkSurfaceElevated
val SlateBorder = DarkBorder
val TextPrimary = DarkTextPrimary
val TextSecondary = DarkTextSecondary
val TextOnAccent = TextOnGreen
