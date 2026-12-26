package io.github.psychocorn.reader.testing.rendering

import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import io.github.psychocorn.reader.rendering.api.model.EngineId
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.session.OpenResult
import io.github.psychocorn.reader.rendering.api.session.RenderFailure
import io.github.psychocorn.reader.rendering.api.session.RenderingEngine
import kotlinx.coroutines.CompletableDeferred

/**
 * Фейковый движок, обслуживающий заранее описанные документы.
 *
 * Он не читает [DocumentSource.file] и не является адаптером какого-либо
 * формата. [openGate] позволяет приостановить открытие для проверки состояния
 * загрузки, [openFailure] и [openException] — соответственно вернуть
 * типизированную ошибку или имитировать сбой реализации.
 */
class FakeRenderingEngine(
    override val id: EngineId = EngineId("fake-rendering"),
    val supportedFormats: Set<DocumentFormat> = DocumentFormat.entries.toSet(),
    private val documents: Map<DocumentId, FakeDocumentSpec> = emptyMap(),
    val openFailure: RenderFailure? = null,
    val openException: Throwable? = null,
    val openGate: CompletableDeferred<Unit>? = null,
) : RenderingEngine {
    private val opened = mutableListOf<FakeRenderSession>()

    /**
     * Сеансы, выданные этим экземпляром. Нужны тестам оболочки, чтобы
     * имитировать наблюдения поверхности, события и ошибку после открытия.
     */
    val openedSessions: List<FakeRenderSession>
        get() = synchronized(opened) { opened.toList() }

    override fun supports(format: DocumentFormat): Boolean = format in supportedFormats

    override suspend fun open(source: DocumentSource, initial: Locator?): OpenResult {
        openGate?.await()
        openException?.let { throw it }
        openFailure?.let { return OpenResult.Failed(it) }
        if (!supports(source.descriptor.format)) {
            return OpenResult.Failed(RenderFailure.UnsupportedFormat)
        }
        val spec = documents[source.descriptor.id]
            ?: return OpenResult.Failed(RenderFailure.CorruptedOrUnreadable)
        val session = FakeRenderSession(
                engineId = id,
                source = source,
                spec = spec,
                initial = initial,
            )
        synchronized(opened) { opened += session }
        return OpenResult.Opened(session)
    }
}
