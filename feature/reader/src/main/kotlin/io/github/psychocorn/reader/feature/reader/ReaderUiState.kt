package io.github.psychocorn.reader.feature.reader

import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.ReadingProgress
import io.github.psychocorn.reader.rendering.api.model.RenderedDocument
import io.github.psychocorn.reader.rendering.api.model.RenderPreferences
import io.github.psychocorn.reader.rendering.api.session.RenderFailure

/**
 * Состояние оболочки читалки.
 *
 * [Ready] — проекция состояния сеанса, а не второй владелец позиции. После
 * ошибки открытия или ошибки после открытия показывается [Failed].
 */
sealed interface ReaderUiState {
    data object Idle : ReaderUiState

    data class Loading(val displayName: String) : ReaderUiState

    data class Ready(
        val document: RenderedDocument,
        val title: String,
        val locator: Locator?,
        val progress: ReadingProgress?,
        val preferences: RenderPreferences,
        val actions: ReaderActions,
        val selectedText: String? = null,
        val pendingExternalLink: String? = null,
    ) : ReaderUiState

    data class Failed(val reason: RenderFailure) : ReaderUiState
}
