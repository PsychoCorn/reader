package io.github.psychocorn.reader.rendering.api.session

import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.ReadingProgress
import io.github.psychocorn.reader.rendering.api.model.RenderPreferences

/**
 * Состояние одного сеанса чтения.
 *
 * После открытия ошибка остаётся в [failure] при [Phase.FAILED], а не живёт
 * только в одноразовом событии. В [Phase.CLOSED] команды сеанса запрещены.
 */
data class RenderState(
    val phase: Phase = Phase.LOADING,
    val locator: Locator? = null,
    val progress: ReadingProgress? = null,
    val canGoForward: Boolean = false,
    val canGoBackward: Boolean = false,
    val preferences: RenderPreferences = RenderPreferences(),
    val failure: RenderFailure? = null,
) {
    enum class Phase { LOADING, READY, FAILED, CLOSED }
}
