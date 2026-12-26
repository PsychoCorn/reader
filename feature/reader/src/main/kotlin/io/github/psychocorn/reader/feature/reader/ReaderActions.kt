package io.github.psychocorn.reader.feature.reader

import io.github.psychocorn.reader.rendering.api.model.AppearanceOption
import io.github.psychocorn.reader.rendering.api.model.ReadingProgress
import io.github.psychocorn.reader.rendering.api.model.RenderedDocument
import io.github.psychocorn.reader.rendering.api.model.ZoomMode
import io.github.psychocorn.reader.rendering.api.session.RenderState

/**
 * Действия оболочки, выведенные только из возможностей документа и состояния.
 *
 * Здесь нет формата, идентификатора движка или типа поверхности. Один и тот
 * же документ с другим набором [io.github.psychocorn.reader.rendering.api.model.RenderCapabilities]
 * даёт другой набор доступных действий.
 */
data class ReaderActions(
    val showToc: Boolean = false,
    val showPageJump: Boolean = false,
    val showStepNavigation: Boolean = false,
    val canGoBackward: Boolean = false,
    val canGoForward: Boolean = false,
    val appearanceOptions: Set<AppearanceOption> = emptySet(),
    val zoomModes: Set<ZoomMode> = emptySet(),
) {
    val showTheme: Boolean
        get() = AppearanceOption.THEME in appearanceOptions

    val showTextSize: Boolean
        get() = ZoomMode.TEXT_SIZE in zoomModes

    val showSettings: Boolean
        get() = showTheme || showTextSize

    companion object {
        fun from(document: RenderedDocument, state: RenderState): ReaderActions {
            val capabilities = document.capabilities
            val ready = state.phase == RenderState.Phase.READY
            val pages = state.progress as? ReadingProgress.Pages
            return ReaderActions(
                showToc = capabilities.toc && document.toc.isNotEmpty(),
                showPageJump = capabilities.pageJump && pages != null && pages.total > 0,
                showStepNavigation = capabilities.stepNavigation,
                canGoBackward = ready && capabilities.stepNavigation && state.canGoBackward,
                canGoForward = ready && capabilities.stepNavigation && state.canGoForward,
                appearanceOptions = capabilities.appearance,
                zoomModes = capabilities.zoom,
            )
        }
    }
}
