package io.github.psychocorn.reader.rendering.docx

import io.github.psychocorn.reader.rendering.api.session.RenderFailure
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Проверки извлечения логических блоков и классификации ошибок чтения.
 * Android API не нужны: разбор идёт средствами JDK (SAX + java.util.zip).
 */
class DocxDocumentReaderTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val counter = AtomicInteger()

    @Test
    fun `paragraphs empty paragraphs table and special characters keep document order`() {
        val body = buildString {
            append("<w:p><w:r><w:t>Первый абзац</w:t></w:r></w:p>")
            append("<w:p/>")
            append("<w:p><w:pPr><w:pStyle w:val=\"Heading1\"/></w:pPr><w:r><w:rPr><w:b/></w:rPr><w:t>Заголовок</w:t></w:r></w:p>")
            append("<w:tbl><w:tr><w:tc><w:p><w:r><w:t>Ячейка A</w:t></w:r></w:p></w:tc>")
            append("<w:tc><w:p><w:r><w:t>Ячейка B</w:t></w:r></w:p></w:tc></w:tr></w:tbl>")
            append("<w:p><w:r><w:t>Спецсимволы: &amp; &lt;тег&gt; &quot;кавычки&quot; &apos;апостроф&apos; &#x41; &#1046; «ёлка» — 😀</w:t></w:r></w:p>")
            append("<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/></w:sectPr>")
        }
        assertEquals(
            listOf(
                "Первый абзац",
                "",
                "Заголовок",
                "Ячейка A Ячейка B",
                "Спецсимволы: & <тег> \"кавычки\" 'апостроф' A Ж «ёлка» — 😀",
            ),
            blocksOf(body),
        )
    }

    @Test
    fun `multiple runs are concatenated and only w t text contributes`() {
        val body = "<w:p>" +
            "<w:r><w:t>При</w:t></w:r>" +
            "<w:r><w:t xml:space=\"preserve\"> вет</w:t></w:r>" +
            "<w:proofErr w:type=\"spellStart\"/>" +
            "<w:ins w:id=\"1\" w:author=\"a\"><w:r><w:t>ер</w:t></w:r></w:ins>" +
            "<w:r><w:instrText>PAGE</w:instrText></w:r>" +
            "<w:r><w:delText>Удалённый</w:delText></w:r>" +
            "</w:p>"
        assertEquals(listOf("При ветер"), blocksOf(body))
    }

    @Test
    fun `tab and break elements inside runs become spaces`() {
        val body = "<w:p><w:r>" +
            "<w:t>До</w:t><w:tab/><w:t>таба</w:t>" +
            "<w:br/><w:t>после</w:t>" +
            "<w:cr/><w:t>переноса</w:t>" +
            "</w:r></w:p>"
        assertEquals(listOf("До таба после переноса"), blocksOf(body))
    }

    @Test
    fun `tab stops in paragraph properties do not add spaces`() {
        val body = "<w:p>" +
            "<w:pPr><w:tabs><w:tab w:val=\"left\" w:pos=\"720\"/><w:tab w:val=\"right\" w:pos=\"9360\"/></w:tabs></w:pPr>" +
            "<w:r><w:t>Без табов</w:t></w:r>" +
            "</w:p>"
        assertEquals(listOf("Без табов"), blocksOf(body))
    }

    @Test
    fun `table collects cell paragraphs in document order`() {
        val body = buildString {
            append("<w:p><w:r><w:t>До таблицы</w:t></w:r></w:p>")
            append("<w:tbl><w:tblPr/><w:tblGrid><w:gridCol w:w=\"2000\"/></w:tblGrid>")
            append("<w:tr><w:tc><w:tcPr/>")
            append("<w:p><w:pPr><w:jc w:val=\"center\"/></w:pPr><w:r><w:t>Ячейка A</w:t></w:r></w:p>")
            append("<w:p><w:r><w:t>второй абзац</w:t></w:r></w:p>")
            append("</w:tc><w:tc><w:p><w:r><w:t>Ячейка B</w:t></w:r></w:p></w:tc></w:tr>")
            append("<w:tr><w:tc><w:p/></w:tc><w:tc><w:p><w:r><w:t>Ячейка D</w:t></w:r></w:p></w:tc></w:tr>")
            append("</w:tbl>")
            append("<w:p><w:r><w:t>После таблицы</w:t></w:r></w:p>")
        }
        assertEquals(
            listOf("До таблицы", "Ячейка A второй абзац Ячейка B Ячейка D", "После таблицы"),
            blocksOf(body),
        )
    }

    @Test
    fun `nested paragraph inside a drawing stays part of the outer paragraph`() {
        // Модель текстового поля: w:p, вложенный в w:drawing внутри run внешнего абзаца.
        val body = "<w:p>" +
            "<w:r><w:t>До </w:t></w:r>" +
            "<w:r><w:drawing><w:p><w:r><w:t>Внутри</w:t></w:r></w:p></w:drawing></w:r>" +
            "<w:r><w:t> После</w:t></w:r>" +
            "</w:p>"
        assertEquals(listOf("До Внутри После"), blocksOf(body))
    }

    @Test
    fun `empty body gives single empty block`() {
        assertEquals(listOf(""), blocksOf("<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/></w:sectPr>"))
        assertEquals(listOf(""), blocksOf(""))
    }

    @Test
    fun `blocks inside block level content control are not direct body blocks`() {
        // Снимок Kotlin повторяет контракт «прямые дети w:body»; содержимое
        // w:sdt подхватит DOM-путь docx-preview через onRuntimeBlocks.
        val body = "<w:sdt><w:sdtPr/><w:sdtContent>" +
            "<w:p><w:r><w:t>Внутри sdt</w:t></w:r></w:p>" +
            "</w:sdtContent></w:sdt>" +
            "<w:p><w:r><w:t>Прямой абзац</w:t></w:r></w:p>"
        assertEquals(listOf("Прямой абзац"), blocksOf(body))
    }

    @Test
    fun `strict ooxml namespace is accepted`() {
        val file = writeDocument(
            DocxTestDocuments.document(
                DocxTestDocuments.paragraph("Строгий стандарт"),
                DocxTestDocuments.STRICT_WORD_NAMESPACE,
            ),
        )
        assertEquals(
            listOf("Строгий стандарт"),
            (DocxDocumentReader.read(file) as DocxReadResult.Success).blocks,
        )
    }

    @Test
    fun `utf16 encoded document xml is parsed`() {
        val xml = DocxTestDocuments.document(DocxTestDocuments.paragraph("Юникод в UTF-16"))
            .replace("encoding=\"UTF-8\"", "encoding=\"UTF-16\"")
        val bytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + xml.toByteArray(Charsets.UTF_16LE)
        val file = temporaryFolder.newFile("utf16-${counter.incrementAndGet()}.docx")
        DocxTestDocuments.writeZip(
            file,
            mapOf(
                "[Content_Types].xml" to DocxTestDocuments.CONTENT_TYPES_XML.toByteArray(Charsets.UTF_8),
                "word/document.xml" to bytes,
            ),
        )
        assertEquals(
            listOf("Юникод в UTF-16"),
            (DocxDocumentReader.read(file) as DocxReadResult.Success).blocks,
        )
    }

    @Test
    fun `unicode spaces are normalized like webflow js`() {
        val body = "<w:p><w:r><w:t>Слово\u00A0\u00A0слово\u2003и\u2009ещё</w:t></w:r></w:p>"
        assertEquals(listOf("Слово слово и ещё"), blocksOf(body))
    }

    @Test
    fun `zip without content types is corrupted`() {
        val file = temporaryFolder.newFile("no-types-${counter.incrementAndGet()}.docx")
        DocxTestDocuments.writeDocx(
            file,
            documentXml = DocxTestDocuments.document(DocxTestDocuments.paragraph("Текст")),
            contentTypes = false,
        )
        assertFailure(RenderFailure.CorruptedOrUnreadable, file)
    }

    @Test
    fun `zip without document part is corrupted`() {
        val file = temporaryFolder.newFile("no-doc-${counter.incrementAndGet()}.docx")
        DocxTestDocuments.writeDocx(file, documentPart = false)
        assertFailure(RenderFailure.CorruptedOrUnreadable, file)
    }

    @Test
    fun `garbage empty and missing files are corrupted`() {
        val garbage = temporaryFolder.newFile("garbage-${counter.incrementAndGet()}.docx")
        garbage.writeText("это не zip и не docx")
        assertFailure(RenderFailure.CorruptedOrUnreadable, garbage)

        val empty = temporaryFolder.newFile("empty-${counter.incrementAndGet()}.docx")
        assertFailure(RenderFailure.CorruptedOrUnreadable, empty)

        val missing = File(temporaryFolder.root, "missing-${counter.incrementAndGet()}.docx")
        assertFailure(RenderFailure.CorruptedOrUnreadable, missing)

        val directory = temporaryFolder.newFolder("dir-${counter.incrementAndGet()}")
        assertFailure(RenderFailure.CorruptedOrUnreadable, directory)
    }

    @Test
    fun `malformed xml is corrupted`() {
        val file = writeDocument(
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" +
                "<w:document xmlns:w=\"${DocxTestDocuments.WORD_NAMESPACE}\"><w:body><w:p><w:r><w:t>обрыв",
        )
        assertFailure(RenderFailure.CorruptedOrUnreadable, file)
    }

    @Test
    fun `xml without body or with foreign root is corrupted`() {
        assertFailure(
            RenderFailure.CorruptedOrUnreadable,
            writeDocument("<w:document xmlns:w=\"${DocxTestDocuments.WORD_NAMESPACE}\"><w:x/></w:document>"),
        )
        assertFailure(
            RenderFailure.CorruptedOrUnreadable,
            writeDocument("<root><body><p>чужой документ</p></body></root>"),
        )
        assertFailure(
            RenderFailure.CorruptedOrUnreadable,
            writeDocument("<document><body><p>без пространства имён</p></body></document>"),
        )
    }

    @Test
    fun `doctype and entity declarations are rejected without expanding entities`() {
        val xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" +
            "<!DOCTYPE w:document [<!ENTITY xxe SYSTEM \"file:///etc/hostname\">]>" +
            "<w:document xmlns:w=\"${DocxTestDocuments.WORD_NAMESPACE}\">" +
            "<w:body><w:p><w:r><w:t>&xxe;</w:t></w:r></w:p></w:body></w:document>"
        assertFailure(RenderFailure.CorruptedOrUnreadable, writeDocument(xml))

        val internalOnly = "<?xml version=\"1.0\"?>" +
            "<!DOCTYPE w:document [<!ENTITY lol \"lol\">]>" +
            "<w:document xmlns:w=\"${DocxTestDocuments.WORD_NAMESPACE}\">" +
            "<w:body><w:p><w:r><w:t>&lol;</w:t></w:r></w:p></w:body></w:document>"
        assertFailure(RenderFailure.CorruptedOrUnreadable, writeDocument(internalOnly))
    }

    @Test
    fun `cfb container with encrypted ooxml streams requires a password`() {
        assertFailure(RenderFailure.PasswordRequired, cfbFile(listOf("EncryptedPackage")))
        assertFailure(RenderFailure.PasswordRequired, cfbFile(listOf("EncryptionInfo")))
    }

    @Test
    fun `cfb container without encryption markers is corrupted`() {
        // Старый .doc или другой OLE-контейнер: это не DOCX-пакет, и пароль
        // здесь ни при чём.
        assertFailure(RenderFailure.CorruptedOrUnreadable, cfbFile(emptyList()))
        assertFailure(RenderFailure.CorruptedOrUnreadable, cfbFile(listOf("WordDocument")))
    }

    private fun cfbFile(markers: List<String>): File =
        DocxTestDocuments.writeCfb(
            temporaryFolder.newFile("cfb-${counter.incrementAndGet()}.docx"),
            markers,
        )

    private fun blocksOf(body: String): List<String> {
        val file = writeDocument(DocxTestDocuments.document(body))
        val result = DocxDocumentReader.read(file)
        assertTrue("Ожидался успех, получено $result", result is DocxReadResult.Success)
        return (result as DocxReadResult.Success).blocks
    }

    private fun writeDocument(xml: String): File {
        val file = temporaryFolder.newFile("doc-${counter.incrementAndGet()}.docx")
        return DocxTestDocuments.writeDocx(file, documentXml = xml)
    }

    private fun assertFailure(expected: RenderFailure, file: File) {
        val result = DocxDocumentReader.read(file)
        assertTrue("Для ${file.name} ожидалась ошибка $expected, получено $result", result is DocxReadResult.Failure)
        assertEquals(expected, (result as DocxReadResult.Failure).reason)
    }
}
