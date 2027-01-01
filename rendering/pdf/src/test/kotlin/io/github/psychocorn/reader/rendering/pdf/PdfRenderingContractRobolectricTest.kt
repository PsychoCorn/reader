package io.github.psychocorn.reader.rendering.pdf

import android.net.Uri
import android.widget.FrameLayout
import androidx.fragment.app.FragmentActivity
import io.github.psychocorn.reader.rendering.api.model.DocumentDescriptor
import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import io.github.psychocorn.reader.rendering.api.session.RenderingEngine
import io.github.psychocorn.reader.rendering.api.surface.ReaderSurfaceHost
import io.github.psychocorn.reader.rendering.api.surface.RenderSurfaceBinder
import io.github.psychocorn.reader.testing.rendering.RenderingContractChecks
import io.github.psychocorn.reader.testing.rendering.RenderingContractFixture
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Общий набор `RenderingContractChecks` на настоящих `PdfRenderingEngine` и
 * `PdfSurfaceBinder` с тестовым швом: документ — `FakePdfDocument`, viewport —
 * `TestPdfViewport`, хост — реальный `FragmentActivity`/`FrameLayout` под
 * Robolectric. Реальные `SandboxedPdfLoader`, sandbox-сервис и `PdfView` здесь
 * не вызываются; они требуют устройства/эмулятора и проверяются отдельно.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PdfRenderingContractRobolectricTest {
    @Test
    fun pdfEngineAndBinderPassCommonContractThroughTestSeamWithoutRealSandbox() = runBlocking {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        val fixture = PdfContractFixture(activity)

        RenderingContractChecks(fixture = fixture).runAll()

        assertTrue("Контракт должен был открыть документы", fixture.openedDocuments.isNotEmpty())
        fixture.openedDocuments.forEachIndexed { index, document ->
            assertEquals("Документ $index должен быть закрыт ровно один раз", 1, document.closeCalls)
        }
        assertTrue("Контракт должен был создать поверхности", fixture.viewportFactory.created.isNotEmpty())
        fixture.viewportFactory.created.forEachIndexed { index, viewport ->
            assertEquals("Поверхность $index должна быть закрыта", 1, viewport.closed)
        }
    }
}

private class PdfContractFixture(
    private val activity: FragmentActivity,
) : RenderingContractFixture {
    private val documentId = DocumentId("pdf:contract")

    private val sourceFile: File by lazy {
        File.createTempFile("reader-pdf-contract-", ".pdf").apply {
            writeBytes("%PDF-1.7\n% контрактный PDF-заголовок\n".toByteArray(Charsets.US_ASCII))
            deleteOnExit()
        }
    }

    val openedDocuments = mutableListOf<FakePdfDocument>()
    val viewportFactory = RecordingViewportFactory()

    override val engine: RenderingEngine = PdfRenderingEngine(
        PdfDocumentOpener {
            val document = FakePdfDocument(
                pageCount = 4,
                selectionSupported = true,
                searchSupported = true,
            )
            openedDocuments += document
            PdfDocumentHandle(document)
        },
    )

    override val binder: RenderSurfaceBinder = binderWithTestViewports(viewportFactory)

    override val expectedForwardSteps: Int get() = 2

    override fun createSource(): DocumentSource = ContractPdfSource(
        descriptor = DocumentDescriptor(
            id = documentId,
            displayName = "Контрактный PDF",
            format = DocumentFormat.PDF,
            sizeBytes = sourceFile.length(),
        ),
        file = sourceFile,
        uri = Uri.parse("content://io.github.psychocorn.reader.test/pdf/contract"),
    )

    override fun createHost(): ReaderSurfaceHost {
        val container = FrameLayout(activity)
        activity.setContentView(container)
        return FrameLayoutHost(activity, container)
    }
}

private class ContractPdfSource(
    override val descriptor: DocumentDescriptor,
    override val file: File,
    override val uri: Uri,
) : DocumentSource
