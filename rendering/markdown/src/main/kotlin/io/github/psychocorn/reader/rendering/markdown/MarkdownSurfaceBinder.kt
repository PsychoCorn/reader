package io.github.psychocorn.reader.rendering.markdown

import io.github.psychocorn.reader.rendering.api.surface.RenderSurfaceBinder
import io.github.psychocorn.reader.rendering.webflow.FlowSurfaceBinder

/**
 * Binder Markdown-движка: делегирует общему WebView-потоку с тем же EngineId.
 * KaTeX/Mermaid и их ассеты подключаются оболочкой webflow по FlowEnhancement.
 */
class MarkdownSurfaceBinder : RenderSurfaceBinder by FlowSurfaceBinder(MarkdownRenderingEngine.ENGINE_ID)
