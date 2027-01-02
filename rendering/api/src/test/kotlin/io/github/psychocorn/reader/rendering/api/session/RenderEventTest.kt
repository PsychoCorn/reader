package io.github.psychocorn.reader.rendering.api.session

import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.PositionAnchor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RenderEventTest {
    @Test
    fun selectionEventWithoutRangeKeepsLegacyShape() {
        val event = RenderEvent.SelectionChanged("цитата")

        assertEquals("цитата", event.text)
        assertNull("Явно не переданный start остаётся null", event.start)
        assertNull("Явно не переданный end остаётся null", event.end)
        assertEquals(RenderEvent.SelectionChanged("цитата", null, null), event)
    }

    @Test
    fun selectionEventKeepsOptionalRangeAsValue() {
        val documentId = DocumentId("book-1")
        val start = Locator(documentId, PositionAnchor.Flow("flow-1", "section-1", "1:2"))
        val end = Locator(documentId, PositionAnchor.Flow("flow-1", "section-1", "1:7"))

        val event = RenderEvent.SelectionChanged("цитата", start, end)

        assertEquals("цитата", event.text)
        assertEquals(start, event.start)
        assertEquals(end, event.end)
        assertEquals(RenderEvent.SelectionChanged("цитата", start, end), event)
        assertNotEquals(
            "Событие с диапазоном не равно событию без него",
            RenderEvent.SelectionChanged("цитата"),
            event,
        )
    }
}
