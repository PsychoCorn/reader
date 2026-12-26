package io.github.psychocorn.reader.rendering.api.session

import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import io.github.psychocorn.reader.rendering.api.model.EngineId
import io.github.psychocorn.reader.rendering.api.model.Locator

/**
 * Точка входа движка рендеринга.
 *
 * Один движок может обслуживать несколько форматов. Тяжёлую часть [open]
 * выполняет вне главного потока. [initial] — позиция из памяти, не из БД;
 * неподходящий начальный якорь не должен приводить к исключению.
 */
interface RenderingEngine {
    val id: EngineId

    fun supports(format: DocumentFormat): Boolean

    suspend fun open(source: DocumentSource, initial: Locator? = null): OpenResult
}
