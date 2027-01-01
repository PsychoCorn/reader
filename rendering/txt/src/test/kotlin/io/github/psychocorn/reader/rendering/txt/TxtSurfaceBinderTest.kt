package io.github.psychocorn.reader.rendering.txt

import android.widget.FrameLayout
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.LifecycleOwner
import io.github.psychocorn.reader.rendering.api.model.EngineId
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.RenderedDocument
import io.github.psychocorn.reader.rendering.api.model.RenderPreferences
import io.github.psychocorn.reader.rendering.api.session.GoToResult
import io.github.psychocorn.reader.rendering.api.session.RenderEvent
import io.github.psychocorn.reader.rendering.api.session.RenderSession
import io.github.psychocorn.reader.rendering.api.session.RenderState
import io.github.psychocorn.reader.rendering.api.surface.ReaderSurfaceHost
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TxtSurfaceBinderTest {
    @Test
    fun `binder uses the same engine id as the txt engine`() {
        assertEquals(EngineId("txt-web"), TxtRenderingEngine().id)
        assertEquals(EngineId("txt-web"), TxtSurfaceBinder().engineId)
        assertEquals(TxtRenderingEngine.ENGINE_ID, TxtSurfaceBinder().engineId)
    }

    @Test
    fun `binder delegates engine id check to flow surface binder`() {
        val binder = TxtSurfaceBinder()

        val foreign = assertThrows(IllegalArgumentException::class.java) {
            binder.bind(unusedHost(), FakeSession(EngineId("other-engine")))
        }
        assertTrue(foreign.message.orEmpty().contains("other-engine"))

        val notFlow = assertThrows(IllegalArgumentException::class.java) {
            binder.bind(unusedHost(), FakeSession(TxtRenderingEngine.ENGINE_ID))
        }
        assertTrue(
            "После проверки EngineId делегат должен ожидать FlowSession, получено: ${notFlow.message}",
            notFlow.message.orEmpty().contains("FlowSession"),
        )
    }

    private fun unusedHost(): ReaderSurfaceHost = object : ReaderSurfaceHost {
        override val activity: FragmentActivity
            get() = error("Хост не должен использоваться при отказе bind")
        override val fragmentManager: FragmentManager
            get() = error("Хост не должен использоваться при отказе bind")
        override val container: FrameLayout
            get() = error("Хост не должен использоваться при отказе bind")
        override val viewLifecycleOwner: LifecycleOwner
            get() = error("Хост не должен использоваться при отказе bind")
    }

    private class FakeSession(override val engineId: EngineId) : RenderSession {
        override val document: RenderedDocument
            get() = error("Сеанс-заглушка не должен использоваться")
        override val state: StateFlow<RenderState>
            get() = error("Сеанс-заглушка не должен использоваться")
        override val events: Flow<RenderEvent>
            get() = error("Сеанс-заглушка не должен использоваться")

        override suspend fun goTo(locator: Locator): GoToResult = error("Сеанс-заглушка не должен использоваться")
        override suspend fun goForward(): Boolean = error("Сеанс-заглушка не должен использоваться")
        override suspend fun goBackward(): Boolean = error("Сеанс-заглушка не должен использоваться")
        override suspend fun update(preferences: RenderPreferences) = error("Сеанс-заглушка не должен использоваться")
        override fun close() = Unit
    }
}
