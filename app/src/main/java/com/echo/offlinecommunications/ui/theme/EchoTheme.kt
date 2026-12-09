package com.echo.offlinecommunications.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object EchoColors {
    val BgMain = Color(0xFF080E13)
    val BgSecondary = Color(0xFF101E24)
    val BgElevated = Color(0xFF16272F)
    val BorderSubtle = Color(0xFF1E343E)
    val BorderActive = Color(0xFF335867)

    val Accent = Color(0xFF62E5A0)
    val AccentBright = Color(0xFF7CF5B5)
    val AccentDim = Color(0xFF1B4D36)

    val TextPrimary = Color(0xFFE2F5ED)
    val TextSecondary = Color(0xFF83969D)
    val TextMuted = Color(0xFF566870)

    val ReceivingBlue = Color(0xFF38BDF8)
    val ReceivingBlueDim = Color(0xFF123B52)

    val Warning = Color(0xFFF5B942)
    val WarningDim = Color(0xFF47330E)

    val Emergency = Color(0xFFF87171)
    val EmergencyDim = Color(0xFF4A1818)

    val OfflineGrey = Color(0xFF64748B)
}

private val EchoColorScheme = darkColorScheme(
    primary = EchoColors.Accent,
    onPrimary = EchoColors.BgMain,
    primaryContainer = EchoColors.AccentDim,
    onPrimaryContainer = EchoColors.TextPrimary,
    secondary = EchoColors.ReceivingBlue,
    onSecondary = EchoColors.BgMain,
    secondaryContainer = EchoColors.BgElevated,
    onSecondaryContainer = EchoColors.TextPrimary,
    tertiary = EchoColors.Warning,
    onTertiary = EchoColors.BgMain,
    background = EchoColors.BgMain,
    onBackground = EchoColors.TextPrimary,
    surface = EchoColors.BgSecondary,
    onSurface = EchoColors.TextPrimary,
    surfaceVariant = EchoColors.BgElevated,
    onSurfaceVariant = EchoColors.TextSecondary,
    outline = EchoColors.BorderSubtle,
    outlineVariant = EchoColors.BorderActive,
    error = EchoColors.Emergency,
    onError = EchoColors.BgMain,
    errorContainer = EchoColors.EmergencyDim,
    onErrorContainer = EchoColors.TextPrimary
)

val EchoTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 28.sp,
        letterSpacing = 1.2.sp,
        color = EchoColors.TextPrimary
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 22.sp,
        letterSpacing = 0.8.sp,
        color = EchoColors.TextPrimary
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        letterSpacing = 0.4.sp,
        color = EchoColors.TextPrimary
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        color = EchoColors.TextPrimary
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        color = EchoColors.TextSecondary
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        letterSpacing = 0.8.sp,
        color = EchoColors.TextPrimary
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        letterSpacing = 0.7.sp,
        color = EchoColors.TextSecondary
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 10.sp,
        letterSpacing = 0.6.sp,
        color = EchoColors.TextSecondary
    )
)

val EchoShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(6.dp),
    medium = RoundedCornerShape(8.dp),
    large = RoundedCornerShape(10.dp),
    extraLarge = RoundedCornerShape(14.dp)
)

@Composable
fun EchoTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = EchoColorScheme,
        typography = EchoTypography,
        shapes = EchoShapes,
        content = content
    )
}
