package io.github.psychocorn.reader.testing.rendering

import android.net.Uri
import android.widget.FrameLayout
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.LifecycleOwner
import io.github.psychocorn.reader.rendering.api.model.DocumentDescriptor
import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import io.github.psychocorn.reader.rendering.api.model.EngineId
import io.github.psychocorn.reader.rendering.api.surface.ReaderSurfaceHost
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.File

/**
 * Фейковый движок проходит тот же набор проверок, который позже должны
 * проходить реальные адаптеры. Набор запускается и для Flow-якорей с дробным
 * прогрессом, и для Page-якорей со страничным прогрессом.
 */
class FakeRenderingContractTest {
    @Test
    fun flowFakePassesCommonContract() = runBlocking {
        RenderingContractChecks(
            fixture = FakeContractFixture(FakeDocumentSpec.flow(steps = 5)),
        ).runAll()
    }

    @Test
    fun pagedFakePassesCommonContract() = runBlocking {
        RenderingContractChecks(
            fixture = FakeContractFixture(FakeDocumentSpec.paged(pages = 4)),
        ).runAll()
    }

    private class FakeContractFixture(
        spec: FakeDocumentSpec,
        private val format: DocumentFormat = DocumentFormat.TXT,
    ) : RenderingContractFixture {
        private val engineId = EngineId("fake-contract-engine")
        private val documentId = DocumentId("fake-contract-document")

        override val engine: FakeRenderingEngine = FakeRenderingEngine(
            id = engineId,
            supportedFormats = setOf(format),
            documents = mapOf(documentId to spec),
        )
        override val binder: FakeSurfaceBinder = FakeSurfaceBinder(engineId)

        override fun createSource(): DocumentSource = FakeSource(
            DocumentDescriptor(
                id = documentId,
                displayName = "Контрактный фейковый документ",
                format = format,
                sizeBytes = 128,
            ),
        )

        override fun createHost(): ReaderSurfaceHost = UnusedSurfaceHost
    }
}

internal class FakeSource(
    override val descriptor: DocumentDescriptor,
) : DocumentSource {
    override val file: File = File("unused-${descriptor.id.value}.fake")
    override val uri: Uri
        get() = error("Фейковый движок не обращается к Uri")
}

/**
 * Хост, части которого не читает FakeSurfaceBinder без attachPlaceholder.
 * Если реализация неожиданно обратится к Android-View, тест сразу сообщит об этом.
 */
internal object UnusedSurfaceHost : ReaderSurfaceHost {
    override val activity: FragmentActivity
        get() = error("activity не должен читаться фейковым binder")
    override val fragmentManager: FragmentManager
        get() = error("fragmentManager не должен читаться фейковым binder")
    override val container: FrameLayout
        get() = error("container не должен читаться фейковым binder")
    override val viewLifecycleOwner: LifecycleOwner
        get() = error("viewLifecycleOwner не должен читаться фейковым binder")
}
