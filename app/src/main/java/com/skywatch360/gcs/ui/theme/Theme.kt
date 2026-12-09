package com.skywatch360.gcs.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object Sw {
    val Background = Color(0xFF070B14)
    val Panel = Color(0xFF0D1422)
    val PanelRaised = Color(0xFF121B2D)
    val Border = Color(0xFF1F2B44)
    val Text = Color(0xFFE3EAF6)
    val TextDim = Color(0xFF8A97B1)
    /** Primary layout colour, rgb(155, 240, 11). */
    val Accent = Color(0xFF9BF00B)
    // Healthy-status green is kept distinctly bluer than the lime primary so the two are not confused.
    val Ok = Color(0xFF1FD39A)
    val Warn = Color(0xFFF5A623)
    val Critical = Color(0xFFFF4D4F)
    val Sim = Color(0xFFB36BFF)
}

private val Mono = FontFamily.Monospace

val SwTypography = Typography(
    titleMedium = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Sw.Text, letterSpacing = 1.sp),
    titleSmall = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Sw.TextDim, letterSpacing = 1.2.sp),
    bodyMedium = TextStyle(fontSize = 13.sp, color = Sw.Text),
    bodySmall = TextStyle(fontSize = 11.sp, color = Sw.TextDim),
    labelLarge = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp),
    labelSmall = TextStyle(fontSize = 10.sp, color = Sw.TextDim, letterSpacing = 0.8.sp),
    bodyLarge = TextStyle(fontSize = 14.sp, fontFamily = Mono, color = Sw.Text),
)

@Composable
fun SkyWatchTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Sw.Accent,
            background = Sw.Background,
            surface = Sw.Panel,
            surfaceVariant = Sw.PanelRaised,
            onSurface = Sw.Text,
            onBackground = Sw.Text,
            error = Sw.Critical,
            outline = Sw.Border,
        ),
        typography = SwTypography,
        content = content,
    )
}
