package io.github.psychocorn.reader.rendering.api.codec

import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.PositionAnchor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class LocatorCodecTest {
    @Test
    fun flowLocatorWithSectionAndProgressionRoundTrips() {
        val original = Locator(
            documentId = DocumentId("book:42"),
            anchor = PositionAnchor.Flow(
                scheme = "readium-3",
                sectionId = "chapter-2",
                value = "epubcfi(/6/4[chapter-2]!/4/2/1:0)",
            ),
            progression = 0.375,
        )

        assertEquals(original, LocatorCodec.decode(LocatorCodec.encode(original)))
    }

    @Test
    fun flowLocatorWithoutOptionalFieldsRoundTrips() {
        val original = Locator(
            documentId = DocumentId("opaque-id"),
            anchor = PositionAnchor.Flow(
                scheme = "custom-engine-v9",
                sectionId = null,
                value = "непрозрачное значение: {}[]\"\\\n",
            ),
            progression = null,
        )

        val encoded = LocatorCodec.encode(original)
        assertEquals(original, LocatorCodec.decode(encoded))
    }

    @Test
    fun pageLocatorsWithAndWithoutOffsetRoundTrip() {
        val withOffset = Locator(
            documentId = DocumentId("pdf-1"),
            anchor = PositionAnchor.Page(pageIndex = 17, offsetY = 0.625),
            progression = 0.18,
        )
        val withoutOffset = Locator(
            documentId = DocumentId("pdf-2"),
            anchor = PositionAnchor.Page(pageIndex = 0),
        )

        assertEquals(withOffset, LocatorCodec.decode(LocatorCodec.encode(withOffset)))
        assertEquals(withoutOffset, LocatorCodec.decode(LocatorCodec.encode(withoutOffset)))
    }

    @Test
    fun unicodeAndJsonSpecialCharactersSurviveRoundTrip() {
        val original = Locator(
            documentId = DocumentId("книга \"А\" \\\\ 1\nстрока"),
            anchor = PositionAnchor.Flow(
                scheme = "схема-1",
                sectionId = "раздел\t[1]",
                value = "\u0000\u001f эмодзи 📖 и кавычки \"'",
            ),
            progression = 1.0,
        )

        assertEquals(original, LocatorCodec.decode(LocatorCodec.encode(original)))
    }

    @Test
    fun codecDoesNotInterpretOpaqueFlowValue() {
        val value = "{\"i\":12,\"not\":\"mine\"}"
        val original = Locator(
            documentId = DocumentId("doc"),
            anchor = PositionAnchor.Flow("future-scheme-7", "s", value),
        )

        val decoded = LocatorCodec.decode(LocatorCodec.encode(original))
        val anchor = decoded.anchor as PositionAnchor.Flow
        assertEquals(value, anchor.value)
        assertEquals("future-scheme-7", anchor.scheme)
    }

    @Test
    fun versionIsExplicitInEncodingAndCheckedOnDecode() {
        val encoded = LocatorCodec.encode(
            Locator(DocumentId("d"), PositionAnchor.Page(1)),
        )
        assertEquals(true, encoded.contains("\"version\":${LocatorCodec.FORMAT_VERSION}"))

        val wrongVersion = encoded.replace(
            "\"version\":${LocatorCodec.FORMAT_VERSION}",
            "\"version\":${LocatorCodec.FORMAT_VERSION + 1}",
        )
        assertInvalid(wrongVersion)
    }

    @Test
    fun malformedOrIncompleteJsonIsRejected() {
        val invalid = listOf(
            "",
            "not json",
            "[]",
            "{}",
            """{"version":1}""",
            """{"version":1,"documentId":"d"}""",
            """{"version":1,"documentId":"d","anchor":null}""",
            """{"version":1,"documentId":"d","anchor":"page"}""",
            """{"version":1,"documentId":"d","anchor":{"type":"page"}}""",
            """{"version":1,"documentId":"d","anchor":{"type":"page","pageIndex":"1"}}""",
            """{"version":1,"documentId":"d","anchor":{"type":"page","pageIndex":1.5}}""",
            """{"version":1,"documentId":"d","anchor":{"type":"page","pageIndex":1,"offsetY":"0.5"}}""",
            """{"version":1,"documentId":"d","anchor":{"type":"flow","scheme":"s"}}""",
            """{"version":1,"documentId":"d","anchor":{"type":"flow","scheme":"s","sectionId":7,"value":"v"}}""",
            """{"version":1,"documentId":7,"anchor":{"type":"page","pageIndex":0}}""",
            """{"version":1,"documentId":"d","progression":"0.5","anchor":{"type":"page","pageIndex":0}}""",
            """{"version":1,"documentId":"d","anchor":{"type":"unknown","value":"v"}}""",
        )

        invalid.forEach { json ->
            assertInvalid(json)
        }
    }

    private fun assertInvalid(json: String) {
        assertThrows(
            "Ожидался LocatorFormatException для: $json",
            LocatorFormatException::class.java,
        ) {
            LocatorCodec.decode(json)
        }
    }
}
