package io.github.psychocorn.reader.rendering.pdf

import android.net.Uri
import androidx.pdf.PdfPasswordException
import io.github.psychocorn.reader.rendering.api.model.DocumentDescriptor
import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import io.github.psychocorn.reader.rendering.api.model.EngineId
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.PositionAnchor
import io.github.psychocorn.reader.rendering.api.session.OpenResult
import io.github.psychocorn.reader.rendering.api.session.RenderFailure
import io.github.psychocorn.reader.rendering.api.session.RenderState
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PdfRenderingEngineTest {
    @get:Rule
    val tempFolder = TemporaryFolder()
    private val pdfCounter = AtomicInteger(0)

    @Test
    fun engineIdIsFixedAndOnlyPdfIsSupported() {
        val engine = PdfRenderingEngine(PdfDocumentOpener { error("open не должен вызываться") })
        assertEquals(EngineId("androidx-pdf"), engine.id)
        assertEquals(PdfRenderingEngine.ENGINE_ID, engine.id)
        assertEquals("androidx-pdf", PdfRenderingEngine.ENGINE_ID_VALUE)
        assertTrue(engine.supports(DocumentFormat.PDF))
        DocumentFormat.entries.filter { it != DocumentFormat.PDF }.forEach { format ->
            assertFalse("Формат $format не должен поддерживаться PDF-движком", engine.supports(format))
        }
    }

    @Test
    fun openRunsOffMainThreadAndReturnsReadySessionWithLibraryDocument() = runBlocking {
        val mainThread = Thread.currentThread()
        var openerThread: Thread? = null
        val seenUris = mutableListOf<Uri>()
        val document = FakePdfDocument(pageCount = 3, selectionSupported = true, searchSupported = false)
        val opener = PdfDocumentOpener { uri ->
            seenUris += uri
            openerThread = Thread.currentThread()
            PdfDocumentHandle(document)
        }
        val engine = PdfRenderingEngine(opener)
        val source = TestSource(
            descriptor = descriptor(),
            file = pdfFile(),
            uri = Uri.parse("content://io.github.psychocorn.reader.fileprovider/pdf/1"),
        )
        val initial = Locator(source.descriptor.id, PositionAnchor.Page(2))

        val result = engine.open(source, initial)

        assertTrue("Ожидался Opened, получено $result", result is OpenResult.Opened)
        val session = (result as OpenResult.Opened).session as PdfSession
        assertEquals(engine.id, session.engineId)
        assertEquals(RenderState.Phase.READY, session.state.value.phase)
        assertNull(session.state.value.failure)
        assertEquals(PositionAnchor.Page(2), session.state.value.locator!!.anchor)
        assertEquals(source.descriptor, session.document.descriptor)
        assertTrue(session.document.capabilities.selection)
        assertFalse(session.document.capabilities.search)
        assertEquals(listOf(source.uri), seenUris)
        assertNotSame("Открытие документа должно идти вне главного потока", mainThread, openerThread)
        assertSame(document, session.pdfDocument)

        session.close()
        assertEquals(1, document.closeCalls)
        session.close()
        assertEquals(1, document.closeCalls)
    }

    @Test
    fun nonPdfFormatIsRejectedBeforeFileOrOpener() = runBlocking {
        val engine = PdfRenderingEngine(PdfDocumentOpener { error("opener не должен вызываться") })
        val source = TestSource(
            descriptor = descriptor(format = DocumentFormat.EPUB),
            file = File(tempFolder.root, "missing.epub"),
            uri = Uri.parse("content://test/missing"),
        )
        assertEquals(OpenResult.Failed(RenderFailure.UnsupportedFormat), engine.open(source))
    }

    @Test
    fun missingFileIsCorruptedOrUnreadableWithoutCallingOpener() = runBlocking {
        val engine = PdfRenderingEngine(PdfDocumentOpener { error("opener не должен вызываться") })
        val source = TestSource(
            descriptor = descriptor(),
            file = File(tempFolder.root, "missing.pdf"),
            uri = Uri.parse("content://test/missing.pdf"),
        )
        assertEquals(OpenResult.Failed(RenderFailure.CorruptedOrUnreadable), engine.open(source))
    }

    @Test
    fun fileWithoutPdfSignatureIsCorruptedOrUnreadableWithoutCallingOpener() = runBlocking {
        val engine = PdfRenderingEngine(PdfDocumentOpener { error("opener не должен вызываться") })
        val file = tempFolder.newFile("not-a.pdf").apply { writeText("это не PDF, а текст") }
        val source = TestSource(descriptor(), file, Uri.parse("content://test/not-a.pdf"))
        assertEquals(OpenResult.Failed(RenderFailure.CorruptedOrUnreadable), engine.open(source))
    }

    @Test
    fun pdfSignatureWithinFirst1024BytesIsAccepted() = runBlocking {
        val file = tempFolder.newFile("leading-junk.pdf").apply {
            writeBytes(ByteArray(600) { 0x20 } + "%PDF-1.7\n% test".toByteArray(Charsets.US_ASCII))
        }
        val document = FakePdfDocument(pageCount = 1)
        val engine = PdfRenderingEngine(PdfDocumentOpener { PdfDocumentHandle(document) })
        val source = TestSource(descriptor(), file, Uri.parse("content://test/leading-junk.pdf"))
        val result = engine.open(source)
        assertTrue(result is OpenResult.Opened)
        (result as OpenResult.Opened).session.close()
        assertEquals(1, document.closeCalls)
    }

    @Test
    fun passwordExceptionMapsToPasswordRequired() = runBlocking {
        assertOpenFailure(
            opener = PdfDocumentOpener { throw PdfPasswordException("Запаролен") },
            expected = RenderFailure.PasswordRequired,
        )
    }

    @Test
    fun ioExceptionMapsToCorruptedOrUnreadable() = runBlocking {
        assertOpenFailure(
            opener = PdfDocumentOpener { throw IOException("Сломанный PDF") },
            expected = RenderFailure.CorruptedOrUnreadable,
        )
    }

    @Test
    fun unexpectedOpenFailuresMapToInternalWithoutEscaping() = runBlocking {
        assertOpenFailure(
            opener = PdfDocumentOpener { throw IllegalStateException("Сбой sandbox-сервиса") },
            expected = RenderFailure.Internal,
        )
        assertOpenFailure(
            opener = PdfDocumentOpener { throw RuntimeException("Неожиданный сбой") },
            expected = RenderFailure.Internal,
        )
        assertOpenFailure(
            opener = PdfDocumentOpener { throw IllegalArgumentException("Некорректный ответ") },
            expected = RenderFailure.Internal,
        )
    }

    @Test
    fun zeroPageDocumentIsCorruptedAndClosedOnce() = runBlocking {
        val document = FakePdfDocument(pageCount = 0)
        val engine = PdfRenderingEngine(PdfDocumentOpener { PdfDocumentHandle(document) })
        val result = engine.open(validSource())
        assertEquals(OpenResult.Failed(RenderFailure.CorruptedOrUnreadable), result)
        assertEquals("Документ без страниц должен быть закрыт", 1, document.closeCalls)
    }

    @Test
    fun cancellationIsPropagatedAndNotTurnedIntoFailure() {
        val engine = PdfRenderingEngine(PdfDocumentOpener { awaitCancellation() })
        val thrown = runCatching {
            runBlocking {
                withTimeout(150) {
                    engine.open(validSource())
                }
            }
        }.exceptionOrNull()
        assertTrue(
            "Отмена должна пробрасываться как CancellationException, получено $thrown",
            thrown is kotlinx.coroutines.TimeoutCancellationException,
        )
    }

    @Test
    fun documentClosingIsIdempotentAndDoesNotThrowFromClose() {
        val failing = FakePdfDocument(pageCount = 1, closeFailure = RuntimeException("boom"))
        val failingHandle = PdfDocumentHandle(failing)
        failingHandle.close()
        failingHandle.close()
        assertEquals(1, failing.closeCalls)
        assertTrue(failingHandle.isClosed)
    }

    private suspend fun assertOpenFailure(opener: PdfDocumentOpener, expected: RenderFailure) {
        val engine = PdfRenderingEngine(opener)
        assertEquals(OpenResult.Failed(expected), engine.open(validSource()))
    }

    private fun validSource(): DocumentSource = TestSource(
        descriptor = descriptor(),
        file = pdfFile(),
        uri = Uri.parse("content://test/valid.pdf"),
    )

    private fun pdfFile(): File =
        tempFolder.newFile("pdf-${pdfCounter.incrementAndGet()}.pdf").apply {
            writeBytes("%PDF-1.7\n% небольшой тестовый заголовок\n".toByteArray(Charsets.US_ASCII))
        }

    private fun descriptor(format: DocumentFormat = DocumentFormat.PDF): DocumentDescriptor =
        DocumentDescriptor(
            id = DocumentId("pdf:engine-test"),
            displayName = "Документ.pdf",
            format = format,
            sizeBytes = 1234L,
        )
}

private class TestSource(
    override val descriptor: DocumentDescriptor,
    override val file: File,
    override val uri: Uri,
) : DocumentSource {
}
