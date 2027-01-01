package io.github.psychocorn.reader.rendering.html

import io.github.psychocorn.reader.rendering.api.model.EngineId
import io.github.psychocorn.reader.rendering.api.session.RenderSession
import io.github.psychocorn.reader.rendering.api.surface.BoundSurface
import io.github.psychocorn.reader.rendering.api.surface.ReaderSurfaceHost
import io.github.psychocorn.reader.rendering.api.surface.RenderSurfaceBinder
import io.github.psychocorn.reader.rendering.webflow.FlowSurfaceBinder

/**
 * Binder HTML-адаптера: без изменений делегирует общему [FlowSurfaceBinder]
 * с тем же [EngineId]. Безопасность (внутренний https-origin, CSP, токен
 * содержимого, origin-bound мост) целиком обеспечивается webflow.
 *
 * Конструктор без аргументов — `ReaderAssembly` может вызвать `HtmlSurfaceBinder()`.
 */
class HtmlSurfaceBinder : RenderSurfaceBinder {
    private val delegate: FlowSurfaceBinder = FlowSurfaceBinder(HtmlRenderingEngine.ENGINE_ID)

    override val engineId: EngineId = HtmlRenderingEngine.ENGINE_ID

    override fun bind(host: ReaderSurfaceHost, session: RenderSession): BoundSurface =
        delegate.bind(host, session)
}
