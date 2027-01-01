package io.github.psychocorn.reader.rendering.txt

import org.junit.Assert.assertEquals
import org.junit.Test

class TxtTextNormalizerTest {
    @Test
    fun `crlf and lone cr become lf`() {
        assertEquals(
            "a\nb\nc\n\nd",
            TxtTextNormalizer.normalize("a\r\nb\rc\n\nd"),
        )
    }

    @Test
    fun `control characters are removed while tab and newline stay`() {
        val raw = "\u0000a\u0001b\u0007\tc\u007F\u009F\nd\u001Be\u000Cf\u0085g"

        assertEquals("ab\tc\ndefg", TxtTextNormalizer.normalize(raw))
    }

    @Test
    fun `crlf is normalized before control characters are dropped`() {
        assertEquals("первая\nвторая", TxtTextNormalizer.normalize("первая\r\nвторая"))
    }

    @Test
    fun `already normalized text is returned unchanged`() {
        val text = "строка\n\tс табуляцией"

        assertEquals(text, TxtTextNormalizer.normalize(text))
    }
}
