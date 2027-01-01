package io.github.psychocorn.reader.rendering.fb2

import io.github.psychocorn.reader.rendering.api.model.AppearanceOption
import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.EngineId
import io.github.psychocorn.reader.rendering.api.model.LayoutKind
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.NavigationMode
import io.github.psychocorn.reader.rendering.api.model.PositionAnchor
import io.github.psychocorn.reader.rendering.api.model.ReadingProgress
import io.github.psychocorn.reader.rendering.api.model.ZoomMode
import io.github.psychocorn.reader.rendering.api.session.OpenResult
import io.github.psychocorn.reader.rendering.api.session.RenderFailure
import io.github.psychocorn.reader.rendering.api.session.RenderState
import io.github.psychocorn.reader.rendering.webflow.FlowAnchorCodec
import io.github.psychocorn.reader.rendering.webflow.FlowPosition
import io.github.psychocorn.reader.rendering.webflow.FlowSession
import java.io.File
import java.nio.charset.Charset
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class Fb2RenderingEngineTest {
    private val engine = Fb2RenderingEngine()

    @Test
    fun `engine identity and supported format are stable`() {
        assertEquals(EngineId("fb2-web"), engine.id)
        assertEquals(EngineId("fb2-web"), Fb2RenderingEngine.ENGINE_ID)
        assertEquals("fb2-flow-1", Fb2RenderingEngine.ANCHOR_SCHEME)
        DocumentFormat.entries.forEach { format ->
            assertEquals("FB2 поддерживается и только он", format == DocumentFormat.FB2, engine.supports(format))
        }
    }

    @Test
    fun `open returns ready FlowSession with flow capabilities and working navigation`() = runBlocking {
        val source = Fb2TestSupport.source(sampleBook())
        val result = engine.open(source)
        assertTrue("Ожидался OpenResult.Opened, получено $result", result is OpenResult.Opened)
        val session = (result as OpenResult.Opened).session
        try {
            assertTrue("Движок должен вернуть FlowSession", session is FlowSession)
            assertEquals(engine.id, session.engineId)
            assertEquals(RenderState.Phase.READY, session.state.value.phase)
            assertEquals(null, session.state.value.failure)

            val document = session.document
            assertEquals("Книга для движка", document.title)
            assertEquals(listOf("Иван Петров"), document.authors)
            assertEquals(source.descriptor, document.descriptor)
            assertEquals(listOf("Глава первая", "Глава вторая"), document.toc.map { it.title })

            val capabilities = document.capabilities
            assertEquals(LayoutKind.FLOW, capabilities.layout)
            assertTrue(capabilities.toc)
            assertEquals(setOf(NavigationMode.SCROLL, NavigationMode.INTERNAL_LINKS), capabilities.navigation)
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

            val state = session.state.value
            assertTrue("Прогресс потока — Fraction", state.progress is ReadingProgress.Fraction)
            assertNotNull(state.locator)
            val locator = state.locator!!
            assertEquals(source.descriptor.id, locator.documentId)
            val flowAnchor = locator.anchor as? PositionAnchor.Flow
            assertNotNull("Якорь потока должен быть PositionAnchor.Flow", flowAnchor)
            val anchor = flowAnchor!!
            assertEquals("fb2-flow-1", anchor.scheme)
            assertNotNull("value якоря должен декодироваться общей схемой потока", FlowAnchorCodec.decode(anchor.value))
            assertFalse("Старт не должен позволять шаг назад", state.canGoBackward)
            assertTrue(state.canGoForward)

            val startAnchor = anchor
            assertTrue("goForward на старте обязан сдвинуть позицию", session.goForward())
            assertNotEquals(startAnchor, session.state.value.locator!!.anchor)
            assertTrue(session.state.value.canGoBackward)
            assertEquals(RenderState.Phase.READY, session.state.value.phase)

            assertTrue("goBackward обязан вернуть к началу", session.goBackward())
            assertEquals(startAnchor, session.state.value.locator!!.anchor)

            var moves = 0
            while (session.state.value.canGoForward) {
                assertTrue(session.goForward())
                moves += 1
                assertTrue("Слишком много шагов — нарушен инвариант границы", moves < 100)
            }
            assertTrue("Ожидался хотя бы один шаг до конца", moves > 0)
            assertFalse("В конце документа goForward должен вернуть false", session.goForward())
            assertTrue(session.state.value.canGoBackward)

            session.close()
            assertEquals(RenderState.Phase.CLOSED, session.state.value.phase)
            session.close()
            assertEquals("Повторное закрытие безопасно", RenderState.Phase.CLOSED, session.state.value.phase)
            expectIllegalState("goForward после close") { session.goForward() }
            expectIllegalState("goBackward после close") { session.goBackward() }
            expectIllegalState("goTo после close") { session.goTo(locator) }
        } finally {
            session.close()
        }
    }

    @Test
    fun `foreign format returns UnsupportedFormat before reading the file`() = runBlocking {
        val source = Fb2TestSupport.source(sampleBook(), format = DocumentFormat.EPUB)
        assertEquals(OpenResult.Failed(RenderFailure.UnsupportedFormat), engine.open(source))

        val garbage = Fb2TestSupport.source("это не книга", format = DocumentFormat.TXT)
        assertEquals(OpenResult.Failed(RenderFailure.UnsupportedFormat), engine.open(garbage))
    }

    @Test
    fun `garbage and broken or non fb2 xml return CorruptedOrUnreadable`() = runBlocking {
        val badContents = listOf(
            "",
            "это не XML",
            "<html><body><p>Не FB2.</p></body></html>",
            "<FictionBook><body><section><p>Не закрыт</section></body></FictionBook>",
            "<FictionBook><body><p>a</p></body></FictionBook><FictionBook/>",
            "<FictionBook><body><p a=\"x>t</p></body></FictionBook>",
        )
        for (content in badContents) {
            val result = engine.open(Fb2TestSupport.source(content))
            assertEquals(
                "Ожидалась ошибка CorruptedOrUnreadable для ${content.take(40)}",
                OpenResult.Failed(RenderFailure.CorruptedOrUnreadable),
                result,
            )
        }
    }

    @Test
    fun `missing file returns CorruptedOrUnreadable`() = runBlocking {
        val source = Fb2TestSupport.source(sampleBook())
        assertTrue(source.file.delete())
        assertEquals(OpenResult.Failed(RenderFailure.CorruptedOrUnreadable), engine.open(source))
    }

    @Test
    fun `declared windows1251 and utf16 bom encodings are decoded`() = runBlocking {
        val cp1251Text = """
            <?xml version="1.0" encoding="windows-1251"?>
            <FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0">
              <description><title-info><book-title>Книга в кодировке</book-title></title-info></description>
              <body><section><p>Привет из windows-1251.</p></section></body>
            </FictionBook>
        """.trimIndent()
        val cp1251Bytes = cp1251Text.toByteArray(Charset.forName("windows-1251"))
        val cp1251Model = Fb2DocumentParser.parse(Fb2TestSupport.source(cp1251Bytes))
        assertEquals("Книга в кодировке", cp1251Model.title)
        assertEquals(listOf("Привет из windows-1251."), cp1251Model.blocks.map { it.text })
        assertOpened(engine.open(Fb2TestSupport.source(cp1251Bytes)))

        val utf16Text = """
            <?xml version="1.0" encoding="utf-16"?>
            <FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0">
              <description><title-info><book-title>Книга UTF-16</book-title></title-info></description>
              <body><section><p>Текст в UTF-16.</p></section></body>
            </FictionBook>
        """.trimIndent()
        val utf16Le = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + utf16Text.toByteArray(Charsets.UTF_16LE)
        val utf16Model = Fb2DocumentParser.parse(Fb2TestSupport.source(utf16Le))
        assertEquals("Книга UTF-16", utf16Model.title)
        assertEquals(listOf("Текст в UTF-16."), utf16Model.blocks.map { it.text })
        assertOpened(engine.open(Fb2TestSupport.source(utf16Le)))

        val utf16Be = utf16Text.toByteArray(Charsets.UTF_16BE)
        val beModel = Fb2DocumentParser.parse(Fb2TestSupport.source(utf16Be))
        assertEquals("Книга UTF-16", beModel.title)
        assertEquals(listOf("Текст в UTF-16."), beModel.blocks.map { it.text })

        val utf8Bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) +
            sampleBook().toByteArray(Charsets.UTF_8)
        assertEquals("Книга для движка", Fb2DocumentParser.parse(Fb2TestSupport.source(utf8Bom)).title)
    }

    @Test
    fun `undeclared windows1251 is used as fallback when strict utf8 fails`() = runBlocking {
        val text = """
            <FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0">
              <description><title-info><book-title>Без декларации</book-title></title-info></description>
              <body><section><p>Привет без декларации.</p></section></body>
            </FictionBook>
        """.trimIndent()
        val bytes = text.toByteArray(Charset.forName("windows-1251"))
        val model = Fb2DocumentParser.parse(Fb2TestSupport.source(bytes))
        assertEquals("Без декларации", model.title)
        assertEquals(listOf("Привет без декларации."), model.blocks.map { it.text })
        assertOpened(engine.open(Fb2TestSupport.source(bytes)))
    }

    @Test
    fun `unknown declared encoding returns CorruptedOrUnreadable`() = runBlocking {
        val xml = """<?xml version="1.0" encoding="x-no-such-charset-42"?><FictionBook/>"""
        assertEquals(
            OpenResult.Failed(RenderFailure.CorruptedOrUnreadable),
            engine.open(Fb2TestSupport.source(xml)),
        )
    }

    @Test
    fun `initial locator restores position and invalid initial falls back to start`() = runBlocking {
        val source = Fb2TestSupport.source(sampleBook())
        val first = engine.open(source) as OpenResult.Opened
        val documentId = first.session.document.descriptor.id
        val moved = try {
            assertTrue(first.session.goForward())
            first.session.state.value.locator!!
        } finally {
            first.session.close()
        }

        val restored = engine.open(source, moved) as OpenResult.Opened
        try {
            assertEquals(moved.anchor, restored.session.state.value.locator!!.anchor)
        } finally {
            restored.session.close()
        }

        // progression — только подсказка: восстановление идёт по anchor.
        val hintIgnored = engine.open(source, moved.copy(progression = 0.01)) as OpenResult.Opened
        try {
            assertEquals(moved.anchor, hintIgnored.session.state.value.locator!!.anchor)
        } finally {
            hintIgnored.session.close()
        }

        val invalidAnchors = listOf(
            Locator(documentId, PositionAnchor.Flow(Fb2RenderingEngine.ANCHOR_SCHEME, null, "9999:0")),
            Locator(documentId, PositionAnchor.Flow(Fb2RenderingEngine.ANCHOR_SCHEME, null, "мусор")),
            Locator(documentId, PositionAnchor.Flow("foreign-scheme", null, "0:0")),
            Locator(DocumentId("foreign-document"), moved.anchor),
            Locator(documentId, PositionAnchor.Page(0)),
        )
        for (invalid in invalidAnchors) {
            val fallback = engine.open(source, invalid) as OpenResult.Opened
            try {
                val anchor = fallback.session.state.value.locator!!.anchor as PositionAnchor.Flow
                assertEquals("Неверный initial должен начинать с первого блока", FlowPosition(0, 0), FlowAnchorCodec.decode(anchor.value))
                assertEquals(RenderState.Phase.READY, fallback.session.state.value.phase)
            } finally {
                fallback.session.close()
            }
        }
        assertTrue(File(source.file.path).exists())
    }

    @Test
    fun `toc capability is false when there are no headings`() = runBlocking {
        val xml = sampleBook(body = """<body><section><p>Текст без заголовка.</p></section></body>""")
        val opened = engine.open(Fb2TestSupport.source(xml))
        assertTrue(opened is OpenResult.Opened)
        val session = (opened as OpenResult.Opened).session
        try {
            assertFalse(session.document.capabilities.toc)
            assertTrue(session.document.toc.isEmpty())
            assertEquals(RenderState.Phase.READY, session.state.value.phase)
            assertNotNull(session.state.value.locator)
        } finally {
            session.close()
        }
    }

    private suspend fun expectIllegalState(message: String, block: suspend () -> Unit) {
        val thrown = try {
            block()
            null
        } catch (error: Throwable) {
            error
        }
        if (thrown !is IllegalStateException) {
            fail("$message: ожидалось IllegalStateException, получено $thrown")
        }
    }

    private fun assertOpened(result: OpenResult) {
        assertTrue("Ожидался OpenResult.Opened, получено $result", result is OpenResult.Opened)
        val session = (result as OpenResult.Opened).session
        try {
            assertEquals(RenderState.Phase.READY, session.state.value.phase)
            assertEquals(Fb2RenderingEngine.ENGINE_ID, session.engineId)
        } finally {
            session.close()
        }
    }

    private fun sampleBook(body: String? = null): String {
        val defaultBody = """
            <body>
              <section>
                <title><p>Глава первая</p></title>
                <p>${"Длинный текст для проверки навигации. ".repeat(16)}</p>
                <p>Второй абзац.</p>
              </section>
              <section>
                <title><p>Глава вторая</p></title>
                <p>Финал.</p>
              </section>
            </body>
        """.trimIndent()
        return buildString {
            append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
            append("<FictionBook xmlns=\"http://www.gribuser.ru/xml/fictionbook/2.0\" xmlns:l=\"http://www.w3.org/1999/xlink\">\n")
            append("  <description>\n")
            append("    <title-info>\n")
            append("      <author><first-name>Иван</first-name><last-name>Петров</last-name></author>\n")
            append("      <book-title>Книга для движка</book-title>\n")
            append("    </title-info>\n")
            append("  </description>\n")
            append((body ?: defaultBody).trim()).append('\n')
            append("</FictionBook>")
        }
    }
}
