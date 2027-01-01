package io.github.psychocorn.reader.rendering.fb2

import io.github.psychocorn.reader.rendering.api.surface.RenderSurfaceBinder
import io.github.psychocorn.reader.rendering.webflow.FlowSurfaceBinder

/**
 * Поверхность FB2 — общий WebView-поток без собственного View-кода.
 *
 * Делегирует [FlowSurfaceBinder] с тем же [Fb2RenderingEngine.ENGINE_ID]:
 * CSP, локальный origin, origin-bound мост, темы, размер текста, шрифт,
 * межстрочный интервал, поля и внутренние ссылки уже реализованы в webflow.
 */
class Fb2SurfaceBinder : RenderSurfaceBinder by FlowSurfaceBinder(Fb2RenderingEngine.ENGINE_ID)
