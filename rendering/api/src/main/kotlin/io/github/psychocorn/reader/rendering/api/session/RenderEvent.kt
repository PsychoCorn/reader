package io.github.psychocorn.reader.rendering.api.session

import io.github.psychocorn.reader.rendering.api.model.Locator

/** Краткоживущие уведомления поверхности. */
sealed interface RenderEvent {
    data class ExternalLink(val url: String) : RenderEvent

    /**
     * Выделение в документе.
     *
     * [start] и [end] — необязательный устойчивый диапазон того же документа:
     * [start] указывает на первый выделенный символ, [end] — на позицию сразу
     * после последнего (в порядке документа [start] не позже [end]). Движок
     * заполняет диапазон, только когда умеет построить устойчивые якоря; иначе
     * оба поля равны null. Частично заполненного диапазона не бывает.
     */
    data class SelectionChanged(
        val text: String?,
        val start: Locator? = null,
        val end: Locator? = null,
    ) : RenderEvent
}
