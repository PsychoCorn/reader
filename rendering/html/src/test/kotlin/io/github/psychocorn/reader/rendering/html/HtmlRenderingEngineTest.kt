package io.github.psychocorn.reader.rendering.html

import android.net.Uri
import android.widget.FrameLayout
import androidx.fragment.app.FragmentActivity
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.psychocorn.reader.rendering.api.model.AppearanceOption
import io.github.psychocorn.reader.rendering.api.model.DocumentDescriptor
import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import io.github.psychocorn.reader.rendering.api.model.EngineId
import io.github.psychocorn.reader.rendering.api.model.LayoutKind
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.NavigationMode
import io.github.psychocorn.reader.rendering.api.model.PositionAnchor
import io.github.psychocorn.reader.rendering.api.model.ReaderTheme
import io.github.psychocorn.reader.rendering.api.model.ReadingProgress
import io.github.psychocorn.reader.rendering.api.model.RenderPreferences
import io.github.psychocorn.reader.rendering.api.model.ZoomMode
import io.github.psychocorn.reader.rendering.api.session.GoToResult
import io.github.psychocorn.reader.rendering.api.session.OpenResult
import io.github.psychocorn.reader.rendering.api.session.RenderFailure
import io.github.psychocorn.reader.rendering.api.session.RenderSession
import io.github.psychocorn.reader.rendering.api.session.RenderState
import io.github.psychocorn.reader.rendering.api.session.RenderingEngine
import io.github.psychocorn.reader.rendering.api.surface.BoundSurface
import io.github.psychocorn.reader.rendering.api.surface.ReaderSurfaceHost
import io.github.psychocorn.reader.rendering.api.surface.RenderSurfaceBinder
import io.github.psychocorn.reader.rendering.webflow.FlowAnchorCodec
import io.github.psychocorn.reader.rendering.webflow.FlowPosition
import io.github.psychocorn.reader.rendering.webflow.FlowSession
import io.github.psychocorn.reader.testing.rendering.RenderingContractChecks
import io.github.psychocorn.reader.testing.rendering.RenderingContractFixture
import java.io.File
import java.nio.charset.Charset
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class HtmlRenderingEngineTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val engine = HtmlRenderingEngine()

    private val validHtml = """
        <!DOCTYPE html>
        <html lang="ru">
        <head>
          <title>Тестовый документ</title>
          <meta name="author" content="Иван Петров">
          <meta name="author" content="Пётр Сидоров">
          <style>body { color: red }</style>
          <script>window.__originalScriptRan = true;</script>
        </head>
        <body onload="window.__originalScriptRan = true">
          <h1>Часть первая</h1>
          <p>Первый абзац с достаточно длинным текстом для пошаговой навигации по документу.</p>
          <h2 id="chapter-1">Глава первая</h2>
          <p>${"Текст первой главы. ".repeat(30)}</p>
          <img src="https://evil.example/tracker.png" alt="внешняя">
          <script>document.body.innerHTML = "hacked";</script>
          <h2>Глава вторая</h2>
          <p>${"Текст второй главы. ".repeat(30)}</p>
          <p><a href="javascript:alert(1)">плохая ссылка</a> <a href="#chapter-1">к главе</a></p>
        </body>
        </html>
    """.trimIndent()

    @Test
    fun `open valid html returns ready flow session with toc and capabilities`() = runBlocking {
        val session = open(source(writeHtml(validHtml)))
        try {
            assertEquals(HtmlRenderingEngine.ENGINE_ID, session.engineId)
            assertEquals("html-web", session.engineId.value)
            assertTrue(engine.supports(DocumentFormat.HTML))
            assertFalse(engine.supports(DocumentFormat.PDF))
            assertFalse(engine.supports(DocumentFormat.EPUB))

            val document = session.document
            assertEquals("Тестовый документ", document.title)
            assertEquals(listOf("Иван Петров", "Пётр Сидоров"), document.authors)
            assertEquals(DocumentFormat.HTML, document.descriptor.format)
            val capabilities = document.capabilities
            assertEquals(LayoutKind.FLOW, capabilities.layout)
            assertEquals(setOf(NavigationMode.SCROLL, NavigationMode.INTERNAL_LINKS), capabilities.navigation)
            assertTrue(capabilities.toc)
            assertTrue(capabilities.selection)
            assertFalse(capabilities.search)
            assertFalse(capabilities.pageJump)
            assertTrue(capabilities.stepNavigation)
            assertEquals(setOf(ZoomMode.TEXT_SIZE), capabilities.zoom)
            assertEquals(
                setOf(
                    AppearanceOption.THEME,
                    AppearanceOption.FONT_FAMILY,
                    AppearanceOption.LINE_HEIGHT,
                    AppearanceOption.MARGINS,
                ),
                capabilities.appearance,
            )

            assertEquals(listOf("Часть первая"), document.toc.map { it.title })
            val chapterEntries = document.toc.single().children
            assertEquals(listOf("Глава первая", "Глава вторая"), chapterEntries.map { it.title })
            val allEntries = listOf(document.toc.single()) + chapterEntries
            val ids = allEntries.map { it.id }
            assertTrue(ids.all { it.isNotBlank() })
            assertEquals(ids.size, ids.toSet().size)
            assertEquals("chapter-1", chapterEntries.first().id)
            for (entry in allEntries) {
                assertEquals(document.descriptor.id, entry.target.documentId)
                val anchor = entry.target.anchor as PositionAnchor.Flow
                assertEquals("html-flow-1", anchor.scheme)
                val decoded = FlowAnchorCodec.decode(anchor.value)
                assertNotNull(decoded)
                assertEquals(0, decoded!!.charOffset)
            }

            val state = session.state.value
            assertEquals(RenderState.Phase.READY, state.phase)
            assertNull(state.failure)
            val progress = state.progress as ReadingProgress.Fraction
            assertEquals(0.0, progress.value, 0.0)
            val locator = state.locator!!
            assertEquals(document.descriptor.id, locator.documentId)
            val startAnchor = locator.anchor as PositionAnchor.Flow
            assertEquals("html-flow-1", startAnchor.scheme)
            assertEquals(FlowPosition(0, 0), FlowAnchorCodec.decode(startAnchor.value))
            assertFalse(state.canGoBackward)
            assertTrue(state.canGoForward)

            // Переход по оглавлению: глава первая — блок 2 (h1, p, h2).
            val chapterTarget = chapterEntries.first().target
            assertEquals(GoToResult.Accepted, session.goTo(chapterTarget))
            assertEquals(chapterTarget.anchor, session.state.value.locator!!.anchor)
            val chapterAnchor = session.state.value.locator!!.anchor as PositionAnchor.Flow
            assertEquals(FlowPosition(2, 0), FlowAnchorCodec.decode(chapterAnchor.value))

            // Шаги вперёд/назад от позиции главы.
            val beforeStep = session.state.value.locator!!.anchor
            assertTrue(session.goForward())
            assertNotEquals(beforeStep, session.state.value.locator!!.anchor)
            assertTrue(session.goBackward())
            assertEquals(RenderState.Phase.READY, session.state.value.phase)

            // Эффективные настройки: всё заявленное в возможностях применяется.
            session.update(
                RenderPreferences(
                    textScale = 1.3f,
                    theme = ReaderTheme.DARK,
                    fontFamily = "serif",
                    lineHeight = 1.7f,
                    margins = 24f,
                ),
            )
            val preferences = session.state.value.preferences
            assertEquals(1.3f, preferences.textScale)
            assertEquals(ReaderTheme.DARK, preferences.theme)
            assertEquals("serif", preferences.fontFamily)
            assertEquals(1.7f, preferences.lineHeight)
            assertEquals(24f, preferences.margins)

            session.close()
            assertEquals(RenderState.Phase.CLOSED, session.state.value.phase)
            session.close()
            assertEquals(RenderState.Phase.CLOSED, session.state.value.phase)
            val rejected = runCatching { session.goForward() }.exceptionOrNull()
            assertTrue("После close шаги должны отклоняться IllegalStateException", rejected is IllegalStateException)
            assertFalse(session.state.value.canGoForward)
            assertFalse(session.state.value.canGoBackward)
        } finally {
            session.close()
        }
    }

    @Test
    fun `empty file opens as valid empty document with fallback title`() = runBlocking {
        val file = tempFolder.newFile("empty.html")
        val session = open(source(file, displayName = "Пустой файл.html"))
        try {
            val document = session.document
            assertEquals("Пустой файл.html", document.title)
            assertTrue(document.authors.isEmpty())
            assertTrue(document.toc.isEmpty())
            assertFalse(document.capabilities.toc)
            assertEquals(LayoutKind.FLOW, document.capabilities.layout)
            val state = session.state.value
            assertEquals(RenderState.Phase.READY, state.phase)
            assertNull(state.failure)
            val anchor = state.locator!!.anchor as PositionAnchor.Flow
            assertEquals("html-flow-1", anchor.scheme)
            assertEquals("0:0", anchor.value)
            assertEquals(ReadingProgress.Fraction(0.0), state.progress)
            assertFalse(state.canGoForward)
            assertFalse(state.canGoBackward)
        } finally {
            session.close()
        }
    }

    @Test
    fun `foreign format missing unreadable and binary files fail without exceptions`() = runBlocking {
        val htmlFile = writeHtml("<p>Текст</p>")
        assertEquals(
            OpenResult.Failed(RenderFailure.UnsupportedFormat),
            engine.open(source(htmlFile, format = DocumentFormat.PDF)),
        )
        for (format in DocumentFormat.entries.filter { it != DocumentFormat.HTML }) {
            assertEquals(
                "Формат $format не должен обслуживаться HTML-движком",
                OpenResult.Failed(RenderFailure.UnsupportedFormat),
                engine.open(source(htmlFile, format = format)),
            )
        }

        // Заявлен HTML, но содержимое — чужой бинарный формат.
        val pdf = tempFolder.newFile("fake-pdf.html").apply {
            writeBytes("%PDF-1.7\n%\u00e2\u00e3\u00cf\u00d3\n".toByteArray(Charsets.ISO_8859_1))
        }
        assertEquals(OpenResult.Failed(RenderFailure.UnsupportedFormat), engine.open(source(pdf)))

        val zip = tempFolder.newFile("fake-zip.html").apply {
            writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14, 0x00, 0x00, 0x00))
        }
        assertEquals(OpenResult.Failed(RenderFailure.UnsupportedFormat), engine.open(source(zip)))

        val missing = File(tempFolder.root, "missing.html")
        assertEquals(OpenResult.Failed(RenderFailure.CorruptedOrUnreadable), engine.open(source(missing)))

        val directory = tempFolder.newFolder("directory.html")
        assertEquals(OpenResult.Failed(RenderFailure.CorruptedOrUnreadable), engine.open(source(directory)))

        val binary = tempFolder.newFile("binary.html").apply {
            writeBytes(byteArrayOf(0x00, 0x01, 0x02, 0x03, 0x00, 0x05, 0x00, 0x06))
        }
        assertEquals(OpenResult.Failed(RenderFailure.CorruptedOrUnreadable), engine.open(source(binary)))
    }

    @Test
    fun `windows-1251 html with meta charset is decoded`() = runBlocking {
        val html = """
            <html><head><meta charset="windows-1251"><title>Кириллица</title>
            <meta name="author" content="Иван Петров"></head>
            <body><h1>Привет</h1><p>Текст в кодировке windows-1251 с достаточным количеством символов для навигации.</p></body></html>
        """.trimIndent()
        val file = tempFolder.newFile("cp1251.html").apply {
            writeBytes(html.toByteArray(Charset.forName("windows-1251")))
        }
        val session = open(source(file, displayName = "cp1251.html"))
        try {
            assertEquals("Кириллица", session.document.title)
            assertEquals(listOf("Иван Петров"), session.document.authors)
            assertEquals(listOf("Привет"), session.document.toc.map { it.title })
            assertEquals(RenderState.Phase.READY, session.state.value.phase)
        } finally {
            session.close()
        }
    }

    @Test
    fun `initial locator restores position and invalid initial falls back to start`() = runBlocking {
        val src = source(writeHtml(validHtml))

        val valid = open(src, Locator(src.descriptor.id, PositionAnchor.Flow("html-flow-1", null, "1:5")))
        try {
            val anchor = valid.state.value.locator!!.anchor as PositionAnchor.Flow
            assertEquals("1:5", anchor.value)
            assertTrue(valid.state.value.canGoBackward)
        } finally {
            valid.close()
        }

        val invalidAnchors = listOf(
            Locator(src.descriptor.id, PositionAnchor.Flow("html-flow-1", null, "999:0")),
            Locator(src.descriptor.id, PositionAnchor.Flow("other-scheme", null, "1:5")),
            Locator(src.descriptor.id, PositionAnchor.Flow("html-flow-1", null, "garbage")),
            Locator(src.descriptor.id, PositionAnchor.Page(0)),
            Locator(DocumentId("another-document"), PositionAnchor.Flow("html-flow-1", null, "1:5")),
        )
        for (initial in invalidAnchors) {
            val session = open(src, initial)
            try {
                val anchor = session.state.value.locator!!.anchor as PositionAnchor.Flow
                assertEquals("Некорректный initial не должен ронять открытие", "0:0", anchor.value)
                assertEquals(RenderState.Phase.READY, session.state.value.phase)
            } finally {
                session.close()
            }
        }
    }

    @Test
    fun `goTo rejects wrong document unsupported anchor and out of range`() = runBlocking {
        val session = open(source(writeHtml(validHtml)))
        try {
            val issued = session.state.value.locator!!
            val before = issued.anchor
            assertEquals(
                GoToResult.WrongDocument,
                session.goTo(issued.copy(documentId = DocumentId("foreign-document"))),
            )
            assertEquals(
                GoToResult.UnsupportedAnchor,
                session.goTo(Locator(issued.documentId, PositionAnchor.Flow("other-scheme", null, "1:0"))),
            )
            assertEquals(
                GoToResult.UnsupportedAnchor,
                session.goTo(Locator(issued.documentId, PositionAnchor.Flow("html-flow-1", null, "garbage"))),
            )
            assertEquals(
                GoToResult.OutOfRange,
                session.goTo(Locator(issued.documentId, PositionAnchor.Flow("html-flow-1", null, "999:0"))),
            )
            assertEquals("Отказ goTo не меняет позицию", before, session.state.value.locator!!.anchor)
            assertEquals(RenderState.Phase.READY, session.state.value.phase)

            val target = session.document.toc.single().children.first().target
            assertEquals(GoToResult.Accepted, session.goTo(target))
            assertEquals(target.anchor, session.state.value.locator!!.anchor)
        } finally {
            session.close()
        }
    }

    @Test
    fun `open uses the injected io dispatcher`() = runBlocking {
        val callerThread = Thread.currentThread().name
        val workerThread = AtomicReference<String?>(null)
        val dispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                Dispatchers.IO.dispatch(
                    context,
                    Runnable {
                        workerThread.set(Thread.currentThread().name)
                        block.run()
                    },
                )
            }
        }
        val custom = HtmlRenderingEngine(dispatcher)
        val result = custom.open(source(writeHtml("<p>Текст для проверки диспетчера.</p>")))
        assertTrue(result is OpenResult.Opened)
        (result as OpenResult.Opened).session.close()
        assertNotNull(workerThread.get())
        assertNotEquals("Разбор должен идти не в вызывающем потоке", callerThread, workerThread.get())
    }

    @Test
    fun `surface binder exposes the html engine id`() {
        val binder = HtmlSurfaceBinder()
        assertEquals(HtmlRenderingEngine.ENGINE_ID, binder.engineId)
        assertEquals("html-web", binder.engineId.value)
    }

    @Test
    fun `html flow adapter passes shared contract checks with a flow shim binder`() = runBlocking {
        RenderingContractChecks(HtmlContractFixture()).runAll()
    }

    // ----- вспомогательные методы -----

    private suspend fun open(source: DocumentSource, initial: Locator? = null): FlowSession {
        val result = engine.open(source, initial)
        assertTrue("Ожидалось OpenResult.Opened, получено $result", result is OpenResult.Opened)
        return (result as OpenResult.Opened).session as FlowSession
    }

    private fun writeHtml(content: String, name: String = "doc.html"): File =
        tempFolder.newFile(name).apply { writeBytes(content.toByteArray(Charsets.UTF_8)) }

    private fun source(
        file: File,
        format: DocumentFormat = DocumentFormat.HTML,
        id: String = "html-test-document",
        displayName: String = file.name,
    ): DocumentSource {
        val descriptor = DocumentDescriptor(
            id = DocumentId(id),
            displayName = displayName,
            format = format,
            sizeBytes = file.length(),
        )
        return object : DocumentSource {
            override val descriptor: DocumentDescriptor = descriptor
            override val file: File = file
            override val uri: Uri = Uri.fromFile(file)
        }
    }

    /**
     * Тестовый шов вокруг [FlowSession]: реальный WebView в JVM-тестах не
     * поднимаем, но повторяем контракт binder'а (один активный сеанс, запрет
     * привязки к закрытому/неготовому сеансу).
     */
    private class ShimFlowBinder(
        override val engineId: EngineId,
    ) : RenderSurfaceBinder {
        private val active: MutableSet<RenderSession> = ConcurrentHashMap.newKeySet<RenderSession>()

        override fun bind(host: ReaderSurfaceHost, session: RenderSession): BoundSurface {
            if (session.engineId != engineId) throw IllegalArgumentException("Чужой движок")
            if (session !is FlowSession) throw IllegalArgumentException("Ожидался FlowSession")
            if (session.state.value.phase != RenderState.Phase.READY) {
                throw IllegalStateException("Сеанс не готов к привязке")
            }
            if (!active.add(session)) {
                throw IllegalStateException("У сеанса уже есть активная поверхность")
            }
            return object : BoundSurface {
                private var closed = false

                override fun close() {
                    if (closed) return
                    closed = true
                    active.remove(session)
                }
            }
        }
    }

    private class HtmlContractFixture : RenderingContractFixture {
        override val engine: RenderingEngine = HtmlRenderingEngine()
        override val binder: RenderSurfaceBinder = ShimFlowBinder(HtmlRenderingEngine.ENGINE_ID)

        override fun createSource(): DocumentSource {
            val file = File.createTempFile("html-contract", ".html").apply {
                deleteOnExit()
                writeText(
                    """
                    <html><head><title>Контракт HTML</title></head><body>
                    <h1>Начало</h1>
                    <p>${"Первый абзац для контрактной проверки. ".repeat(20)}</p>
                    <h2>Середина</h2>
                    <p>${"Второй абзац для контрактной проверки. ".repeat(20)}</p>
                    <h2>Финал</h2>
                    <p>${"Третий абзац для контрактной проверки. ".repeat(20)}</p>
                    </body></html>
                    """.trimIndent(),
                )
            }
            val descriptor = DocumentDescriptor(
                id = DocumentId("html-contract"),
                displayName = file.name,
                format = DocumentFormat.HTML,
                sizeBytes = file.length(),
            )
            return object : DocumentSource {
                override val descriptor: DocumentDescriptor = descriptor
                override val file: File = file
                override val uri: Uri = Uri.fromFile(file)
            }
        }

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

        override fun outOfRangeLocator(issued: Locator): Locator = Locator(
            issued.documentId,
            PositionAnchor.Flow(HtmlRenderingEngine.ANCHOR_SCHEME, null, "9999:0"),
        )
    }
}
