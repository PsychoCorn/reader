package io.github.psychocorn.reader.rendering.docx

import io.github.psychocorn.reader.rendering.api.session.RenderFailure
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.StringReader
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import javax.xml.XMLConstants
import javax.xml.parsers.ParserConfigurationException
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.ext.DefaultHandler2

/** Результат чтения DOCX-пакета на стороне Kotlin. */
internal sealed interface DocxReadResult {
    /** Логические блоки основного потока; для пустого потока — один пустой блок. */
    data class Success(val blocks: List<String>) : DocxReadResult

    data class Failure(val reason: RenderFailure) : DocxReadResult
}

/**
 * Чтение логических блоков DOCX без WebView и без внешних библиотек.
 *
 * Это «холодный» снимок основного потока для логической навигации до
 * привязки поверхности: блоки — прямые дочерние `w:p` и `w:tbl` элемента
 * `w:body` в порядке документа (`w:sectPr` и прочие дети тела не блоки).
 * После вёрстки docx-preview фактический DOM-список блоков приходит из JS
 * (`onRuntimeBlocks`) и заменяет этот снимок; поэтому расхождение с DOM не
 * ломает навигацию, а лишь уточняется после загрузки WebView.
 *
 * Безопасность разбора: читаются только два элемента ZIP-пакета
 * (`[Content_Types].xml` — проверка наличия, `word/document.xml` — разбор),
 * внешние связи и ресурсы не читаются, DTD/сущности запрещены, внешние
 * сущности не разрешаются, размер файла не ограничивается.
 */
internal object DocxDocumentReader {
    const val CONTENT_TYPES_PART: String = "[Content_Types].xml"
    const val DOCUMENT_PART: String = "word/document.xml"

    /** Сигнатура Compound File Binary (OLE2): так выглядит зашифрованный OOXML и старый .doc. */
    private val CFB_MAGIC = byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte())

    /** Имена потоков зашифрованного OOXML (UTF-16LE в каталоге CFB). */
    private val ENCRYPTED_OOXML_MARKERS = listOf("EncryptedPackage", "EncryptionInfo")

    fun read(file: File): DocxReadResult {
        return try {
            readChecked(file)
        } catch (_: IOException) {
            // ZipException (битый ZIP), ошибки ввода-вывода, обрыв потока.
            DocxReadResult.Failure(RenderFailure.CorruptedOrUnreadable)
        } catch (_: SAXException) {
            // Не well-formed XML, DOCTYPE, неожиданная структура.
            DocxReadResult.Failure(RenderFailure.CorruptedOrUnreadable)
        } catch (_: SecurityException) {
            DocxReadResult.Failure(RenderFailure.CorruptedOrUnreadable)
        } catch (_: ParserConfigurationException) {
            DocxReadResult.Failure(RenderFailure.Internal)
        } catch (_: Exception) {
            DocxReadResult.Failure(RenderFailure.Internal)
        }
    }

    private fun readChecked(file: File): DocxReadResult {
        if (!file.isFile || !file.canRead() || file.length() <= 0L) {
            return DocxReadResult.Failure(RenderFailure.CorruptedOrUnreadable)
        }
        if (hasCfbSignature(file)) {
            // Зашифрованный DOCX — это OLE/CFB-контейнер с потоками
            // EncryptedPackage/EncryptionInfo; отличить его от старого .doc
            // можно по именам потоков в каталоге CFB. Если признаков
            // шифрования нет, это нечитаемый нами контейнер (старый .doc или
            // другой OLE-файл) — честнее сообщить о повреждении, чем звать
            // вводить пароль, которого для .doc не существует.
            return if (hasEncryptedOoxmlMarkers(file)) {
                DocxReadResult.Failure(RenderFailure.PasswordRequired)
            } else {
                DocxReadResult.Failure(RenderFailure.CorruptedOrUnreadable)
            }
        }
        return ZipFile(file).use { zip ->
            val contentTypes = zip.findPart(CONTENT_TYPES_PART)
            val document = zip.findPart(DOCUMENT_PART)
            if (contentTypes == null || document == null) {
                return@use DocxReadResult.Failure(RenderFailure.CorruptedOrUnreadable)
            }
            zip.getInputStream(document).use { stream ->
                val blocks = DocumentXmlParser().parse(stream)
                if (blocks == null) {
                    DocxReadResult.Failure(RenderFailure.CorruptedOrUnreadable)
                } else {
                    DocxReadResult.Success(blocks.ifEmpty { listOf("") })
                }
            }
        }
    }

    /**
     * Находит часть пакета. OPC-имена регистронезависимы; некоторые генераторы
     * пишут ведущий `/`, поэтому дополнительно ищем по нормализованному имени.
     */
    private fun ZipFile.findPart(name: String): ZipEntry? {
        val wanted = name.trimStart('/')
        getEntry(wanted)?.takeUnless { it.isDirectory }?.let { return it }
        getEntry("/$wanted")?.takeUnless { it.isDirectory }?.let { return it }
        return entries().asSequence().firstOrNull { entry ->
            !entry.isDirectory && entry.name.trimStart('/').equals(wanted, ignoreCase = true)
        }
    }

    private fun hasCfbSignature(file: File): Boolean {
        val magic = ByteArray(4)
        val read = FileInputStream(file).use { input -> readFully(input, magic) }
        if (read < CFB_MAGIC.size) return false
        return CFB_MAGIC.indices.all { magic[it] == CFB_MAGIC[it] }
    }

    private fun hasEncryptedOoxmlMarkers(file: File): Boolean =
        ENCRYPTED_OOXML_MARKERS.any { marker -> containsUtf16Le(file, marker) }

    /**
     * Ищет строку в кодировке UTF-16LE в файле потоково, с перекрытием на
     * длину шаблона. Имена потоков CFB хранятся в каталоге именно в UTF-16LE.
     */
    private fun containsUtf16Le(file: File, text: String): Boolean {
        val pattern = text.toByteArray(Charsets.UTF_16LE)
        if (pattern.isEmpty()) return false
        val buffer = ByteArray(SCAN_CHUNK_BYTES)
        var carry = 0
        FileInputStream(file).use { input ->
            while (true) {
                val read = input.read(buffer, carry, buffer.size - carry)
                if (read < 0) return false
                val length = carry + read
                if (indexOf(buffer, length, pattern) >= 0) return true
                carry = minOf(pattern.size - 1, length)
                System.arraycopy(buffer, length - carry, buffer, 0, carry)
            }
        }
    }

    private fun indexOf(haystack: ByteArray, length: Int, needle: ByteArray): Int {
        if (needle.isEmpty() || length < needle.size) return -1
        val last = length - needle.size
        var start = 0
        while (start <= last) {
            var offset = 0
            while (offset < needle.size && haystack[start + offset] == needle[offset]) offset += 1
            if (offset == needle.size) return start
            start += 1
        }
        return -1
    }

    private fun readFully(input: InputStream, target: ByteArray): Int {
        var total = 0
        while (total < target.size) {
            val read = input.read(target, total, target.size - total)
            if (read < 0) break
            total += read
        }
        return total
    }

    private const val SCAN_CHUNK_BYTES: Int = 256 * 1024
}

/**
 * Потоковый разбор `word/document.xml`.
 *
 * Используется SAX из JDK/Android (без DOM): документ может быть большим, а
 * нам нужны только тексты прямых блочных детей `w:body`. Пространства имён
 * проверяются (WordprocessingML Transitional и Strict), поэтому `m:t` формул
 * и чужие элементы не попадают в текст; `w:tab` внутри `w:pPr/w:tabs` — это
 * позиция табуляции, а не символ, и она игнорируется, потому что учитываются
 * только элементы внутри `w:r`.
 */
private class DocumentXmlParser {
    /** Возвращает блоки либо `null`, если XML не является телом Word-документа. */
    fun parse(input: InputStream): List<String>? {
        val buffered = BufferedInputStream(input, PROBE_BYTES + 1024)
        buffered.mark(PROBE_BYTES + 1)
        val probe = ByteArray(PROBE_BYTES)
        val length = readUpTo(buffered, probe)
        buffered.reset()
        if (probeDeclaresDtd(probe, length)) return null

        val handler = BodyHandler()
        val factory = SAXParserFactory.newInstance()
        factory.isNamespaceAware = true
        factory.isValidating = false
        harden(factory)
        val parser = factory.newSAXParser()
        val reader = parser.xmlReader
        reader.contentHandler = handler
        reader.errorHandler = handler
        reader.entityResolver = handler
        // Если парсер не поддерживает lexical-handler, DOCTYPE всё равно
        // отсекается пробой выше и (где поддерживается) disallow-doctype-decl.
        runCatching { reader.setProperty("http://xml.org/sax/properties/lexical-handler", handler) }
        reader.parse(InputSource(buffered))
        if (!handler.rootIsWordDocument || !handler.bodyFound) return null
        return handler.blocks
    }

    private fun harden(factory: SAXParserFactory) {
        runCatching { factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
        runCatching { factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { factory.setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        runCatching { factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
        runCatching { factory.isXIncludeAware = false }
    }

    private fun readUpTo(input: InputStream, buffer: ByteArray): Int {
        var total = 0
        while (total < buffer.size) {
            val read = input.read(buffer, total, buffer.size - total)
            if (read < 0) break
            total += read
        }
        return total
    }

    /**
     * В word/document.xml нет легитимных объявлений DTD. Проверяем префикс
     * файла (в UTF-8 или UTF-16 по BOM), чтобы не отдать потенциально
     * «миллион смехов» и внешние сущности парсеру, который не умеет
     * disallow-doctype-decl (некоторые версии Android).
     */
    private fun probeDeclaresDtd(probe: ByteArray, length: Int): Boolean {
        if (length <= 0) return false
        val charset = when {
            length >= 2 && probe[0] == 0xFE.toByte() && probe[1] == 0xFF.toByte() -> Charsets.UTF_16BE
            length >= 2 && probe[0] == 0xFF.toByte() && probe[1] == 0xFE.toByte() -> Charsets.UTF_16LE
            else -> Charsets.UTF_8
        }
        val head = String(probe, 0, length, charset).uppercase()
        return head.contains("<!DOCTYPE") || head.contains("<!ENTITY")
    }

    private class BodyHandler : DefaultHandler2() {
        private enum class BlockKind { PARAGRAPH, TABLE }

        var rootIsWordDocument: Boolean = false
            private set
        var bodyFound: Boolean = false
            private set
        val blocks: List<String> get() = result

        private val result = ArrayList<String>()
        private var depth = 0
        private var bodyDepth = -1
        private var blockKind: BlockKind? = null
        private var blockDepth = -1
        private var runDepth = 0
        private var textDepth = 0
        private var tableDepth = 0
        private val paragraphs = ArrayDeque<StringBuilder>()
        private var tableParagraphs = ArrayList<String>()
        private var paragraphText = ""

        override fun startDTD(name: String?, publicId: String?, systemId: String?) {
            throw SAXException("DOCTYPE запрещён в word/document.xml")
        }

        override fun resolveEntity(publicId: String?, systemId: String?): InputSource =
            InputSource(StringReader(""))

        override fun resolveEntity(
            name: String?,
            publicId: String?,
            baseURI: String?,
            systemId: String?,
        ): InputSource = InputSource(StringReader(""))

        override fun getExternalSubset(name: String?, baseURI: String?): InputSource? = null

        override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
            depth += 1
            val name = localName ?: qName ?: ""
            val word = isWordNamespace(uri)
            if (depth == 1) {
                rootIsWordDocument = word && name == "document"
                return
            }
            if (!rootIsWordDocument) return

            if (!bodyFound) {
                if (word && name == "body") {
                    bodyFound = true
                    bodyDepth = depth
                }
                return
            }
            if (depth <= bodyDepth) return

            if (depth == bodyDepth + 1) {
                // Прямой ребёнок w:body: блоком считаем только w:p и w:tbl.
                if (!word || (name != "p" && name != "tbl")) return
                blockKind = if (name == "p") BlockKind.PARAGRAPH else BlockKind.TABLE
                blockDepth = depth
                paragraphText = ""
                tableParagraphs = ArrayList()
                paragraphs.clear()
                runDepth = 0
                textDepth = 0
                tableDepth = 0
            }
            val kind = blockKind ?: return
            if (!word) return
            when (name) {
                "p" -> paragraphs.addLast(StringBuilder())
                "tbl" -> if (kind == BlockKind.TABLE) tableDepth += 1
                "r" -> runDepth += 1
                "t" -> if (runDepth > 0) textDepth += 1
                "tab", "br", "cr" -> if (runDepth > 0) paragraphs.lastOrNull()?.append(' ')
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (textDepth <= 0 || length <= 0) return
            paragraphs.lastOrNull()?.append(ch, start, length)
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            val name = localName ?: qName ?: ""
            val kind = blockKind
            if (kind != null && isWordNamespace(uri)) {
                when (name) {
                    "t" -> if (textDepth > 0) textDepth -= 1
                    "r" -> if (runDepth > 0) runDepth -= 1
                    "p" -> {
                        val finished = paragraphs.removeLastOrNull()
                        if (finished != null) {
                            if (paragraphs.isEmpty()) {
                                // Внешний абзац: либо блок верхнего уровня, либо
                                // абзац внутри ячейки таблицы.
                                if (kind == BlockKind.TABLE) {
                                    tableParagraphs.add(finished.toString())
                                } else {
                                    paragraphText = finished.toString()
                                }
                            } else {
                                // Вложенный абзац (текстовое поле и т. п.) не
                                // создаёт отдельный блок: его текст остаётся
                                // частью внешнего абзаца.
                                paragraphs.last().append(finished)
                            }
                        }
                    }
                    "tbl" -> if (kind == BlockKind.TABLE && tableDepth > 0) tableDepth -= 1
                }
            }
            if (kind != null && depth == blockDepth) {
                val text = when (kind) {
                    BlockKind.PARAGRAPH -> paragraphText
                    BlockKind.TABLE -> tableParagraphs.joinToString(" ")
                }
                result.add(normalizeBlockText(text))
                blockKind = null
                blockDepth = -1
                paragraphs.clear()
                tableParagraphs = ArrayList()
                paragraphText = ""
                runDepth = 0
                textDepth = 0
                tableDepth = 0
            }
            depth -= 1
        }
    }

    private companion object {
        const val PROBE_BYTES: Int = 64 * 1024
    }
}

private val WORD_NAMESPACES: Set<String> = setOf(
    "http://schemas.openxmlformats.org/wordprocessingml/2006/main",
    "http://purl.oclc.org/ooxml/wordprocessingml/main",
)

private fun isWordNamespace(uri: String?): Boolean = uri != null && uri in WORD_NAMESPACES

/**
 * Схлопывание пробелов так же, как это делает `normalize()` в webflow.js
 * (`\s` в JavaScript включает неразрывные и прочие Unicode-пробелы).
 */
internal fun normalizeBlockText(raw: String): String = raw.replace(WHITESPACE_RUN, " ").trim()

private val WHITESPACE_RUN = Regex(
    "[\\s\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF]+",
)
