package io.github.psychocorn.reader.rendering.api.session

import io.github.psychocorn.reader.rendering.api.model.EngineId
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.RenderedDocument
import io.github.psychocorn.reader.rendering.api.model.RenderPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * Единственный владелец логического состояния чтения.
 *
 * Поверхность (View/Fragment/WebView) — только представление и источник
 * наблюдений; её закрытие не закрывает сеанс. Команды можно вызывать до
 * привязки поверхности: сеанс помнит последнюю цель и применяет её при bind.
 *
 * После [close] изменяющие команды ([goTo], [goForward], [goBackward],
 * [update]) отклоняются с [IllegalStateException] и не меняют состояние.
 * Состояние остаётся в [RenderState.Phase.CLOSED]. Повторный [close] безопасен.
 */
interface RenderSession : AutoCloseable {
    val engineId: EngineId
    val document: RenderedDocument
    val state: StateFlow<RenderState>
    val events: Flow<RenderEvent>

    /**
     * Принимает намерение перейти к позиции. [GoToResult.WrongDocument],
     * [GoToResult.UnsupportedAnchor] и [GoToResult.OutOfRange] не меняют
     * состояние. [GoToResult.Accepted] означает принятие, а не мгновенную
     * отрисовку: подтверждённую позицию сообщает [state].
     */
    suspend fun goTo(locator: Locator): GoToResult

    /** Возвращает true, только если позиция действительно изменилась. */
    suspend fun goForward(): Boolean

    /** Возвращает true, только если позиция действительно изменилась. */
    suspend fun goBackward(): Boolean

    /**
     * Применяет поддерживаемое подмножество [preferences], сохраняя смысловую
     * позицию. Эффективные значения доступны в [RenderState.preferences].
     */
    suspend fun update(preferences: RenderPreferences)

    /** Идемпотентно освобождает ресурсы и связанную поверхность. */
    override fun close()
}
