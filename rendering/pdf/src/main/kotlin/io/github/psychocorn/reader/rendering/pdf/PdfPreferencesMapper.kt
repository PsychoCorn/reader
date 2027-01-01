package io.github.psychocorn.reader.rendering.pdf

import io.github.psychocorn.reader.rendering.api.model.AppearanceOption
import io.github.psychocorn.reader.rendering.api.model.RenderCapabilities
import io.github.psychocorn.reader.rendering.api.model.RenderPreferences
import io.github.psychocorn.reader.rendering.api.model.ZoomMode

/**
 * Применяет только поддерживаемое возможностями подмножество
 * [RenderPreferences]; неподдержанные поля сохраняют прежние эффективные
 * значения. Для реального PDF `appearance` пуст, а `zoom = {PINCH}`, поэтому
 * на практике сохраняется всё; общая логика нужна для контракта и тестов.
 *
 * Некорректные числовые значения (не положительные/не конечные) не
 * применяются — остаётся прежнее значение.
 */
internal object PdfPreferencesMapper {
    fun effectivePreferences(
        requested: RenderPreferences,
        current: RenderPreferences,
        capabilities: RenderCapabilities,
    ): RenderPreferences {
        val supportsTextScale = ZoomMode.TEXT_SIZE in capabilities.zoom
        val supportsTheme = AppearanceOption.THEME in capabilities.appearance
        val supportsFont = AppearanceOption.FONT_FAMILY in capabilities.appearance
        val supportsLineHeight = AppearanceOption.LINE_HEIGHT in capabilities.appearance
        val supportsMargins = AppearanceOption.MARGINS in capabilities.appearance
        val requestedLineHeight = requested.lineHeight
        val requestedMargins = requested.margins

        return RenderPreferences(
            textScale = if (supportsTextScale && requested.textScale.isPositiveFinite()) {
                requested.textScale
            } else {
                current.textScale
            },
            theme = if (supportsTheme) requested.theme else current.theme,
            fontFamily = if (supportsFont) requested.fontFamily else current.fontFamily,
            lineHeight = if (supportsLineHeight) {
                when {
                    requestedLineHeight == null -> null
                    requestedLineHeight.isPositiveFinite() -> requestedLineHeight
                    else -> current.lineHeight
                }
            } else {
                current.lineHeight
            },
            margins = if (supportsMargins) {
                when {
                    requestedMargins == null -> null
                    requestedMargins.isPositiveFinite() -> requestedMargins
                    else -> current.margins
                }
            } else {
                current.margins
            },
        )
    }

    private fun Float.isPositiveFinite(): Boolean = isFinite() && this > 0f
}
