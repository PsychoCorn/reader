package io.github.psychocorn.reader.rendering.pdf

import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.PositionAnchor
import io.github.psychocorn.reader.rendering.api.model.ReadingProgress
import io.github.psychocorn.reader.rendering.api.session.GoToResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfLocatorMapperTest {
    private val documentId = DocumentId("pdf:test")

    @Test
    fun initialPageAcceptsOnlyOwnDocumentAndPageInRange() {
        assertEquals(0, PdfLocatorMapper.resolveInitialPage(null, documentId, 4))
        assertEquals(0, PdfLocatorMapper.resolveInitialPage(page(0), documentId, 4))
        assertEquals(2, PdfLocatorMapper.resolveInitialPage(page(2), documentId, 4))
        assertEquals(3, PdfLocatorMapper.resolveInitialPage(page(3), documentId, 4))

        assertEquals(
            "Чужой документ начинает с 0",
            0,
            PdfLocatorMapper.resolveInitialPage(page(2, DocumentId("other")), documentId, 4),
        )
        assertEquals(
            "Flow-якорь начинает с 0",
            0,
            PdfLocatorMapper.resolveInitialPage(
                Locator(documentId, PositionAnchor.Flow("scheme", "section", "value")),
                documentId,
                4,
            ),
        )
        assertEquals("Отрицательная страница → 0", 0, PdfLocatorMapper.resolveInitialPage(page(-1), documentId, 4))
        assertEquals("Страница == pageCount → 0", 0, PdfLocatorMapper.resolveInitialPage(page(4), documentId, 4))
        assertEquals("Огромная страница → 0", 0, PdfLocatorMapper.resolveInitialPage(page(Int.MAX_VALUE), documentId, 4))
        assertEquals("0 страниц → 0", 0, PdfLocatorMapper.resolveInitialPage(page(1), documentId, 0))
    }

    @Test
    fun initialPageIgnoresOffsetYAndProgression() {
        val initial = Locator(
            documentId = documentId,
            anchor = PositionAnchor.Page(pageIndex = 1, offsetY = 0.42),
            progression = 0.9,
        )
        assertEquals(1, PdfLocatorMapper.resolveInitialPage(initial, documentId, 4))
    }

    @Test
    fun rejectionOrderIsWrongDocumentThenAnchorTypeThenRange() {
        val flow = Locator(documentId, PositionAnchor.Flow("s", null, "v"))
        val foreignFlow = flow.copy(documentId = DocumentId("other"))
        assertEquals(
            "Чужой документ важнее типа якоря",
            GoToResult.WrongDocument,
            PdfLocatorMapper.rejectionFor(foreignFlow, documentId, 4),
        )
        assertEquals(
            "Чужой документ с валидной страницей",
            GoToResult.WrongDocument,
            PdfLocatorMapper.rejectionFor(page(1, DocumentId("other")), documentId, 4),
        )
        assertEquals(
            "Свой Flow не поддерживается",
            GoToResult.UnsupportedAnchor,
            PdfLocatorMapper.rejectionFor(flow, documentId, 4),
        )
        assertEquals(
            "Отрицательная страница — OutOfRange",
            GoToResult.OutOfRange,
            PdfLocatorMapper.rejectionFor(page(-1), documentId, 4),
        )
        assertEquals(
            "Страница == pageCount — OutOfRange",
            GoToResult.OutOfRange,
            PdfLocatorMapper.rejectionFor(page(4), documentId, 4),
        )
        assertEquals(
            "Int.MAX_VALUE — OutOfRange",
            GoToResult.OutOfRange,
            PdfLocatorMapper.rejectionFor(page(Int.MAX_VALUE), documentId, 4),
        )
        assertNull(PdfLocatorMapper.rejectionFor(page(2), documentId, 4))
        assertNull(
            "offsetY допустим во входном якоре",
            PdfLocatorMapper.rejectionFor(
                Locator(documentId, PositionAnchor.Page(2, offsetY = 0.5)),
                documentId,
                4,
            ),
        )
    }

    @Test
    fun locatorIsPageWithoutOffsetAndWithProgressionHint() {
        val first = PdfLocatorMapper.locator(documentId, 0, 4)
        assertEquals(documentId, first.documentId)
        assertEquals(PositionAnchor.Page(pageIndex = 0), first.anchor)
        assertEquals(0.0, first.progression!!, 0.0)

        val second = PdfLocatorMapper.locator(documentId, 1, 4)
        assertEquals(PositionAnchor.Page(pageIndex = 1), second.anchor)
        assertEquals(1.0 / 3.0, second.progression!!, 1e-12)

        val last = PdfLocatorMapper.locator(documentId, 3, 4)
        assertEquals(PositionAnchor.Page(pageIndex = 3), last.anchor)
        assertEquals(1.0, last.progression!!, 0.0)

        val single = PdfLocatorMapper.locator(documentId, 0, 1)
        assertEquals(0.0, single.progression!!, 0.0)
    }

    @Test
    fun progressionIsClampedToZeroOne() {
        assertEquals(0.0, PdfLocatorMapper.progression(0, 5), 0.0)
        assertEquals(0.25, PdfLocatorMapper.progression(1, 5), 0.0)
        assertEquals(1.0, PdfLocatorMapper.progression(4, 5), 0.0)
        assertEquals(0.0, PdfLocatorMapper.progression(0, 0), 0.0)
        assertEquals(1.0, PdfLocatorMapper.progression(99, 5), 0.0)
        assertEquals(0.0, PdfLocatorMapper.progression(-3, 5), 0.0)
    }

    @Test
    fun progressIsOneBasedPagesForUi() {
        assertEquals(ReadingProgress.Pages(current = 1, total = 4), PdfLocatorMapper.progress(0, 4))
        assertEquals(ReadingProgress.Pages(current = 4, total = 4), PdfLocatorMapper.progress(3, 4))
        assertEquals(ReadingProgress.Pages(current = 1, total = 1), PdfLocatorMapper.progress(0, 1))
    }

    @Test
    fun stepBoundariesAndCapability() {
        assertEquals(1, PdfLocatorMapper.stepTarget(0, +1, 4, stepNavigation = true))
        assertEquals(2, PdfLocatorMapper.stepTarget(3, -1, 4, stepNavigation = true))
        assertNull(PdfLocatorMapper.stepTarget(0, -1, 4, stepNavigation = true))
        assertNull(PdfLocatorMapper.stepTarget(3, +1, 4, stepNavigation = true))
        assertNull(PdfLocatorMapper.stepTarget(1, +1, 4, stepNavigation = false))
        assertNull(PdfLocatorMapper.stepTarget(1, -1, 4, stepNavigation = false))
        assertNull(PdfLocatorMapper.stepTarget(0, 0, 4, stepNavigation = true))
        assertNull("Один шаг за границу", PdfLocatorMapper.stepTarget(2, +3, 4, stepNavigation = true))
        assertNull("Одна страница", PdfLocatorMapper.stepTarget(0, +1, 1, stepNavigation = true))
    }

    @Test
    fun flagsRespectBoundariesAndCapability() {
        assertTrue(PdfLocatorMapper.canGoForward(0, 4, stepNavigation = true))
        assertTrue(PdfLocatorMapper.canGoBackward(1, 4, stepNavigation = true))
        assertTrue(!PdfLocatorMapper.canGoBackward(0, 4, stepNavigation = true))
        assertTrue(!PdfLocatorMapper.canGoForward(3, 4, stepNavigation = true))
        assertTrue(!PdfLocatorMapper.canGoForward(0, 4, stepNavigation = false))
        assertTrue(!PdfLocatorMapper.canGoBackward(1, 4, stepNavigation = false))
        assertTrue("Одна страница: оба флага false", !PdfLocatorMapper.canGoForward(0, 1, true))
        assertTrue(!PdfLocatorMapper.canGoBackward(0, 1, true))
        assertTrue("Нулевой документ: оба флага false", !PdfLocatorMapper.canGoForward(0, 0, true))
        assertTrue(!PdfLocatorMapper.canGoBackward(0, 0, true))
    }

    private fun page(index: Int, id: DocumentId = documentId): Locator =
        Locator(id, PositionAnchor.Page(pageIndex = index))
}
