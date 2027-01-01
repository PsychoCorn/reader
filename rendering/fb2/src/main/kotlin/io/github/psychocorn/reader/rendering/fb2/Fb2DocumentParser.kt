package io.github.psychocorn.reader.rendering.fb2

import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import io.github.psychocorn.reader.rendering.api.session.RenderFailure
import io.github.psychocorn.reader.rendering.webflow.FlowDocumentModel
import java.io.IOException
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import javax.xml.XMLConstants
import javax.xml.parsers.ParserConfigurationException
import javax.xml.parsers.SAXParserFactory
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import org.xml.sax.EntityResolver
import org.xml.sax.ErrorHandler
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.SAXParseException
import org.xml.sax.helpers.DefaultHandler

/** Ожидаемая ошибка разбора/чтения файла; движок переводит её в [RenderFailure]. */
internal class Fb2ParseException(
    val reason: RenderFailure,
    cause: Throwable? = null,
) : Exception("Не удалось разобрать FB2: $reason", cause)

/**
 * Чтение и разбор FictionBook 2.
 *
 * Порядок: файл → строгое декодирование (BOM/XML-декларация) → проверка
 * корректности XML штатным SAX-парсером с отключёнными внешними сущностями и
 * DTD → разбор в jsoup XML DOM (jsoup не раскрывает пользовательские
 * сущности) → извлечение метаданных и безопасная конвертация в HTML.
 *
 * Исключения чтения/кодировки/XML дают [RenderFailure.CorruptedOrUnreadable];
 * ошибки окружения (не удалось создать XML-парсер) — [RenderFailure.Internal].
 */
internal object Fb2DocumentParser {
    fun parse(source: DocumentSource): FlowDocumentModel {
        val bytes = readBytes(source)
            ?: throw Fb2ParseException(RenderFailure.CorruptedOrUnreadable)
        val xml = Fb2TextDecoder.decode(bytes)
        if (!Fb2XmlWellFormedness.isWellFormed(xml)) {
            throw Fb2ParseException(RenderFailure.CorruptedOrUnreadable)
        }
        val document = try {
            Jsoup.parse(xml, "", Parser.xmlParser())
        } catch (error: Exception) {
            throw Fb2ParseException(RenderFailure.CorruptedOrUnreadable, error)
        }
        val root = document.children().singleOrNull()
            ?: throw Fb2ParseException(RenderFailure.CorruptedOrUnreadable)
        if (root.localName() != "FictionBook") {
            throw Fb2ParseException(RenderFailure.CorruptedOrUnreadable)
        }

        val titleInfo = root.directChild("description")?.directChild("title-info")
        val title = titleInfo?.directChild("book-title")
            ?.rawTextContent()
            ?.let(::normalizeFlowText)
            ?.takeIf { it.isNotEmpty() }
        val authors = titleInfo?.directChildren("author")
            ?.mapNotNull(::authorName)
            ?.distinct()
            .orEmpty()

        val binaries = LinkedHashMap<String, Element>()
        for (binary in root.directChildren("binary")) {
            val id = binary.attrByLocal("id")
                ?.trim()
                ?.removePrefix("#")
                ?.takeIf { it.isNotEmpty() }
                ?: continue
            if (id !in binaries) binaries[id] = binary
        }

        val bodies = root.directChildren("body")
        return Fb2HtmlConverter(bodies, binaries).convert(title, authors)
    }

    private fun readBytes(source: DocumentSource): ByteArray? {
        val file = source.file
        if (!file.isFile || !file.canRead()) return null
        return try {
            file.readBytes()
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    private fun authorName(author: Element): String? {
        val parts = ArrayList<String>(3)
        for (partName in AUTHOR_NAME_PARTS) {
            val part = author.directChild(partName)
                ?.rawTextContent()
                ?.let(::normalizeFlowText)
                ?.takeIf { it.isNotEmpty() }
                ?: continue
            parts += part
        }
        if (parts.isEmpty()) {
            author.directChild("nickname")
                ?.rawTextContent()
                ?.let(::normalizeFlowText)
                ?.takeIf { it.isNotEmpty() }
                ?.let(parts::add)
        }
        return parts.joinToString(" ").takeIf { it.isNotBlank() }
    }

    private val AUTHOR_NAME_PARTS = listOf("first-name", "middle-name", "last-name")
}

/**
 * Декодирование байтов FB2.
 *
 * BOM имеет приоритет; без BOM кодировка берётся из XML-декларации
 * (`windows-1251`, `koi8-r`, `utf-8`, …). Без BOM и декларации пробуем
 * строгий UTF-8, затем windows-1251 — так читаются старые книги без
 * декларации. Неизвестная кодировка или невалидные байты — повреждённый файл.
 */
internal object Fb2TextDecoder {
    private val XML_DECLARATION_ENCODING = Regex(
        """^\uFEFF?\s*<\?xml\s[^>]*?encoding\s*=\s*["']([^"']+)["']""",
        RegexOption.IGNORE_CASE,
    )

    private data class Detection(val charset: Charset, val offset: Int, val declared: Boolean)

    fun decode(bytes: ByteArray): String {
        if (bytes.isEmpty()) throw Fb2ParseException(RenderFailure.CorruptedOrUnreadable)
        val detection = detect(bytes)
        val decoded = decodeStrict(bytes, detection.offset, detection.charset)
        if (decoded != null) return decoded.removePrefix("\uFEFF")
        if (!detection.declared) {
            val fallback = WINDOWS_1251?.let { decodeStrict(bytes, 0, it) }
            if (fallback != null) return fallback.removePrefix("\uFEFF")
        }
        throw Fb2ParseException(RenderFailure.CorruptedOrUnreadable)
    }

    private fun detect(bytes: ByteArray): Detection {
        when {
            startsWith(bytes, 0xEF, 0xBB, 0xBF) -> return Detection(StandardCharsets.UTF_8, 3, true)
            startsWith(bytes, 0x00, 0x00, 0xFE, 0xFF) -> return Detection(requireCharset("UTF-32BE"), 4, true)
            startsWith(bytes, 0xFF, 0xFE, 0x00, 0x00) -> return Detection(requireCharset("UTF-32LE"), 4, true)
            startsWith(bytes, 0xFE, 0xFF) -> return Detection(StandardCharsets.UTF_16BE, 2, true)
            startsWith(bytes, 0xFF, 0xFE) -> return Detection(StandardCharsets.UTF_16LE, 2, true)
        }
        if (bytes.size >= 4) {
            when {
                startsWith(bytes, 0x00, 0x00, 0x00, 0x3C) -> return Detection(requireCharset("UTF-32BE"), 0, true)
                startsWith(bytes, 0x3C, 0x00, 0x00, 0x00) -> return Detection(requireCharset("UTF-32LE"), 0, true)
                startsWith(bytes, 0x00, 0x3C, 0x00, 0x3F) -> return Detection(StandardCharsets.UTF_16BE, 0, true)
                startsWith(bytes, 0x3C, 0x00, 0x3F, 0x00) -> return Detection(StandardCharsets.UTF_16LE, 0, true)
            }
        }
        val head = String(bytes, 0, minOf(bytes.size, 1024), StandardCharsets.ISO_8859_1)
        val declared = XML_DECLARATION_ENCODING.find(head)?.groupValues?.get(1)?.trim()
        if (!declared.isNullOrEmpty()) {
            val charset = try {
                Charset.forName(declared)
            } catch (_: Exception) {
                throw Fb2ParseException(RenderFailure.CorruptedOrUnreadable)
            }
            return Detection(charset, 0, true)
        }
        return Detection(StandardCharsets.UTF_8, 0, false)
    }

    private fun decodeStrict(bytes: ByteArray, offset: Int, charset: Charset): String? {
        if (offset >= bytes.size) return ""
        val decoder = charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(bytes, offset, bytes.size - offset)).toString()
        } catch (_: CharacterCodingException) {
            null
        } catch (_: UnsupportedOperationException) {
            null
        }
    }

    private fun startsWith(bytes: ByteArray, vararg prefix: Int): Boolean {
        if (bytes.size < prefix.size) return false
        for (index in prefix.indices) {
            if ((bytes[index].toInt() and 0xFF) != prefix[index]) return false
        }
        return true
    }

    private fun requireCharset(name: String): Charset =
        runCatching { Charset.forName(name) }.getOrNull()
            ?: throw Fb2ParseException(RenderFailure.CorruptedOrUnreadable)

    /** windows-1251 есть в стандартном наборе Android; при её отсутствии просто нет fallback. */
    private val WINDOWS_1251: Charset? by lazy {
        runCatching { Charset.forName("windows-1251") }.getOrNull()
    }
}

/**
 * Строгая проверка корректности XML.
 *
 * jsoup в XML-режиме терпим к незакрытым тегам, поэтому для «битого» файла
 * нужен настоящий XML-парсер. Он используется только как валидатор:
 * содержимое результата не берётся. Внешние общие/параметрические сущности и
 * загрузка внешнего DTD отключены, а [EntityResolver] возвращает пустой
 * источник. Дополнительно сам DOCTYPE (вместе с внутренним подмножеством)
 * вырезается из строки до валидатора: так результат не зависит от того,
 * пытается ли платформенный Expat/Xerces загружать внешний DTD, а
 * объявленные в DOCTYPE сущности не раскрываются. Обычные FB2 с DOCTYPE
 * проходят проверку, потому что DTD не нужен для проверки корректности XML.
 * Ссылка на сущность из DOCTYPE после вырезания становится необъявленной и
 * даёт ошибку разбора; в любом случае jsoup такие сущности не раскрывает.
 */
internal object Fb2XmlWellFormedness {
    private const val EXTERNAL_GENERAL_ENTITIES = "http://xml.org/sax/features/external-general-entities"
    private const val EXTERNAL_PARAMETER_ENTITIES = "http://xml.org/sax/features/external-parameter-entities"
    private const val LOAD_EXTERNAL_DTD = "http://apache.org/xml/features/nonvalidating/load-external-dtd"

    fun isWellFormed(xml: String): Boolean {
        val checkedXml = withoutDoctype(xml)
        val factory = SAXParserFactory.newInstance()
        factory.isNamespaceAware = true
        factory.isValidating = false
        setFeature(factory, EXTERNAL_GENERAL_ENTITIES, false)
        setFeature(factory, EXTERNAL_PARAMETER_ENTITIES, false)
        setFeature(factory, LOAD_EXTERNAL_DTD, false)
        setFeature(factory, XMLConstants.FEATURE_SECURE_PROCESSING, true)

        val parser = try {
            factory.newSAXParser()
        } catch (error: ParserConfigurationException) {
            throw Fb2ParseException(RenderFailure.Internal, error)
        } catch (error: SAXException) {
            throw Fb2ParseException(RenderFailure.Internal, error)
        }
        val reader = try {
            parser.xmlReader
        } catch (error: SAXException) {
            throw Fb2ParseException(RenderFailure.Internal, error)
        }
        runCatching { reader.setFeature(EXTERNAL_GENERAL_ENTITIES, false) }
        runCatching { reader.setFeature(EXTERNAL_PARAMETER_ENTITIES, false) }
        runCatching { reader.setFeature(LOAD_EXTERNAL_DTD, false) }
        runCatching { reader.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
        // В android.jar констант ACCESS_EXTERNAL_* может не быть, поэтому
        // используем стандартные имена свойств JAXP; на платформах без их
        // поддержки runCatching безопасно игнорирует отказ.
        runCatching { parser.setProperty("http://javax.xml.XMLConstants/property/accessExternalDTD", "") }
        runCatching { parser.setProperty("http://javax.xml.XMLConstants/property/accessExternalSchema", "") }
        reader.entityResolver = EntityResolver { _, _ -> InputSource(StringReader("")) }
        reader.errorHandler = object : ErrorHandler {
            override fun warning(exception: SAXParseException) = Unit

            override fun error(exception: SAXParseException) {
                throw exception
            }

            override fun fatalError(exception: SAXParseException) {
                throw exception
            }
        }
        reader.contentHandler = DefaultHandler()
        return try {
            reader.parse(InputSource(StringReader(checkedXml)))
            true
        } catch (_: SAXException) {
            false
        } catch (_: IOException) {
            false
        }
    }

    private fun setFeature(factory: SAXParserFactory, feature: String, value: Boolean) {
        runCatching { factory.setFeature(feature, value) }
    }

    /**
     * Удаляет `<!DOCTYPE ... [ ... ]>` из пролога, не трогая комментарии,
     * инструкции обработки и корневой элемент. Сканер учитывает кавычки и
     * вложенность `[ ]` внутреннего подмножества; после первого элемента
     * пролога остальная строка копируется без изменений.
     */
    internal fun withoutDoctype(xml: String): String {
        val out = StringBuilder(xml.length)
        var index = 0
        while (index < xml.length) {
            val char = xml[index]
            if (char.isWhitespace() || char == '\uFEFF') {
                out.append(char)
                index += 1
                continue
            }
            if (xml.startsWith("<?", index)) {
                val end = xml.indexOf("?>", index + 2)
                if (end < 0) {
                    out.append(xml, index, xml.length)
                    break
                }
                out.append(xml, index, end + 2)
                index = end + 2
                continue
            }
            if (xml.startsWith("<!--", index)) {
                val end = xml.indexOf("-->", index + 4)
                if (end < 0) {
                    out.append(xml, index, xml.length)
                    break
                }
                out.append(xml, index, end + 3)
                index = end + 3
                continue
            }
            if (xml.startsWith("<!DOCTYPE", index)) {
                index = skipDoctype(xml, index)
                out.append(' ')
                continue
            }
            // Начался корневой элемент: пролог закончен.
            out.append(xml, index, xml.length)
            break
        }
        return out.toString()
    }

    private fun skipDoctype(xml: String, start: Int): Int {
        var index = start + "<!DOCTYPE".length
        var bracketDepth = 0
        var quote: Char? = null
        while (index < xml.length) {
            val char = xml[index]
            if (quote != null) {
                if (char == quote) quote = null
            } else {
                when (char) {
                    '"', '\'' -> quote = char
                    '[' -> bracketDepth += 1
                    ']' -> if (bracketDepth > 0) bracketDepth -= 1
                    '>' -> if (bracketDepth == 0) return index + 1
                }
            }
            index += 1
        }
        return xml.length
    }
}
