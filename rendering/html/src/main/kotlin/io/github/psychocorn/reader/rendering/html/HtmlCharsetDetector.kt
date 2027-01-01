package io.github.psychocorn.reader.rendering.html

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Locale

/** Текст, декодированный из локального HTML-файла, и выбранная кодировка. */
internal data class DecodedHtml(
    val text: String,
    val charset: Charset,
)

/**
 * Выбор кодировки локального HTML без Android API (работает и в JVM-тестах).
 *
 * Порядок: BOM → эвристика UTF-16 без BOM → `<meta charset>` / `http-equiv`
 * `Content-Type` / XML-объявление → строгий UTF-8 с откатом на windows-1251.
 * Для явно объявленного UTF-8, который на деле не декодируется, допускается
 * откат на windows-1251 (частая ошибка в старых русскоязычных файлах).
 *
 * Возврат `null` означает, что содержимое не является текстом: в нём есть
 * NUL-байты (или заявленная кодировка не смогла его декодировать). Такие
 * файлы движок отдаёт как `CorruptedOrUnreadable`.
 */
internal object HtmlCharsetDetector {
    private const val META_SCAN_BYTES: Int = 16 * 1024
    private const val REPLACEMENT_CHAR: Char = '\uFFFD'
    private val CYRILLIC_LEGACY: Charset = Charset.forName("windows-1251")

    private val META_CHARSET = Regex(
        """(?i)<meta\b[^>]*?(?<![-\w])charset\s*=\s*["']?\s*([A-Za-z0-9][A-Za-z0-9._-]{1,40})""",
    )
    private val XML_ENCODING = Regex(
        """(?i)^\s*<\?xml\b[^>]*?encoding\s*=\s*["']([A-Za-z0-9][A-Za-z0-9._-]{1,40})["']""",
    )

    /** Сигнатуры заведомо не-HTML форматов (PDF, ZIP/EPUB/DOCX, RAR, gzip, изображения). */
    private val FOREIGN_MAGIC: List<ByteArray> = listOf(
        "%PDF-".toByteArray(Charsets.US_ASCII),
        byteArrayOf(0x50, 0x4B, 0x03, 0x04),
        byteArrayOf(0x50, 0x4B, 0x05, 0x06),
        byteArrayOf(0x50, 0x4B, 0x07, 0x08),
        "Rar!".toByteArray(Charsets.US_ASCII),
        byteArrayOf(0x1F, 0x8B.toByte()),
        byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A),
        byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()),
        "GIF87a".toByteArray(Charsets.US_ASCII),
        "GIF89a".toByteArray(Charsets.US_ASCII),
    )

    fun looksLikeForeignBinary(bytes: ByteArray): Boolean = FOREIGN_MAGIC.any { prefix ->
        bytes.size >= prefix.size && prefix.indices.all { bytes[it] == prefix[it] }
    }

    fun decode(bytes: ByteArray): DecodedHtml? {
        if (bytes.isEmpty()) return DecodedHtml("", Charsets.UTF_8)

        val bom = detectBom(bytes)
        if (bom != null) {
            val text = decodeAt(bytes, bom.second, bom.first) ?: return null
            if (text.indexOf('\u0000') >= 0) return null
            return DecodedHtml(stripLeadingBom(text), bom.first)
        }

        sniffUtf16WithoutBom(bytes)?.let { charset ->
            val text = decodeAt(bytes, 0, charset) ?: return null
            if (text.indexOf('\u0000') >= 0) return null
            return DecodedHtml(stripLeadingBom(text), charset)
        }

        val prefix = String(bytes, 0, minOf(bytes.size, META_SCAN_BYTES), Charsets.ISO_8859_1)
        val declaredName = META_CHARSET.find(prefix)?.groupValues?.getOrNull(1)
            ?: XML_ENCODING.find(prefix)?.groupValues?.getOrNull(1)
        val declared = declaredName?.let(::resolveCharset)
        if (declared != null) {
            val text = decodeAt(bytes, 0, declared) ?: return null
            if (text.indexOf('\u0000') >= 0) return null
            if (declared == Charsets.UTF_8 && text.indexOf(REPLACEMENT_CHAR) >= 0) {
                val alternative = decodeAt(bytes, 0, CYRILLIC_LEGACY)
                if (alternative != null &&
                    alternative.indexOf('\u0000') < 0 &&
                    replacementCount(alternative) < replacementCount(text)
                ) {
                    return DecodedHtml(stripLeadingBom(alternative), CYRILLIC_LEGACY)
                }
            }
            return DecodedHtml(stripLeadingBom(text), declared)
        }

        if (isValid(bytes, 0, Charsets.UTF_8)) {
            val text = String(bytes, Charsets.UTF_8)
            if (text.indexOf('\u0000') >= 0) return null
            return DecodedHtml(stripLeadingBom(text), Charsets.UTF_8)
        }
        val fallback = decodeAt(bytes, 0, CYRILLIC_LEGACY) ?: return null
        if (fallback.indexOf('\u0000') >= 0) return null
        return DecodedHtml(stripLeadingBom(fallback), CYRILLIC_LEGACY)
    }

    private fun detectBom(bytes: ByteArray): Pair<Charset, Int>? = when {
        startsWith(bytes, 0xEF, 0xBB, 0xBF) -> Charsets.UTF_8 to 3
        startsWith(bytes, 0xFF, 0xFE, 0x00, 0x00) -> charsetOrNull("UTF-32LE")?.let { it to 4 }
        startsWith(bytes, 0x00, 0x00, 0xFE, 0xFF) -> charsetOrNull("UTF-32BE")?.let { it to 4 }
        startsWith(bytes, 0xFF, 0xFE) -> Charsets.UTF_16LE to 2
        startsWith(bytes, 0xFE, 0xFF) -> Charsets.UTF_16BE to 2
        else -> null
    }

    /**
     * UTF-16 без BOM обычно узнаётся по нулевым старшим байтам ASCII-разметки.
     * Дополнительно требуется, чтобы начало декодировалось в текст с `</>`:
     * иначе произвольный бинарник с нулями ложно считался бы UTF-16.
     * Для кириллицы старший байт не нулевой, поэтому такой файл без BOM
     * останется в UTF-8/windows-1251 — это осознанное ограничение.
     */
    private fun sniffUtf16WithoutBom(bytes: ByteArray): Charset? {
        val limit = minOf(bytes.size, 4096)
        if (limit < 8 || bytes.size % 2 != 0) return null
        val pairs = limit / 2
        var evenZero = 0
        var oddZero = 0
        for (index in 0 until pairs * 2 step 2) {
            if (bytes[index].toInt() == 0) evenZero += 1
            if (bytes[index + 1].toInt() == 0) oddZero += 1
        }
        val candidate = when {
            oddZero * 10 >= pairs * 6 && evenZero * 10 <= pairs -> Charsets.UTF_16LE
            evenZero * 10 >= pairs * 6 && oddZero * 10 <= pairs -> Charsets.UTF_16BE
            else -> return null
        }
        val sample = decodeAt(bytes, 0, candidate)?.take(1024) ?: return null
        if (sample.indexOf('\u0000') >= 0) return null
        if (sample.none { it == '<' || it == '>' }) return null
        return candidate
    }

    private fun resolveCharset(rawName: String): Charset? {
        val name = rawName.trim().trim('"', '\'').lowercase(Locale.ROOT)
        if (name.isEmpty()) return null
        val alias = when (name) {
            "utf8", "utf-8" -> "UTF-8"
            "utf16", "utf-16" -> "UTF-16"
            "utf16le", "utf-16le" -> "UTF-16LE"
            "utf16be", "utf-16be" -> "UTF-16BE"
            "win-1251", "windows-1251", "cp1251", "x-cp1251" -> "windows-1251"
            "win-1252", "windows-1252", "cp1252", "x-cp1252" -> "windows-1252"
            "koi8r", "koi8-r", "koi8_ru" -> "KOI8-R"
            "iso-8859-1", "iso8859-1", "latin1", "latin-1" -> "ISO-8859-1"
            else -> name
        }
        return charsetOrNull(alias)
    }

    private fun charsetOrNull(name: String): Charset? = try {
        if (Charset.isSupported(name)) Charset.forName(name) else null
    } catch (_: Exception) {
        null
    }

    private fun decodeAt(bytes: ByteArray, offset: Int, charset: Charset): String? = try {
        String(bytes, offset, bytes.size - offset, charset)
    } catch (_: Exception) {
        null
    }

    private fun isValid(bytes: ByteArray, offset: Int, charset: Charset): Boolean {
        val decoder = charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(bytes, offset, bytes.size - offset))
            true
        } catch (_: CharacterCodingException) {
            false
        }
    }

    private fun replacementCount(text: String): Int = text.count { it == REPLACEMENT_CHAR }

    private fun stripLeadingBom(text: String): String = text.removePrefix("\uFEFF")

    private fun startsWith(bytes: ByteArray, vararg prefix: Int): Boolean {
        if (bytes.size < prefix.size) return false
        for (index in prefix.indices) {
            if ((bytes[index].toInt() and 0xFF) != prefix[index]) return false
        }
        return true
    }
}
