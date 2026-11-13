package com.github.mytv.dv.feature.settings

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val CinemaDarkColorScheme = darkColorScheme(
    primary = Color(0xFFFE2C55),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFF3E1220),
    onPrimaryContainer = Color(0xFFFFD9DF),
    secondary = Color(0xFF25F4EE),
    onSecondary = Color(0xFF00201F),
    secondaryContainer = Color(0xFF103036),
    onSecondaryContainer = Color(0xFFB8FAF7),
    tertiary = Color(0xFFFFB84D),
    onTertiary = Color(0xFF2A1700),
    tertiaryContainer = Color(0xFF3A260C),
    onTertiaryContainer = Color(0xFFFFE1B5),
    background = Color(0xFF0B0D12),
    onBackground = Color(0xFFF3F5FA),
    surface = Color(0xFF151922),
    onSurface = Color(0xFFF3F5FA),
    surfaceVariant = Color(0xFF1D2230),
    onSurfaceVariant = Color(0xFFA8B3C8),
    outline = Color(0xFF2A3142),
    outlineVariant = Color(0xFF1E2433),
    error = Color(0xFFFF5C70),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFF3D141C),
    onErrorContainer = Color(0xFFFFDAD8),
    scrim = Color(0xCC05070A),
)

internal val CinemaLightColorScheme = lightColorScheme(
    primary = Color(0xFFE01E48),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFFFD9DF),
    onPrimaryContainer = Color(0xFF3E0012),
    secondary = Color(0xFF007A77),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFB5F2EF),
    onSecondaryContainer = Color(0xFF00201F),
    tertiary = Color(0xFF9C5D00),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFFDEA8),
    onTertiaryContainer = Color(0xFF2A1700),
    background = Color(0xFFF4F6FB),
    onBackground = Color(0xFF121620),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF121620),
    surfaceVariant = Color(0xFFE9EDF6),
    onSurfaceVariant = Color(0xFF4B5568),
    outline = Color(0xFFCBD3E3),
    outlineVariant = Color(0xFFDDE3EF),
    error = Color(0xFFC62839),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD8),
    onErrorContainer = Color(0xFF410006),
    scrim = Color(0x990B0D12),
)

private val CinemaTypography = Typography(
    displaySmall = TextStyle(
        fontSize = 36.sp,
        lineHeight = 44.sp,
        fontWeight = FontWeight.ExtraBold,
        letterSpacing = 0.sp,
    ),
    headlineMedium = TextStyle(
        fontSize = 28.sp,
        lineHeight = 36.sp,
        fontWeight = FontWeight.Bold,
    ),
    headlineSmall = TextStyle(
        fontSize = 24.sp,
        lineHeight = 32.sp,
        fontWeight = FontWeight.Bold,
    ),
    titleLarge = TextStyle(
        fontSize = 20.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    titleSmall = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    bodyLarge = TextStyle(
        fontSize = 16.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.Normal,
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal,
    ),
    bodySmall = TextStyle(
        fontSize = 12.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Normal,
    ),
    labelLarge = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
    ),
)

private val CinemaShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

@Composable
fun ApplicationTheme(settings: AppearanceSettings, content: @Composable () -> Unit) {
    val isDark = settings.themeMode.isDarkTheme(isSystemInDarkTheme())
    val scheme = if (settings.isDynamicColorEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        if (isDark) dynamicDarkColorScheme(LocalContext.current) else dynamicLightColorScheme(LocalContext.current)
    } else if (isDark) {
        CinemaDarkColorScheme
    } else {
        CinemaLightColorScheme
    }
    MaterialTheme(
        colorScheme = scheme,
        typography = CinemaTypography,
        shapes = CinemaShapes,
        content = content,
    )
}
