package com.anotevoce.app.presentation.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val LightColorScheme = lightColorScheme(
    primary = CopperBrand,
    onPrimary = Color.White,
    secondary = GreenBrand,
    onSecondary = DarkBrand,
    background = LightBackground,
    onBackground = LightText,
    surface = LightSurface,
    onSurface = LightText,
    outline = LightLine
)

private val DarkColorScheme = darkColorScheme(
    primary = CopperBrand,
    onPrimary = Color.White,
    secondary = GreenBrand,
    onSecondary = DarkBrand,
    background = DarkBackground,
    onBackground = Color(0xFFF1EEE7),
    surface = DarkSurface,
    onSurface = Color(0xFFF1EEE7),
    outline = Color(0xFF373D38)
)

@Composable
fun AnoteVoceTheme(
    themePreference: String = "day",
    content: @Composable () -> Unit
) {
    val darkTheme = when (themePreference) {
        "night" -> true
        "day" -> false
        else -> isSystemInDarkTheme()
    }

    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme

    MaterialTheme(
        colorScheme = colorScheme,
        content = content
    )
}
