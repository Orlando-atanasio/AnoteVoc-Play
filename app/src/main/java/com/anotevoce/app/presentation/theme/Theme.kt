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
import androidx.core.view.WindowCompat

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

val LocalIsDarkTheme = compositionLocalOf { false }

internal tailrec fun Context.findComponentActivity(): ComponentActivity? = when (this) {
    is ComponentActivity -> this
    is ContextWrapper -> baseContext.findComponentActivity()
    else -> null
}

internal object EdgeToEdgeController {
    @Volatile
    internal var structuralSetupCount: Int = 0
        private set

    @Volatile
    internal var polarityUpdateCount: Int = 0
        private set

    @Volatile
    internal var polarityHistoryForTest: MutableList<Boolean>? = null

    internal fun resetTestTracking() {
        structuralSetupCount = 0
        polarityUpdateCount = 0
        polarityHistoryForTest = null
    }

    internal fun setupWindowOnce(activity: ComponentActivity) {
        structuralSetupCount++
        activity.enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(
                lightScrim = AndroidColor.TRANSPARENT,
                darkScrim = AndroidColor.TRANSPARENT
            ),
            navigationBarStyle = SystemBarStyle.auto(
                lightScrim = AndroidColor.TRANSPARENT,
                darkScrim = AndroidColor.TRANSPARENT
            )
        )
    }

    internal fun updateSystemBarIconPolarity(
        activity: ComponentActivity,
        isDarkBackground: Boolean
    ) {
        polarityUpdateCount++
        polarityHistoryForTest?.add(isDarkBackground)
        val window = activity.window ?: return
        val insetsController = WindowCompat.getInsetsController(window, window.decorView)
        val useDarkIcons = !isDarkBackground
        insetsController.isAppearanceLightStatusBars = useDarkIcons
        insetsController.isAppearanceLightNavigationBars = useDarkIcons
    }
}

internal fun ComponentActivity.setupEdgeToEdgeWindow() {
    EdgeToEdgeController.setupWindowOnce(this)
}

internal fun ComponentActivity.applyEdgeToEdgeSystemBars(isDarkBackground: Boolean) {
    EdgeToEdgeController.updateSystemBarIconPolarity(this, isDarkBackground)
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
