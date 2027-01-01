package io.github.psychocorn.reader.platform.documents

import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FormatDetectorTest {
    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun file(bytes: ByteArray, suffix: String = ".bin"): File =
        File.createTempFile("detect-", suffix).apply {
            writeBytes(bytes)
            deleteOnExit()
        }

    @Test
    fun `pdf is detected by signature even with leading whitespace`() {
        assertEquals(
            FormatDetection.Detected(DocumentFormat.PDF),
            FormatDetector.detect(file(" \n%PDF-1.7\n".toByteArray())),
        )
    }

    @Test
    fun `docx and epub are distinguished inside zip containers`() {
        val docx = zip(
            "[Content_Types].xml" to "<Types/>".toByteArray(),
            "word/document.xml" to "<w:document/>".toByteArray(),
        )
        val epub = zip(
            "mimetype" to "application/epub+zip".toByteArray(),
            "META-INF/container.xml" to "<container/>".toByteArray(),
            "content.opf" to "<package/>".toByteArray(),
        )
        assertEquals(FormatDetection.Detected(DocumentFormat.DOCX), FormatDetector.detect(file(docx, ".bin")))
        assertEquals(FormatDetection.Detected(DocumentFormat.EPUB), FormatDetector.detect(file(epub, ".bin")))
        assertEquals(FormatDetection.Detected(DocumentFormat.DOCX), FormatDetector.detectBytes(docx))
        assertEquals(FormatDetection.Detected(DocumentFormat.EPUB), FormatDetector.detectBytes(epub))
    }

    @Test
    fun `zip with other content and docx extension is corrupted`() {
        val other = zip("hello.txt" to "hi".toByteArray())
        assertEquals(FormatDetection.Corrupted, FormatDetector.detect(file(other, ".docx")))
        assertEquals(FormatDetection.Unsupported, FormatDetector.detect(file(other, ".zip")))
    }

    @Test
    fun `broken zip is corrupted`() {
        val broken = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x00, 0x01, 0x02)
        assertEquals(FormatDetection.Corrupted, FormatDetector.detect(file(broken, ".docx")))
        assertEquals(FormatDetection.Corrupted, FormatDetector.detect(file(broken)))
    }

    @Test
    fun `encrypted ooxml compound file is routed to docx adapter`() {
        val cfb = byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte())
        assertEquals(FormatDetection.Detected(DocumentFormat.DOCX), FormatDetector.detect(file(cfb, ".docx")))
        assertEquals(FormatDetection.Unsupported, FormatDetector.detect(file(cfb, ".bin")))
    }

    @Test
    fun `fb2 html and txt are detected by content or extension hints`() {
        val fb2 = "<?xml version=\"1.0\"?><FictionBook xmlns=\"http://www.gribuser.ru/xml/fictionbook/2.0\"><body/></FictionBook>"
        val html = "<!DOCTYPE html><html><body><p>Привет</p></body></html>"
        assertEquals(FormatDetection.Detected(DocumentFormat.FB2), FormatDetector.detect(file(fb2.toByteArray())))
        assertEquals(FormatDetection.Detected(DocumentFormat.HTML), FormatDetector.detect(file(html.toByteArray())))
        assertEquals(
            FormatDetection.Detected(DocumentFormat.HTML),
            FormatDetector.detect(file(html.toByteArray(), ".txt")),
        )
        assertEquals(
            FormatDetection.Detected(DocumentFormat.TXT),
            FormatDetector.detect(file("просто текст".toByteArray(), ".txt")),
        )
        assertEquals(
            FormatDetection.Detected(DocumentFormat.TXT),
            FormatDetector.detect(file("просто текст".toByteArray()), mimeType = "text/plain"),
        )
    }

    @Test
    fun `binary and unknown content is unsupported`() {
        assertEquals(
            FormatDetection.Unsupported,
            FormatDetector.detect(file(byteArrayOf(0x00, 0x01, 0x02, 0x03))),
        )
        assertEquals(
            FormatDetection.Unsupported,
            FormatDetector.detect(file(byteArrayOf(0x00, 0x01, 0x02, 0x03), ".txt")),
        )
        assertEquals(
            FormatDetection.Unsupported,
            FormatDetector.detect(file("просто текст".toByteArray(), ".bin")),
        )
    }

    @Test
    fun `markdown is detected by extension or MIME`() {
        val md = "# Заголовок\n\nТекст с \$E=mc^2\$ и \$\\alpha\$.".toByteArray()
        assertEquals(
            FormatDetection.Detected(DocumentFormat.MD),
            FormatDetector.detect(file(md, ".md")),
        )
        assertEquals(
            FormatDetection.Detected(DocumentFormat.MD),
            FormatDetector.detect(file(md, ".markdown")),
        )
        assertEquals(
            FormatDetection.Detected(DocumentFormat.MD),
            FormatDetector.detect(file(md, ".bin"), mimeType = "text/markdown"),
        )
        assertEquals(
            FormatDetection.Detected(DocumentFormat.TXT),
            FormatDetector.detect(file(md, ".txt")),
        )
    }

    @Test
    fun `pdf extension with non-pdf content is corrupted`() {
        assertEquals(
            FormatDetection.Corrupted,
            FormatDetector.detect(file("not a pdf".toByteArray(), ".pdf")),
        )
        assertTrue(FormatDetector.detect(file(ByteArray(0), ".txt")) is FormatDetection.Detected)
    }
}
