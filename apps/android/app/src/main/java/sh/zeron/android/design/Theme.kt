package sh.zeron.android.design

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp

private val ZeronLight = lightColorScheme(
    primary = Color(0xFF6F4BB8),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE8DEFA),
    onPrimaryContainer = Color(0xFF2B1A57),
    inversePrimary = Color(0xFFA277FF),
    secondary = Color(0xFF544B70),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE8E2F5),
    onSecondaryContainer = Color(0xFF2D2640),
    tertiary = Color(0xFF7C5CFF),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFE3DCFF),
    onTertiaryContainer = Color(0xFF23135F),
    background = Color(0xFFF5F2FA),
    onBackground = Color(0xFF2D2640),
    surface = Color(0xFFF5F2FA),
    onSurface = Color(0xFF2D2640),
    surfaceVariant = Color(0xFFEAE3F7),
    onSurfaceVariant = Color(0xFF544B70),
    surfaceTint = Color(0xFF6F4BB8),
    surfaceBright = Color(0xFFFFFFFF),
    surfaceDim = Color(0xFFE2D8F5),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFBF9FD),
    surfaceContainer = Color(0xFFEFEAF8),
    surfaceContainerHigh = Color(0xFFE8E2F5),
    surfaceContainerHighest = Color(0xFFE2D8F5),
    outline = Color(0xFF8A7FA8),
    outlineVariant = Color(0xFFE2D8F5),
    error = Color(0xFFB3261E),
    onError = Color.White,
    errorContainer = Color(0xFFF9DEDC),
    onErrorContainer = Color(0xFF5F1111),
    inverseSurface = Color(0xFF2D2640),
    inverseOnSurface = Color(0xFFF5F2FA),
    scrim = Color.Black,
)

private val ZeronDark = darkColorScheme(
    primary = Color(0xFFA277FF),
    onPrimary = Color(0xFF1A0B3D),
    primaryContainer = Color(0xFF2D2640),
    onPrimaryContainer = Color(0xFFEDECEE),
    inversePrimary = Color(0xFF6F4BB8),
    secondary = Color(0xFFC9C5D6),
    onSecondary = Color(0xFF2D2640),
    secondaryContainer = Color(0xFF1D172C),
    onSecondaryContainer = Color(0xFFEDECEE),
    tertiary = Color(0xFFC4A5FF),
    onTertiary = Color(0xFF2B1A57),
    tertiaryContainer = Color(0xFF3B3157),
    onTertiaryContainer = Color(0xFFEDECEE),
    background = Color(0xFF000000),
    onBackground = Color(0xFFEDECEE),
    surface = Color(0xFF000000),
    onSurface = Color(0xFFEDECEE),
    surfaceVariant = Color(0xFF1A1426),
    onSurfaceVariant = Color(0xFFC9C5D6),
    surfaceTint = Color(0xFFA277FF),
    surfaceBright = Color(0xFF2D2640),
    surfaceDim = Color(0xFF000000),
    surfaceContainerLowest = Color(0xFF000000),
    surfaceContainerLow = Color(0xFF0D0B14),
    surfaceContainer = Color(0xFF130F1D),
    surfaceContainerHigh = Color(0xFF1A1426),
    surfaceContainerHighest = Color(0xFF221A33),
    outline = Color(0xFF8B869E),
    outlineVariant = Color(0xFF2D2640),
    error = Color(0xFFFF6767),
    onError = Color(0xFF3A0A0C),
    errorContainer = Color(0xFF2D1214),
    onErrorContainer = Color(0xFFFFDAD9),
    inverseSurface = Color(0xFFEDECEE),
    inverseOnSurface = Color(0xFF0D0B14),
    scrim = Color.Black,
)

val Geist: FontFamily by lazy {
    FontFamily(
    Font("Geist.ttf", LocalAssets.manager, FontWeight.Normal),
    Font("Geist-Medium.ttf", LocalAssets.manager, FontWeight.Medium),
    Font("Geist-SemiBold.ttf", LocalAssets.manager, FontWeight.SemiBold),
    Font("Geist-Bold.ttf", LocalAssets.manager, FontWeight.Bold),
    Font("Geist-Italic.ttf", LocalAssets.manager, FontWeight.Normal, FontStyle.Italic),
    )
}

val GeistMono: FontFamily by lazy {
    FontFamily(
    Font("GeistMono.ttf", LocalAssets.manager, FontWeight.Normal),
    Font("GeistMono-Medium.ttf", LocalAssets.manager, FontWeight.Medium),
    Font("GeistMono-SemiBold.ttf", LocalAssets.manager, FontWeight.SemiBold),
    )
}

object LocalAssets {
    lateinit var manager: android.content.res.AssetManager
}

private fun TextStyle.geist() = copy(fontFamily = Geist)

private fun zeronTypography(): Typography {
    val base = Typography()
    fun TextStyle.w(weight: FontWeight, tracking: Float? = null) =
        geist().copy(fontWeight = weight, letterSpacing = tracking?.sp ?: letterSpacing)
    return Typography(
        displayLarge = base.displayLarge.w(FontWeight.SemiBold, -1.5f),
        displayMedium = base.displayMedium.w(FontWeight.SemiBold, -1.2f),
        displaySmall = base.displaySmall.w(FontWeight.SemiBold, -1f),
        headlineLarge = base.headlineLarge.w(FontWeight.SemiBold, -0.6f),
        headlineMedium = base.headlineMedium.w(FontWeight.SemiBold, -0.4f),
        headlineSmall = base.headlineSmall.w(FontWeight.SemiBold, -0.3f),
        titleLarge = base.titleLarge.w(FontWeight.SemiBold, -0.2f),
        titleMedium = base.titleMedium.w(FontWeight.Medium),
        titleSmall = base.titleSmall.w(FontWeight.Medium),
        bodyLarge = base.bodyLarge.geist().copy(fontSize = 15.sp, lineHeight = 22.sp, letterSpacing = 0.sp),
        bodyMedium = base.bodyMedium.geist().copy(letterSpacing = 0.sp),
        bodySmall = base.bodySmall.geist().copy(letterSpacing = 0.sp),
        labelLarge = base.labelLarge.w(FontWeight.Medium, 0f),
        labelMedium = base.labelMedium.w(FontWeight.Medium, 0f),
        labelSmall = base.labelSmall.w(FontWeight.Medium, 0f),
        displayLargeEmphasized = base.displayLarge.w(FontWeight.Bold, -1.5f),
        displayMediumEmphasized = base.displayMedium.w(FontWeight.Bold, -1.2f),
        displaySmallEmphasized = base.displaySmall.w(FontWeight.Bold, -1f),
        headlineLargeEmphasized = base.headlineLarge.w(FontWeight.Bold, -0.6f),
        headlineMediumEmphasized = base.headlineMedium.w(FontWeight.Bold, -0.4f),
        headlineSmallEmphasized = base.headlineSmall.w(FontWeight.Bold, -0.3f),
        titleLargeEmphasized = base.titleLarge.w(FontWeight.Bold, -0.2f),
        titleMediumEmphasized = base.titleMedium.w(FontWeight.SemiBold),
        titleSmallEmphasized = base.titleSmall.w(FontWeight.SemiBold),
        bodyLargeEmphasized = base.bodyLarge.w(FontWeight.Medium, 0f).copy(fontSize = 15.sp, lineHeight = 22.sp),
        bodyMediumEmphasized = base.bodyMedium.w(FontWeight.Medium, 0f),
        bodySmallEmphasized = base.bodySmall.w(FontWeight.Medium, 0f),
        labelLargeEmphasized = base.labelLarge.w(FontWeight.SemiBold, 0f),
        labelMediumEmphasized = base.labelMedium.w(FontWeight.SemiBold, 0f),
        labelSmallEmphasized = base.labelSmall.w(FontWeight.SemiBold, 0f),
    )
}

private val shapes = androidx.compose.material3.Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(10.dp),
    large = RoundedCornerShape(12.dp),
    extraLarge = RoundedCornerShape(18.dp),
)

enum class ThemeMode { System, Light, Dark }

data class Appearance(val mode: ThemeMode = ThemeMode.System, val dynamicColor: Boolean = false)

val LocalDarkTheme = staticCompositionLocalOf { false }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ZeronTheme(appearance: Appearance = Appearance(), content: @Composable () -> Unit) {
    val dark = when (appearance.mode) {
        ThemeMode.System -> isSystemInDarkTheme()
        ThemeMode.Light -> false
        ThemeMode.Dark -> true
    }
    val context = LocalContext.current
    val scheme: ColorScheme = when {
        appearance.dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> ZeronDark
        else -> ZeronLight
    }
    val typography = remember { zeronTypography() }
    CompositionLocalProvider(LocalDarkTheme provides dark) {
        MaterialExpressiveTheme(
            colorScheme = scheme,
            motionScheme = MotionScheme.standard(),
            shapes = shapes,
            typography = typography,
            content = content,
        )
    }
}
