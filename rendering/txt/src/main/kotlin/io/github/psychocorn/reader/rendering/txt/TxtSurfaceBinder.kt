package io.github.psychocorn.reader.rendering.txt

import io.github.psychocorn.reader.rendering.api.model.EngineId
import io.github.psychocorn.reader.rendering.api.session.RenderSession
import io.github.psychocorn.reader.rendering.api.surface.BoundSurface
import io.github.psychocorn.reader.rendering.api.surface.ReaderSurfaceHost
import io.github.psychocorn.reader.rendering.api.surface.RenderSurfaceBinder
import io.github.psychocorn.reader.rendering.webflow.FlowSurfaceBinder

/**
 * Binder TXT: полностью делегирует общему WebView-потоку
 * [FlowSurfaceBinder] с тем же [EngineId] `"txt-web"`.
 *
 * Публичный конструктор без аргументов — для `ReaderAssembly`:
 * `TxtSurfaceBinder()`.
 */
class TxtSurfaceBinder : RenderSurfaceBinder {
    private val delegate: FlowSurfaceBinder = FlowSurfaceBinder(TxtRenderingEngine.ENGINE_ID)

    override val engineId: EngineId get() = TxtRenderingEngine.ENGINE_ID

    override fun bind(host: ReaderSurfaceHost, session: RenderSession): BoundSurface =
        delegate.bind(host, session)
}
