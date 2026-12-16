package com.afet.mesh.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * AfetMesh acil durum renk paleti: yüksek kontrastlı koyu arayüz ve
 * enkaz altı pil tasarrufu için saf AMOLED siyah renk sabitleri.
 */
object AfetColors {
    val BackgroundDark = Color(0xFF0B1016)
    val SurfaceCard = Color(0xFF141C26)
    val SurfaceElevated = Color(0xFF1C2735)
    val OledBlack = Color(0xFF000000)

    val EmergencyRed = Color(0xFFEF4444)
    val EmergencyRedDark = Color(0xFF991B1B)
    val EmergencyOrange = Color(0xFFF97316)

    val SafeEmerald = Color(0xFF10B981)
    val SafeEmeraldDark = Color(0xFF064E3B)

    val RescuerCyan = Color(0xFF38BDF8)
    val RescuerBlue = Color(0xFF0284C7)

    val WarningAmber = Color(0xFFF59E0B)
    val WarningAmberContainer = Color(0xFF451A03)

    val TextPrimary = Color(0xFFF1F5F9)
    val TextSecondary = Color(0xFF94A3B8)
    val OutlineSubtle = Color(0xFF2D3B4E)
}

private val EmergencyDarkColorScheme = darkColorScheme(
    primary = AfetColors.EmergencyRed,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF450A0A),
    onPrimaryContainer = Color(0xFFFEE2E2),
    secondary = AfetColors.RescuerCyan,
    onSecondary = Color(0xFF082F49),
    secondaryContainer = Color(0xFF0C4A6E),
    onSecondaryContainer = Color(0xFFE0F2FE),
    tertiary = AfetColors.SafeEmerald,
    onTertiary = Color(0xFF022C22),
    tertiaryContainer = AfetColors.SafeEmeraldDark,
    onTertiaryContainer = Color(0xFFD1FAE5),
    error = AfetColors.EmergencyRed,
    onError = Color.White,
    errorContainer = Color(0xFF7F1D1D),
    onErrorContainer = Color(0xFFFEE2E2),
    background = AfetColors.BackgroundDark,
    onBackground = AfetColors.TextPrimary,
    surface = AfetColors.SurfaceCard,
    onSurface = AfetColors.TextPrimary,
    surfaceVariant = AfetColors.SurfaceElevated,
    onSurfaceVariant = AfetColors.TextSecondary,
    outline = AfetColors.OutlineSubtle,
)

@Composable
fun AfetMeshTheme(
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = EmergencyDarkColorScheme,
        content = content,
    )
}
