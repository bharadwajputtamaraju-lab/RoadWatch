package com.roadwatch.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.roadwatch.app.domain.model.ThemeMode

private val RoadWatchDarkColorScheme = darkColorScheme(
    primary = SignalGreen,
    onPrimary = TextOnGreen,
    primaryContainer = SignalGreenSoft,
    onPrimaryContainer = SignalGreen,
    secondary = InfoCyanDark,
    onSecondary = TrueBlack,
    secondaryContainer = DarkSurfaceElevated,
    onSecondaryContainer = DarkTextPrimary,
    tertiary = WarningAmber,
    onTertiary = TrueBlack,
    error = AlertCrimson,
    onError = Color.White,
    errorContainer = AlertCrimsonDarkContainer,
    onErrorContainer = AlertCrimson,
    background = TrueBlack,
    onBackground = DarkTextPrimary,
    surface = DarkSurface,
    onSurface = DarkTextPrimary,
    surfaceVariant = DarkSurfaceElevated,
    onSurfaceVariant = DarkTextSecondary,
    outline = DarkBorder
)

private val RoadWatchLightColorScheme = lightColorScheme(
    primary = RoadBlue,
    onPrimary = PureWhite,
    primaryContainer = RoadBlueContainer,
    onPrimaryContainer = RoadBlueOnContainer,
    secondary = RoadBlueSecondary,
    onSecondary = PureWhite,
    secondaryContainer = LightSurfaceVariant,
    onSecondaryContainer = LightTextPrimary,
    tertiary = Color(0xFFD97706),
    onTertiary = PureWhite,
    error = AlertCrimson,
    onError = PureWhite,
    errorContainer = AlertCrimsonLightContainer,
    onErrorContainer = Color(0xFF991B1B),
    background = LightBg,
    onBackground = LightTextPrimary,
    surface = PureWhite,
    onSurface = LightTextPrimary,
    surfaceVariant = LightSurfaceVariant,
    onSurfaceVariant = LightTextSecondary,
    outline = LightBorder
)

@Composable
fun isRoadWatchDark(
    themeMode: ThemeMode
): Boolean = when (themeMode) {
    ThemeMode.DARK -> true
    ThemeMode.LIGHT -> false
    ThemeMode.SYSTEM -> isSystemInDarkTheme()
}

@Composable
fun RoadWatchTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    content: @Composable () -> Unit
) {
    val useDark = isRoadWatchDark(themeMode)

    MaterialTheme(
        colorScheme = if (useDark) RoadWatchDarkColorScheme else RoadWatchLightColorScheme,
        typography = RoadWatchTypography,
        content = content
    )
}
