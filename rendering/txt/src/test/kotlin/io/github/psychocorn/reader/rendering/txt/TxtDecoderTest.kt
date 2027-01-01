package io.github.psychocorn.reader.rendering.txt

import java.nio.charset.Charset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TxtDecoderTest {
    private val sample = "Привет, мир!\nВторая строка."

    @Test
    fun `utf8 without bom is decoded as utf8`() {
        val decoded = TxtDecoder.decode(sample.toByteArray(Charsets.UTF_8))

        assertEquals(sample, decoded?.text)
        assertEquals(TxtCharset.UTF_8, decoded?.charset)
    }

    @Test
    fun `ascii without bom is decoded as utf8`() {
        val decoded = TxtDecoder.decode("plain ascii text".toByteArray(Charsets.US_ASCII))

        assertEquals("plain ascii text", decoded?.text)
        assertEquals(TxtCharset.UTF_8, decoded?.charset)
    }

    @Test
    fun `utf8 bom is stripped and does not leak into text`() {
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        val decoded = TxtDecoder.decode(bom + sample.toByteArray(Charsets.UTF_8))

        assertEquals(sample, decoded?.text)
        assertEquals(TxtCharset.UTF_8, decoded?.charset)
    }

    @Test
    fun `utf16 little endian bom selects utf16le`() {
        val bom = byteArrayOf(0xFF.toByte(), 0xFE.toByte())
        val decoded = TxtDecoder.decode(bom + sample.toByteArray(Charsets.UTF_16LE))

        assertEquals(sample, decoded?.text)
        assertEquals(TxtCharset.UTF_16_LE, decoded?.charset)
    }

    @Test
    fun `utf16 big endian bom selects utf16be`() {
        val bom = byteArrayOf(0xFE.toByte(), 0xFF.toByte())
        val decoded = TxtDecoder.decode(bom + sample.toByteArray(Charsets.UTF_16BE))

        assertEquals(sample, decoded?.text)
        assertEquals(TxtCharset.UTF_16_BE, decoded?.charset)
    }

    @Test
    fun `invalid utf8 without bom falls back to windows1251`() {
        val bytes = sample.toByteArray(Charset.forName("windows-1251"))

        val decoded = TxtDecoder.decode(bytes)

        assertEquals(sample, decoded?.text)
        assertEquals(TxtCharset.WINDOWS_1251, decoded?.charset)
    }

    @Test
    fun `malformed utf8 bom payload is rejected instead of being read as windows1251`() {
        val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte(), 0xC3.toByte(), 0x28)

        assertNull(TxtDecoder.decode(bytes))
    }

    @Test
    fun `odd payload after utf16 bom is rejected`() {
        val bytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x41, 0x00, 0x42)

        assertNull(TxtDecoder.decode(bytes))
    }

    @Test
    fun `empty file decodes to empty utf8 text`() {
        val decoded = TxtDecoder.decode(ByteArray(0))

        assertEquals("", decoded?.text)
        assertEquals(TxtCharset.UTF_8, decoded?.charset)
    }

    @Test
    fun `bom only file decodes to empty text`() {
        assertEquals("", TxtDecoder.decode(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()))?.text)
        assertEquals("", TxtDecoder.decode(byteArrayOf(0xFF.toByte(), 0xFE.toByte()))?.text)
        assertEquals("", TxtDecoder.decode(byteArrayOf(0xFE.toByte(), 0xFF.toByte()))?.text)
    }

    @Test
    fun `windows1251 fallback decodes cyrillic letters and punctuation`() {
        val text = "Съешь же ещё этих мягких французских булок, да выпей чаю."
        val decoded = TxtDecoder.decode(text.toByteArray(Charset.forName("windows-1251")))

        assertEquals(text, decoded?.text)
        assertEquals(TxtCharset.WINDOWS_1251, decoded?.charset)
    }
}
