package io.github.psychocorn.reader.design

import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.font.FontFamily

@JvmInline
value class AppFontId(val value: String)

/**
 * Шрифт для типографики оболочки.
 *
 * [family] — Compose FontFamily. Встроенные варианты используют системные
 * семейства Android; позже каталог можно пополнить пользовательскими
 * шрифтами через [AppThemeController.registerFont], не меняя модель темы.
 */
@Immutable
data class AppFontChoice(
    val id: AppFontId,
    val displayName: String,
    val family: FontFamily,
) {
    init {
        require(id.value.isNotBlank()) { "Идентификатор шрифта не должен быть пустым" }
        require(displayName.isNotBlank()) { "Название шрифта не должно быть пустым" }
    }
}

object AppFonts {
    val System: AppFontChoice = AppFontChoice(
        id = AppFontId("system-sans"),
        displayName = "Системный",
        family = FontFamily.SansSerif,
    )
    val Serif: AppFontChoice = AppFontChoice(
        id = AppFontId("serif"),
        displayName = "С засечками",
        family = FontFamily.Serif,
    )
    val Monospace: AppFontChoice = AppFontChoice(
        id = AppFontId("monospace"),
        displayName = "Моноширинный",
        family = FontFamily.Monospace,
    )

    val choices: List<AppFontChoice> = listOf(System, Serif, Monospace)
    val DefaultId: AppFontId = System.id
    val builtInIds: Set<AppFontId> = choices.mapTo(mutableSetOf()) { it.id }
}
