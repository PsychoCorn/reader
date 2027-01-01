package io.github.psychocorn.reader.rendering.docx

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
import io.github.psychocorn.reader.rendering.api.session.OpenResult
import io.github.psychocorn.reader.rendering.api.session.RenderSession
import io.github.psychocorn.reader.rendering.api.session.RenderState
import io.github.psychocorn.reader.rendering.api.session.RenderingEngine
import io.github.psychocorn.reader.rendering.api.surface.BoundSurface
import io.github.psychocorn.reader.rendering.api.surface.ReaderSurfaceHost
import io.github.psychocorn.reader.rendering.api.surface.RenderSurfaceBinder
import io.github.psychocorn.reader.rendering.webflow.FlowAnchorCodec
import io.github.psychocorn.reader.rendering.webflow.FlowBlock
import io.github.psychocorn.reader.rendering.webflow.FlowContentKind
import io.github.psychocorn.reader.rendering.webflow.FlowDocumentModel
import io.github.psychocorn.reader.rendering.webflow.FlowPosition
import io.github.psychocorn.reader.rendering.webflow.FlowSession
import io.github.psychocorn.reader.testing.rendering.RenderingContractChecks
import io.github.psychocorn.reader.testing.rendering.RenderingContractFixture
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config

/**
 * Общий контракт рендеринга на DOCX-движке и его настоящей [FlowSession].
 *
 * WebView под Robolectric JavaScript не исполняет, поэтому для контрактных
 * проверок binder — тестовая обёртка, которая ведёт себя как контрактный
 * binder (один активный экран на сеанс, отказ для закрытого/чужого сеанса), а
 * не подменяет логику сеанса. Настоящий [DocxSurfaceBinder] проверяется на
 * engineId и на отказах до создания WebView; живой рендер — на устройстве.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class DocxSessionContractTest {
    @Test
    fun `docx session passes shared rendering contract checks`() = runBlocking {
        RenderingContractChecks(DocxContractFixture()).runAll()
    }

    @Test
    fun `docx surface binder advertises docx engine id`() {
        val binder = DocxSurfaceBinder()
        assertEquals(DocxRenderingEngine.ENGINE_ID, binder.engineId)
        assertEquals(EngineId("docx-web"), binder.engineId)
    }

    @Test
    fun `docx surface binder rejects session of another engine`() {
        runBlocking {
            val foreign = FlowSession(
                engineId = EngineId("other-engine"),
                source = DocxContractFixture.createContractSource(),
                model = FlowDocumentModel(
                    kind = FlowContentKind.DOCX,
                    blocks = listOf(FlowBlock("block-0", "Текст")),
                ),
                scheme = DocxRenderingEngine.ANCHOR_SCHEME,
            )
            try {
                assertThrows(IllegalArgumentException::class.java) {
                    DocxSurfaceBinder().bind(testHost(), foreign)
                }
            } finally {
                foreign.close()
            }
        }
    }

    @Test
    fun `docx surface binder rejects closed session before creating webview`() {
        runBlocking {
            val engine = DocxRenderingEngine()
            val result = engine.open(DocxContractFixture.createContractSource())
            val session = (result as OpenResult.Opened).session
            session.close()
            assertEquals(RenderState.Phase.CLOSED, session.state.value.phase)
            assertThrows(IllegalStateException::class.java) {
                DocxSurfaceBinder().bind(testHost(), session)
            }
        }
    }
}

private class DocxContractFixture : RenderingContractFixture {
    override val engine: RenderingEngine = DocxRenderingEngine()
    override val binder: RenderSurfaceBinder = DocxContractRecordingBinder()

    override fun createSource(): DocumentSource = createContractSource()

    override fun createHost(): ReaderSurfaceHost = testHost()

    override fun outOfRangeLocator(issued: Locator): Locator = Locator(
        documentId = issued.documentId,
        anchor = PositionAnchor.Flow(
            scheme = DocxRenderingEngine.ANCHOR_SCHEME,
            sectionId = null,
            value = FlowAnchorCodec.encode(FlowPosition(9999, 0)),
        ),
    )

    companion object {
        private val contractFile: File by lazy {
            val file = File.createTempFile("docx-contract", ".docx")
            DocxTestDocuments.writeDocx(file, DocxTestDocuments.document(DocxTestDocuments.longBody()))
            file.deleteOnExit()
            file
        }

        fun createContractSource(): DocumentSource {
            val id = DocumentId("docx-contract")
            val descriptor = DocumentDescriptor(
                id = id,
                displayName = "contract.docx",
                format = DocumentFormat.DOCX,
                sizeBytes = contractFile.length(),
            )
            return object : DocumentSource {
                override val descriptor: DocumentDescriptor = descriptor
                override val file: File = contractFile
                override val uri: Uri = Uri.parse("content://test/docx-contract")
            }
        }
    }
}

/** Тестовая обёртка binder-а: ведёт учёт активной поверхности, но не трогает WebView. */
private class DocxContractRecordingBinder : RenderSurfaceBinder {
    override val engineId: EngineId = DocxRenderingEngine.ENGINE_ID
    private val active = HashSet<RenderSession>()

    override fun bind(host: ReaderSurfaceHost, session: RenderSession): BoundSurface {
        if (session.engineId != engineId) {
            throw IllegalArgumentException("Binder ${engineId.value} не обслуживает ${session.engineId.value}")
        }
        if (session !is FlowSession) {
            throw IllegalArgumentException("Ожидался FlowSession")
        }
        if (session.state.value.phase != RenderState.Phase.READY) {
            throw IllegalStateException("Сеанс закрыт или не готов")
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

private fun testHost(): ReaderSurfaceHost {
    val activity: FragmentActivity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
    val container = FrameLayout(activity)
    return object : ReaderSurfaceHost {
        override val activity: FragmentActivity = activity
        override val fragmentManager get() = activity.supportFragmentManager
        override val container: FrameLayout = container
        override val viewLifecycleOwner get() = activity
    }
}
