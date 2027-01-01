package io.github.psychocorn.reader.rendering.fb2

import android.net.Uri
import io.github.psychocorn.reader.rendering.api.model.DocumentDescriptor
import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import io.github.psychocorn.reader.rendering.webflow.FlowDocumentModel
import java.io.File
import java.util.Base64
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

internal object Fb2TestSupport {
    const val PNG_BASE64: String =
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=="

    fun source(
        xml: String,
        format: DocumentFormat = DocumentFormat.FB2,
        name: String = "test.fb2",
        id: String? = null,
    ): DocumentSource = source(xml.toByteArray(Charsets.UTF_8), format, name, id)

    fun source(
        bytes: ByteArray,
        format: DocumentFormat = DocumentFormat.FB2,
        name: String = "test.fb2",
        id: String? = null,
    ): DocumentSource {
        val file = File.createTempFile("fb2-test-", ".fb2").apply {
            writeBytes(bytes)
            deleteOnExit()
        }
        val descriptor = DocumentDescriptor(
            id = DocumentId(id ?: "fb2-test-${System.nanoTime()}"),
            displayName = name,
            format = format,
            sizeBytes = bytes.size.toLong(),
        )
        return object : DocumentSource {
            override val descriptor: DocumentDescriptor = descriptor
            override val file: File = file
            override val uri: Uri
                get() = throw UnsupportedOperationException("FB2-движок не обращается к uri")
        }
    }

    fun parse(xml: String): FlowDocumentModel = Fb2DocumentParser.parse(source(xml))

    fun base64(text: String): String = Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))

    fun base64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    fun dataUri(bytes: ByteArray, mime: String): String = "data:$mime;base64," + base64(bytes)

    fun marked(htmlBody: String): List<Element> =
        Jsoup.parseBodyFragment(htmlBody).body().select("[data-flow-block]")

    /**
     * Проверяет главный инвариант моста: элементы с `data-flow-block` идут
     * подряд 0..lastIndex, а их нормализованный `textContent` совпадает с
     * текстом блока. Для HTML используется HTML-парсер, как в WebView.
     */
    fun assertBlocksMatchHtml(model: FlowDocumentModel) {
        val elements = marked(model.htmlBody)
        assertEquals("Число элементов data-flow-block должно совпадать с числом блоков", model.blocks.size, elements.size)
        elements.forEachIndexed { index, element ->
            assertEquals("Индексы блоков должны идти подряд", index.toString(), element.attr("data-flow-block"))
            assertEquals(
                "Текст блока $index не совпадает с textContent элемента",
                model.blocks[index].text,
                normalizeFlowText(element.rawTextContent()),
            )
        }
        model.blocks.forEachIndexed { index, block ->
            assertTrue("id блока $index не должен быть пустым", block.id.isNotBlank())
        }
    }
}
