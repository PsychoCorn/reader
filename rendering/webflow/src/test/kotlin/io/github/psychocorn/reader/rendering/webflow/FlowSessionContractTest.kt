package io.github.psychocorn.reader.rendering.webflow

import android.net.Uri
import android.widget.FrameLayout
import androidx.fragment.app.FragmentActivity
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.psychocorn.reader.rendering.api.model.DocumentDescriptor
import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import io.github.psychocorn.reader.rendering.api.model.EngineId
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.PositionAnchor
import io.github.psychocorn.reader.rendering.api.model.RenderPreferences
import io.github.psychocorn.reader.rendering.api.session.GoToResult
import io.github.psychocorn.reader.rendering.api.session.OpenResult
import io.github.psychocorn.reader.rendering.api.session.RenderingEngine
import io.github.psychocorn.reader.rendering.api.session.RenderEvent
import io.github.psychocorn.reader.rendering.api.session.RenderSession
import io.github.psychocorn.reader.rendering.api.surface.BoundSurface
import io.github.psychocorn.reader.rendering.api.surface.ReaderSurfaceHost
import io.github.psychocorn.reader.rendering.api.surface.RenderSurfaceBinder
import io.github.psychocorn.reader.testing.rendering.RenderingContractChecks
import io.github.psychocorn.reader.testing.rendering.RenderingContractFixture
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class FlowSessionContractTest {
    private val model = FlowDocumentModel(
        kind = FlowContentKind.HTML,
        blocks = List(5) { index ->
            FlowBlock("b$index", "Блок $index. " + "Текст для проверки навигации. ".repeat(12))
        },
        htmlBody = List(5) { index ->
            """<p data-flow-block="$index">Блок $index. Текст для проверки навигации.</p>"""
        }.joinToString(""),
        toc = listOf(FlowTocEntry("toc-0", "Начало", 0), FlowTocEntry("toc-2", "Середина", 2)),
        title = "Поток",
        authors = listOf("Автор"),
        options = FlowOptions(stepChars = 100),
    )

    @Test
    fun `flow session passes shared contract checks`() = runBlocking {
        RenderingContractChecks(TestFixture()).runAll()
    }

    @Test
    fun `toc targets are mapped to flow anchors of same document`() {
        val session = FlowSession(TestFixture.ENGINE_ID, TestFixture.createContractSource(), model, TestFixture.SCHEME)
        val toc = session.document.toc
        assertEquals(2, toc.size)
        assertEquals("Начало", toc[0].title)
        val target = toc[1].target
        assertEquals(session.document.descriptor.id, target.documentId)
        val anchor = target.anchor as PositionAnchor.Flow
        assertEquals(TestFixture.SCHEME, anchor.scheme)
        assertEquals(FlowPosition(2, 0), FlowAnchorCodec.decode(anchor.value))
        assertTrue(session.document.capabilities.toc)
    }

    @Test
    fun `initial locator restores position and invalid initial falls back to start`() = runBlocking {
        val source = TestFixture.createContractSource()
        val target = sessionLocator(source, 3, 25)
        val restored = FlowSession(TestFixture.ENGINE_ID, source, model, TestFixture.SCHEME, target)
        assertEquals(PositionAnchor.Flow(TestFixture.SCHEME, "b3", "3:25"), restored.state.value.locator?.anchor)

        val invalid = FlowSession(
            TestFixture.ENGINE_ID,
            source,
            model,
            TestFixture.SCHEME,
            Locator(source.descriptor.id, PositionAnchor.Flow(TestFixture.SCHEME, null, "9999:0")),
        )
        assertEquals(FlowPosition(0, 0), FlowAnchorCodec.decode((invalid.state.value.locator!!.anchor as PositionAnchor.Flow).value))
        restored.close()
        invalid.close()
    }

    @Test
    fun `user observations and runtime docx blocks update position`() = runBlocking {
        val source = TestFixture.createContractSource()
        val session = FlowSession(TestFixture.ENGINE_ID, source, model, TestFixture.SCHEME)
        val surface = RecordingSurface()
        session.attachSurface(surface)
        assertTrue(session.goForward())
        assertEquals(FlowPosition(0, 100), FlowAnchorCodec.decode((session.state.value.locator!!.anchor as PositionAnchor.Flow).value))
        assertEquals(FlowPosition(0, 100), surface.lastPosition)

        session.onUserPosition(2, 17)
        assertEquals(FlowPosition(2, 17), FlowAnchorCodec.decode((session.state.value.locator!!.anchor as PositionAnchor.Flow).value))
        assertTrue(session.state.value.canGoForward)
        assertTrue(session.state.value.canGoBackward)

        val docxModel = model.copy(kind = FlowContentKind.DOCX, toc = emptyList())
        val docx = FlowSession(TestFixture.ENGINE_ID, source, docxModel, "docx-dom-1")
        docx.attachSurface(RecordingSurface())
        docx.onRuntimeBlocks(listOf("Первый блок", "Второй блок", "Третий блок"))
        val after = docx.state.value.locator!!.anchor as PositionAnchor.Flow
        assertEquals("docx-dom-1", after.scheme)
        assertTrue(FlowAnchorCodec.decode(after.value)!!.blockIndex in 0..2)
        session.close()
        docx.close()
    }

    @Test
    fun `unsupported preferences keep effective values`() = runBlocking {
        val source = TestFixture.createContractSource()
        val session = FlowSession(TestFixture.ENGINE_ID, source, model, TestFixture.SCHEME)
        session.update(
            RenderPreferences(
                textScale = 1.3f,
                theme = io.github.psychocorn.reader.rendering.api.model.ReaderTheme.SEPIA,
                fontFamily = "serif",
                lineHeight = 1.8f,
                margins = 24f,
            ),
        )
        val effective = session.state.value.preferences
        assertEquals(1.3f, effective.textScale)
        assertEquals(io.github.psychocorn.reader.rendering.api.model.ReaderTheme.SEPIA, effective.theme)
        assertEquals(null, effective.fontFamily)
        assertEquals(null, effective.lineHeight)
        assertEquals(null, effective.margins)
        assertFalse(session.state.value.locator == null)
        session.close()
    }

    @Test
    fun `external link bridge accepts web local and relative urls and rejects unsafe values`() = runBlocking {
        val session = FlowSession(TestFixture.ENGINE_ID, TestFixture.createContractSource(), model, TestFixture.SCHEME)
        val received = mutableListOf<RenderEvent>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            session.events.collect { received += it }
        }
        val accepted = listOf(
            "https://example.org/a",
            "http://example.org/a",
            "mailto:reader@example.org",
            "file:///sdcard/Download/notes.txt",
            "content://io.github.psychocorn.reader.documents/files/book.pdf",
            "./chapters/next.docx",
            "../notes/file.pdf?download=1#page=2",
            "name.docx",
            "path/to/file.pdf",
            "path/with%20space/%D1%84%D0%B0%D0%B9%D0%BB.pdf?x=1#frag",
        )
        for (url in accepted) session.onExternalLink(url)

        val rejected = listOf(
            "",
            "   ",
            "#anchor",
            "javascript:alert(1)",
            "JaVaScRiPt:alert(1)",
            "java\nscript:alert(1)",
            "data:text/html,evil",
            "vbscript:msgbox(1)",
            "blob:https://example.org/id",
            "intent:#Intent;scheme=evil;end",
            "//evil.example/x",
            "ftp://example.org/file",
            "file:",
            "content:",
            "https://",
            "mailto:",
        )
        for (url in rejected) session.onExternalLink(url)

        yield()
        assertEquals(
            accepted,
            received.filterIsInstance<RenderEvent.ExternalLink>().map { it.url },
        )
        session.close()
        collector.cancel()
    }

    @Test
    fun `bridge link message accepts relative and local urls and rejects javascript`() {
        assertEquals(
            "chapters/next.docx",
            flowLinkFromMessage(JSONObject("""{"type":"link","url":"chapters/next.docx"}""")),
        )
        assertEquals(
            "file:///sdcard/Download/notes.pdf",
            flowLinkFromMessage(JSONObject("""{"type":"link","url":"file:///sdcard/Download/notes.pdf"}""")),
        )
        assertEquals(
            "content://io.github.psychocorn.reader.documents/files/book.fb2",
            flowLinkFromMessage(
                JSONObject("""{"type":"link","url":"content://io.github.psychocorn.reader.documents/files/book.fb2"}"""),
            ),
        )
        assertNull(flowLinkFromMessage(JSONObject("""{"type":"link","url":"javascript:alert(1)"}""")))
        assertNull(flowLinkFromMessage(JSONObject("""{"type":"link","url":"data:text/html,evil"}""")))
        assertNull(flowLinkFromMessage(JSONObject("""{"type":"link","url":"//evil.example/x"}""")))
        assertNull(flowLinkFromMessage(JSONObject("""{"type":"position","url":"https://example.org"}""")))
    }

    @Test
    fun `only exact reader shell url stays inside webview`() {
        assertTrue(isReaderShellUrl(Uri.parse(FlowSurfaceBinder.READER_URL)))
        assertFalse(
            isReaderShellUrl(Uri.parse("https://appassets.androidplatform.net/reader/chapter.docx")),
        )
        assertFalse(
            isReaderShellUrl(Uri.parse("https://appassets.androidplatform.net/reader/index.html?x=1")),
        )
        assertFalse(
            isReaderShellUrl(Uri.parse("https://appassets.androidplatform.net/doc/token/content")),
        )
        assertFalse(isReaderShellUrl(Uri.parse("https://example.org/reader/index.html")))
    }

    @Test
    fun `selection without range keeps text and reports no anchors`() = runBlocking {
        val session = FlowSession(TestFixture.ENGINE_ID, TestFixture.createContractSource(), model, TestFixture.SCHEME)

        val event = nextSelection(session) { session.onSelectionChanged("выбранный фрагмент") }

        assertEquals("выбранный фрагмент", event.text)
        assertNull(event.start)
        assertNull(event.end)
        assertEquals(RenderEvent.SelectionChanged("выбранный фрагмент"), event)

        val blank = nextSelection(session) {
            session.onSelectionChanged("   ", FlowSelectionRange(FlowPosition(0, 0), FlowPosition(0, 1)))
        }
        assertNull("Пустой текст по-прежнему даёт null", blank.text)
        assertNull("Без текста диапазон не публикуется", blank.start)
        assertNull("Без текста диапазон не публикуется", blank.end)
        session.close()
    }

    @Test
    fun `selection range maps to flow locators of the same document`() = runBlocking {
        val source = TestFixture.createContractSource()
        val session = FlowSession(TestFixture.ENGINE_ID, source, model, TestFixture.SCHEME)

        val event = nextSelection(session) {
            session.onSelectionChanged(
                "выбранный фрагмент",
                FlowSelectionRange(FlowPosition(1, 5), FlowPosition(2, 0)),
            )
        }

        assertEquals("выбранный фрагмент", event.text)
        val start = event.start!!
        val end = event.end!!
        val documentId = session.document.descriptor.id
        assertEquals(source.descriptor.id, documentId)
        assertEquals(documentId, start.documentId)
        assertEquals(documentId, end.documentId)
        val startAnchor = start.anchor as PositionAnchor.Flow
        val endAnchor = end.anchor as PositionAnchor.Flow
        assertEquals(TestFixture.SCHEME, startAnchor.scheme)
        assertEquals(TestFixture.SCHEME, endAnchor.scheme)
        assertEquals("b1", startAnchor.sectionId)
        assertEquals("b2", endAnchor.sectionId)
        val startPosition = FlowAnchorCodec.decode(startAnchor.value)
        val endPosition = FlowAnchorCodec.decode(endAnchor.value)
        assertEquals(FlowPosition(1, 5), startPosition)
        assertEquals(FlowPosition(2, 0), endPosition)
        assertTrue("start не позже end", startPosition!! <= endPosition!!)
        assertEquals(GoToResult.Accepted, session.goTo(start))
        assertEquals(startAnchor, session.state.value.locator!!.anchor)
        session.close()
    }

    @Test
    fun `selection range accepts same block and end at block length`() = runBlocking {
        val source = TestFixture.createContractSource()
        val session = FlowSession(TestFixture.ENGINE_ID, source, model, TestFixture.SCHEME)
        val blockLength = model.blocks[0].text.length

        val event = nextSelection(session) {
            session.onSelectionChanged(
                "фрагмент",
                FlowSelectionRange(FlowPosition(0, 3), FlowPosition(0, blockLength)),
            )
        }

        val startAnchor = event.start!!.anchor as PositionAnchor.Flow
        val endAnchor = event.end!!.anchor as PositionAnchor.Flow
        assertEquals("b0", startAnchor.sectionId)
        assertEquals("b0", endAnchor.sectionId)
        assertEquals(FlowPosition(0, 3), FlowAnchorCodec.decode(startAnchor.value))
        assertEquals(FlowPosition(0, blockLength), FlowAnchorCodec.decode(endAnchor.value))
        assertTrue(FlowPosition(0, 3) <= FlowPosition(0, blockLength))
        session.close()
    }

    @Test
    fun `selection with invalid range drops anchors but keeps text`() = runBlocking {
        val session = FlowSession(TestFixture.ENGINE_ID, TestFixture.createContractSource(), model, TestFixture.SCHEME)
        val blockLength = model.blocks[0].text.length
        val invalid = listOf(
            FlowSelectionRange(FlowPosition(-1, 0), FlowPosition(0, 1)),
            FlowSelectionRange(FlowPosition(0, -1), FlowPosition(0, 1)),
            FlowSelectionRange(FlowPosition(99, 0), FlowPosition(99, 1)),
            FlowSelectionRange(FlowPosition(0, 0), FlowPosition(0, blockLength + 1)),
            FlowSelectionRange(FlowPosition(0, 5), FlowPosition(0, 4)),
            FlowSelectionRange(FlowPosition(3, 0), FlowPosition(2, 0)),
        )

        for (range in invalid) {
            val event = nextSelection(session) { session.onSelectionChanged("цитата", range) }
            assertEquals("цитата", event.text)
            assertNull("start для $range", event.start)
            assertNull("end для $range", event.end)
        }
        session.close()
    }

    @Test
    fun `bridge selection range requires all integer coordinates`() {
        assertEquals(
            FlowSelectionRange(FlowPosition(1, 5), FlowPosition(2, 7)),
            selectionRangeFrom(
                JSONObject("""{"startBlockIndex":1,"startCharOffset":5,"endBlockIndex":2,"endCharOffset":7}"""),
            ),
        )
        assertNull(selectionRangeFrom(null))
        assertNull(selectionRangeFrom(JSONObject("""{}""")))
        assertNull(
            selectionRangeFrom(
                JSONObject("""{"startBlockIndex":1,"startCharOffset":5,"endBlockIndex":2}"""),
            ),
        )
        assertNull(
            selectionRangeFrom(
                JSONObject("""{"startBlockIndex":1,"startCharOffset":5.5,"endBlockIndex":2,"endCharOffset":7}"""),
            ),
        )
        assertNull(
            selectionRangeFrom(
                JSONObject("""{"startBlockIndex":"1","startCharOffset":5,"endBlockIndex":2,"endCharOffset":7}"""),
            ),
        )
        assertNull(
            selectionRangeFrom(
                JSONObject("""{"startBlockIndex":null,"startCharOffset":5,"endBlockIndex":2,"endCharOffset":7}"""),
            ),
        )
    }

    /**
     * Подписывается на события сеанса до вызова [emit], чтобы не потерять
     * событие из SharedFlow без replay.
     */
    private suspend fun CoroutineScope.nextSelection(
        session: FlowSession,
        emit: () -> Unit,
    ): RenderEvent.SelectionChanged {
        val deferred = async(start = CoroutineStart.UNDISPATCHED) {
            session.events.filterIsInstance<RenderEvent.SelectionChanged>().first()
        }
        emit()
        return deferred.await()
    }

    private fun sessionLocator(source: DocumentSource, block: Int, offset: Int) =
        Locator(
            source.descriptor.id,
            PositionAnchor.Flow(TestFixture.SCHEME, "b$block", FlowAnchorCodec.encode(FlowPosition(block, offset))),
        )

    private class RecordingSurface : FlowSurface {
        var lastPosition: FlowPosition? = null
        var closeCalls = 0
        override fun onCommandPosition(position: FlowPosition) {
            lastPosition = position
        }

        override fun onPreferencesChanged(preferences: RenderPreferences) = Unit

        override fun close() {
            closeCalls += 1
        }
    }

    private class TestFlowBoundSurface(
        private val session: FlowSession,
        private val surface: RecordingSurface,
    ) : BoundSurface {
        private var closed = false

        init {
            session.attachSurface(surface)
        }

        override fun close() {
            if (closed) return
            closed = true
            session.detachSurface(surface)
            surface.close()
        }
    }

    private class TestFlowEngine : RenderingEngine {
        override val id: EngineId = TestFixture.ENGINE_ID

        override fun supports(format: DocumentFormat): Boolean = format == DocumentFormat.HTML

        override suspend fun open(source: DocumentSource, initial: Locator?): OpenResult =
            OpenResult.Opened(
                FlowSession(id, source, TestFixture.MODEL, TestFixture.SCHEME, initial),
            )
    }

    private class TestFlowBinder : RenderSurfaceBinder {
        override val engineId: EngineId = TestFixture.ENGINE_ID

        override fun bind(host: ReaderSurfaceHost, session: RenderSession): BoundSurface {
            if (session.engineId != engineId) throw IllegalArgumentException("Чужой движок")
            val flow = session as? FlowSession ?: throw IllegalArgumentException("Ожидался FlowSession")
            return TestFlowBoundSurface(flow, RecordingSurface())
        }
    }

    private class TestFixture : RenderingContractFixture {
        override val engine: RenderingEngine = TestFlowEngine()
        override val binder: RenderSurfaceBinder = TestFlowBinder()

        override fun createSource(): DocumentSource = createContractSource()

        override fun createHost(): ReaderSurfaceHost {
            val activity: FragmentActivity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
            val container = FrameLayout(activity)
            return object : ReaderSurfaceHost {
                override val activity: FragmentActivity = activity
                override val fragmentManager get() = activity.supportFragmentManager
                override val container: FrameLayout = container
                override val viewLifecycleOwner get() = activity
            }
        }

        override fun outOfRangeLocator(issued: Locator): Locator =
            Locator(
                issued.documentId,
                PositionAnchor.Flow(SCHEME, null, FlowAnchorCodec.encode(FlowPosition(9999, 0))),
            )

        companion object {
            val ENGINE_ID = EngineId("test-flow-engine")
            const val SCHEME = "test-flow-1"
            private val contractFile: File = File.createTempFile("flow-contract", ".html").apply {
                writeText("<p>contract</p>")
                deleteOnExit()
            }

            fun createContractSource(): DocumentSource {
                val id = DocumentId("flow-contract")
                val descriptor = DocumentDescriptor(id, "flow-contract.html", DocumentFormat.HTML, contractFile.length())
                return object : DocumentSource {
                    override val descriptor: DocumentDescriptor = descriptor
                    override val file: File = contractFile
                    override val uri: Uri = Uri.parse("content://test/flow-contract")
                }
            }

            val MODEL = FlowDocumentModel(
                kind = FlowContentKind.HTML,
                blocks = List(5) { index ->
                    FlowBlock("b$index", "Блок $index. " + "Текст для проверки навигации. ".repeat(12))
                },
                htmlBody = List(5) { index ->
                    """<p data-flow-block="$index">Блок $index. Текст для проверки навигации.</p>"""
                }.joinToString(""),
                toc = listOf(FlowTocEntry("toc-0", "Начало", 0), FlowTocEntry("toc-2", "Середина", 2)),
                options = FlowOptions(stepChars = 100),
            )
        }
    }
}
