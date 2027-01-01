package io.github.psychocorn.reader.rendering.epub

import io.github.psychocorn.reader.rendering.api.codec.LocatorCodec
import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.PositionAnchor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.shared.publication.Locator as ReadiumLocator
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.mediatype.MediaType
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReadiumLocatorMapperTest {

    private val documentId = DocumentId("book:42")

    private fun sample(): ReadiumLocator = ReadiumLocator(
        href = Url("OEBPS/chapter2.xhtml")!!,
        mediaType = MediaType.XHTML,
        title = "Глава 2",
        locations = ReadiumLocator.Locations(
            fragments = listOf("part-2"),
            progression = 0.25,
            position = 3,
            totalProgression = 0.4,
            otherLocations = mapOf("cssSelector" to "#p3"),
        ),
        text = ReadiumLocator.Text(
            before = "до",
            highlight = "выделение",
            after = "после",
        ),
    )

    @Test
    fun readiumLocatorJsonRoundTrip() {
        val original = sample()
        val encoded = ReadiumLocatorMapper.encode(original)
        val decoded = ReadiumLocatorMapper.decode(encoded)
        assertNotNull(decoded)
        assertEquals(original, decoded)
        assertEquals(encoded, ReadiumLocatorMapper.encode(decoded!!))
    }

    @Test
    fun fromReadiumWrapsFlowAnchorAndBack() {
        val original = sample()
        val ours = ReadiumLocatorMapper.fromReadium(documentId, original, progressionHint = 0.3)
        assertEquals(documentId, ours.documentId)
        assertEquals(0.3, ours.progression)
        val anchor = ours.anchor as PositionAnchor.Flow
        assertEquals("readium-3", anchor.scheme)
        assertEquals("OEBPS/chapter2.xhtml", anchor.sectionId)
        assertEquals(ReadiumLocatorMapper.encode(original), anchor.value)
        assertEquals(original, ReadiumLocatorMapper.toReadium(ours))

        val viaCodec = LocatorCodec.decode(LocatorCodec.encode(ours))
        assertEquals(ours, viaCodec)
        assertEquals(original, ReadiumLocatorMapper.toReadium(viaCodec))
    }

    @Test
    fun sectionIdIsOnlyAHint() {
        val ours = ReadiumLocatorMapper.fromReadium(documentId, sample())
        val anchor = ours.anchor as PositionAnchor.Flow
        val tampered = ours.copy(
            anchor = anchor.copy(sectionId = null),
        )
        assertEquals(sample(), ReadiumLocatorMapper.toReadium(tampered))
    }

    @Test
    fun toReadiumRejectsForeignAndBrokenAnchors() {
        val valid = ReadiumLocatorMapper.fromReadium(documentId, sample())
        val anchor = valid.anchor as PositionAnchor.Flow

        fun assertRejected(locator: Locator) {
            assertNull(ReadiumLocatorMapper.toReadium(locator))
        }

        assertRejected(valid.copy(anchor = PositionAnchor.Page(pageIndex = 0)))
        assertRejected(valid.copy(anchor = anchor.copy(scheme = "readium-2")))
        assertRejected(valid.copy(anchor = anchor.copy(scheme = "")))
        assertRejected(valid.copy(anchor = anchor.copy(value = "")))
        assertRejected(valid.copy(anchor = anchor.copy(value = "не-json")))
        assertRejected(valid.copy(anchor = anchor.copy(value = "null")))
        assertRejected(valid.copy(anchor = anchor.copy(value = "[]")))
        assertRejected(valid.copy(anchor = anchor.copy(value = "123")))
        assertRejected(valid.copy(anchor = anchor.copy(value = "{}")))
        assertRejected(
            valid.copy(anchor = anchor.copy(value = """{"href":"OEBPS/chapter2.xhtml"}""")),
        )
        assertRejected(
            valid.copy(anchor = anchor.copy(value = """{"href":"OEBPS/chapter2.xhtml","type":""}""")),
        )
    }
}
