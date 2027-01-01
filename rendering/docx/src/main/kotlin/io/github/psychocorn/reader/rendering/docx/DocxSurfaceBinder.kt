package io.github.psychocorn.reader.rendering.docx

import io.github.psychocorn.reader.rendering.api.surface.RenderSurfaceBinder
import io.github.psychocorn.reader.rendering.webflow.FlowSurfaceBinder

/**
 * Binder DOCX-поверхности: WebView, локальный origin, одноразовый токен на
 * документ, origin-bound WebMessageListener и CSP целиком реализованы общим
 * слоем [FlowSurfaceBinder]; здесь только фиксируется [DocxRenderingEngine.ENGINE_ID].
 *
 * Публичный конструктор без аргументов: `DocxSurfaceBinder()`.
 */
class DocxSurfaceBinder : RenderSurfaceBinder by FlowSurfaceBinder(DocxRenderingEngine.ENGINE_ID)
