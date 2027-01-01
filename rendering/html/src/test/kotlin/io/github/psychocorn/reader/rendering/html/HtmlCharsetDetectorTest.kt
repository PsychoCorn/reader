package io.github.psychocorn.reader.rendering.html

import java.nio.charset.Charset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HtmlCharsetDetectorTest {
    private val cp1251: Charset = Charset.forName("windows-1251")

    @Test
    fun `utf8 bom is stripped and utf8 is chosen`() {
        val html = "<p>Привет</p>"
        val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + html.toByteArray(Charsets.UTF_8)
        val decoded = HtmlCharsetDetector.decode(bytes)
        assertNotNull(decoded)
        assertEquals("UTF-8", decoded!!.charset.name())
        assertEquals(html, decoded.text)
    }

    @Test
    fun `utf16 little and big endian bom are decoded`() {
        val html = "<p>Привет, мир</p>"
        val le = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + html.toByteArray(Charsets.UTF_16LE)
        val leDecoded = HtmlCharsetDetector.decode(le)!!
        assertEquals("UTF-16LE", leDecoded.charset.name())
        assertEquals(html, leDecoded.text)

        val be = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + html.toByteArray(Charsets.UTF_16BE)
        val beDecoded = HtmlCharsetDetector.decode(be)!!
        assertEquals("UTF-16BE", beDecoded.charset.name())
        assertEquals(html, beDecoded.text)
    }

    @Test
    fun `meta charset windows-1251 is honoured`() {
        val html = """<html><head><meta charset="windows-1251"><title>Кодировка</title></head><body><p>Привет, мир</p></body></html>"""
        val decoded = HtmlCharsetDetector.decode(html.toByteArray(cp1251))!!
        assertEquals("windows-1251", decoded.charset.name().lowercase())
        assertEquals(html, decoded.text)
    }

    @Test
    fun `http-equiv content type charset is honoured`() {
        val html = """<html><head><meta http-equiv="Content-Type" content="text/html; charset=windows-1251"></head><body><p>Привет, мир</p></body></html>"""
        val decoded = HtmlCharsetDetector.decode(html.toByteArray(cp1251))!!
        assertEquals("windows-1251", decoded.charset.name().lowercase())
        assertTrue(decoded.text.contains("Привет, мир"))
    }

    @Test
    fun `windows-1251 is the fallback when utf8 is invalid and no charset is declared`() {
        val html = "<p>Привет, мир</p>"
        val decoded = HtmlCharsetDetector.decode(html.toByteArray(cp1251))!!
        assertEquals("windows-1251", decoded.charset.name().lowercase())
        assertEquals(html, decoded.text)
    }

    @Test
    fun `valid utf8 without declaration is decoded as utf8`() {
        val html = "<p>Привет, мир</p>"
        val decoded = HtmlCharsetDetector.decode(html.toByteArray(Charsets.UTF_8))!!
        assertEquals("UTF-8", decoded.charset.name())
        assertEquals(html, decoded.text)
    }

    @Test
    fun `mislabeled utf8 with cyrillic bytes falls back to windows-1251`() {
        val html = """<html><head><meta charset="utf-8"></head><body><p>Привет, мир</p></body></html>"""
        val decoded = HtmlCharsetDetector.decode(html.toByteArray(cp1251))!!
        assertEquals("windows-1251", decoded.charset.name().lowercase())
        assertTrue(decoded.text.contains("Привет, мир"))
        assertFalse(decoded.text.contains('\uFFFD'))
    }

    @Test
    fun `unknown declared charset is ignored and detection continues`() {
        val html = """<html><head><meta charset="x-unknown-encoding"></head><body><p>Привет, мир</p></body></html>"""
        val decoded = HtmlCharsetDetector.decode(html.toByteArray(cp1251))!!
        assertEquals("windows-1251", decoded.charset.name().lowercase())
        assertTrue(decoded.text.contains("Привет, мир"))
    }

    @Test
    fun `empty input is empty utf8 text`() {
        val decoded = HtmlCharsetDetector.decode(ByteArray(0))!!
        assertEquals("", decoded.text)
        assertEquals("UTF-8", decoded.charset.name())
    }

    @Test
    fun `nul bytes are not text and foreign binaries are recognised`() {
        assertNull(HtmlCharsetDetector.decode(byteArrayOf(0x00, 0x01, 0x02, 0x03, 0x00, 0x05, 0x00, 0x06)))
        assertTrue(HtmlCharsetDetector.looksLikeForeignBinary("%PDF-1.7\n".toByteArray(Charsets.US_ASCII)))
        assertTrue(HtmlCharsetDetector.looksLikeForeignBinary(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14)))
        assertFalse(HtmlCharsetDetector.looksLikeForeignBinary("<!DOCTYPE html><p>ok</p>".toByteArray(Charsets.UTF_8)))
        assertFalse(HtmlCharsetDetector.looksLikeForeignBinary(ByteArray(0)))
    }
}
