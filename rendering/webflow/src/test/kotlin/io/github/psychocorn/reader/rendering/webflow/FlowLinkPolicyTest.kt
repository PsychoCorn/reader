package io.github.psychocorn.reader.rendering.webflow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FlowLinkPolicyTest {
    @Test
    fun `href allows fragments web local and relative links`() {
        val allowed = listOf(
            "#chapter",
            "https://example.org/a?b=1#c",
            "HTTP://OK.EXAMPLE/x",
            "mailto:reader@example.org",
            "file:///sdcard/Download/book.fb2",
            "content://io.github.psychocorn.reader.documents/files/book.pdf",
            "./chapters/next.docx",
            "../notes/file.pdf?download=1#page=2",
            "name.docx",
            "path/to/file.pdf",
            "path/with%20space/%D1%84%D0%B0%D0%B9%D0%BB.pdf?x=1#frag",
            "/root-relative/file.html",
            "https://example.org/путь",
        )
        for (href in allowed) {
            assertEquals("href=$href", href, FlowLinkPolicy.sanitizeHref(href))
        }
    }

    @Test
    fun `href rejects active schemes protocol relative and obfuscation`() {
        val rejected = listOf(
            null,
            "",
            "   ",
            "#bad id",
            "javascript:alert(1)",
            "JaVaScRiPt:alert(1)",
            "java\nscript:alert(1)",
            "java\u0000script:alert(1)",
            "data:text/html,evil",
            "vbscript:msgbox(1)",
            "blob:https://example.org/id",
            "intent:#Intent;scheme=evil;end",
            "//evil.example/x",
            "\\\\evil.example\\x",
            "https://example.org/a b",
            "https://example.org/a\tb",
            "https://",
            "http:///path",
            "mailto:",
            "file:",
            "content:",
            "file:///",
            "content://",
            "ftp://example.org/file",
            "unknown:value",
            "C:/Users/reader/book.pdf",
        )
        for (href in rejected) {
            assertNull("href=$href", FlowLinkPolicy.sanitizeHref(href))
        }
    }

    @Test
    fun `external link policy excludes fragments and trims outer whitespace`() {
        assertEquals("https://example.org/a", FlowLinkPolicy.sanitizeExternalLink("  https://example.org/a  "))
        assertEquals("chapter.docx", FlowLinkPolicy.sanitizeExternalLink("chapter.docx"))
        assertEquals(
            "file:///sdcard/Download/notes.pdf?x=1#page=2",
            FlowLinkPolicy.sanitizeExternalLink("file:///sdcard/Download/notes.pdf?x=1#page=2"),
        )
        assertNull(FlowLinkPolicy.sanitizeExternalLink("#fragment"))
        assertNull(FlowLinkPolicy.sanitizeExternalLink(""))
        assertNull(FlowLinkPolicy.sanitizeExternalLink("javascript:alert(1)"))
        assertNull(FlowLinkPolicy.sanitizeExternalLink("//evil.example/x"))
    }
}
