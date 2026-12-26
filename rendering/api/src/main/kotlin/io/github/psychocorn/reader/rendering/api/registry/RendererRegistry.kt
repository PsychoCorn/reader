package io.github.psychocorn.reader.rendering.api.registry

import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.rendering.api.model.EngineId
import io.github.psychocorn.reader.rendering.api.session.RenderingEngine
import io.github.psychocorn.reader.rendering.api.surface.RenderSurfaceBinder

/**
 * Выбирает движок по формату, а binder — по идентификатору движка.
 *
 * При нескольких подходящих движках побеждает первый зарегистрированный.
 * Реестр не знает конкретных реализаций; их список собирается в точке сборки.
 */
class RendererRegistry(
    private val engines: List<RenderingEngine>,
    private val binders: List<RenderSurfaceBinder>,
) {
    fun engineFor(format: DocumentFormat): RenderingEngine? =
        engines.firstOrNull { it.supports(format) }

    fun binderFor(engineId: EngineId): RenderSurfaceBinder? =
        binders.firstOrNull { it.engineId == engineId }
}
