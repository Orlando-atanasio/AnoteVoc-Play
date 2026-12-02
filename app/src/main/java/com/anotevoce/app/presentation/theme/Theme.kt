package com.anotevoce.app.presentation.theme

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color as AndroidColor
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView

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

private val DEFAULT_LIGHT_NAV_DARK_SCRIM = AndroidColor.argb(0x80, 0x1b, 0x1b, 0x1b)

val LocalIsDarkTheme = compositionLocalOf { false }

internal tailrec fun Context.findComponentActivity(): ComponentActivity? = when (this) {
    is ComponentActivity -> this
    is ContextWrapper -> baseContext.findComponentActivity()
    else -> null
}

internal fun ComponentActivity.applyEdgeToEdgeSystemBars(isDarkBackground: Boolean) {
    enableEdgeToEdge(
        statusBarStyle = if (isDarkBackground) {
            SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        } else {
            SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
        },
        navigationBarStyle = if (isDarkBackground) {
            SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        } else {
            SystemBarStyle.light(AndroidColor.TRANSPARENT, DEFAULT_LIGHT_NAV_DARK_SCRIM)
        }
    )
}

@Composable
internal fun SystemBarAppearanceEffect(isDarkBackground: Boolean) {
    val view = LocalView.current
    if (!view.isInEditMode) {
        val activity = view.context.findComponentActivity()
        DisposableEffect(activity, isDarkBackground) {
            activity?.applyEdgeToEdgeSystemBars(isDarkBackground)
            onDispose {}
        }
    }
}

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

    SystemBarAppearanceEffect(isDarkBackground = darkTheme)

    CompositionLocalProvider(LocalIsDarkTheme provides darkTheme) {
        MaterialTheme(
            colorScheme = colorScheme,
            content = content
        )
    }
}
