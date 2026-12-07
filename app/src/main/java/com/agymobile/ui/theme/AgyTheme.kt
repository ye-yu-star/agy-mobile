package com.agymobile.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

@Immutable
data class AgySemanticColors(
    val codeSurface: Color,
    val codeBorder: Color,
    val codeText: Color,
    val userBubbleContainer: Color,
    val userBubbleContent: Color,
    val agentCardContainer: Color,
    val agentCardBorder: Color,
    val thinkingContainer: Color,
    val thinkingBorder: Color,
    val thinkingAccent: Color,
    val toolContainer: Color,
    val toolBorder: Color,
    val cacheHitGoodContainer: Color,
    val cacheHitGoodText: Color,
    val warningContainer: Color,
    val warningText: Color,
    val dangerContainer: Color,
    val dangerText: Color,
    val streamingAccent: Color,
    val subtleDivider: Color,
)

/**
 * Stitch taste-design calibrated Dark Palette:
 * Precision Zinc/Slate neutral hierarchy (never pure #000000) with a single restrained
 * Mineral Teal accent (saturation < 80%).
 */
private val DarkSemanticColors = AgySemanticColors(
    codeSurface = Color(0xFF0C0C0F),
    codeBorder = Color(0xFF27272A),
    codeText = Color(0xFFE4E4E7),
    userBubbleContainer = Color(0xFF133430),
    userBubbleContent = Color(0xFFE6FFFA),
    agentCardContainer = Color(0xFF16161A),
    agentCardBorder = Color(0xFF27272A),
    thinkingContainer = Color(0xFF131317),
    thinkingBorder = Color(0xFF2A2A32),
    thinkingAccent = Color(0xFFA1A1AA),
    toolContainer = Color(0xFF121518),
    toolBorder = Color(0xFF252D33),
    cacheHitGoodContainer = Color(0xFF0F2E26),
    cacheHitGoodText = Color(0xFF5EEAD4),
    warningContainer = Color(0xFF2E210A),
    warningText = Color(0xFFF59E0B),
    dangerContainer = Color(0xFF351417),
    dangerText = Color(0xFFF87171),
    streamingAccent = Color(0xFF2DD4BF),
    subtleDivider = Color(0xFF232328),
)

/**
 * Stitch taste-design calibrated Light Palette:
 * Clean architectural Alabaster/Zinc neutrals with a single Mineral Teal accent.
 */
private val LightSemanticColors = AgySemanticColors(
    codeSurface = Color(0xFFF4F4F5),
    codeBorder = Color(0xFFE4E4E7),
    codeText = Color(0xFF18181B),
    userBubbleContainer = Color(0xFF0F766E),
    userBubbleContent = Color(0xFFFFFFFF),
    agentCardContainer = Color(0xFFFFFFFF),
    agentCardBorder = Color(0xFFE4E4E7),
    thinkingContainer = Color(0xFFF8F8FA),
    thinkingBorder = Color(0xFFE4E4E7),
    thinkingAccent = Color(0xFF52525B),
    toolContainer = Color(0xFFF5F7F8),
    toolBorder = Color(0xFFDCE3E6),
    cacheHitGoodContainer = Color(0xFFCCFBF1),
    cacheHitGoodText = Color(0xFF0F766E),
    warningContainer = Color(0xFFFEF3C7),
    warningText = Color(0xFFB45309),
    dangerContainer = Color(0xFFFEE2E2),
    dangerText = Color(0xFFB91C1C),
    streamingAccent = Color(0xFF0F766E),
    subtleDivider = Color(0xFFE4E4E7),
)

val LocalAgySemanticColors = staticCompositionLocalOf { DarkSemanticColors }

private val AgyDarkColorScheme = darkColorScheme(
    primary = Color(0xFF2DD4BF),
    onPrimary = Color(0xFF042F2E),
    primaryContainer = Color(0xFF113532),
    onPrimaryContainer = Color(0xFFCCFBF1),
    secondary = Color(0xFF94A3B8),
    onSecondary = Color(0xFF0F172A),
    secondaryContainer = Color(0xFF1E242C),
    onSecondaryContainer = Color(0xFFE2E8F0),
    tertiary = Color(0xFF5EEAD4),
    onTertiary = Color(0xFF042F2E),
    tertiaryContainer = Color(0xFF12302C),
    onTertiaryContainer = Color(0xFFCCFBF1),
    background = Color(0xFF09090B),
    onBackground = Color(0xFFF4F4F5),
    surface = Color(0xFF09090B),
    onSurface = Color(0xFFF4F4F5),
    surfaceVariant = Color(0xFF18181B),
    onSurfaceVariant = Color(0xFFA1A1AA),
    surfaceContainerLowest = Color(0xFF09090B),
    surfaceContainerLow = Color(0xFF111114),
    surfaceContainer = Color(0xFF16161A),
    surfaceContainerHigh = Color(0xFF1E1E24),
    surfaceContainerHighest = Color(0xFF27272E),
    outline = Color(0xFF3F3F46),
    outlineVariant = Color(0xFF27272A),
    error = Color(0xFFF87171),
    onError = Color(0xFF450A0A),
    errorContainer = Color(0xFF351417),
    onErrorContainer = Color(0xFFFECACA),
)

private val AgyLightColorScheme = lightColorScheme(
    primary = Color(0xFF0F766E),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFCCFBF1),
    onPrimaryContainer = Color(0xFF115E59),
    secondary = Color(0xFF475569),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE2E8F0),
    onSecondaryContainer = Color(0xFF1E293B),
    tertiary = Color(0xFF0D9488),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFCCFBF1),
    onTertiaryContainer = Color(0xFF134E4A),
    background = Color(0xFFFAFAFA),
    onBackground = Color(0xFF18181B),
    surface = Color(0xFFFAFAFA),
    onSurface = Color(0xFF18181B),
    surfaceVariant = Color(0xFFF4F4F5),
    onSurfaceVariant = Color(0xFF52525B),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF4F4F5),
    surfaceContainer = Color(0xFFEEEEF0),
    surfaceContainerHigh = Color(0xFFE4E4E7),
    surfaceContainerHighest = Color(0xFFD4D4D8),
    outline = Color(0xFFA1A1AA),
    outlineVariant = Color(0xFFE4E4E7),
    error = Color(0xFFDC2626),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF7F1D1D),
)

val AgyTypography = Typography(
    titleLarge = TextStyle(
        fontSize = 20.sp,
        lineHeight = 26.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.3).sp,
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.15).sp,
    ),
    titleSmall = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Medium,
    ),
    bodyLarge = TextStyle(
        fontSize = 15.sp,
        lineHeight = 23.sp,
        fontWeight = FontWeight.Normal,
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 21.sp,
        fontWeight = FontWeight.Normal,
    ),
    bodySmall = TextStyle(
        fontSize = 12.5.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Normal,
    ),
    labelLarge = TextStyle(
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Medium,
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
    ),
    labelSmall = TextStyle(
        fontSize = 11.sp,
        lineHeight = 15.sp,
        fontWeight = FontWeight.Medium,
    ),
)

val AgyMonoBodyStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontSize = 12.5.sp,
    lineHeight = 19.sp,
    fontFeatureSettings = "tnum",
)

val AgyMonoCaptionStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontSize = 11.sp,
    lineHeight = 15.sp,
    fontFeatureSettings = "tnum",
)

object AgyTheme {
    val semanticColors: AgySemanticColors
        @Composable
        @ReadOnlyComposable
        get() = LocalAgySemanticColors.current
}

@Composable
fun AgyMobileTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colorScheme = if (darkTheme) AgyDarkColorScheme else AgyLightColorScheme
    val semanticColors = if (darkTheme) DarkSemanticColors else LightSemanticColors

    CompositionLocalProvider(LocalAgySemanticColors provides semanticColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = AgyTypography,
            content = content,
        )
    }
}
