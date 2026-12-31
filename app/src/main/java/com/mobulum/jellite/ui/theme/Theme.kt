package com.mobulum.jellite.ui.theme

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

private val Cobalt = Color(0xFF38BDF8)
private val Emerald = Color(0xFF10B981)
private val DeepNavy = Color(0xFF090E1A)
private val CardNavy = Color(0xFF111A2E)

private val DarkColors = darkColorScheme(
    primary = Cobalt,
    onPrimary = Color(0xFF031B2A),
    secondary = Emerald,
    onSecondary = Color(0xFF032318),
    background = DeepNavy,
    onBackground = Color(0xFFE6EEF9),
    surface = DeepNavy,
    onSurface = Color(0xFFE6EEF9),
    surfaceVariant = CardNavy,
    onSurfaceVariant = Color(0xFF9EB0CC),
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF0284C7),
    onPrimary = Color.White,
    secondary = Color(0xFF059669),
    onSecondary = Color.White,
    background = Color(0xFFF5F8FC),
    onBackground = Color(0xFF0F172A),
    surface = Color.White,
    onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFE6EEF7),
    onSurfaceVariant = Color(0xFF475569),
)

@Composable
fun JelliteTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val scheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val ctx = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        }
        darkTheme -> DarkColors
        else -> LightColors
    }
    MaterialTheme(colorScheme = scheme, content = content)
}
