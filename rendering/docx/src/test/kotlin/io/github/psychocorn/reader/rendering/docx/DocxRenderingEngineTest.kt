package io.github.psychocorn.reader.rendering.docx

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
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
import io.github.psychocorn.reader.rendering.api.session.RenderState
import io.github.psychocorn.reader.rendering.webflow.FlowSession
import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import kotlin.coroutines.CoroutineContext

/**
 * Открытие DOCX через движок. Robolectric нужен только из-за `android.net.Uri`
 * в `DocumentSource`; WebView и JavaScript здесь не участвуют.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class DocxRenderingEngineTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val engine = DocxRenderingEngine()

    @Test
    fun `engine id and supported formats are fixed`() {
        assertEquals("docx-web", DocxRenderingEngine.ENGINE_ID_VALUE)
        assertEquals("docx-web", engine.id.value)
        assertEquals(DocxRenderingEngine.ENGINE_ID, engine.id)
        assertEquals("docx-dom-1", DocxRenderingEngine.ANCHOR_SCHEME)
        assertTrue(engine.supports(DocumentFormat.DOCX))
        for (format in DocumentFormat.values()) {
            if (format != DocumentFormat.DOCX) {
                assertFalse("Не должен поддерживать $format", engine.supports(format))
            }
        }
    }

    @Test
    fun `non docx descriptor fails with UnsupportedFormat before touching the file`() = runBlocking {
        val missing = File(temporaryFolder.root, "нет-файла.txt")
        val result = engine.open(source(missing, format = DocumentFormat.TXT))
        assertEquals(OpenResult.Failed(RenderFailure.UnsupportedFormat), result)
    }

    @Test
    fun `garbage broken and missing files fail with CorruptedOrUnreadable`() = runBlocking {
        val garbage = temporaryFolder.newFile("garbage.docx").apply { writeText("не zip") }
        assertEquals(OpenResult.Failed(RenderFailure.CorruptedOrUnreadable), engine.open(source(garbage)))

        val withoutDocument = temporaryFolder.newFile("without-document.docx")
        DocxTestDocuments.writeDocx(withoutDocument, documentPart = false)
        assertEquals(
            OpenResult.Failed(RenderFailure.CorruptedOrUnreadable),
            engine.open(source(withoutDocument)),
        )

        val malformed = temporaryFolder.newFile("malformed.docx")
        DocxTestDocuments.writeDocx(malformed, documentXml = "<w:document xmlns:w=\"${DocxTestDocuments.WORD_NAMESPACE}\"><w:body><w:p>")
        assertEquals(OpenResult.Failed(RenderFailure.CorruptedOrUnreadable), engine.open(source(malformed)))

        val missing = File(temporaryFolder.root, "missing.docx")
        assertEquals(OpenResult.Failed(RenderFailure.CorruptedOrUnreadable), engine.open(source(missing)))
    }

    @Test
    fun `encrypted cfb container fails with PasswordRequired`() = runBlocking {
        val encrypted = temporaryFolder.newFile("encrypted.docx")
        DocxTestDocuments.writeCfb(encrypted, listOf("EncryptionInfo", "EncryptedPackage"))
        assertEquals(
            OpenResult.Failed(RenderFailure.PasswordRequired),
            engine.open(source(encrypted)),
        )
    }

    @Test
    fun `valid docx opens as ready FlowSession with honest capabilities`() = runBlocking {
        val file = validFile()
        val documentSource = source(file)
        val result = engine.open(documentSource)
        assertTrue("Ожидался Opened, получено $result", result is OpenResult.Opened)
        val session = (result as OpenResult.Opened).session
        try {
            assertTrue(session is FlowSession)
            assertEquals(DocxRenderingEngine.ENGINE_ID, session.engineId)
            assertEquals(documentSource.descriptor, session.document.descriptor)

            val document = session.document
            assertNull(document.title)
            assertTrue(document.authors.isEmpty())
            assertTrue("Оглавление DOCX не строится", document.toc.isEmpty())

            val capabilities = document.capabilities
            assertEquals(LayoutKind.FLOW, capabilities.layout)
            assertEquals(
                setOf(NavigationMode.SCROLL, NavigationMode.INTERNAL_LINKS),
                capabilities.navigation,
            )
            assertFalse(capabilities.toc)
            assertTrue(capabilities.selection)
            assertFalse(capabilities.search)
            assertEquals(emptySet<ZoomMode>(), capabilities.zoom)
            assertEquals(emptySet<io.github.psychocorn.reader.rendering.api.model.AppearanceOption>(), capabilities.appearance)
            assertFalse(capabilities.pageJump)
            assertTrue(capabilities.stepNavigation)

            val state = session.state.value
            assertEquals(RenderState.Phase.READY, state.phase)
            assertNull(state.failure)
            assertTrue("Прогресс DOCX — доля, а не страницы", state.progress is ReadingProgress.Fraction)
            assertEquals(0.0, (state.progress as ReadingProgress.Fraction).value, 0.0)
            assertTrue(state.canGoForward)
            assertFalse(state.canGoBackward)
            assertEquals(io.github.psychocorn.reader.rendering.api.model.RenderPreferences(), state.preferences)

            val locator = state.locator
            assertTrue(locator != null)
            assertEquals(documentSource.descriptor.id, locator!!.documentId)
            val anchor = locator.anchor as PositionAnchor.Flow
            assertEquals("docx-dom-1", anchor.scheme)
            assertEquals("block-0", anchor.sectionId)
            assertEquals("0:0", anchor.value)
        } finally {
            session.close()
        }
    }

    @Test
    fun `initial flow locator restores position and invalid initial falls back to start`() = runBlocking {
        val file = validFile()
        val id = DocumentId("docx-engine-test")

        val restored = openSession(
            source(file),
            Locator(
                documentId = id,
                anchor = PositionAnchor.Flow("docx-dom-1", "block-1", "1:5"),
                progression = 0.1,
            ),
        )
        try {
            val anchor = restored.state.value.locator!!.anchor as PositionAnchor.Flow
            assertEquals("docx-dom-1", anchor.scheme)
            assertEquals("block-1", anchor.sectionId)
            assertEquals("1:5", anchor.value)
        } finally {
            restored.close()
        }

        val outOfRange = openSession(
            source(file),
            Locator(id, PositionAnchor.Flow("docx-dom-1", null, "9999:0")),
        )
        try {
            val anchor = outOfRange.state.value.locator!!.anchor as PositionAnchor.Flow
            assertEquals("0:0", anchor.value)
        } finally {
            outOfRange.close()
        }

        val foreignScheme = openSession(
            source(file),
            Locator(id, PositionAnchor.Flow("other-scheme", null, "1:5")),
        )
        try {
            val anchor = foreignScheme.state.value.locator!!.anchor as PositionAnchor.Flow
            assertEquals("docx-dom-1", anchor.scheme)
            assertEquals("0:0", anchor.value)
        } finally {
            foreignScheme.close()
        }
    }

    @Test
    fun `open performs package reading on the injected io dispatcher`() = runBlocking {
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "docx-test-io").apply { isDaemon = true }
        }
        val delegate = executor.asCoroutineDispatcher()
        try {
            var workerThread: String? = null
            val recording = object : CoroutineDispatcher() {
                override fun dispatch(context: CoroutineContext, block: Runnable) {
                    delegate.dispatch(context) {
                        workerThread = Thread.currentThread().name
                        block.run()
                    }
                }
            }
            val result = DocxRenderingEngine(recording).open(source(validFile()))
            assertTrue(result is OpenResult.Opened)
            (result as OpenResult.Opened).session.close()
            assertEquals("docx-test-io", workerThread)
            assertNotEquals(Thread.currentThread().name, workerThread)
        } finally {
            delegate.close()
            executor.shutdownNow()
        }
    }

    private suspend fun openSession(
        source: DocumentSource,
        initial: Locator?,
    ): FlowSession {
        val result = engine.open(source, initial)
        assertTrue("Ожидался Opened, получено $result", result is OpenResult.Opened)
        return (result as OpenResult.Opened).session as FlowSession
    }

    private fun validFile(): File = DocxTestDocuments.longDocumentFile(temporaryFolder.root, "valid.docx")

    private fun source(
        file: File,
        format: DocumentFormat = DocumentFormat.DOCX,
        id: DocumentId = DocumentId("docx-engine-test"),
    ): DocumentSource {
        val descriptor = DocumentDescriptor(
            id = id,
            displayName = file.name,
            format = format,
            sizeBytes = file.length(),
        )
        return object : DocumentSource {
            override val descriptor: DocumentDescriptor = descriptor
            override val file: File = file
            override val uri: Uri = Uri.parse("content://test/${id.value}")
        }
    }
}
