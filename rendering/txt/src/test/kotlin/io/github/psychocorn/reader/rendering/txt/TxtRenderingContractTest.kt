package io.github.psychocorn.reader.rendering.txt

import android.widget.FrameLayout
import androidx.fragment.app.FragmentActivity
import androidx.test.ext.junit.runners.AndroidJUnit4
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
import io.github.psychocorn.reader.testing.rendering.RenderingContractChecks
import io.github.psychocorn.reader.testing.rendering.RenderingContractFixture
import java.io.File
import java.util.Collections
import java.util.IdentityHashMap
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config

/**
 * Общий набор контрактных проверок на настоящем [TxtRenderingEngine] и
 * настоящем [io.github.psychocorn.reader.rendering.webflow.FlowSession].
 *
 * Binder здесь — тестовый шов учёта активной поверхности вокруг [FlowSession]:
 * реальный [TxtSurfaceBinder] делегирует [io.github.psychocorn.reader.rendering.webflow.FlowSurfaceBinder],
 * которому для WebView нужен Android-WebView и который покрыт тестами webflow.
 * Шов воспроизводит контракт bind/rebind/close на уровне API, не подменяя
 * состояние сеанса: позицию, шаги, настройки и закрытие ведёт сам FlowSession.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class TxtRenderingContractTest {
    @Test
    fun `txt engine and flow session pass shared contract checks`() = runBlocking {
        RenderingContractChecks(TestFixture()).runAll()
    }

    @Test
    fun `binder seam refuses closed session and second active surface`() = runBlocking {
        val fixture = TestFixture()
        val opened = fixture.engine.open(fixture.createSource()) as OpenResult.Opened
        val session = opened.session
        val first = fixture.binder.bind(fixture.createHost(), session)
        try {
            assertThrows(IllegalStateException::class.java) {
                fixture.binder.bind(fixture.createHost(), session)
            }
        } finally {
            first.close()
            session.close()
        }
        assertTrue(session.state.value.phase == RenderState.Phase.CLOSED)
        assertThrows(IllegalStateException::class.java) {
            fixture.binder.bind(fixture.createHost(), session)
        }
        Unit
    }

    private class TestFixture : RenderingContractFixture {
        override val engine: RenderingEngine = TxtRenderingEngine()
        override val binder: RenderSurfaceBinder = SessionTrackingBinder()

        override fun createSource(): DocumentSource = TxtAndroidTestSupport.source(contractFile)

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
            documentId = issued.documentId,
            anchor = PositionAnchor.Flow(
                scheme = TxtRenderingEngine.ANCHOR_SCHEME,
                sectionId = null,
                value = "9999:0",
            ),
        )

        companion object {
            private val contractFile: File by lazy {
                File.createTempFile("txt-contract", ".txt").apply {
                    writeText("Текст для проверки навигации. ".repeat(120))
                    deleteOnExit()
                }
            }
        }
    }

    /** Тестовый шов поверхности: учитывает активный bind, но не создаёт WebView. */
    private class SessionTrackingBinder : RenderSurfaceBinder {
        override val engineId: EngineId = TxtRenderingEngine.ENGINE_ID
        private val active: MutableSet<RenderSession> =
            Collections.newSetFromMap(IdentityHashMap<RenderSession, Boolean>())

        override fun bind(host: ReaderSurfaceHost, session: RenderSession): BoundSurface {
            if (session.engineId != engineId) {
                throw IllegalArgumentException(
                    "Binder ${engineId.value} не обслуживает движок ${session.engineId.value}",
                )
            }
            if (session.state.value.phase != RenderState.Phase.READY) {
                throw IllegalStateException("Нельзя привязать поверхность к закрытому или неготовому сеансу")
            }
            synchronized(active) {
                if (!active.add(session)) {
                    throw IllegalStateException("У сеанса уже есть активная поверхность")
                }
            }
            return object : BoundSurface {
                private var closed = false

                override fun close() {
                    if (closed) return
                    closed = true
                    synchronized(active) { active.remove(session) }
                }
            }
        }
    }
}
