package io.github.psychocorn.reader.design

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

@JvmInline
value class AppBackgroundId(val value: String)

/**
 * Вариант фонового градиента оболочки. Цвета подбираются под светлую или
 * тёмную тему; [glow] используется как мягкий цветовой акцент на стекле.
 */
@Immutable
data class AppBackgroundOption(
    val id: AppBackgroundId,
    val displayName: String,
    val isDark: Boolean,
    val top: Color,
    val bottom: Color,
    val glow: Color,
)

object AppThemeBackgrounds {
    val Mist: AppBackgroundOption = AppBackgroundOption(
        id = AppBackgroundId("mist"),
        displayName = "Туман",
        isDark = false,
        top = Color(0xFFF8FAFE),
        bottom = Color(0xFFE9EEF7),
        glow = Color(0xFFD8E7FF),
    )
    val WarmPaper: AppBackgroundOption = AppBackgroundOption(
        id = AppBackgroundId("warm-paper"),
        displayName = "Тёплая бумага",
        isDark = false,
        top = Color(0xFFFCF8F2),
        bottom = Color(0xFFF1E6D4),
        glow = Color(0xFFFFDFC0),
    )
    val Mint: AppBackgroundOption = AppBackgroundOption(
        id = AppBackgroundId("mint"),
        displayName = "Мята",
        isDark = false,
        top = Color(0xFFF5FBF8),
        bottom = Color(0xFFE1F1EA),
        glow = Color(0xFFC8EBDF),
    )
    val Night: AppBackgroundOption = AppBackgroundOption(
        id = AppBackgroundId("night"),
        displayName = "Ночь",
        isDark = true,
        top = Color(0xFF111520),
        bottom = Color(0xFF05070D),
        glow = Color(0xFF1B2A4A),
    )
    val Graphite: AppBackgroundOption = AppBackgroundOption(
        id = AppBackgroundId("graphite"),
        displayName = "Графит",
        isDark = true,
        top = Color(0xFF1A1B1F),
        bottom = Color(0xFF090A0C),
        glow = Color(0xFF343842),
    )
    val Aurora: AppBackgroundOption = AppBackgroundOption(
        id = AppBackgroundId("aurora"),
        displayName = "Аврора",
        isDark = true,
        top = Color(0xFF101622),
        bottom = Color(0xFF070B12),
        glow = Color(0xFF2B5A67),
    )

    val choices: List<AppBackgroundOption> = listOf(
        Mist, WarmPaper, Mint, Night, Graphite, Aurora,
    )

    fun compatible(isDark: Boolean): List<AppBackgroundOption> =
        choices.filter { it.isDark == isDark }
}
