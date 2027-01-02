package com.ink.reader.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

enum class InkThemeMode(val label: String) {
    DARK("Oscuro"),
    AMOLED("AMOLED"),
    LIGHT("Claro"),
    SEPIA("Sepia")
}

private val InkDarkColors = darkColorScheme(
    primary = Color(0xFFFFFFFF),
    onPrimary = Color(0xFF0A0A0A),
    background = Color(0xFF0A0A0A),
    onBackground = Color(0xFFF5F5F5),
    surface = Color(0xFF131313),
    onSurface = Color(0xFFF5F5F5),
    surfaceVariant = Color(0xFF1C1C1C),
    onSurfaceVariant = Color(0xFF8A8A8A),
    outline = Color(0xFF242424)
)

private val InkAmoledColors = darkColorScheme(
    primary = Color(0xFFFFFFFF),
    onPrimary = Color(0xFF000000),
    background = Color(0xFF000000),
    onBackground = Color(0xFFF5F5F5),
    surface = Color(0xFF0A0A0A),
    onSurface = Color(0xFFF5F5F5),
    surfaceVariant = Color(0xFF141414),
    onSurfaceVariant = Color(0xFF8A8A8A),
    outline = Color(0xFF1F1F1F)
)

private val InkLightColors = lightColorScheme(
    primary = Color(0xFF0A0A0A),
    onPrimary = Color(0xFFFFFFFF),
    background = Color(0xFFFAFAFA),
    onBackground = Color(0xFF0A0A0A),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF0A0A0A),
    surfaceVariant = Color(0xFFF0F0F0),
    onSurfaceVariant = Color(0xFF6B6B6B),
    outline = Color(0xFFE5E5E5)
)

private val InkSepiaColors = lightColorScheme(
    primary = Color(0xFF3E2C1C),
    onPrimary = Color(0xFFF8F1E3),
    background = Color(0xFFF4ECD8),
    onBackground = Color(0xFF2B2118),
    surface = Color(0xFFEDE2C8),
    onSurface = Color(0xFF2B2118),
    surfaceVariant = Color(0xFFE3D5B6),
    onSurfaceVariant = Color(0xFF6E5A46),
    outline = Color(0xFFD5C4A1)
)

@Composable
fun InkTheme(
    themeMode: InkThemeMode = InkThemeMode.DARK,
    content: @Composable () -> Unit
) {
    val scheme = when (themeMode) {
        InkThemeMode.DARK -> InkDarkColors
        InkThemeMode.AMOLED -> InkAmoledColors
        InkThemeMode.LIGHT -> InkLightColors
        InkThemeMode.SEPIA -> InkSepiaColors
    }
    MaterialTheme(
        colorScheme = scheme,
        content = content
    )
}
