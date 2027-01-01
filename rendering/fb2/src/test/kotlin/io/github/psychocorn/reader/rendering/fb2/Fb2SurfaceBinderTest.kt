package io.github.psychocorn.reader.rendering.fb2

import android.widget.FrameLayout
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.LifecycleOwner
import io.github.psychocorn.reader.rendering.api.model.EngineId
import io.github.psychocorn.reader.rendering.api.surface.ReaderSurfaceHost
import io.github.psychocorn.reader.rendering.webflow.FlowBlock
import io.github.psychocorn.reader.rendering.webflow.FlowContentKind
import io.github.psychocorn.reader.rendering.webflow.FlowDocumentModel
import io.github.psychocorn.reader.rendering.webflow.FlowSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Fb2SurfaceBinderTest {
    @Test
    fun `binder delegates shared flow surface with fb2 engine id`() {
        val binder = Fb2SurfaceBinder()
        assertEquals(EngineId("fb2-web"), binder.engineId)
        assertEquals(Fb2RenderingEngine.ENGINE_ID, binder.engineId)
        assertEquals(Fb2RenderingEngine().id, binder.engineId)
    }

    @Test
    fun `binder rejects session of another engine before touching the host`() {
        val binder = Fb2SurfaceBinder()
        val source = Fb2TestSupport.source(
            """<FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0"><body><section><p>Текст.</p></section></body></FictionBook>""",
        )
        val foreignModel = FlowDocumentModel(
            kind = FlowContentKind.HTML,
            blocks = listOf(FlowBlock("b0", "Текст.")),
            htmlBody = """<p data-flow-block="0">Текст.</p>""",
        )
        val foreign = FlowSession(EngineId("some-other-engine"), source, foreignModel, "other-flow-1")
        try {
            val error = try {
                binder.bind(UnusedHost(), foreign)
                null
            } catch (error: Throwable) {
                error
            }
            assertTrue("Ожидалось IllegalArgumentException, получено $error", error is IllegalArgumentException)
        } finally {
            foreign.close()
        }
    }

    /** Хост-заглушка: при несовпадении EngineId binder не должен трогать ни одно его свойство. */
    private class UnusedHost : ReaderSurfaceHost {
        override val activity: FragmentActivity
            get() = error("host.activity не должен использоваться")
        override val fragmentManager: FragmentManager
            get() = error("host.fragmentManager не должен использоваться")
        override val container: FrameLayout
            get() = error("host.container не должен использоваться")
        override val viewLifecycleOwner: LifecycleOwner
            get() = error("host.viewLifecycleOwner не должен использоваться")
    }
}
