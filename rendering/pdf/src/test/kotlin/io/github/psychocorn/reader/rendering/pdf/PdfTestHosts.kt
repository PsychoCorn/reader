package io.github.psychocorn.reader.rendering.pdf

import android.content.Context
import android.view.View
import android.widget.FrameLayout
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.LifecycleOwner
import androidx.pdf.PdfDocument
import io.github.psychocorn.reader.rendering.api.surface.ReaderSurfaceHost
import io.github.psychocorn.reader.rendering.api.surface.RenderSurfaceBinder

internal class FrameLayoutHost(
    override val activity: FragmentActivity,
    override val container: FrameLayout,
) : ReaderSurfaceHost {
    override val fragmentManager: FragmentManager get() = activity.supportFragmentManager
    override val viewLifecycleOwner: LifecycleOwner get() = activity
}

internal fun newReaderHost(activity: FragmentActivity): FrameLayoutHost {
    val container = FrameLayout(activity)
    activity.setContentView(container)
    return FrameLayoutHost(activity, container)
}

/**
 * Детерминированный двойник настоящего `PdfView`: без AndroidX PDF и sandbox
 * сервиса, но через тот же [PdfViewport]/[PdfViewportListener] seam, что и
 * продакшн-реализация. По умолчанию `restore`/`scrollToPage` сразу сообщают
 * целевую страницу, как это делает PdfView после применения scrollToPage.
 */
internal class TestPdfViewport(
    context: Context,
    val listener: PdfViewportListener,
) : PdfViewport {
    override val view: View = View(context)
    var document: PdfDocument? = null
        private set
    val restored = mutableListOf<Pair<Int, Float?>>()
    val scrolled = mutableListOf<Int>()
    var closed: Int = 0
        private set
    var zoom: Float = 1.0f
        private set
    var autoReportOnScroll: Boolean = true

    override fun showDocument(document: PdfDocument) {
        this.document = document
    }

    override fun restore(targetPage: Int, zoom: Float?) {
        restored += targetPage to zoom
        if (zoom != null && zoom > 0f) {
            this.zoom = zoom
        }
        listener.onViewportChanged(targetPage, this.zoom, userDriven = false)
    }

    override fun scrollToPage(pageIndex: Int) {
        scrolled += pageIndex
        if (autoReportOnScroll) {
            listener.onViewportChanged(pageIndex, zoom, userDriven = false)
        }
    }

    override fun close() {
        closed += 1
    }

    /** Имитирует наблюдение viewport после ручного жеста пользователя. */
    fun reportManual(pageIndex: Int, zoomLevel: Float = zoom) {
        zoom = zoomLevel
        listener.onViewportChanged(pageIndex, zoomLevel, userDriven = true)
    }

    /** Имитирует промежуточный/программный viewport-callback. */
    fun reportProgrammatic(pageIndex: Int, zoomLevel: Float = zoom) {
        zoom = zoomLevel
        listener.onViewportChanged(pageIndex, zoomLevel, userDriven = false)
    }
}

internal class RecordingViewportFactory : PdfViewportFactory {
    val created = mutableListOf<TestPdfViewport>()
    var lastContext: Context? = null
        private set

    override fun create(context: Context, listener: PdfViewportListener): PdfViewport {
        lastContext = context
        return TestPdfViewport(context, listener).also { created += it }
    }
}

internal fun binderWithTestViewports(factory: RecordingViewportFactory): RenderSurfaceBinder =
    PdfSurfaceBinder(factory)
