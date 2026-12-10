package com.magflow.android.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object CinemaPalette {
    val Background = Color(0xFF0A0C10)
    val Surface = Color(0xFF12161F)
    val SurfaceElevated = Color(0xFF191F2C)
    val Border = Color(0xFF252D3D)
    val AccentBlue = Color(0xFF3B82F6)
    val AccentBlueSoft = Color(0xFF1E3A5F)
    val AccentEmerald = Color(0xFF10B981)
    val AccentAmber = Color(0xFFF59E0B)
    val AccentPurple = Color(0xFF8B5CF6)
    val TextPrimary = Color(0xFFF3F6FC)
    val TextSecondary = Color(0xFF94A3B8)
    val Danger = Color(0xFFEF4444)
}

private val CinemaDarkColors = darkColorScheme(
    primary = CinemaPalette.AccentBlue,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF172554),
    onPrimaryContainer = Color(0xFFBFDBFE),
    secondary = CinemaPalette.AccentEmerald,
    onSecondary = Color(0xFF022C22),
    secondaryContainer = Color(0xFF1E293B),
    onSecondaryContainer = Color(0xFFE2E8F0),
    tertiary = CinemaPalette.AccentAmber,
    background = CinemaPalette.Background,
    onBackground = CinemaPalette.TextPrimary,
    surface = CinemaPalette.Surface,
    onSurface = CinemaPalette.TextPrimary,
    surfaceVariant = CinemaPalette.SurfaceElevated,
    onSurfaceVariant = CinemaPalette.TextSecondary,
    outline = CinemaPalette.Border,
    outlineVariant = Color(0xFF1E2534),
    error = CinemaPalette.Danger,
    onError = Color.White,
    errorContainer = Color(0xFF3F1519),
    onErrorContainer = Color(0xFFFCA5A5)
)

private val CinemaTypography = Typography(
    headlineSmall = TextStyle(
        fontSize = 22.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.3).sp
    ),
    titleLarge = TextStyle(
        fontSize = 20.sp,
        lineHeight = 26.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.2).sp
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.SemiBold
    ),
    titleSmall = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.SemiBold
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal
    ),
    bodySmall = TextStyle(
        fontSize = 12.sp,
        lineHeight = 17.sp,
        fontWeight = FontWeight.Normal
    ),
    labelLarge = TextStyle(
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.SemiBold
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium
    ),
    labelSmall = TextStyle(
        fontSize = 11.sp,
        lineHeight = 14.sp,
        fontWeight = FontWeight.Medium
    )
)

@Composable
fun MagFlowTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = CinemaDarkColors,
        typography = CinemaTypography,
        content = content
    )
}
