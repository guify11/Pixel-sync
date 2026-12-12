package com.example.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val DarkColorScheme = darkColorScheme(
    primary = PulseCoralDark,
    onPrimary = Color(0xFF3E0010),
    primaryContainer = PulseCoralContainerDark,
    onPrimaryContainer = Color(0xFFFFD9DF),
    secondary = SyncEmeraldDark,
    onSecondary = Color(0xFF002116),
    secondaryContainer = SyncEmeraldContainerDark,
    onSecondaryContainer = Color(0xFFA7F3D0),
    tertiary = BatteryAmberDark,
    onTertiary = Color(0xFF2B1800),
    tertiaryContainer = BatteryAmberContainerDark,
    onTertiaryContainer = Color(0xFFFDE68A),
    background = ObsidianBackground,
    onBackground = ObsidianOnSurface,
    surface = ObsidianSurface,
    onSurface = ObsidianOnSurface,
    surfaceVariant = ObsidianSurfaceHigh,
    onSurfaceVariant = ObsidianOnSurfaceVariant,
    surfaceContainerLow = ObsidianSurface,
    surfaceContainer = ObsidianSurfaceHigh,
    outline = ObsidianOutline
)

private val LightColorScheme = lightColorScheme(
    primary = PulseCoral,
    onPrimary = Color.White,
    primaryContainer = PulseCoralContainerLight,
    onPrimaryContainer = Color(0xFF410011),
    secondary = SyncEmerald,
    onSecondary = Color.White,
    secondaryContainer = SyncEmeraldContainerLight,
    onSecondaryContainer = Color(0xFF064E3B),
    tertiary = BatteryAmber,
    onTertiary = Color.White,
    tertiaryContainer = BatteryAmberContainerLight,
    onTertiaryContainer = Color(0xFF451A03),
    background = PorcelainBackground,
    onBackground = PorcelainOnSurface,
    surface = PorcelainSurface,
    onSurface = PorcelainOnSurface,
    surfaceVariant = PorcelainSurfaceHigh,
    onSurfaceVariant = PorcelainOnSurfaceVariant,
    surfaceContainerLow = PorcelainSurface,
    surfaceContainer = PorcelainSurfaceHigh,
    outline = PorcelainOutline
)

@Composable
fun PulseBridgeTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColorScheme
        else -> LightColorScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = PulseBridgeTypography,
        content = content
    )
}
