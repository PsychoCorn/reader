package io.github.psychocorn.reader.rendering.docx

import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import io.github.psychocorn.reader.rendering.api.model.EngineId
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.session.OpenResult
import io.github.psychocorn.reader.rendering.api.session.RenderFailure
import io.github.psychocorn.reader.rendering.api.session.RenderingEngine
import io.github.psychocorn.reader.rendering.webflow.FlowBlock
import io.github.psychocorn.reader.rendering.webflow.FlowContentKind
import io.github.psychocorn.reader.rendering.webflow.FlowDocumentModel
import io.github.psychocorn.reader.rendering.webflow.FlowOptions
import io.github.psychocorn.reader.rendering.webflow.FlowSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * DOCX-движок поверх общего WebView-слоя `:rendering:webflow`.
 *
 * Рендер выполняет `docx-preview` в WebView (через [FlowSession] и
 * `FlowSurfaceBinder`), а [open] лишь проверяет пакет и извлекает логические
 * блоки основного потока, чтобы навигация, позиция и шаги работали до
 * привязки поверхности и без исполнения JavaScript. После вёрстки фактический
 * DOM-список блоков приходит из JS и заменяет снимок.
 *
 * Публичный конструктор без аргументов: `DocxRenderingEngine()`. Второй,
 * внутренний конструктор принимает диспетчер ввода-вывода для тестов.
 */
class DocxRenderingEngine internal constructor(
    private val ioDispatcher: CoroutineDispatcher,
) : RenderingEngine {
    /** Продакшн-конструктор: тяжёлая часть [open] уходит на [Dispatchers.IO]. */
    constructor() : this(Dispatchers.IO)

    override val id: EngineId = ENGINE_ID

    override fun supports(format: DocumentFormat): Boolean = format == DocumentFormat.DOCX

    override suspend fun open(source: DocumentSource, initial: Locator?): OpenResult {
        return try {
            if (!supports(source.descriptor.format)) {
                return OpenResult.Failed(RenderFailure.UnsupportedFormat)
            }
            withContext(ioDispatcher) {
                when (val read = DocxDocumentReader.read(source.file)) {
                    is DocxReadResult.Failure -> OpenResult.Failed(read.reason)
                    is DocxReadResult.Success -> OpenResult.Opened(
                        FlowSession(
                            engineId = ENGINE_ID,
                            source = source,
                            model = modelFor(read.blocks),
                            scheme = ANCHOR_SCHEME,
                            initial = initial,
                        ),
                    )
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            // Контракт движка: штатные сбои кодируются OpenResult.Failed,
            // исключения наружу не выходят (кроме отмены корутины).
            OpenResult.Failed(RenderFailure.Internal)
        }
    }

    companion object {
        /** Строковое значение фиксированного [EngineId]. */
        const val ENGINE_ID_VALUE: String = "docx-web"

        /** Фиксированный идентификатор движка для реестра и `ReaderAssembly`. */
        val ENGINE_ID: EngineId = EngineId(ENGINE_ID_VALUE)

        /**
         * Схема Flow-якоря: номер блока DOM + смещение в его нормализованном
         * тексте. Меняется при изменении алгоритма разметки блоков или версии
         * docx-preview, а не переиспользуется молча.
         */
        const val ANCHOR_SCHEME: String = "docx-dom-1"

        /** Возможности честно ограничены тем, что подтверждено для DOCX. */
        val OPTIONS: FlowOptions = FlowOptions(
            textScale = false,
            theme = false,
            fontFamily = false,
            lineHeight = false,
            margins = false,
            selection = true,
            search = false,
            internalLinks = true,
            stepChars = 900,
        )

        private fun modelFor(blocks: List<String>): FlowDocumentModel = FlowDocumentModel(
            kind = FlowContentKind.DOCX,
            blocks = blocks.mapIndexed { index, text -> FlowBlock("block-$index", text) },
            htmlBody = "",
            toc = emptyList(),
            title = null,
            authors = emptyList(),
            options = OPTIONS,
        )
    }
}
