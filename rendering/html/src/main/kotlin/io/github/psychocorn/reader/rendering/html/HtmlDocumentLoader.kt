package io.github.psychocorn.reader.rendering.html

import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import io.github.psychocorn.reader.rendering.api.session.RenderFailure
import io.github.psychocorn.reader.rendering.webflow.FlowDocumentModel
import java.io.IOException

/** Исход разбора локального HTML-файла. */
internal sealed interface HtmlLoadOutcome {
    data class Loaded(val model: FlowDocumentModel) : HtmlLoadOutcome

    data class Failed(val reason: RenderFailure) : HtmlLoadOutcome
}

/**
 * Чтение и разбор локального HTML-файла. Метод блокирующий: движок вызывает
 * его на IO-диспетчере.
 *
 * Политика ошибок:
 * - `descriptor.format != HTML` — `UnsupportedFormat`;
 * - файл отсутствует/не читается/является каталогом — `CorruptedOrUnreadable`;
 * - содержимое начинается с сигнатуры чужого бинарного формата (PDF, ZIP, …) —
 *   `UnsupportedFormat`;
 * - байты не декодируются как текст (NUL-символы и т.п.) — `CorruptedOrUnreadable`;
 * - пустой/пробельный файл — НЕ ошибка: корректный пустой документ с одним
 *   пустым блоком и заголовком из `displayName` (HTML терпим к пустоте, а
 *   пользователь видит пустую страницу вместо ложной ошибки);
 * - неожиданные исключения разбора пробрасываются в движок и становятся
 *   `Internal`.
 */
internal object HtmlDocumentLoader {
    fun load(source: DocumentSource): HtmlLoadOutcome {
        if (source.descriptor.format != DocumentFormat.HTML) {
            return HtmlLoadOutcome.Failed(RenderFailure.UnsupportedFormat)
        }
        val file = source.file
        if (!file.isFile) return HtmlLoadOutcome.Failed(RenderFailure.CorruptedOrUnreadable)
        val bytes: ByteArray = try {
            file.readBytes()
        } catch (_: IOException) {
            return HtmlLoadOutcome.Failed(RenderFailure.CorruptedOrUnreadable)
        } catch (_: SecurityException) {
            return HtmlLoadOutcome.Failed(RenderFailure.CorruptedOrUnreadable)
        }
        if (HtmlCharsetDetector.looksLikeForeignBinary(bytes)) {
            return HtmlLoadOutcome.Failed(RenderFailure.UnsupportedFormat)
        }
        val decoded = HtmlCharsetDetector.decode(bytes)
            ?: return HtmlLoadOutcome.Failed(RenderFailure.CorruptedOrUnreadable)
        val model = HtmlSanitizer.sanitize(decoded.text, source.descriptor.displayName)
        return HtmlLoadOutcome.Loaded(model)
    }
}
