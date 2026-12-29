package com.suzhou.bussentinel.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val TransitBlue = Color(0xFF2563EB)
val Emerald = Color(0xFF10B981)
val AlertRed = Color(0xFFEF4444)
val Slate = Color(0xFF64748B)
val Ink = Color(0xFF0F172A)
val Panel = Color(0xFF111D36)
val Numerals = TextStyle(fontFeatureSettings = "tnum", fontWeight = FontWeight.Bold)

private val light = lightColorScheme(
    primary = TransitBlue, onPrimary = Color.White,
    primaryContainer = Color(0xFFE8F0FF), onPrimaryContainer = Color(0xFF194DAD),
    secondary = Color(0xFF047857), onSecondary = Color.White,
    secondaryContainer = Color(0xFFD9F8EC), onSecondaryContainer = Color(0xFF02543D),
    tertiary = Color(0xFF904400), tertiaryContainer = Color(0xFFFFF3DE),
    onTertiaryContainer = Color(0xFF864207), error = Color(0xFFBF2929),
    background = Color(0xFFF8FAFC), onBackground = Ink, surface = Color.White, onSurface = Ink,
    onSurfaceVariant = Color(0xFF52637A), surfaceVariant = Color(0xFFF0F4FA),
    surfaceContainer = Color(0xFFF0F4FA), outline = Slate, outlineVariant = Color(0xFFDFE6F0)
)
private val dark = darkColorScheme(
    primary = Color(0xFFA4C6FF), onPrimary = Color(0xFF082C72),
    primaryContainer = Color(0xFF1A3964), onPrimaryContainer = Color(0xFFCCDEFF),
    secondary = Color(0xFF57EAB4), onSecondary = Color(0xFF002E23),
    secondaryContainer = Color(0xFF103E35), onSecondaryContainer = Color(0xFF8AF7CE),
    tertiary = Color(0xFFFFC681), tertiaryContainer = Color(0xFF412F1C),
    onTertiaryContainer = Color(0xFFFFD59F), error = Color(0xFFFFA59F),
    background = Ink, onBackground = Color(0xFFF1F5F9), surface = Color(0xFF19253A),
    onSurface = Color(0xFFF1F5F9), onSurfaceVariant = Color(0xFFB6C4D8),
    surfaceVariant = Color(0xFF25334D), surfaceContainer = Color(0xFF25334D),
    outline = Color(0xFF92A3BA), outlineVariant = Color(0xFF34435D)
)

@Composable
fun SentinelTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) dark else light,
        shapes = Shapes(small = RoundedCornerShape(10.dp), medium = RoundedCornerShape(14.dp),
            large = RoundedCornerShape(20.dp)),
        typography = Typography(
            titleLarge = TextStyle(fontSize = 21.sp, lineHeight = 29.sp, fontWeight = FontWeight.Bold),
            titleMedium = TextStyle(fontSize = 17.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold),
            titleSmall = TextStyle(fontSize = 15.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
            bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 21.sp),
            bodySmall = TextStyle(fontSize = 13.sp, lineHeight = 19.sp),
            labelLarge = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold)
        ),
        content = content
    )
}
