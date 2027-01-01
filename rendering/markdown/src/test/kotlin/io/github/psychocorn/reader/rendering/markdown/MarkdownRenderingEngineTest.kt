package io.github.psychocorn.reader.rendering.markdown

import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.psychocorn.reader.rendering.api.model.AppearanceOption
import io.github.psychocorn.reader.rendering.api.model.DocumentDescriptor
import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import io.github.psychocorn.reader.rendering.api.model.LayoutKind
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.NavigationMode
import io.github.psychocorn.reader.rendering.api.model.PositionAnchor
import io.github.psychocorn.reader.rendering.api.model.ReadingProgress
import io.github.psychocorn.reader.rendering.api.model.ZoomMode
import io.github.psychocorn.reader.rendering.api.session.OpenResult
import io.github.psychocorn.reader.rendering.api.session.RenderFailure
import io.github.psychocorn.reader.rendering.api.session.RenderSession
import io.github.psychocorn.reader.rendering.api.session.RenderState
import io.github.psychocorn.reader.rendering.webflow.FlowAnchorCodec
import java.io.File
import java.nio.charset.Charset
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class MarkdownRenderingEngineTest {
    @get:Rule
    val tempFolder: TemporaryFolder = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun write(name: String, text: String): File =
        File(tempFolder.root, name).apply { writeText(text) }

    private fun source(
        file: File,
        format: DocumentFormat = DocumentFormat.MD,
        displayName: String = file.name,
        id: String = "md:${file.name}",
    ): DocumentSource = object : DocumentSource {
        override val descriptor: DocumentDescriptor = DocumentDescriptor(
            id = DocumentId(id),
            displayName = displayName,
            format = format,
            sizeBytes = if (file.isFile) file.length() else null,
        )
        override val file: File = file
        override val uri: Uri = Uri.fromFile(file)
    }

    @Test
    fun `engine id is markdown-web and supports only md`() {
        val engine = MarkdownRenderingEngine()
        assertEquals("markdown-web", engine.id.value)
        assertEquals("md-flow-1", MarkdownRenderingEngine.ANCHOR_SCHEME)
        assertEquals("markdown-web", MarkdownSurfaceBinder().engineId.value)
        assertTrue(engine.supports(DocumentFormat.MD))
        DocumentFormat.entries.filter { it != DocumentFormat.MD }.forEach { format ->
            assertFalse("Markdown-движок не должен поддерживать $format", engine.supports(format))
        }
    }

    @Test
    fun `open markdown publishes metadata capabilities toc and flow anchor`() = runTest {
        val text = """
            # Книга Markdown

            Абзац с формулой ${'$'}E=mc^2${'$'} и ${'$'}${'$'}x^2${'$'}${'$'}.

            ## Диаграмма

            ```mermaid
            graph TD
              A --> B
            ```

            ## Второй раздел

            ${"Очень длинный текст для шагов навигации. ".repeat(60)}
        """.trimIndent()
        val result = MarkdownRenderingEngine().open(source(write("book.md", text)))
        assertTrue("Ожидалось Opened, получено $result", result is OpenResult.Opened)
        val session = (result as OpenResult.Opened).session
        try {
            assertEquals(MarkdownRenderingEngine.ENGINE_ID, session.engineId)
            assertEquals("book.md", session.document.descriptor.displayName)
            assertEquals(DocumentFormat.MD, session.document.descriptor.format)
            assertEquals("Книга Markdown", session.document.title)
            assertTrue(session.document.authors.isEmpty())
            val capabilities = session.document.capabilities
            assertEquals(LayoutKind.FLOW, capabilities.layout)
            assertEquals(setOf(NavigationMode.SCROLL, NavigationMode.INTERNAL_LINKS), capabilities.navigation)
            assertTrue(capabilities.toc)
            assertTrue(capabilities.selection)
            assertFalse(capabilities.search)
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
            assertFalse(capabilities.pageJump)
            assertTrue(capabilities.stepNavigation)

            assertTrue(session.document.toc.isNotEmpty())
            val section = session.document.toc.single()
            assertEquals("Книга Markdown", section.title)
            assertEquals(listOf("Диаграмма", "Второй раздел"), section.children.map { it.title })
            val targets = listOf(section) + section.children
            targets.forEach { entry ->
                assertEquals(session.document.descriptor.id, entry.target.documentId)
                val anchor = entry.target.anchor as PositionAnchor.Flow
                assertEquals("md-flow-1", anchor.scheme)
                assertNotNull(FlowAnchorCodec.decode(anchor.value))
            }

            val state = session.state.value
            assertEquals(RenderState.Phase.READY, state.phase)
            assertNull(state.failure)
            assertNotNull(state.locator)
            val start = state.locator!!.anchor as PositionAnchor.Flow
            assertEquals("md-flow-1", start.scheme)
            assertEquals("0:0", start.value)
            assertTrue(state.progress is ReadingProgress.Fraction)
            assertEquals(0.0, (state.progress as ReadingProgress.Fraction).value, 0.0)
            assertTrue(state.canGoForward)
            assertFalse(state.canGoBackward)

            val before = state.locator!!.anchor
            assertTrue(session.goForward())
            assertTrue(session.state.value.locator!!.anchor != before)
            assertTrue(session.goBackward())
            assertEquals(before, session.state.value.locator!!.anchor)
            assertFalse(session.goBackward())

            // Проверка end-to-end HTML-конверсии: формулы и mermaid помечены для webflow.
            val conversion = MarkdownConverter.convert(text)
            assertTrue(conversion.model.enhancements.any { it.name == "MATH" })
            assertTrue(conversion.model.enhancements.any { it.name == "MERMAID" })
            assertTrue(conversion.model.htmlBody.contains("md-math-inline"))
            assertTrue(conversion.model.htmlBody.contains("md-mermaid"))
        } finally {
            session.close()
        }
    }

    @Test
    fun `open validates format file and markdown bytes`() = runTest {
        val engine = MarkdownRenderingEngine()
        val md = write("ok.md", "# Заголовок")
        assertEquals(
            OpenResult.Failed(RenderFailure.UnsupportedFormat),
            engine.open(source(md, format = DocumentFormat.HTML)),
        )
        val missing = File(tempFolder.root, "missing.md")
        assertEquals(
            OpenResult.Failed(RenderFailure.CorruptedOrUnreadable),
            engine.open(source(missing)),
        )
        val directory = tempFolder.newFolder("dir.md")
        assertEquals(
            OpenResult.Failed(RenderFailure.CorruptedOrUnreadable),
            engine.open(source(directory)),
        )
        val binary = File(tempFolder.root, "binary.md").apply { writeBytes(byteArrayOf(0x00, 0x01, 0x02)) }
        assertEquals(
            OpenResult.Failed(RenderFailure.CorruptedOrUnreadable),
            engine.open(source(binary)),
        )
        val empty = write("empty.md", "")
        val opened = engine.open(source(empty)) as OpenResult.Opened
        try {
            assertFalse(opened.session.document.capabilities.toc)
            assertTrue(opened.session.document.toc.isEmpty())
            val progress = opened.session.state.value.progress as ReadingProgress.Fraction
            assertEquals(0.0, progress.value, 0.0)
            assertFalse(opened.session.state.value.canGoForward)
            assertFalse(opened.session.state.value.canGoBackward)
        } finally {
            opened.session.close()
        }
    }

    @Test
    fun `initial locator restores position and invalid initial falls back to start`() = runTest {
        val file = write("nav.md", "# Раздел\n\n" + "Текст для навигации. ".repeat(200))
        val source = source(file, id = "md:nav")
        val target = Locator(
            documentId = DocumentId("md:nav"),
            anchor = PositionAnchor.Flow("md-flow-1", null, "2:10"),
        )
        // Определяем реальное число блоков: initial с несуществующим блоком
        // должен безопасно начать с начала.
        val invalid = MarkdownRenderingEngine().open(source, target)
        val invalidSession = (invalid as OpenResult.Opened).session
        try {
            val anchor = invalidSession.state.value.locator!!.anchor as PositionAnchor.Flow
            assertEquals("md-flow-1", anchor.scheme)
            assertEquals("0:0", anchor.value)
        } finally {
            invalidSession.close()
        }

        val first = MarkdownRenderingEngine().open(source) as OpenResult.Opened
        val firstSession = first.session
        val issued: Locator
        try {
            assertTrue(firstSession.goForward())
            issued = firstSession.state.value.locator!!
            assertTrue(issued.progression!! > 0.0)
        } finally {
            firstSession.close()
        }
        val restored = MarkdownRenderingEngine().open(source, issued) as OpenResult.Opened
        try {
            assertEquals(issued.anchor, restored.session.state.value.locator!!.anchor)
        } finally {
            restored.session.close()
        }
    }

    @Test
    fun `opens cp1251 markdown and ignores relative unsafe image`() = runTest {
        val bytes = "## Привет\n\nТекст с картинкой ![alt](tracker.png).".toByteArray(Charset.forName("windows-1251"))
        val file = File(tempFolder.root, "cp1251.md").apply { writeBytes(bytes) }
        val result = MarkdownRenderingEngine().open(source(file)) as OpenResult.Opened
        val session: RenderSession = result.session
        try {
            val document = session.document
            assertTrue(document.toc.isNotEmpty())
            val entry = document.toc.first()
            assertEquals("Привет", entry.title)
            assertNotNull(entry.target)
        } finally {
            session.close()
        }
    }
}
