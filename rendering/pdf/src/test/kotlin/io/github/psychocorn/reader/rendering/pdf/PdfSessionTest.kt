package io.github.psychocorn.reader.rendering.pdf

import io.github.psychocorn.reader.rendering.api.model.AppearanceOption
import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.LayoutKind
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.NavigationMode
import io.github.psychocorn.reader.rendering.api.model.PositionAnchor
import io.github.psychocorn.reader.rendering.api.model.ReadingProgress
import io.github.psychocorn.reader.rendering.api.model.RenderCapabilities
import io.github.psychocorn.reader.rendering.api.model.RenderedDocument
import io.github.psychocorn.reader.rendering.api.model.RenderPreferences
import io.github.psychocorn.reader.rendering.api.model.ReaderTheme
import io.github.psychocorn.reader.rendering.api.model.ZoomMode
import io.github.psychocorn.reader.rendering.api.session.GoToResult
import io.github.psychocorn.reader.rendering.api.session.RenderEvent
import io.github.psychocorn.reader.rendering.api.session.RenderState
import io.github.psychocorn.reader.rendering.api.session.RenderFailure
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PdfSessionTest {
    private val documentId = DocumentId("pdf:test")

    @Test
    fun openPublishesReadyStateAndDocumentWithFactualCapabilities() {
        val document = FakePdfDocument(
            pageCount = 4,
            selectionSupported = true,
            searchSupported = false,
        )
        val source = SessionTestSource(testDescriptor())
        val session = PdfSession(
            engineId = pdfEngineId(),
            source = source,
            handle = PdfDocumentHandle(document),
            initial = null,
        )

        val state = session.state.value
        assertEquals(pdfEngineId(), session.engineId)
        assertEquals(RenderState.Phase.READY, state.phase)
        assertNull(state.failure)
        assertEquals(Locator(documentId, PositionAnchor.Page(0), 0.0), state.locator)
        assertEquals(ReadingProgress.Pages(current = 1, total = 4), state.progress)
        assertTrue(state.canGoForward)
        assertFalse(state.canGoBackward)
        assertEquals(RenderPreferences(), state.preferences)
        assertFalse(session.isClosed)
        assertEquals(0, document.closeCalls)

        val rendered: RenderedDocument = session.document
        assertEquals(source.descriptor, rendered.descriptor)
        assertNull("PDF-метаданные не выдаются как title", rendered.title)
        assertEquals(emptyList<String>(), rendered.authors)
        assertEquals(emptyList<Any>(), rendered.toc)
        val capabilities = rendered.capabilities
        assertEquals(LayoutKind.FIXED_PAGES, capabilities.layout)
        assertEquals(
            setOf(NavigationMode.SCROLL, NavigationMode.INTERNAL_LINKS),
            capabilities.navigation,
        )
        assertFalse(capabilities.toc)
        assertTrue(capabilities.selection)
        assertFalse("search берётся из isFeatureSupported(SEARCH)", capabilities.search)
        assertEquals(setOf(ZoomMode.PINCH), capabilities.zoom)
        assertEquals(emptySet<AppearanceOption>(), capabilities.appearance)
        assertTrue(capabilities.pageJump)
        assertTrue(capabilities.stepNavigation)
    }

    @Test
    fun featureQueryFailureMeansFalseNotOpenFailure() {
        val document = FakePdfDocument(featureFailure = IllegalStateException("feature unsupported"))
        val session = newSession(document = document)
        assertFalse(session.document.capabilities.selection)
        assertFalse(session.document.capabilities.search)
        assertEquals(RenderState.Phase.READY, session.state.value.phase)
    }

    @Test
    fun initialPageIsTakenOnlyFromOwnDocumentAndValidPageAnchor() {
        val valid = newSession(initial = page(2))
        assertEquals(PositionAnchor.Page(2), valid.state.value.locator!!.anchor)
        assertEquals(ReadingProgress.Pages(current = 3, total = 5), valid.state.value.progress)
        assertTrue(valid.state.value.canGoForward)
        assertTrue(valid.state.value.canGoBackward)

        assertEquals(PositionAnchor.Page(0), newSession(initial = page(2, DocumentId("other"))).state.value.locator!!.anchor)
        assertEquals(
            PositionAnchor.Page(0),
            newSession(initial = Locator(documentId, PositionAnchor.Flow("s", "id", "v"))).state.value.locator!!.anchor,
        )
        assertEquals(PositionAnchor.Page(0), newSession(initial = page(-1)).state.value.locator!!.anchor)
        assertEquals(PositionAnchor.Page(0), newSession(initial = page(5)).state.value.locator!!.anchor)
        assertEquals(PositionAnchor.Page(0), newSession(pageCount = 1, initial = page(1)).state.value.locator!!.anchor)

        val withOffset = newSession(
            initial = Locator(documentId, PositionAnchor.Page(3, offsetY = 0.75), progression = 0.2),
        )
        val locator = withOffset.state.value.locator!!
        assertEquals(
            "offsetY не поддерживается на уровне точности, состояние нормализуется до страницы",
            PositionAnchor.Page(3),
            locator.anchor,
        )
        assertEquals(0.75, locator.progression!!, 0.0)
    }

    @Test
    fun goToAcceptsValidPageAndPublishesPositionProgressAndFlags() = runTest {
        val session = newSession(pageCount = 4)
        val surface = RecordingPdfSurface()
        val snapshot = session.attachSurface(surface)
        assertEquals(PdfSurfaceSnapshot(pageIndex = 0, zoom = null), snapshot)

        assertEquals(GoToResult.Accepted, session.goTo(page(2)))
        var state = session.state.value
        assertEquals(PositionAnchor.Page(2), state.locator!!.anchor)
        assertEquals(2.0 / 3.0, state.locator!!.progression!!, 1e-12)
        assertEquals(ReadingProgress.Pages(current = 3, total = 4), state.progress)
        assertTrue(state.canGoForward)
        assertTrue(state.canGoBackward)
        assertEquals(listOf(2), surface.scrollRequests)

        assertEquals(GoToResult.Accepted, session.goTo(page(3)))
        state = session.state.value
        assertFalse(state.canGoForward)
        assertTrue(state.canGoBackward)
        assertEquals(listOf(2, 3), surface.scrollRequests)

        assertEquals(GoToResult.Accepted, session.goTo(page(0)))
        state = session.state.value
        assertTrue(state.canGoForward)
        assertFalse(state.canGoBackward)
        assertEquals(ReadingProgress.Pages(1, 4), state.progress)

        assertEquals(
            GoToResult.Accepted,
            session.goTo(Locator(documentId, PositionAnchor.Page(1, offsetY = 0.5), progression = 0.99)),
        )
        state = session.state.value
        assertEquals(PositionAnchor.Page(1), state.locator!!.anchor)
        assertEquals(1.0 / 3.0, state.locator!!.progression!!, 1e-12)
        assertEquals(listOf(2, 3, 0, 1), surface.scrollRequests)
    }

    @Test
    fun goToRejectionsDoNotChangeStateOrRequestScroll() = runTest {
        val session = newSession(pageCount = 4)
        val surface = RecordingPdfSurface()
        session.attachSurface(surface)
        assertEquals(GoToResult.Accepted, session.goTo(page(1)))
        val before = session.state.value
        surface.scrollRequests.clear()

        assertEquals(GoToResult.WrongDocument, session.goTo(page(2, DocumentId("other"))))
        assertEquals(before, session.state.value)
        assertEquals(
            GoToResult.WrongDocument,
            session.goTo(Locator(DocumentId("other"), PositionAnchor.Flow("s", null, "v"))),
        )
        assertEquals(GoToResult.UnsupportedAnchor, session.goTo(Locator(documentId, PositionAnchor.Flow("s", null, "v"))))
        assertEquals(GoToResult.OutOfRange, session.goTo(page(-1)))
        assertEquals(GoToResult.OutOfRange, session.goTo(page(4)))
        assertEquals(GoToResult.OutOfRange, session.goTo(page(Int.MAX_VALUE)))
        assertEquals(before, session.state.value)
        assertEquals("Отказы не трогают поверхность", emptyList<Int>(), surface.scrollRequests)

        // Отказы не отменяют ожидание цели, принятой ранее.
        assertFalse(session.onViewportChanged(surface, 0, 1f, userDriven = false))
        assertEquals(PositionAnchor.Page(1), session.state.value.locator!!.anchor)
        session.onViewportChanged(surface, 1, 1f, userDriven = false)
        assertTrue(session.onViewportChanged(surface, 0, 1f, userDriven = false))
    }

    @Test
    fun stepNavigationMovesOnePageAndHonoursBoundaries() = runTest {
        val session = newSession(pageCount = 4)
        val surface = RecordingPdfSurface()
        session.attachSurface(surface)

        assertFalse(session.goBackward())
        assertEquals(PositionAnchor.Page(0), session.state.value.locator!!.anchor)
        assertTrue(surface.scrollRequests.isEmpty())

        assertTrue(session.goForward())
        assertEquals(PositionAnchor.Page(1), session.state.value.locator!!.anchor)
        assertTrue(session.state.value.canGoBackward)
        assertTrue(session.state.value.canGoForward)
        assertEquals(listOf(1), surface.scrollRequests)

        assertTrue(session.goForward())
        assertTrue(session.goForward())
        assertEquals(PositionAnchor.Page(3), session.state.value.locator!!.anchor)
        assertFalse(session.state.value.canGoForward)
        assertEquals(listOf(1, 2, 3), surface.scrollRequests)

        assertFalse("На последней странице шаг вперёд невозможен", session.goForward())
        assertEquals(PositionAnchor.Page(3), session.state.value.locator!!.anchor)
        assertEquals("Неуспешный шаг не просит поверхность", listOf(1, 2, 3), surface.scrollRequests)

        assertTrue(session.goBackward())
        assertEquals(PositionAnchor.Page(2), session.state.value.locator!!.anchor)
        assertTrue(session.goForward())
        assertTrue(session.goBackward())
        assertTrue(session.goBackward())
        assertTrue(session.goBackward())
        assertEquals(PositionAnchor.Page(0), session.state.value.locator!!.anchor)
        assertFalse(session.state.value.canGoBackward)
        assertFalse(session.goBackward())
        assertEquals(PositionAnchor.Page(0), session.state.value.locator!!.anchor)
    }

    @Test
    fun stepNavigationFalseKeepsFlagsFalseAndStepsReturnFalse() = runTest {
        val capabilities = pdfCapabilities().copy(stepNavigation = false)
        val session = newSession(pageCount = 4, capabilities = capabilities)
        val surface = RecordingPdfSurface()
        session.attachSurface(surface)

        assertFalse(session.state.value.canGoForward)
        assertFalse(session.state.value.canGoBackward)
        assertFalse(session.goForward())
        assertFalse(session.goBackward())
        assertEquals(PositionAnchor.Page(0), session.state.value.locator!!.anchor)
        assertTrue(surface.scrollRequests.isEmpty())

        // goTo по-прежнему допустим постранично, флаги шагов остаются false.
        assertEquals(GoToResult.Accepted, session.goTo(page(2)))
        assertFalse(session.state.value.canGoForward)
        assertFalse(session.state.value.canGoBackward)
        assertFalse(session.goForward())
        assertFalse(session.goBackward())
    }

    @Test
    fun updateKeepsAnchorAndAppliesOnlySupportedPreferences() = runTest {
        val session = newSession(pageCount = 4)
        val surface = RecordingPdfSurface()
        session.attachSurface(surface)
        session.goTo(page(1))
        val before = session.state.value

        session.update(
            RenderPreferences(
                textScale = 1.4f,
                theme = ReaderTheme.DARK,
                fontFamily = "serif",
                lineHeight = 1.8f,
                margins = 20f,
            ),
        )
        assertEquals("Для реального PDF ни одно поле не поддержано", before.preferences, session.state.value.preferences)
        assertEquals(before.locator, session.state.value.locator)
        assertEquals(before.progress, session.state.value.progress)
        assertTrue(surface.scrollRequests.none { it != 1 })

        // Синтетические возможности: применяются только TEXT_SIZE и THEME.
        val capabilities = pdfCapabilities().copy(
            zoom = setOf(ZoomMode.PINCH, ZoomMode.TEXT_SIZE),
            appearance = setOf(AppearanceOption.THEME),
        )
        val rich = newSession(pageCount = 4, capabilities = capabilities)
        rich.attachSurface(RecordingPdfSurface())
        rich.goTo(page(2))
        val locatorBefore = rich.state.value.locator
        val current = rich.state.value.preferences
        rich.update(
            RenderPreferences(
                textScale = 1.25f,
                theme = ReaderTheme.SEPIA,
                fontFamily = "ignored-font",
                lineHeight = 2.0f,
                margins = 30f,
            ),
        )
        assertEquals(
            current.copy(textScale = 1.25f, theme = ReaderTheme.SEPIA),
            rich.state.value.preferences,
        )
        assertEquals("update не меняет смысловой якорь", locatorBefore, rich.state.value.locator)

        rich.update(RenderPreferences(textScale = -1f, theme = ReaderTheme.DARK))
        assertEquals(
            "Некорректный textScale сохраняет прежний, theme применяется",
            current.copy(textScale = 1.25f, theme = ReaderTheme.DARK),
            rich.state.value.preferences,
        )
    }

    @Test
    fun intermediateProgrammaticViewportCallbacksDoNotRollBackTarget() = runTest {
        val session = newSession(pageCount = 6)
        val surface = RecordingPdfSurface()
        session.attachSurface(surface)
        assertEquals(GoToResult.Accepted, session.goTo(page(4)))
        assertEquals(PositionAnchor.Page(4), session.state.value.locator!!.anchor)

        assertFalse("Старая позиция до скролла — промежуточная", session.onViewportChanged(surface, 0, 1.0f, userDriven = false))
        assertFalse("Страница по пути — промежуточная", session.onViewportChanged(surface, 2, 1.05f, userDriven = false))
        assertEquals(PositionAnchor.Page(4), session.state.value.locator!!.anchor)
        assertEquals("Масштаб промежуточного callback'а всё равно запоминается", 1.05f, session.zoom!!, 0.0001f)

        assertFalse(
            "Подтверждение целевой страницы: позиция уже 4, но ожидание снимается",
            session.onViewportChanged(surface, 4, 1.1f, userDriven = false),
        )
        assertTrue(
            "После подтверждения цели обычное наблюдение снова принимается",
            session.onViewportChanged(surface, 3, 1.1f, userDriven = false),
        )
        assertEquals(PositionAnchor.Page(3), session.state.value.locator!!.anchor)
        assertTrue(session.onViewportChanged(surface, 2, 1.15f, userDriven = false))
        assertEquals(ReadingProgress.Pages(3, 6), session.state.value.progress)
        assertTrue(session.state.value.canGoForward)
        assertTrue(session.state.value.canGoBackward)
    }

    @Test
    fun userDrivenViewportTakesPriorityAndCancelsPendingTarget() = runTest {
        val session = newSession(pageCount = 6)
        val surface = RecordingPdfSurface()
        session.attachSurface(surface)
        session.goTo(page(4))
        session.onViewportChanged(surface, 0, 1f, userDriven = false)

        assertTrue(
            "Пользовательский скролл принимается даже при ожидании цели",
            session.onViewportChanged(surface, 1, 1f, userDriven = true),
        )
        assertEquals(PositionAnchor.Page(1), session.state.value.locator!!.anchor)

        assertTrue(
            "Ожидание цели снято — дальнейшие программные callback'и не подавляются",
            session.onViewportChanged(surface, 3, 1f, userDriven = false),
        )
        assertEquals(PositionAnchor.Page(3), session.state.value.locator!!.anchor)
    }

    @Test
    fun outOfRangeViewportPagesAreIgnoredAndDoNotClearPendingTarget() = runTest {
        val session = newSession(pageCount = 4)
        val surface = RecordingPdfSurface()
        session.attachSurface(surface)
        session.goTo(page(3))

        assertFalse(session.onViewportChanged(surface, -1, 1f, userDriven = false))
        assertFalse(session.onViewportChanged(surface, 4, 1f, userDriven = false))
        assertFalse(session.onViewportChanged(surface, 99, 1f, userDriven = false))
        assertEquals(PositionAnchor.Page(3), session.state.value.locator!!.anchor)

        assertFalse(session.onViewportChanged(surface, 3, 1f, userDriven = false))
        assertTrue(session.onViewportChanged(surface, 1, 1f, userDriven = false))
        assertEquals(PositionAnchor.Page(1), session.state.value.locator!!.anchor)
    }

    @Test
    fun rebindRestoresLatestTargetAndZoomAndIgnoresOldSurface() = runTest {
        val session = newSession(pageCount = 6)
        val first = RecordingPdfSurface()
        session.attachSurface(first)
        session.goTo(page(5))
        session.onViewportChanged(first, 0, 1.7f, userDriven = false)
        assertEquals(1.7f, session.zoom!!, 0.0001f)
        assertEquals(PositionAnchor.Page(5), session.state.value.locator!!.anchor)

        session.detachSurface(first)
        assertFalse(
            "Callback отвязанной поверхности игнорируется",
            session.onViewportChanged(first, 2, 2.0f, userDriven = true),
        )
        assertEquals(1.7f, session.zoom!!, 0.0001f)

        val second = RecordingPdfSurface()
        val snapshot = session.attachSurface(second)
        assertEquals(PdfSurfaceSnapshot(pageIndex = 5, zoom = 1.7f), snapshot)
        assertEquals(PositionAnchor.Page(5), session.state.value.locator!!.anchor)

        assertFalse(session.onViewportChanged(first, 1, 1f, userDriven = true))
        assertFalse(session.onViewportChanged(second, 1, 1.7f, userDriven = false))
        assertFalse(session.onViewportChanged(second, 5, 1.7f, userDriven = false))
        assertTrue(session.onViewportChanged(second, 4, 1.7f, userDriven = false))
        assertEquals(PositionAnchor.Page(4), session.state.value.locator!!.anchor)
    }

    @Test
    fun commandsWithoutSurfaceRemainDeterministicAndRebindSeesLastTarget() = runTest {
        val session = newSession(pageCount = 6)
        assertEquals(GoToResult.Accepted, session.goTo(page(3)))
        assertTrue(session.goForward())
        assertTrue(session.goBackward())
        assertEquals(PositionAnchor.Page(3), session.state.value.locator!!.anchor)
        assertTrue(session.state.value.canGoForward)
        assertTrue(session.state.value.canGoBackward)

        val surface = RecordingPdfSurface()
        val snapshot = session.attachSurface(surface)
        assertEquals(3, snapshot.pageIndex)
        assertNull(snapshot.zoom)
        assertTrue("До bind поверхность ничего не получала", surface.scrollRequests.isEmpty())

        // Поздний callback поверхности без активной привязки игнорируется.
        val detached = RecordingPdfSurface()
        assertFalse(session.onViewportChanged(detached, 1, 1f, userDriven = true))
        assertEquals(PositionAnchor.Page(3), session.state.value.locator!!.anchor)
    }

    @Test
    fun eventsComeOnlyFromActiveSurfaceAndTrackLinkAndSelection() = runTest {
        val session = newSession(pageCount = 4)
        val surface = RecordingPdfSurface()
        session.attachSurface(surface)
        val received = mutableListOf<RenderEvent>()
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            session.events.collect { received += it }
        }

        session.onExternalLink(surface, "https://example.com/a")
        session.onSelectionChanged(surface, "выделенный текст")
        session.onSelectionChanged(surface, null)
        runCurrent()
        assertEquals(
            listOf(
                RenderEvent.ExternalLink("https://example.com/a"),
                RenderEvent.SelectionChanged("выделенный текст"),
                RenderEvent.SelectionChanged(null),
            ),
            received,
        )

        val detached = RecordingPdfSurface()
        session.onExternalLink(detached, "https://example.com/stale")
        session.onSelectionChanged(detached, "stale")
        runCurrent()
        assertEquals("События отвязанной поверхности не публикуются", 3, received.size)

        session.detachSurface(surface)
        session.onExternalLink(surface, "https://example.com/after-detach")
        runCurrent()
        assertEquals(3, received.size)

        collector.cancel()
    }

    @Test
    fun closeIsIdempotentClosesBoundSurfaceAndDocumentOnceAndForbidsCommands() = runTest {
        val document = FakePdfDocument(pageCount = 4)
        val session = newSession(document = document)
        val surface = RecordingPdfSurface()
        session.attachSurface(surface)
        session.goTo(page(2))
        session.update(RenderPreferences(textScale = 2f))
        val beforeClose = session.state.value

        session.close()
        val closed = session.state.value
        assertEquals(RenderState.Phase.CLOSED, closed.phase)
        assertFalse(closed.canGoForward)
        assertFalse(closed.canGoBackward)
        assertNull(closed.failure)
        assertEquals(PositionAnchor.Page(2), closed.locator!!.anchor)
        assertEquals(beforeClose.preferences, closed.preferences)
        assertEquals("close сеанса закрывает связанную поверхность", 1, surface.closeCalls)
        assertEquals("PdfDocument закрывается ровно один раз", 1, document.closeCalls)
        assertTrue(session.isClosed)

        session.close()
        session.close()
        assertEquals(1, surface.closeCalls)
        assertEquals(1, document.closeCalls)
        assertEquals(closed, session.state.value)

        expectIllegalState("goTo после close") { session.goTo(page(1)) }
        expectIllegalState("goForward после close") { session.goForward() }
        expectIllegalState("goBackward после close") { session.goBackward() }
        expectIllegalState("update после close") { session.update(RenderPreferences(theme = ReaderTheme.DARK)) }
        expectIllegalState("attach после close") { session.attachSurface(RecordingPdfSurface()) }
        assertEquals("Запрещённые команды не меняют состояние", closed, session.state.value)
    }

    @Test
    fun closeWithoutSurfaceClosesDocumentOnceAndSwallowsCloseErrors() = runTest {
        val document = FakePdfDocument(pageCount = 2, closeFailure = IllegalStateException("boom"))
        val session = newSession(document = document)

        session.close()
        assertEquals(RenderState.Phase.CLOSED, session.state.value.phase)
        assertEquals(1, document.closeCalls)
        session.close()
        assertEquals(1, document.closeCalls)
    }

    @Test
    fun secondActiveSurfaceIsRejectedUntilDetach() = runTest {
        val session = newSession(pageCount = 3)
        val first = RecordingPdfSurface()
        session.attachSurface(first)
        expectIllegalState("вторая активная поверхность") { session.attachSurface(RecordingPdfSurface()) }

        session.detachSurface(first)
        val second = RecordingPdfSurface()
        assertEquals(PdfSurfaceSnapshot(0, null), session.attachSurface(second))
    }

    @Test
    fun externalLinkNeverTouchesStateOrPosition() = runTest {
        val session = newSession(pageCount = 3)
        val surface = RecordingPdfSurface()
        session.attachSurface(surface)
        session.goTo(page(1))
        val before = session.state.value
        session.onExternalLink(surface, "https://example.com/a")
        assertEquals(before, session.state.value)
        assertTrue(surface.scrollRequests.none { it != 1 })
    }

    private fun newSession(
        pageCount: Int = 5,
        initial: Locator? = null,
        document: FakePdfDocument = FakePdfDocument(pageCount = pageCount),
        capabilities: RenderCapabilities? = null,
        id: DocumentId = documentId,
    ): PdfSession {
        val source = SessionTestSource(testDescriptor(id.value))
        val handle = PdfDocumentHandle(document)
        return if (capabilities == null) {
            PdfSession(
                engineId = pdfEngineId(),
                source = source,
                handle = handle,
                initial = initial,
            )
        } else {
            PdfSession(
                engineId = pdfEngineId(),
                source = source,
                handle = handle,
                initial = initial,
                capabilities = capabilities,
            )
        }
    }

    private fun page(index: Int, id: DocumentId = documentId): Locator =
        Locator(id, PositionAnchor.Page(pageIndex = index))

    private fun pdfCapabilities(): RenderCapabilities = RenderCapabilities(
        layout = LayoutKind.FIXED_PAGES,
        navigation = setOf(NavigationMode.SCROLL, NavigationMode.INTERNAL_LINKS),
        toc = false,
        selection = true,
        search = true,
        zoom = setOf(ZoomMode.PINCH),
        appearance = emptySet(),
        pageJump = true,
        stepNavigation = true,
    )

    private suspend fun expectIllegalState(message: String, block: suspend () -> Any?) {
        try {
            block()
            fail("$message: ожидалось IllegalStateException")
        } catch (_: IllegalStateException) {
            // Ожидаемо.
        }
    }
}
