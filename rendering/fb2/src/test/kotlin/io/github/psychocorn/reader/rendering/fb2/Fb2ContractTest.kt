package io.github.psychocorn.reader.rendering.fb2

import android.widget.FrameLayout
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.LifecycleOwner
import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.PositionAnchor
import io.github.psychocorn.reader.rendering.api.session.RenderSession
import io.github.psychocorn.reader.rendering.api.session.RenderState
import io.github.psychocorn.reader.rendering.api.session.RenderingEngine
import io.github.psychocorn.reader.rendering.api.surface.BoundSurface
import io.github.psychocorn.reader.rendering.api.surface.ReaderSurfaceHost
import io.github.psychocorn.reader.rendering.api.surface.RenderSurfaceBinder
import io.github.psychocorn.reader.rendering.webflow.FlowSession
import io.github.psychocorn.reader.testing.rendering.RenderingContractChecks
import io.github.psychocorn.reader.testing.rendering.RenderingContractFixture
import kotlinx.coroutines.runBlocking
import org.junit.Test

/**
 * Общий набор контрактных проверок на реальном FB2-движке.
 *
 * Binder здесь — тестовый шов вокруг [FlowSession]: он повторяет правила
 * жизненного цикла поверхности (одна активная, нельзя привязать к
 * закрытому/неготовому сеансу), но не создаёт WebView. Настоящий
 * [Fb2SurfaceBinder] — тонкая делегация [io.github.psychocorn.reader.rendering.webflow.FlowSurfaceBinder],
 * его WebView-часть проверяется отдельно на устройстве/в Robolectric.
 */
class Fb2ContractTest {
    @Test
    fun `fb2 engine passes shared rendering contract checks`() = runBlocking {
        RenderingContractChecks(Fb2ContractFixture()).runAll()
    }

    private class Fb2ContractFixture : RenderingContractFixture {
        override val engine: RenderingEngine = Fb2RenderingEngine()
        override val binder: RenderSurfaceBinder = SeamBinder()

        // Общий набор переиспользует Locator, выданный сеансом другого
        // createSource(), поэтому документ должен иметь стабильный id.
        override fun createSource(): DocumentSource = Fb2TestSupport.source(book(), id = "fb2-contract")

        override fun createHost(): ReaderSurfaceHost = UnusedHost()

        override fun outOfRangeLocator(issued: Locator): Locator = Locator(
            documentId = issued.documentId,
            anchor = PositionAnchor.Flow(Fb2RenderingEngine.ANCHOR_SCHEME, null, "9999:0"),
        )

        private fun book(): String = buildString {
            append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
            append("<FictionBook xmlns=\"http://www.gribuser.ru/xml/fictionbook/2.0\" xmlns:l=\"http://www.w3.org/1999/xlink\">\n")
            append("  <description><title-info><book-title>Контрактная книга</book-title></title-info></description>\n")
            append("  <body>\n")
            append("    <section>\n")
            append("      <title><p>Глава первая</p></title>\n")
            append("      <p>${"Текст для контрактной проверки навигации и границ. ".repeat(10)}</p>\n")
            append("      <p>Второй абзац главы.</p>\n")
            append("    </section>\n")
            append("    <section>\n")
            append("      <title><p>Глава вторая</p></title>\n")
            append("      <p>Завершающий абзац.</p>\n")
            append("    </section>\n")
            append("  </body>\n")
            append("</FictionBook>")
        }
    }

    private class SeamBinder : RenderSurfaceBinder {
        override val engineId = Fb2RenderingEngine.ENGINE_ID
        private var active: BoundSurface? = null

        override fun bind(host: ReaderSurfaceHost, session: RenderSession): BoundSurface {
            if (session.engineId != engineId) {
                throw IllegalArgumentException("Binder ${engineId.value} не обслуживает движок ${session.engineId.value}")
            }
            if (session !is FlowSession) throw IllegalArgumentException("Ожидался FlowSession")
            if (session.state.value.phase != RenderState.Phase.READY) {
                throw IllegalStateException("Нельзя привязать поверхность к неготовому или закрытому сеансу")
            }
            if (active != null) throw IllegalStateException("У сеанса уже есть активная поверхность")
            val surface = object : BoundSurface {
                private var closed = false
                override fun close() {
                    if (closed) return
                    closed = true
                    if (active === this) active = null
                }
            }
            active = surface
            return surface
        }
    }

    /** Шов не создаёт View, поэтому хост не должен запрашиваться. */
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
