package io.github.psychocorn.reader.rendering.txt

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
 * Движок простых текстовых файлов (`.txt`) поверх общего WebView-потока
 * [io.github.psychocorn.reader.rendering.webflow].
 *
 * Открытие выполняется на [ioDispatcher] (по умолчанию [Dispatchers.IO]):
 * проверяется формат и читаемость файла, байты декодируются (BOM UTF-8 /
 * UTF-16LE / UTF-16BE, строгий UTF-8, иначе windows-1251), текст
 * нормализуется и превращается в [io.github.psychocorn.reader.rendering.webflow.FlowDocumentModel]
 * с экранированным HTML. Наружу штатные сбои не бросаются: они кодируются
 * [OpenResult.Failed]; отмена корутины пробрасывается как обычно.
 *
 * Публичный конструктор без аргументов — для `ReaderAssembly`:
 * `TxtRenderingEngine()`. Тестовый шов с диспетчером —
 * `internal constructor(ioDispatcher)`.
 */
class TxtRenderingEngine internal constructor(
    private val ioDispatcher: CoroutineDispatcher,
) : RenderingEngine {
    /** Продакшн-конструктор без зависимостей от Android Context. */
    constructor() : this(Dispatchers.IO)

    override val id: EngineId = ENGINE_ID

    override fun supports(format: DocumentFormat): Boolean = format == DocumentFormat.TXT

    override suspend fun open(source: DocumentSource, initial: Locator?): OpenResult {
        return try {
            withContext(ioDispatcher) { openOnIo(source, initial) }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            // Неожиданный сбой (например, OutOfMemoryError или ошибка источника,
            // не являющаяся IOException/SecurityException) не должен ронять UI.
            OpenResult.Failed(RenderFailure.Internal)
        }
    }

    private fun openOnIo(source: DocumentSource, initial: Locator?): OpenResult {
        if (!supports(source.descriptor.format)) {
            return OpenResult.Failed(RenderFailure.UnsupportedFormat)
        }
        val bytes = try {
            val file = source.file
            if (!file.isFile || !file.canRead()) {
                return OpenResult.Failed(RenderFailure.CorruptedOrUnreadable)
            }
            file.readBytes()
        } catch (_: IOException) {
            return OpenResult.Failed(RenderFailure.CorruptedOrUnreadable)
        } catch (_: SecurityException) {
            return OpenResult.Failed(RenderFailure.CorruptedOrUnreadable)
        }

        val decoded = TxtDecoder.decode(bytes)
            ?: return OpenResult.Failed(RenderFailure.CorruptedOrUnreadable)
        val normalized = TxtTextNormalizer.normalize(decoded.text)
        val model = TxtDocumentModelBuilder.build(normalized)
        return OpenResult.Opened(
            FlowSession(
                engineId = ENGINE_ID,
                source = source,
                model = model,
                scheme = ANCHOR_SCHEME,
                initial = initial,
            ),
        )
    }

    companion object {
        /** Строковое значение фиксированного [EngineId]. */
        const val ENGINE_ID_VALUE: String = "txt-web"

        /** Фиксированный идентификатор движка для реестра и `ReaderAssembly`. */
        val ENGINE_ID: EngineId = EngineId(ENGINE_ID_VALUE)

        /** Версионированная схема Flow-якоря TXT: `"<блок>:<смещение>"`. */
        const val ANCHOR_SCHEME: String = "txt-flow-1"
    }
}
