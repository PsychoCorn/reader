package io.github.psychocorn.reader.testing.rendering

import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.PositionAnchor
import io.github.psychocorn.reader.rendering.api.session.RenderingEngine
import io.github.psychocorn.reader.rendering.api.surface.ReaderSurfaceHost
import io.github.psychocorn.reader.rendering.api.surface.RenderSurfaceBinder

/**
 * Приспособление для запуска общего набора проверок на конкретном движке.
 *
 * Реализация для реального адаптера создаёт его [engine] и [binder], свежий
 * [DocumentSource] небольшого тестового документа и Android-хост поверхности.
 * Набор сам открывает и закрывает сеансы, поэтому [createSource] и
 * [createHost] должны быть многократно вызываемыми. Команды, меняющие View,
 * должны выполняться на главном потоке; тестовая обвязка адаптера отвечает за
 * это так же, как [ReaderSurfaceHost] в приложении.
 */
interface RenderingContractFixture {
    val engine: RenderingEngine
    val binder: RenderSurfaceBinder

    fun createSource(): DocumentSource

    fun createHost(): ReaderSurfaceHost

    /**
     * Сколько успешных шагов вперёд должен допускать документ от начала до
     * конца. По умолчанию — минимум два, то есть не меньше трёх единиц
     * навигации. Для документа из одной единицы допустимо указать 0.
     */
    val expectedForwardSteps: Int
        get() = 2

    /**
     * Необязательный заведомо выходящий за границы якорь того же документа.
     * Для [PositionAnchor.Page] набор умеет построить его сам; для Flow-схем
     * адаптер может вернуть null, если понятие «вне диапазона» не применимо.
     */
    fun outOfRangeLocator(issued: Locator): Locator? =
        if (issued.anchor is PositionAnchor.Page) {
            Locator(
                documentId = issued.documentId,
                anchor = PositionAnchor.Page(pageIndex = Int.MAX_VALUE),
            )
        } else {
            null
        }
}
