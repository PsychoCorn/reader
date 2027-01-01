package io.github.psychocorn.reader.platform.documents

import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.zip.ZipFile

sealed interface FormatDetection {
    data class Detected(val format: DocumentFormat) : FormatDetection

    data object Unsupported : FormatDetection

    data object Corrupted : FormatDetection
}

/**
 * Определяет формат локального файла по содержимому.
 *
 * Расширение и MIME — только подсказки: содержимое важнее. ZIP-контейнеры
 * различаются по составу пакета: EPUB обязан иметь запись `mimetype` с
 * `application/epub+zip`, DOCX — OOXML-признаки `[Content_Types].xml` и
 * `word/document.xml`. Сломанный узнаваемый контейнер даёт [FormatDetection.Corrupted],
 * неизвестное содержимое — [FormatDetection.Unsupported].
 */
object FormatDetector {
    private val pdfSignature = "%PDF-".toByteArray(Charsets.US_ASCII)
    private val cfbSignature = byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte())
    private val zipSignatures = listOf(
        byteArrayOf(0x50, 0x4B, 0x03, 0x04),
        byteArrayOf(0x50, 0x4B, 0x05, 0x06),
        byteArrayOf(0x50, 0x4B, 0x07, 0x08),
    )
    private val epubMime = "application/epub+zip"

    fun detect(file: File, displayName: String? = null, mimeType: String? = null): FormatDetection {
        if (!file.isFile || !file.canRead()) return FormatDetection.Corrupted
        val extension = (displayName ?: file.name).substringAfterLast('.', "").lowercase(Locale.ROOT)
        val mime = mimeType?.lowercase(Locale.ROOT)?.substringBefore(';')?.trim()
        val head = try {
            file.inputStream().use { it.readNBytesCompat(1024 * 64) }
        } catch (_: IOException) {
            return FormatDetection.Corrupted
        }
        return detectHead(file, head, head.size, extension, mime)
    }

    /**
     * Проверка по первым байтам без обращения к файловой системе (удобно для
     * тестов и уже прочитанных данных).
     */
    fun detectBytes(bytes: ByteArray, displayName: String? = null, mimeType: String? = null): FormatDetection {
        val extension = displayName.orEmpty().substringAfterLast('.', "").lowercase(Locale.ROOT)
        val mime = mimeType?.lowercase(Locale.ROOT)?.substringBefore(';')?.trim()
        val head = bytes.copyOfRange(0, minOf(bytes.size, 1024 * 64))
        return detectHead(file = null, head = head, headLength = head.size, extension = extension, mime = mime, fullBytes = bytes)
    }

    private fun detectHead(
        file: File?,
        head: ByteArray,
        headLength: Int,
        extension: String,
        mime: String?,
        fullBytes: ByteArray? = null,
    ): FormatDetection {
        val headSlice = head.copyOfRange(0, headLength)
        if (startsWithPdf(headSlice)) return FormatDetection.Detected(DocumentFormat.PDF)
        if (startsWith(headSlice, cfbSignature)) {
            // Зашифрованный OOXML (или старый .doc) — сигнатура OLE/CFB. Для
            // .docx-подсказки отдаём адаптеру, чтобы он вернул понятную ошибку.
            if (extension == "docx" || mime == docxMime) {
                return FormatDetection.Detected(DocumentFormat.DOCX)
            }
            return FormatDetection.Unsupported
        }
        if (zipSignatures.any { startsWith(headSlice, it) }) {
            val zipResult = if (file != null) inspectZipFile(file) else inspectZipBytes(fullBytes ?: headSlice)
            when (zipResult) {
                ZipKind.EPUB -> return FormatDetection.Detected(DocumentFormat.EPUB)
                ZipKind.DOCX -> return FormatDetection.Detected(DocumentFormat.DOCX)
                ZipKind.BROKEN -> return FormatDetection.Corrupted
                ZipKind.OTHER -> {
                    return when {
                        extension == "epub" || mime == "application/epub+zip" -> FormatDetection.Corrupted
                        extension == "docx" || mime == docxMime -> FormatDetection.Corrupted
                        else -> FormatDetection.Unsupported
                    }
                }
            }
        }
        if (looksLikeFb2(headSlice) || extension == "fb2" || mime == "application/x-fictionbook+xml") {
            return FormatDetection.Detected(DocumentFormat.FB2)
        }
        if (extension in markdownExtensions || mime == "text/markdown" || mime == "text/x-markdown") {
            return FormatDetection.Detected(DocumentFormat.MD)
        }
        if (looksLikeHtml(headSlice) || extension in htmlExtensions || mime == "text/html" || mime == "application/xhtml+xml") {
            return FormatDetection.Detected(DocumentFormat.HTML)
        }
        if (extension == "txt" || mime == "text/plain") {
            val utf16Bom = headSlice.size >= 2 &&
                ((headSlice[0] == 0xFF.toByte() && headSlice[1] == 0xFE.toByte()) ||
                    (headSlice[0] == 0xFE.toByte() && headSlice[1] == 0xFF.toByte()))
            return if (!utf16Bom && looksBinary(headSlice)) {
                FormatDetection.Unsupported
            } else {
                FormatDetection.Detected(DocumentFormat.TXT)
            }
        }
        if (extension == "pdf" || mime == "application/pdf") {
            // Расширение обещало PDF, но сигнатуры нет: файл повреждён или это
            // не PDF под чужим именем.
            return FormatDetection.Corrupted
        }
        return FormatDetection.Unsupported
    }

    private enum class ZipKind { EPUB, DOCX, BROKEN, OTHER }

    private fun inspectZipFile(file: File): ZipKind = try {
        ZipFile(file).use { zip ->
            val names = zip.entries().asSequence().map { it.name }.toSet()
            val mimeEntry = zip.getEntry("mimetype")
            val mime = if (mimeEntry != null) {
                zip.getInputStream(mimeEntry).use { stream ->
                    stream.readNBytesCompat(64).toString(Charsets.US_ASCII).trim()
                }
            } else {
                null
            }
            when {
                mime == epubMime -> ZipKind.EPUB
                names.any { it.startsWith("META-INF/") } && names.any { it.endsWith(".opf") } -> ZipKind.EPUB
                "[Content_Types].xml" in names && names.any { it == "word/document.xml" } -> ZipKind.DOCX
                else -> ZipKind.OTHER
            }
        }
    } catch (_: IOException) {
        ZipKind.BROKEN
    } catch (_: IllegalArgumentException) {
        ZipKind.BROKEN
    }

    private fun inspectZipBytes(bytes: ByteArray): ZipKind = try {
        // Для байтовых тестов достаточно прочитать поток записей (центральный
        // каталог может отсутствовать в усечённых данных).
        val names = mutableSetOf<String>()
        var mime: String? = null
        java.util.zip.ZipInputStream(bytes.inputStream()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                names += entry.name
                if (entry.name == "mimetype" && mime == null) {
                    mime = zip.readNBytesCompat(64).toString(Charsets.US_ASCII).trim()
                }
                entry = zip.nextEntry
            }
        }
        when {
            mime == epubMime -> ZipKind.EPUB
            names.any { it.startsWith("META-INF/") } && names.any { it.endsWith(".opf") } -> ZipKind.EPUB
            "[Content_Types].xml" in names && "word/document.xml" in names -> ZipKind.DOCX
            else -> ZipKind.OTHER
        }
    } catch (_: IOException) {
        ZipKind.BROKEN
    } catch (_: IllegalArgumentException) {
        ZipKind.BROKEN
    }

    private fun startsWithPdf(head: ByteArray): Boolean {
        val limit = minOf(head.size - pdfSignature.size, 1024)
        for (index in 0..limit) {
            if (matchesAt(head, index, pdfSignature)) return true
        }
        return false
    }

    private fun startsWith(head: ByteArray, prefix: ByteArray): Boolean = matchesAt(head, 0, prefix)

    private fun matchesAt(data: ByteArray, offset: Int, prefix: ByteArray): Boolean {
        if (offset < 0 || offset + prefix.size > data.size) return false
        for (index in prefix.indices) {
            if (data[offset + index] != prefix[index]) return false
        }
        return true
    }

    private fun looksLikeFb2(head: ByteArray): Boolean {
        val text = String(head, Charsets.ISO_8859_1).lowercase(Locale.ROOT)
        return text.contains("<fictionbook")
    }

    private fun looksLikeHtml(head: ByteArray): Boolean {
        val text = String(head, Charsets.ISO_8859_1).trimStart().lowercase(Locale.ROOT)
        if (!text.startsWith("<")) return false
        return text.startsWith("<!doctype html") || text.startsWith("<html") || text.startsWith("<head") || text.startsWith("<body")
    }

    private fun looksBinary(head: ByteArray): Boolean {
        if (head.isEmpty()) return false
        var suspicious = 0
        for (byte in head) {
            val value = byte.toInt() and 0xFF
            if (value == 0) return true
            if (value < 0x09 || (value in 0x0E..0x1F)) suspicious += 1
        }
        return suspicious > head.size / 10
    }

    private const val docxMime = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"

    private val htmlExtensions = setOf("html", "htm", "xhtml")
    private val markdownExtensions = setOf("md", "markdown", "mdown", "mkd")
}

private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
    val buffer = java.io.ByteArrayOutputStream()
    val chunk = ByteArray(minOf(limit, 4096))
    var remaining = limit
    while (remaining > 0) {
        val read = read(chunk, 0, minOf(chunk.size, remaining))
        if (read < 0) break
        buffer.write(chunk, 0, read)
        remaining -= read
    }
    return buffer.toByteArray()
}
