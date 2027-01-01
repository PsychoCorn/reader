package io.github.psychocorn.reader.rendering.docx

import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Генерация минимальных DOCX-пакетов для тестов (без внешних библиотек). */
internal object DocxTestDocuments {
    const val WORD_NAMESPACE: String = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    const val STRICT_WORD_NAMESPACE: String = "http://purl.oclc.org/ooxml/wordprocessingml/main"

    val CONTENT_TYPES_XML: String = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>" +
        "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
        "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
        "<Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
        "<Override PartName=\"/word/document.xml\" " +
        "ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/>" +
        "</Types>"

    val ROOT_RELS_XML: String = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>" +
        "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
        "<Relationship Id=\"rId1\" " +
        "Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" " +
        "Target=\"word/document.xml\"/>" +
        "</Relationships>"

    /** Оборачивает тело в `w:document`/`w:body` с обычным WordprocessingML-namespace. */
    fun document(body: String, namespace: String = WORD_NAMESPACE): String =
        "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>" +
            "<w:document xmlns:w=\"$namespace\"><w:body>$body</w:body></w:document>"

    /** Абзац с одним run и одним `w:t` (текст экранируется как XML). */
    fun paragraph(text: String): String =
        "<w:p><w:r><w:t xml:space=\"preserve\">${xmlEscape(text)}</w:t></w:r></w:p>"

    fun xmlEscape(text: String): String = buildString(text.length) {
        for (symbol in text) {
            when (symbol) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> append(symbol)
            }
        }
    }

    /**
     * Пишет DOCX в [file]: `[Content_Types].xml`, `_rels/.rels` и, если не
     * отключено, `word/document.xml`.
     */
    fun writeDocx(
        file: File,
        documentXml: String? = document(""),
        contentTypes: Boolean = true,
        documentPart: Boolean = true,
    ): File {
        val entries = LinkedHashMap<String, ByteArray>()
        if (contentTypes) entries["[Content_Types].xml"] = CONTENT_TYPES_XML.toByteArray(Charsets.UTF_8)
        entries["_rels/.rels"] = ROOT_RELS_XML.toByteArray(Charsets.UTF_8)
        if (documentPart && documentXml != null) {
            entries["word/document.xml"] = documentXml.toByteArray(Charsets.UTF_8)
        }
        writeZip(file, entries)
        return file
    }

    fun writeZip(file: File, entries: Map<String, ByteArray>): File {
        ZipOutputStream(FileOutputStream(file)).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return file
    }

    /**
     * Длинный корректный документ: абзацы суммарно заметно длиннее
     * `stepChars = 900`, чтобы контрактные шаги вперёд/назад давали несколько
     * различных позиций.
     */
    fun longBody(paragraphs: Int = 12): String = buildString {
        for (index in 0 until paragraphs) {
            val text = "Абзац $index. " + "Проверочный текст для шагов навигации по потоку DOCX. ".repeat(7)
            append(paragraph(text))
        }
    }

    /**
     * Минимальный CFB-контейнер: 8-байтная сигнатура OLE2 и имена потоков в
     * UTF-16LE (как в каталоге CFB). Нужен только для классификации ошибок.
     */
    fun writeCfb(file: File, markers: List<String>): File {
        val bytes = ByteArray(4096)
        byteArrayOf(
            0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(),
            0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte(),
        ).copyInto(bytes)
        var offset = 512
        for (marker in markers) {
            val encoded = marker.toByteArray(Charsets.UTF_16LE)
            encoded.copyInto(bytes, offset)
            offset += encoded.size + 2
        }
        file.writeBytes(bytes)
        return file
    }

    private val longDocumentXml: String by lazy { document(longBody()) }

    /** Один и тот же длинный документ на диске (создаётся один раз). */
    fun longDocumentFile(directory: File, name: String = "long.docx"): File {
        val file = File(directory, name)
        if (!file.isFile) {
            writeDocx(file, documentXml = longDocumentXml)
        }
        return file
    }
}
