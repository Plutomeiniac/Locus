package app.locus.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** Design tokens. Warm neutral dark palette with a single brass accent; no gradients. */
object C {
    val bg = Color(0xFF0E0F11)
    val surface = Color(0xFF15171A)
    val surfaceHigh = Color(0xFF1C1F23)
    val surfaceHigher = Color(0xFF24282D)
    val hairline = Color(0xFF2A2E34)
    val text = Color(0xFFECE8E1)
    val textMuted = Color(0xFF9C978F)
    val textFaint = Color(0xFF6B6760)
    val accent = Color(0xFFD8B26E)
    val accentDim = Color(0xFF3A3122)
    val ok = Color(0xFF86B98C)
    val warn = Color(0xFFE2B455)
    val danger = Color(0xFFE07A66)
    val dangerDim = Color(0xFF3B231F)
    val info = Color(0xFF8FB3D9)
}

private val scheme = darkColorScheme(
    primary = C.accent, onPrimary = Color(0xFF1A140A), primaryContainer = C.accentDim, onPrimaryContainer = C.accent,
    secondary = C.textMuted, onSecondary = C.bg,
    background = C.bg, onBackground = C.text,
    surface = C.bg, onSurface = C.text, surfaceVariant = C.surfaceHigh, onSurfaceVariant = C.textMuted,
    surfaceContainerLowest = C.bg, surfaceContainerLow = C.surface, surfaceContainer = C.surface,
    surfaceContainerHigh = C.surfaceHigh, surfaceContainerHighest = C.surfaceHigher,
    outline = C.hairline, outlineVariant = C.hairline,
    error = C.danger, onError = Color(0xFF1A0A07), errorContainer = C.dangerDim, onErrorContainer = C.danger,
)

val Mono = FontFamily.Monospace

private val type = Typography(
    displaySmall = TextStyle(fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.5).sp),
    headlineSmall = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.2).sp),
    titleLarge = TextStyle(fontSize = 19.sp, lineHeight = 26.sp, fontWeight = FontWeight.Medium),
    titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium),
    titleSmall = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 21.sp),
    bodySmall = TextStyle(fontSize = 12.5.sp, lineHeight = 18.sp),
    labelLarge = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.1.sp),
    labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.3.sp),
    labelSmall = TextStyle(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.6.sp),
)

@Composable
fun LocusTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = scheme, typography = type, content = content)
