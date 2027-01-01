package io.github.psychocorn.reader.rendering.epub

import io.github.psychocorn.reader.rendering.api.model.AppearanceOption
import io.github.psychocorn.reader.rendering.api.model.ReaderTheme
import io.github.psychocorn.reader.rendering.api.model.RenderCapabilities
import io.github.psychocorn.reader.rendering.api.model.RenderPreferences
import io.github.psychocorn.reader.rendering.api.model.ZoomMode
import org.readium.r2.navigator.epub.EpubPreferences
import org.readium.r2.navigator.preferences.Theme
import org.readium.r2.shared.ExperimentalReadiumApi

/**
 * Фильтрует пожелания оболочки по возможностям документа и переводит
 * эффективные значения в настройки EPUB-навигатора.
 *
 * Адаптер поддерживает только тему и размер текста. Остальные поля сохраняют
 * прежние значения, как того требует контракт.
 */
internal object ReadiumSettingsMapper {

    fun effective(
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
            fontFamily = if (supportsFont) {
                requested.fontFamily
            } else {
                current.fontFamily
            },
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

    @OptIn(ExperimentalReadiumApi::class)
    fun toEpubPreferences(preferences: RenderPreferences): EpubPreferences = EpubPreferences(
        fontSize = preferences.textScale
            .takeIf { it.isPositiveFinite() }
            ?.toDouble(),
        theme = when (preferences.theme) {
            ReaderTheme.SYSTEM -> null
            ReaderTheme.LIGHT -> Theme.LIGHT
            ReaderTheme.SEPIA -> Theme.SEPIA
            ReaderTheme.DARK -> Theme.DARK
        },
    )

    private fun Float.isPositiveFinite(): Boolean = isFinite() && this > 0f
}
