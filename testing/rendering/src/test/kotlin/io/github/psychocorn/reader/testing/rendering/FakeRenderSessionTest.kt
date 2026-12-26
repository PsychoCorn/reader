package io.github.psychocorn.reader.testing.rendering

import io.github.psychocorn.reader.rendering.api.model.AppearanceOption
import io.github.psychocorn.reader.rendering.api.model.DocumentDescriptor
import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.EngineId
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.PositionAnchor
import io.github.psychocorn.reader.rendering.api.model.ReaderTheme
import io.github.psychocorn.reader.rendering.api.model.ReadingProgress
import io.github.psychocorn.reader.rendering.api.model.RenderPreferences
import io.github.psychocorn.reader.rendering.api.model.ZoomMode
import io.github.psychocorn.reader.rendering.api.session.GoToResult
import io.github.psychocorn.reader.rendering.api.session.OpenResult
import io.github.psychocorn.reader.rendering.api.session.RenderEvent
import io.github.psychocorn.reader.rendering.api.session.RenderFailure
import io.github.psychocorn.reader.rendering.api.session.RenderState
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FakeRenderSessionTest {
    private val engineId = EngineId("fake-test")
    private val docId = DocumentId("doc-1")
    private val descriptor = DocumentDescriptor(docId, "Тестовый фейк", DocumentFormat.TXT, 256)

    @Test
    fun openUsesInitialLocatorAndDescribesDocument() = runBlocking {
        val spec = FakeDocumentSpec.flow(steps = 5)
        val session = open(spec, initial = flowLocator(2), descriptor = descriptor)

        assertEquals(engineId, session.engineId)
        assertEquals(descriptor, session.document.descriptor)
        assertEquals("Фейковая текучая книга", session.document.title)
        assertEquals(listOf("Фейковый автор"), session.document.authors)
        assertEquals(spec.capabilities, session.document.capabilities)
        assertEquals("Глава 1, Глава 2, Глава 3", 3, session.document.toc.size)

        val state = session.state.value
        assertEquals(RenderState.Phase.READY, state.phase)
        assertEquals(PositionAnchor.Flow("fake-flow-1", "section-2", "position-2"), state.locator?.anchor)
        assertEquals(0.5, state.locator?.progression ?: -1.0, 0.0)
        assertEquals(ReadingProgress.Fraction(0.5), state.progress)
        assertTrue(state.canGoBackward)
        assertTrue(state.canGoForward)
        assertNull(state.failure)
        assertEquals(RenderPreferences(), state.preferences)
        session.close()
    }

    @Test
    fun invalidInitialLocatorFallsBackToStartWithoutThrowing() = runBlocking {
        val session = open(
            FakeDocumentSpec.paged(pages = 3),
            initial = Locator(docId, PositionAnchor.Flow("unknown", null, "unknown")),
        )

        assertEquals(PositionAnchor.Page(0), session.state.value.locator?.anchor)
        assertEquals(ReadingProgress.Pages(1, 3), session.state.value.progress)
        session.close()
    }

    @Test
    fun goToAcceptsIssuedAnchorAndRejectsOtherAnchorsWithoutMutation() = runBlocking {
        val session = open(FakeDocumentSpec.flow(steps = 5))
        val initial = session.state.value

        assertEquals(
            GoToResult.WrongDocument,
            session.goTo(flowLocator(3, documentId = DocumentId("other"))),
        )
        assertEquals(
            GoToResult.UnsupportedAnchor,
            session.goTo(Locator(docId, PositionAnchor.Flow("fake-flow-1", null, "position-999"))),
        )
        assertEquals(
            GoToResult.UnsupportedAnchor,
            session.goTo(Locator(docId, PositionAnchor.Page(0))),
        )
        assertEquals(
            GoToResult.OutOfRange,
            session.goTo(Locator(docId, PositionAnchor.Page(99))),
        )
        assertEquals(initial, session.state.value)

        assertEquals(
            GoToResult.Accepted,
            session.goTo(flowLocator(3, progression = 0.999)),
        )
        val moved = session.state.value
        assertEquals(PositionAnchor.Flow("fake-flow-1", "section-3", "position-3"), moved.locator?.anchor)
        assertEquals("progression — подсказка, а не вход в ядро позиции", 0.75, moved.locator?.progression ?: -1.0, 0.0)
        assertEquals(ReadingProgress.Fraction(0.75), moved.progress)
        assertTrue(moved.canGoBackward)
        assertTrue(moved.canGoForward)
        session.close()
    }

    @Test
    fun pageAnchorsDistinguishOffsetAndRange() = runBlocking {
        val session = open(FakeDocumentSpec.paged(pages = 4))

        assertEquals(GoToResult.OutOfRange, session.goTo(Locator(docId, PositionAnchor.Page(4))))
        assertEquals(GoToResult.OutOfRange, session.goTo(Locator(docId, PositionAnchor.Page(-1))))
        assertEquals(
            GoToResult.UnsupportedAnchor,
            session.goTo(Locator(docId, PositionAnchor.Page(1, offsetY = 0.5))),
        )
        assertEquals(GoToResult.Accepted, session.goTo(Locator(docId, PositionAnchor.Page(2))))
        assertEquals(ReadingProgress.Pages(3, 4), session.state.value.progress)
        session.close()
    }

    @Test
    fun stepNavigationStopsAtBothBoundaries() = runBlocking {
        val session = open(FakeDocumentSpec.paged(pages = 3))

        assertFalse(session.state.value.canGoBackward)
        assertFalse(session.goBackward())
        val firstAnchor = session.state.value.locator?.anchor
        assertTrue(session.goForward())
        assertTrue(session.goForward())
        assertEquals(ReadingProgress.Pages(3, 3), session.state.value.progress)
        assertFalse(session.state.value.canGoForward)
        assertFalse(session.goForward())
        assertEquals(PositionAnchor.Page(2), session.state.value.locator?.anchor)
        assertTrue(session.goBackward())
        assertTrue(session.goBackward())
        assertFalse(session.goBackward())
        assertEquals(firstAnchor, session.state.value.locator?.anchor)
        session.close()
    }

    @Test
    fun disabledStepNavigationAlwaysReturnsFalseButGoToStillWorks() = runBlocking {
        val spec = FakeDocumentSpec.flow(
            steps = 4,
            capabilities = FakeDocumentSpec.flowCapabilities(toc = false, stepNavigation = false),
        )
        val session = open(spec)
        val initialAnchor = session.state.value.locator?.anchor

        assertFalse(session.goForward())
        assertFalse(session.goBackward())
        assertFalse(session.state.value.canGoForward)
        assertFalse(session.state.value.canGoBackward)
        assertEquals(initialAnchor, session.state.value.locator?.anchor)

        assertEquals(GoToResult.Accepted, session.goTo(flowLocator(3)))
        assertEquals(flowLocator(3).anchor, session.state.value.locator?.anchor)
        assertFalse(session.state.value.canGoForward)
        assertFalse(session.state.value.canGoBackward)
        assertFalse(session.goForward())
        session.close()
    }

    @Test
    fun updateAppliesOnlySupportedSubsetAndKeepsAnchor() = runBlocking {
        val capabilities = FakeDocumentSpec.flowCapabilities(
            appearance = setOf(AppearanceOption.THEME),
            zoom = setOf(ZoomMode.TEXT_SIZE),
        )
        val session = open(FakeDocumentSpec.flow(steps = 5, capabilities = capabilities))
        assertTrue(session.goForward())
        val anchorBefore = session.state.value.locator?.anchor

        session.update(
            RenderPreferences(
                textScale = 1.25f,
                theme = ReaderTheme.DARK,
                fontFamily = "serif",
                lineHeight = 2f,
                margins = 32f,
            ),
        )
        val applied = session.state.value
        assertEquals(
            RenderPreferences(textScale = 1.25f, theme = ReaderTheme.DARK),
            applied.preferences,
        )
        assertEquals(anchorBefore, applied.locator?.anchor)

        session.update(RenderPreferences(textScale = -3f, theme = ReaderTheme.SEPIA))
        assertEquals(1.25f, session.state.value.preferences.textScale)
        assertEquals(ReaderTheme.SEPIA, session.state.value.preferences.theme)
        assertEquals(anchorBefore, session.state.value.locator?.anchor)
        session.close()
    }

    @Test
    fun optionalSupportedPreferencesCanBeSetAndReset() = runBlocking {
        val session = open(FakeDocumentSpec.flow(steps = 3))
        assertTrue(AppearanceOption.FONT_FAMILY in session.document.capabilities.appearance)

        session.update(
            RenderPreferences(
                textScale = 1.4f,
                theme = ReaderTheme.SEPIA,
                fontFamily = "literata",
                lineHeight = 1.5f,
                margins = 24f,
            ),
        )
        assertEquals("literata", session.state.value.preferences.fontFamily)
        assertEquals(1.5f, session.state.value.preferences.lineHeight)
        assertEquals(24f, session.state.value.preferences.margins)

        session.update(RenderPreferences())
        assertEquals(RenderPreferences(), session.state.value.preferences)
        session.close()
    }

    @Test
    fun unsupportedPreferencesOnPagedFakeAreIgnored() = runBlocking {
        val session = open(FakeDocumentSpec.paged(pages = 3))
        assertEquals(emptySet<AppearanceOption>(), session.document.capabilities.appearance)

        session.update(
            RenderPreferences(
                textScale = 1.8f,
                theme = ReaderTheme.DARK,
                fontFamily = "serif",
                lineHeight = 2f,
                margins = 20f,
            ),
        )

        assertEquals(RenderPreferences(), session.state.value.preferences)
        session.close()
    }

    @Test
    fun bindAppliesLatestTargetAndObservationsUpdatePosition() = runBlocking {
        val session = open(FakeDocumentSpec.flow(steps = 5))
        assertTrue(session.goForward())
        assertTrue(session.goForward())
        val expectedBeforeBind = flowLocator(2).anchor

        val bound = FakeSurfaceBinder(engineId).bind(UnusedSurfaceHost, session) as FakeBoundSurface
        assertEquals(expectedBeforeBind, bound.locatorAtBind?.anchor)
        assertSame(UnusedSurfaceHost, bound.host)
        assertFalse(bound.isClosed)

        assertTrue(bound.report(flowLocator(4).anchor))
        assertEquals(flowLocator(4).anchor, session.state.value.locator?.anchor)
        assertEquals(ReadingProgress.Fraction(1.0), session.state.value.progress)
        assertFalse(session.state.value.canGoForward)
        assertFalse("Неизвестный якорь от поверхности игнорируется", bound.report(PositionAnchor.Flow("bad", null, "bad")))

        val atEnd = session.state.value.locator?.anchor
        bound.close()
        assertTrue(bound.isClosed)
        assertFalse("Позднее наблюдение закрытой поверхности игнорируется", bound.report(flowLocator(0).anchor))
        assertEquals(atEnd, session.state.value.locator?.anchor)
        assertEquals(RenderState.Phase.READY, session.state.value.phase)

        val rebound = FakeSurfaceBinder(engineId).bind(UnusedSurfaceHost, session) as FakeBoundSurface
        assertEquals(atEnd, rebound.locatorAtBind?.anchor)
        rebound.close()
        rebound.close()
        session.close()
    }

    @Test
    fun secondActiveBindIsRejectedAndDetachingSurfaceDoesNotCloseSession() = runBlocking {
        val session = open(FakeDocumentSpec.paged(pages = 3))
        val binder = FakeSurfaceBinder(engineId)
        val first = binder.bind(UnusedSurfaceHost, session) as FakeBoundSurface

        assertThrows(IllegalStateException::class.java) {
            binder.bind(UnusedSurfaceHost, session)
        }
        assertEquals(RenderState.Phase.READY, session.state.value.phase)
        assertFalse(first.isClosed)

        first.close()
        first.close()
        assertEquals(RenderState.Phase.READY, session.state.value.phase)
        assertTrue(session.goForward())

        val second = binder.bind(UnusedSurfaceHost, session) as FakeBoundSurface
        assertThrows(IllegalStateException::class.java) {
            FakeSurfaceBinder(engineId).bind(UnusedSurfaceHost, session)
        }
        second.close()
        session.close()
    }

    @Test
    fun binderRejectsWrongEngineAndClosedSession() = runBlocking {
        val session = open(FakeDocumentSpec.flow(steps = 2))
        val wrong = FakeSurfaceBinder(EngineId("not-$engineId"))

        val error = assertThrows(IllegalArgumentException::class.java) {
            wrong.bind(UnusedSurfaceHost, session)
        }
        assertTrue(error.message.orEmpty().isNotBlank())
        assertEquals(RenderState.Phase.READY, session.state.value.phase)

        val bound = FakeSurfaceBinder(engineId).bind(UnusedSurfaceHost, session) as FakeBoundSurface
        session.close()
        assertTrue("Закрытие сеанса закрывает связанную поверхность", bound.isClosed)
        assertEquals(RenderState.Phase.CLOSED, session.state.value.phase)
        assertThrows(IllegalStateException::class.java) {
            FakeSurfaceBinder(engineId).bind(UnusedSurfaceHost, session)
        }
        bound.close()
    }

    @Test
    fun closeIsIdempotentAndCommandsAfterCloseAreRejectedWithoutStateChange() = runBlocking {
        val session = open(FakeDocumentSpec.flow(steps = 3))
        val anchorBeforeClose = session.state.value.locator?.anchor
        val preferencesBeforeClose = session.state.value.preferences

        session.close()
        session.close()
        val closed = session.state.value
        assertEquals(RenderState.Phase.CLOSED, closed.phase)
        assertFalse(closed.canGoForward)
        assertFalse(closed.canGoBackward)
        assertNull(closed.failure)
        assertEquals(anchorBeforeClose, closed.locator?.anchor)
        assertEquals(preferencesBeforeClose, closed.preferences)
        assertTrue(session.isClosed)

        suspend fun expectRejected(block: suspend () -> Unit) {
            val thrown = try {
                block()
                null
            } catch (error: Throwable) {
                error
            }
            assertTrue("Ожидалось IllegalStateException, получено $thrown", thrown is IllegalStateException)
        }
        expectRejected { session.goTo(flowLocator(1)) }
        expectRejected { session.goForward() }
        expectRejected { session.goBackward() }
        expectRejected { session.update(RenderPreferences(theme = ReaderTheme.DARK)) }
        assertEquals(closed, session.state.value)
    }

    @Test
    fun failureAfterOpenIsTerminalAndPublishedInState() = runBlocking {
        val active = open(FakeDocumentSpec.flow(steps = 3))

        active.fail(RenderFailure.CorruptedOrUnreadable)
        val failed = active.state.value
        assertEquals(RenderState.Phase.FAILED, failed.phase)
        assertEquals(RenderFailure.CorruptedOrUnreadable, failed.failure)
        assertFalse(failed.canGoForward)
        assertFalse(failed.canGoBackward)

        val thrown = runCatching { active.goForward() }.exceptionOrNull()
        assertTrue(thrown is IllegalStateException)
        active.close()
        assertEquals(RenderState.Phase.CLOSED, active.state.value.phase)
        assertNull(active.state.value.failure)
    }

    @Test
    fun eventsReachCollectorAndStopAfterClose() = runBlocking {
        val session = open(FakeDocumentSpec.flow(steps = 2))
        val received = mutableListOf<RenderEvent>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            session.events.take(2).toList(received)
        }
        yield()

        assertTrue(session.emitEvent(RenderEvent.SelectionChanged("цитата")))
        assertTrue(session.emitEvent(RenderEvent.ExternalLink("https://example.invalid/book")))
        collector.join()
        assertEquals(
            listOf(
                RenderEvent.SelectionChanged("цитата"),
                RenderEvent.ExternalLink("https://example.invalid/book"),
            ),
            received,
        )
        session.close()
        assertFalse(session.emitEvent(RenderEvent.SelectionChanged("после close")))
    }

    @Test
    fun engineReturnsTypedOpenFailuresAndPropagatesExceptions() = runBlocking {
        val source = FakeSource(descriptor)
        val failed = FakeRenderingEngine(id = engineId, openFailure = RenderFailure.TooLarge)
        assertEquals(OpenResult.Failed(RenderFailure.TooLarge), failed.open(source))

        val unsupported = FakeRenderingEngine(
            id = engineId,
            supportedFormats = setOf(DocumentFormat.PDF),
            documents = mapOf(docId to FakeDocumentSpec.flow(steps = 2)),
        )
        assertEquals(OpenResult.Failed(RenderFailure.UnsupportedFormat), unsupported.open(source))

        val missing = FakeRenderingEngine(id = engineId, documents = emptyMap())
        assertEquals(OpenResult.Failed(RenderFailure.CorruptedOrUnreadable), missing.open(source))

        val broken = FakeRenderingEngine(id = engineId, openException = IllegalStateException("сбой движка"))
        val thrown = runCatching { broken.open(source) }.exceptionOrNull()
        assertTrue(thrown is IllegalStateException)
    }

    @Test
    fun openWaitsForGateAndCanBeCancelled() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val engine = FakeRenderingEngine(
            id = engineId,
            documents = mapOf(docId to FakeDocumentSpec.flow(steps = 2)),
            openGate = gate,
        )
        val source = FakeSource(descriptor)
        var finished = false
        val pending = launch {
            engine.open(source)
            finished = true
        }
        yield()
        assertFalse(finished)
        gate.complete(Unit)
        pending.join()
        assertTrue(finished)
    }

    @Test
    fun specRejectsContradictoryCapabilities() {
        assertThrows(IllegalArgumentException::class.java) {
            FakeDocumentSpec(
                anchors = listOf(PositionAnchor.Flow("s", null, "v")),
                capabilities = FakeDocumentSpec.flowCapabilities(toc = true),
                tocNodes = emptyList(),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            FakeDocumentSpec.flow(
                steps = 3,
                capabilities = FakeDocumentSpec.pagedCapabilities(toc = false),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            FakeDocumentSpec.paged(pages = 0, capabilities = FakeDocumentSpec.pagedCapabilities())
        }
    }

    private suspend fun open(
        spec: FakeDocumentSpec,
        initial: Locator? = null,
        descriptor: DocumentDescriptor = this.descriptor,
    ): FakeRenderSession {
        val engine = FakeRenderingEngine(
            id = engineId,
            supportedFormats = setOf(descriptor.format),
            documents = mapOf(descriptor.id to spec),
        )
        val result = engine.open(FakeSource(descriptor), initial)
        assertTrue("Ожидался OpenResult.Opened, получено $result", result is OpenResult.Opened)
        return (result as OpenResult.Opened).session as FakeRenderSession
    }

    private fun flowLocator(
        index: Int,
        documentId: DocumentId = docId,
        progression: Double? = null,
    ): Locator = Locator(
        documentId = documentId,
        anchor = PositionAnchor.Flow(
            scheme = FakeDocumentSpec.FLOW_SCHEME,
            sectionId = "section-$index",
            value = "position-$index",
        ),
        progression = progression,
    )
}
