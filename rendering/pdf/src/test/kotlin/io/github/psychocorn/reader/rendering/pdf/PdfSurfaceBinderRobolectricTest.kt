package io.github.psychocorn.reader.rendering.pdf

import android.net.Uri
import android.os.Looper
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.fragment.app.FragmentActivity
import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import io.github.psychocorn.reader.rendering.api.model.EngineId
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.PositionAnchor
import io.github.psychocorn.reader.rendering.api.model.ReadingProgress
import io.github.psychocorn.reader.rendering.api.session.GoToResult
import io.github.psychocorn.reader.rendering.api.session.OpenResult
import io.github.psychocorn.reader.rendering.api.session.RenderEvent
import io.github.psychocorn.reader.rendering.api.session.RenderState
import io.github.psychocorn.reader.rendering.api.surface.RenderSurfaceBinder
import io.github.psychocorn.reader.testing.rendering.FakeDocumentSpec
import io.github.psychocorn.reader.testing.rendering.FakeRenderingEngine
import java.io.File
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PdfSurfaceBinderRobolectricTest {
    private lateinit var activity: FragmentActivity
    private lateinit var factory: RecordingViewportFactory
    private lateinit var binder: RenderSurfaceBinder

    @Before
    fun setUp() {
        shadowOf(Looper.getMainLooper()).idle()
        activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        factory = RecordingViewportFactory()
        binder = binderWithTestViewports(factory)
    }

    @Test
    fun bindAddsMatchedPdfViewShowsDocumentAppliesTargetAndRestoresZoomAfterRebind() = runBlocking {
        val document = FakePdfDocument(pageCount = 5)
        val session = newSession(document = document, initial = page(2))
        val host = newReaderHost(activity)

        val bound = binder.bind(host, session)

        assertEquals("Создаётся ровно один viewport", 1, factory.created.size)
        val first = factory.created.single()
        assertEquals(host.container.context, factory.lastContext)
        assertEquals("View добавлен в host.container", 1, host.container.childCount)
        assertSame(first.view, host.container.getChildAt(0))
        val params = first.view.layoutParams as FrameLayout.LayoutParams
        assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, params.width)
        assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, params.height)
        assertSame("В PdfView передан документ сеанса", session.pdfDocument, first.document)
        assertEquals("Последняя цель применена при bind", listOf(2 to null), first.restored)
        assertEquals(PositionAnchor.Page(2), session.state.value.locator!!.anchor)
        assertEquals(1.0f, session.zoom!!, 0.0001f)

        val secondBind = assertThrows(IllegalStateException::class.java) {
            binder.bind(newReaderHost(activity), session)
        }
        assertTrue(secondBind.message!!.isNotBlank())
        assertEquals("Отказ второго bind не создаёт новый viewport", 1, factory.created.size)

        first.reportManual(pageIndex = 4, zoomLevel = 1.75f)
        assertEquals(PositionAnchor.Page(4), session.state.value.locator!!.anchor)
        assertEquals(1.75f, session.zoom!!, 0.0001f)

        bound.close()
        assertEquals("View удалён из контейнера", 0, host.container.childCount)
        assertEquals("Слушатели/Viewport закрыты один раз", 1, first.closed)
        assertEquals("Закрытие поверхности не закрывает сеанс", RenderState.Phase.READY, session.state.value.phase)
        assertEquals("Документ не закрывается при отвязке поверхности", 0, document.closeCalls)

        bound.close()
        assertEquals("Повторное закрытие идемпотентно", 1, first.closed)
        assertEquals(0, host.container.childCount)

        assertTrue("Команды после отвязки работают", session.goBackward())
        assertEquals(PositionAnchor.Page(3), session.state.value.locator!!.anchor)

        val reboundHost = newReaderHost(activity)
        val rebound = binder.bind(reboundHost, session)
        assertEquals("Повторный bind создаёт новый PdfView/Viewport", 2, factory.created.size)
        val second = factory.created[1]
        assertNotSame(first, second)
        assertNotSame(first.view, second.view)
        assertEquals(1, reboundHost.container.childCount)
        assertSame(second.view, reboundHost.container.getChildAt(0))
        assertEquals(
            "Новая поверхность получает последнюю цель и сохранённый масштаб",
            listOf(3 to 1.75f),
            second.restored,
        )
        assertEquals(PositionAnchor.Page(3), session.state.value.locator!!.anchor)

        rebound.close()
        assertEquals(0, reboundHost.container.childCount)
        assertEquals(1, second.closed)
        session.close()
        assertEquals(1, document.closeCalls)
        assertEquals(RenderState.Phase.CLOSED, session.state.value.phase)
    }

    @Test
    fun programmaticIntermediateViewportCallbacksDoNotRollBackButManualScrollDoes() = runBlocking {
        val session = newSession(pageCount = 5)
        val bound = binder.bind(newReaderHost(activity), session)
        val viewport = factory.created.single()
        viewport.autoReportOnScroll = false

        assertEquals(GoToResult.Accepted, session.goTo(page(4)))
        assertEquals(PositionAnchor.Page(4), session.state.value.locator!!.anchor)
        assertEquals(listOf(4), viewport.scrolled)
        assertEquals(ReadingProgress.Pages(5, 5), session.state.value.progress)

        viewport.reportProgrammatic(pageIndex = 1, zoomLevel = 1.1f)
        assertEquals("Промежуточный callback не откатывает цель", PositionAnchor.Page(4), session.state.value.locator!!.anchor)
        assertEquals("Масштаб запоминается независимо от позиции", 1.1f, session.zoom!!, 0.0001f)

        viewport.reportProgrammatic(pageIndex = 4, zoomLevel = 1.1f)
        viewport.reportManual(pageIndex = 2, zoomLevel = 1.2f)
        assertEquals("Ручной скролл обновляет позицию", PositionAnchor.Page(2), session.state.value.locator!!.anchor)
        assertEquals(ReadingProgress.Pages(3, 5), session.state.value.progress)
        assertTrue(session.state.value.canGoForward)
        assertTrue(session.state.value.canGoBackward)

        bound.close()
        session.close()
    }

    @Test
    fun externalLinkAndSelectionAreDeliveredAsEventsWithoutChangingPosition() = runBlocking {
        val session = newSession(pageCount = 5)
        val bound = binder.bind(newReaderHost(activity), session)
        val viewport = factory.created.single()
        session.goTo(page(2))
        val before = session.state.value

        val events = async(start = CoroutineStart.UNDISPATCHED) {
            session.events.take(3).toList()
        }
        viewport.listener.onExternalLink("https://example.com/book")
        viewport.listener.onSelectionChanged("выбранный фрагмент")
        viewport.listener.onSelectionChanged(null)
        val received = events.await()

        assertEquals(
            listOf(
                RenderEvent.ExternalLink("https://example.com/book"),
                RenderEvent.SelectionChanged("выбранный фрагмент"),
                RenderEvent.SelectionChanged(null),
            ),
            received,
        )
        assertEquals("События не меняют состояние и позицию", before, session.state.value)

        bound.close()
        session.close()
    }

    @Test
    fun bindRejectsForeignEngineClosedSessionForeignSessionAndNonMainThread() = runBlocking {
        val host = newReaderHost(activity)

        val closedSession = newSession(pageCount = 3)
        closedSession.close()
        assertThrows(IllegalStateException::class.java) {
            binder.bind(host, closedSession)
        }
        assertEquals("Отказ не создаёт viewport", 0, factory.created.size)

        val otherEngine = FakeRenderingEngine(
            id = EngineId("other-engine"),
            documents = mapOf(DocumentId("pdf:fake") to FakeDocumentSpec.paged(pages = 2)),
        )
        val fakeSource = FakeContractSource(descriptor(id = "pdf:fake", format = DocumentFormat.PDF))
        val otherSession = (otherEngine.open(fakeSource) as OpenResult.Opened).session
        val wrongEngine = assertThrows(IllegalArgumentException::class.java) {
            binder.bind(host, otherSession)
        }
        assertTrue(wrongEngine.message!!.contains("androidx-pdf"))
        otherSession.close()

        val sameIdFakeEngine = FakeRenderingEngine(
            id = PdfRenderingEngine.ENGINE_ID,
            documents = mapOf(DocumentId("pdf:fake") to FakeDocumentSpec.paged(pages = 2)),
        )
        val foreignSession = (sameIdFakeEngine.open(fakeSource) as OpenResult.Opened).session
        assertThrows(IllegalArgumentException::class.java) {
            binder.bind(host, foreignSession)
        }
        foreignSession.close()
        assertEquals("Отказы по engineId/типу сеанса не создают viewport", 0, factory.created.size)

        val session = newSession(pageCount = 3)
        val failure = AtomicReference<Throwable?>(null)
        val thread = Thread {
            failure.set(runCatching { binder.bind(host, session) }.exceptionOrNull())
        }
        thread.start()
        thread.join()
        assertTrue(
            "bind вне главного потока должен давать IllegalStateException, получено ${failure.get()}",
            failure.get() is IllegalStateException,
        )
        assertEquals(0, factory.created.size)
        session.close()
    }

    @Test
    fun viewportCreationFailureRollsBackAttachmentSoSessionCanBeBoundAgain() = runBlocking {
        val failingFactory = PdfViewportFactory { _, _ -> throw IllegalStateException("Не удалось создать PdfView") }
        val failingBinder = PdfSurfaceBinder(failingFactory)
        val session = newSession(pageCount = 3)
        val host = newReaderHost(activity)

        val error = assertThrows(IllegalStateException::class.java) {
            failingBinder.bind(host, session)
        }
        assertEquals("Не удалось создать PdfView", error.message)
        assertEquals(0, host.container.childCount)
        assertEquals(RenderState.Phase.READY, session.state.value.phase)

        val bound = binder.bind(host, session)
        assertEquals(1, factory.created.size)
        assertEquals(1, host.container.childCount)
        bound.close()
        session.close()
    }

    @Test
    fun closeSessionClosesBoundSurfaceRemovesViewAndClosesDocumentOnce() {
        val document = FakePdfDocument(pageCount = 4)
        val session = newSession(document = document)
        val host = newReaderHost(activity)
        val bound = binder.bind(host, session)
        val viewport = factory.created.single()

        session.close()

        assertEquals("close сеанса закрывает связанную поверхность", 1, viewport.closed)
        assertEquals("View удалён", 0, host.container.childCount)
        assertEquals(RenderState.Phase.CLOSED, session.state.value.phase)
        assertFalse(session.state.value.canGoForward)
        assertFalse(session.state.value.canGoBackward)
        assertEquals("Документ закрыт ровно один раз", 1, document.closeCalls)

        bound.close()
        assertEquals(1, viewport.closed)
        assertEquals(0, host.container.childCount)
        assertEquals(1, document.closeCalls)
    }

    private fun newSession(
        pageCount: Int = 5,
        initial: Locator? = null,
        document: FakePdfDocument = FakePdfDocument(pageCount = pageCount),
    ): PdfSession = PdfSession(
        engineId = PdfRenderingEngine.ENGINE_ID,
        source = SessionTestSource(testDescriptor()),
        handle = PdfDocumentHandle(document),
        initial = initial,
    )

    private fun page(index: Int): Locator =
        Locator(testDescriptor().id, PositionAnchor.Page(pageIndex = index))

    private fun descriptor(id: String = "pdf:test", format: DocumentFormat = DocumentFormat.PDF) =
        testDescriptor(id = id, format = format)

}

private class FakeContractSource(
    override val descriptor: io.github.psychocorn.reader.rendering.api.model.DocumentDescriptor,
) : DocumentSource {
    override val file: File = File("unused-${descriptor.id.value}.fake")
    override val uri: Uri
        get() = error("FakeRenderingEngine не читает Uri")
}
