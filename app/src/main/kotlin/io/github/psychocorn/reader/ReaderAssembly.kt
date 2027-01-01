package io.github.psychocorn.reader

import android.content.Context
import io.github.psychocorn.reader.rendering.api.registry.RendererRegistry
import io.github.psychocorn.reader.rendering.docx.DocxRenderingEngine
import io.github.psychocorn.reader.rendering.docx.DocxSurfaceBinder
import io.github.psychocorn.reader.rendering.epub.ReadiumEpubEngine
import io.github.psychocorn.reader.rendering.epub.ReadiumSurfaceBinder
import io.github.psychocorn.reader.rendering.fb2.Fb2RenderingEngine
import io.github.psychocorn.reader.rendering.fb2.Fb2SurfaceBinder
import io.github.psychocorn.reader.rendering.html.HtmlRenderingEngine
import io.github.psychocorn.reader.rendering.html.HtmlSurfaceBinder
import io.github.psychocorn.reader.rendering.markdown.MarkdownRenderingEngine
import io.github.psychocorn.reader.rendering.markdown.MarkdownSurfaceBinder
import io.github.psychocorn.reader.rendering.pdf.PdfRenderingEngine
import io.github.psychocorn.reader.rendering.pdf.PdfSurfaceBinder
import io.github.psychocorn.reader.rendering.txt.TxtRenderingEngine
import io.github.psychocorn.reader.rendering.txt.TxtSurfaceBinder

/**
 * Единственная точка сборки графа рендеринга.
 *
 * Здесь регистрируются все шесть реальных форматов: PDF (AndroidX PDF),
 * EPUB (Readium), DOCX (WebView + docx-preview + JSZip), FB2, HTML и TXT
 * (общий WebView-поток). Оболочка и `:rendering:api` о реализациях не знают.
 */
object ReaderAssembly {
    /**
     * Создаёт реестр движков и поверхностей для приложения. Контекст нужен
     * только Android-адаптерам (AndroidX PDF, Readium); хранить Activity
     * нельзя, поэтому используется application context.
     */
    fun registry(context: Context): RendererRegistry {
        val appContext = context.applicationContext
        val engines = listOf(
            PdfRenderingEngine(appContext),
            ReadiumEpubEngine(appContext),
            Fb2RenderingEngine(),
            DocxRenderingEngine(),
            HtmlRenderingEngine(),
            TxtRenderingEngine(),
            MarkdownRenderingEngine(),
        )
        val binders = listOf(
            PdfSurfaceBinder(),
            ReadiumSurfaceBinder(),
            Fb2SurfaceBinder(),
            DocxSurfaceBinder(),
            HtmlSurfaceBinder(),
            TxtSurfaceBinder(),
            MarkdownSurfaceBinder(),
        )
        return RendererRegistry(engines = engines, binders = binders)
    }
}
