package io.github.psychocorn.reader.rendering.api.session

/**
 * Результат запроса перехода.
 *
 * [Accepted] подтверждает только принятое намерение. Когда позиция реально
 * применится, движок опубликует её в [RenderSession.state]. Остальные варианты
 * означают отказ без изменения позиции.
 */
sealed interface GoToResult {
    data object Accepted : GoToResult

    data object WrongDocument : GoToResult

    data object UnsupportedAnchor : GoToResult

    data object OutOfRange : GoToResult
}

sealed interface OpenResult {
    data class Opened(val session: RenderSession) : OpenResult

    data class Failed(val reason: RenderFailure) : OpenResult
}
