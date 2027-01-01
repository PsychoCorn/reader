package io.github.psychocorn.reader.rendering.fb2

import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import io.github.psychocorn.reader.rendering.api.model.EngineId
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.session.OpenResult
import io.github.psychocorn.reader.rendering.api.session.RenderFailure
import io.github.psychocorn.reader.rendering.api.session.RenderingEngine
import io.github.psychocorn.reader.rendering.webflow.FlowSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * FB2-движок поверх общего WebView-потока.
 *
 * Открывает только локальный файл [DocumentSource.file]: читает его целиком,
 * определяет кодировку по BOM/XML-декларации, проверяет корректность XML и
 * конвертирует FictionBook 2 в очищенный HTML. Тяжёлая работа выполняется
 * в [Dispatchers.IO]; наружу не выбрасывается исключений, кроме отмены
 * корутины.
 *
 * Позиция в книге — `Flow`-якорь схемы [ANCHOR_SCHEME]: `blockIndex:charOffset`
 * в нормализованном тексте блоков. Заголовки разделов, `<p>`, строки стихов
 * и таблицы — отдельные блоки; контейнеры (`section`, `epigraph`, `cite`,
 * `poem`, `stanza`, `blockquote`) разметки `data-flow-block` не получают.
 */
class Fb2RenderingEngine : RenderingEngine {
    override val id: EngineId
        get() = ENGINE_ID

    override fun supports(format: DocumentFormat): Boolean = format == DocumentFormat.FB2

    override suspend fun open(source: DocumentSource, initial: Locator?): OpenResult {
        if (!supports(source.descriptor.format)) {
            return OpenResult.Failed(RenderFailure.UnsupportedFormat)
        }
        return withContext(Dispatchers.IO) {
            try {
                val model = Fb2DocumentParser.parse(source)
                OpenResult.Opened(FlowSession(ENGINE_ID, source, model, ANCHOR_SCHEME, initial))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (malformed: Fb2ParseException) {
                OpenResult.Failed(malformed.reason)
            } catch (_: Throwable) {
                // В том числе неожиданные ошибки окружения/памяти и слишком
                // глубокая вложенность: открытие не должно ронять приложение.
                OpenResult.Failed(RenderFailure.Internal)
            }
        }
    }

    companion object {
        /** Идентификатор движка, общий для сеанса и [Fb2SurfaceBinder]. */
        val ENGINE_ID: EngineId = EngineId("fb2-web")

        /** Схема `Flow`-якоря FB2: `"blockIndex:charOffset"`. */
        const val ANCHOR_SCHEME: String = "fb2-flow-1"
    }
}
