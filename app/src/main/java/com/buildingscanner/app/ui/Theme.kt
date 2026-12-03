package com.buildingscanner.app.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.buildingscanner.app.App

private val Amber = Color(0xFFFFC233)

private val DarkColors = darkColorScheme(
    primary = Amber,
    onPrimary = Color(0xFF1B1B1B),
    primaryContainer = Color(0xFF4A3A0A),
    onPrimaryContainer = Color(0xFFFFE6A6),
    secondary = Color(0xFF7FB6FF),
    background = Color(0xFF14171C),
    surface = Color(0xFF14171C),
    surfaceVariant = Color(0xFF242A33),
    surfaceContainer = Color(0xFF1C2027),
    surfaceContainerHigh = Color(0xFF242A33),
    surfaceContainerHighest = Color(0xFF2C333D),
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF8A6500),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFE6A6),
    onPrimaryContainer = Color(0xFF2B1F00),
    secondary = Color(0xFF2F6BC2),
)

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors, content = content)
}

val Context.app: App get() = applicationContext as App

fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}
