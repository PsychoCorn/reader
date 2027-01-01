package io.github.psychocorn.reader.rendering.html

import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import io.github.psychocorn.reader.rendering.api.model.EngineId
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.session.OpenResult
import io.github.psychocorn.reader.rendering.api.session.RenderFailure
import io.github.psychocorn.reader.rendering.api.session.RenderingEngine
import io.github.psychocorn.reader.rendering.webflow.FlowSession
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Адаптер локальных HTML-документов через общий потоковый WebView-слой
 * (`:rendering:webflow`).
 *
 * Движок не создаёт WebView и не исполняет исходные скрипты: он читает файл,
 * определяет кодировку, санитизирует разметку jsoup и отдаёт
 * [FlowDocumentModel] с уже расставленными блоками и оглавлением. Поверхность
 * (`HtmlSurfaceBinder`) загружает только этот безопасный фрагмент во
 * внутреннюю оболочку webflow.
 *
 * Конструктор без аргументов — продакшн-вариант; внутренний конструктор с
 * диспетчером нужен для тестов. Открытие всегда выполняется вне главного
 * потока (по умолчанию [Dispatchers.IO]). Наружу бросается только отмена
 * корутины; штатные ошибки кодируются [OpenResult.Failed].
 */
class HtmlRenderingEngine internal constructor(
    private val ioDispatcher: CoroutineDispatcher,
) : RenderingEngine {
    /** Продакшн-конструктор: `ReaderAssembly` может вызвать `HtmlRenderingEngine()`. */
    constructor() : this(Dispatchers.IO)

    override val id: EngineId = ENGINE_ID

    override fun supports(format: DocumentFormat): Boolean = format == DocumentFormat.HTML

    override suspend fun open(source: DocumentSource, initial: Locator?): OpenResult {
        if (!supports(source.descriptor.format)) {
            return OpenResult.Failed(RenderFailure.UnsupportedFormat)
        }
        return try {
            withContext(ioDispatcher) {
                when (val outcome = HtmlDocumentLoader.load(source)) {
                    is HtmlLoadOutcome.Loaded -> OpenResult.Opened(
                        FlowSession(
                            engineId = id,
                            source = source,
                            model = outcome.model,
                            scheme = ANCHOR_SCHEME,
                            initial = initial,
                        ),
                    )

                    is HtmlLoadOutcome.Failed -> OpenResult.Failed(outcome.reason)
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: IOException) {
            OpenResult.Failed(RenderFailure.CorruptedOrUnreadable)
        } catch (_: Throwable) {
            OpenResult.Failed(RenderFailure.Internal)
        }
    }

    companion object {
        /** Строковое значение фиксированного [EngineId]. */
        const val ENGINE_ID_VALUE: String = "html-web"

        /** Фиксированный идентификатор движка для реестра и `ReaderAssembly`. */
        val ENGINE_ID: EngineId = EngineId(ENGINE_ID_VALUE)

        /** Схема якоря потока HTML (`PositionAnchor.Flow.scheme`). */
        const val ANCHOR_SCHEME: String = "html-flow-1"
    }
}
