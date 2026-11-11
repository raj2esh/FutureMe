package app.futureme.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.futureme.data.prefs.ThemeMode

/** Design tokens beyond Material's scheme. */
class FmColors(
    val bgTop: Color, val bgBottom: Color, val glass: Color, val glassBorder: Color,
    val glow: Color, val accentA: Color, val accentB: Color, val muted: Color, val isDark: Boolean,
)

val LocalFm = staticCompositionLocalOf { darkFm }
val LocalReduceMotion = staticCompositionLocalOf { false }

private val warmWhite = Color(0xFFF6F0E4)
private val navy = Color(0xFF0B1026)
private val darkFm = FmColors(
    bgTop = Color(0xFF0B1026), bgBottom = Color(0xFF1A1442), glass = Color(0x1AFFFFFF), glassBorder = Color(0x33FFFFFF),
    glow = Color(0xFF8B7CF6), accentA = Color(0xFF8B7CF6), accentB = Color(0xFF6FA8FF), muted = Color(0xFFB8B4C9), isDark = true,
)
private val lightFm = FmColors(
    bgTop = Color(0xFFF8F5EF), bgBottom = Color(0xFFEAE8FA), glass = Color(0xB3FFFFFF), glassBorder = Color(0x33000000),
    glow = Color(0xFF6A5AE0), accentA = Color(0xFF6A5AE0), accentB = Color(0xFF3F7DE0), muted = Color(0xFF5E5B73), isDark = false,
)

private val darkScheme = darkColorScheme(
    primary = Color(0xFF9D90FA), onPrimary = Color(0xFF14103A), primaryContainer = Color(0xFF2B2468), onPrimaryContainer = warmWhite,
    secondary = Color(0xFF7DB2FF), onSecondary = Color(0xFF06193A), background = navy, onBackground = warmWhite,
    surface = Color(0xFF151A3D), onSurface = warmWhite, surfaceVariant = Color(0xFF1F2450), onSurfaceVariant = Color(0xFFC9C5DA),
    outline = Color(0xFF5B5F8F), error = Color(0xFFFFB4AB),
)
private val lightScheme = lightColorScheme(
    primary = Color(0xFF5B4BDB), onPrimary = Color.White, primaryContainer = Color(0xFFE4E0FF), onPrimaryContainer = Color(0xFF1B1550),
    secondary = Color(0xFF2F6AD0), background = Color(0xFFF8F5EF), onBackground = Color(0xFF1C1B2E),
    surface = Color.White, onSurface = Color(0xFF1C1B2E), surfaceVariant = Color(0xFFECE9F7), onSurfaceVariant = Color(0xFF4A4760),
    outline = Color(0xFF8A87A3), error = Color(0xFFBA1A1A),
)

private val serif = FontFamily.Serif
private val typography = Typography(
    displaySmall = TextStyle(fontFamily = serif, fontWeight = FontWeight.Medium, fontSize = 34.sp, lineHeight = 42.sp),
    headlineMedium = TextStyle(fontFamily = serif, fontWeight = FontWeight.Medium, fontSize = 28.sp, lineHeight = 36.sp),
    headlineSmall = TextStyle(fontFamily = serif, fontWeight = FontWeight.Medium, fontSize = 24.sp, lineHeight = 32.sp),
    titleLarge = TextStyle(fontFamily = serif, fontWeight = FontWeight.Medium, fontSize = 21.sp, lineHeight = 28.sp),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 21.sp),
    labelLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 14.sp),
    labelMedium = TextStyle(fontWeight = FontWeight.Medium, fontSize = 12.sp),
)

@Composable
fun FutureMeTheme(mode: ThemeMode, reduceMotion: Boolean, content: @Composable () -> Unit) {
    val dark = when (mode) { ThemeMode.SYSTEM -> isSystemInDarkTheme(); ThemeMode.DARK -> true; ThemeMode.LIGHT -> false }
    CompositionLocalProvider(LocalFm provides if (dark) darkFm else lightFm, LocalReduceMotion provides reduceMotion) {
        MaterialTheme(colorScheme = if (dark) darkScheme else lightScheme, typography = typography, content = content)
    }
}

/** Full-screen deep gradient with a soft glow: the app's signature backdrop. */
@Composable
fun FutureMeBackground(modifier: Modifier = Modifier.fillMaxSize(), content: @Composable () -> Unit) {
    val fm = LocalFm.current
    Box(
        modifier
            .background(Brush.verticalGradient(listOf(fm.bgTop, fm.bgBottom)))
            .drawBehind {
                drawCircle(
                    Brush.radialGradient(listOf(fm.glow.copy(alpha = if (fm.isDark) 0.22f else 0.14f), Color.Transparent), center = Offset(size.width * 0.85f, size.height * 0.05f), radius = size.width * 0.9f),
                    radius = size.width * 0.9f, center = Offset(size.width * 0.85f, size.height * 0.05f),
                )
            },
    ) { content() }
}

val CardShape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp)
