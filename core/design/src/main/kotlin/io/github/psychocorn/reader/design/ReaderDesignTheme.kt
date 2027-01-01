package io.github.psychocorn.reader.design

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Активная тема оболочки внутри [ReaderDesignTheme]. */
val LocalAppTheme = staticCompositionLocalOf { AppThemePresets.Default }

/**
 * Тема дизайн-системы оболочки.
 *
 * Преобразует эффективную тему из [AppThemeState] в Material3 `ColorScheme`,
 * `Shapes` и типографику: цвета, фон, стекло, шрифт из каталога и масштаб
 * шрифта. Системный Sans Serif используется как ближайшая кроссплатформенная
 * замена SF Pro; фирменный шрифт Apple в APK не входит.
 *
 * `LocalContentColor` задаётся здесь же как `colorScheme.onSurface`: иначе
 * `Text` без явного цвета получает чёрный цвет по умолчанию и не читается
 * в тёмной теме.
 */
@Composable
fun ReaderDesignTheme(
    themeState: AppThemeState = AppThemeState.default(),
    content: @Composable () -> Unit,
) {
    val theme = themeState.effectiveTheme
    val fontFamily = themeState.fonts.firstOrNull { it.id == theme.fontFamilyId }?.family
        ?: FontFamily.SansSerif
    val colorScheme = remember(theme) { theme.toColorScheme() }
    val shapes = remember(theme.cornerScale) { theme.toMaterialShapes() }
    val typography = remember(theme.fontScale, fontFamily) {
        readerTypography(fontFamily = fontFamily, scale = theme.fontScale)
    }
    CompositionLocalProvider(
        LocalAppTheme provides theme,
        LocalContentColor provides colorScheme.onSurface,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = typography,
            shapes = shapes,
            content = content,
        )
    }
}

/**
 * Цвета одного слоя «стекла» для текущей темы.
 *
 * Это визуальная аппроксимация Liquid Glass средствами Compose: полупрозрачная
 * градиентная заливка + тонкий световой контур. Настоящее преломление фона
 * (backdrop blur/refraction) Material3/Compose без отдельного слоя не даёт.
 */
data class GlassColors(
    val fillTop: Color,
    val fillBottom: Color,
    val strokeTop: Color,
    val strokeBottom: Color,
    val highlight: Color,
)

fun AppThemeDefinition.glassColors(): GlassColors {
    val t = glassTint.coerceIn(0f, 1f)
    val fillTopAlpha = 0.46f + (0.88f - 0.46f) * t
    val fillBottomAlpha = 0.30f + (0.84f - 0.30f) * t
    val strokeTopAlpha = if (isDark) {
        0.46f + (0.22f - 0.46f) * t
    } else {
        0.86f + (0.50f - 0.86f) * t
    }
    val strokeBottomAlpha = if (isDark) {
        0.44f + (0.72f - 0.44f) * t
    } else {
        0.34f + (0.66f - 0.34f) * t
    }
    return GlassColors(
        fillTop = colors.glassBase.copy(alpha = fillTopAlpha),
        fillBottom = colors.glassBase.copy(alpha = fillBottomAlpha),
        strokeTop = colors.glassHighlight.copy(alpha = strokeTopAlpha),
        strokeBottom = colors.glassBorder.copy(alpha = strokeBottomAlpha),
        highlight = colors.glassHighlight.copy(alpha = if (isDark) 0.12f else 0.42f),
    )
}

/**
 * Цвет фона кнопок и переключателей, лежащих поверх содержимого документа.
 *
 * Отдельная от [glassColors] шкала [AppThemeDefinition.buttonTint]: 0 даёт
 * почти прозрачный фон (35% непрозрачности), 1 — полностью непрозрачный.
 * Значение по умолчанию для встроенных тем — 85% (около 90% непрозрачности),
 * поэтому подписи кнопок не смешиваются с текстом документа под панелью.
 */
fun AppThemeDefinition.buttonFillColor(): Color {
    val t = buttonTint.coerceIn(0f, 1f)
    return colors.glassBase.copy(alpha = 0.35f + 0.65f * t)
}

private fun AppThemeDefinition.toColorScheme(): ColorScheme {
    val p = colors
    val surface = p.surface
    val errorContainer = p.danger.copy(alpha = 0.16f).compositeOver(surface)
    return if (isDark) {
        darkColorScheme(
            primary = p.accent,
            onPrimary = p.onAccent,
            primaryContainer = p.accentSoft,
            onPrimaryContainer = p.onSurface,
            inversePrimary = p.accent,
            secondary = p.accent,
            onSecondary = p.onAccent,
            secondaryContainer = p.accentSoft,
            onSecondaryContainer = p.onSurface,
            tertiary = p.accent,
            onTertiary = p.onAccent,
            tertiaryContainer = p.accentSoft,
            onTertiaryContainer = p.onSurface,
            background = p.backgroundBottom,
            onBackground = p.onSurface,
            surface = surface,
            onSurface = p.onSurface,
            surfaceVariant = p.surfaceVariant,
            onSurfaceVariant = p.onSurfaceMuted,
            surfaceTint = p.accent,
            inverseSurface = p.onSurface,
            inverseOnSurface = surface,
            error = p.danger,
            onError = p.onDanger,
            errorContainer = errorContainer,
            onErrorContainer = p.onSurface,
            outline = p.outline,
            outlineVariant = p.outline.copy(alpha = 0.6f),
            scrim = Color.Black,
            surfaceBright = p.surfaceVariant,
            surfaceContainer = surface,
            surfaceContainerHigh = surface,
            surfaceContainerHighest = p.surfaceVariant,
            surfaceContainerLow = p.surfaceVariant,
            surfaceContainerLowest = p.backgroundBottom,
            surfaceDim = p.backgroundBottom,
        )
    } else {
        lightColorScheme(
            primary = p.accent,
            onPrimary = p.onAccent,
            primaryContainer = p.accentSoft,
            onPrimaryContainer = p.onSurface,
            inversePrimary = p.accent,
            secondary = p.accent,
            onSecondary = p.onAccent,
            secondaryContainer = p.accentSoft,
            onSecondaryContainer = p.onSurface,
            tertiary = p.accent,
            onTertiary = p.onAccent,
            tertiaryContainer = p.accentSoft,
            onTertiaryContainer = p.onSurface,
            background = p.backgroundTop,
            onBackground = p.onSurface,
            surface = surface,
            onSurface = p.onSurface,
            surfaceVariant = p.surfaceVariant,
            onSurfaceVariant = p.onSurfaceMuted,
            surfaceTint = p.accent,
            inverseSurface = p.onSurface,
            inverseOnSurface = surface,
            error = p.danger,
            onError = p.onDanger,
            errorContainer = errorContainer,
            onErrorContainer = p.onSurface,
            outline = p.outline,
            outlineVariant = p.outline.copy(alpha = 0.6f),
            scrim = Color.Black,
            surfaceBright = surface,
            surfaceContainer = surface,
            surfaceContainerHigh = surface,
            surfaceContainerHighest = p.surfaceVariant,
            surfaceContainerLow = p.surfaceVariant,
            surfaceContainerLowest = surface,
            surfaceDim = p.backgroundBottom,
        )
    }
}

private fun AppThemeDefinition.toMaterialShapes(): Shapes {
    val s = cornerScale.coerceIn(0.5f, 2f)
    return Shapes(
        extraSmall = RoundedCornerShape((10f * s).dp),
        small = RoundedCornerShape((14f * s).dp),
        medium = RoundedCornerShape((20f * s).dp),
        large = RoundedCornerShape((28f * s).dp),
        extraLarge = RoundedCornerShape((36f * s).dp),
    )
}

private fun readerTypography(fontFamily: FontFamily, scale: Float): Typography {
    fun size(value: Float) = (value * scale).sp
    return Typography(
        titleLarge = TextStyle(
            fontFamily = fontFamily,
            fontWeight = FontWeight.SemiBold,
            fontSize = size(28f),
            lineHeight = size(34f),
            letterSpacing = (-0.3).sp,
        ),
        titleMedium = TextStyle(
            fontFamily = fontFamily,
            fontWeight = FontWeight.SemiBold,
            fontSize = size(20f),
            lineHeight = size(26f),
            letterSpacing = (-0.15).sp,
        ),
        titleSmall = TextStyle(
            fontFamily = fontFamily,
            fontWeight = FontWeight.SemiBold,
            fontSize = size(17f),
            lineHeight = size(22f),
        ),
        bodyLarge = TextStyle(
            fontFamily = fontFamily,
            fontWeight = FontWeight.Normal,
            fontSize = size(17f),
            lineHeight = size(24f),
        ),
        bodyMedium = TextStyle(
            fontFamily = fontFamily,
            fontWeight = FontWeight.Normal,
            fontSize = size(15f),
            lineHeight = size(21f),
        ),
        bodySmall = TextStyle(
            fontFamily = fontFamily,
            fontWeight = FontWeight.Normal,
            fontSize = size(13f),
            lineHeight = size(18f),
        ),
        labelLarge = TextStyle(
            fontFamily = fontFamily,
            fontWeight = FontWeight.Medium,
            fontSize = size(15f),
            lineHeight = size(20f),
        ),
        labelMedium = TextStyle(
            fontFamily = fontFamily,
            fontWeight = FontWeight.Medium,
            fontSize = size(13f),
            lineHeight = size(18f),
        ),
        labelSmall = TextStyle(
            fontFamily = fontFamily,
            fontWeight = FontWeight.Medium,
            fontSize = size(12f),
            lineHeight = size(16f),
        ),
    )
}
