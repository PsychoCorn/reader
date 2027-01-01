package io.github.psychocorn.reader.rendering.pdf

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.pdf.PdfDocument
import io.github.psychocorn.reader.rendering.api.model.EngineId
import io.github.psychocorn.reader.rendering.api.session.RenderSession
import io.github.psychocorn.reader.rendering.api.surface.BoundSurface
import io.github.psychocorn.reader.rendering.api.surface.ReaderSurfaceHost
import io.github.psychocorn.reader.rendering.api.surface.RenderSurfaceBinder
import java.util.concurrent.atomic.AtomicBoolean

/**
 * То, что поверхность сообщает сеансу. Реализуется binder-обёрткой;
 * тестовый двойник viewport вызывает эти методы без AndroidX PDF.
 */
internal interface PdfViewportListener {
    /**
     * @param userDriven `true`, если изменение вызвано жестом пользователя
     * (перетаскивание/инерция/масштабирование), а не программным скроллом.
     */
    fun onViewportChanged(firstVisiblePage: Int, zoomLevel: Float, userDriven: Boolean)

    fun onExternalLink(url: String)

    fun onSelectionChanged(text: String?)
}

/**
 * Абстракция над `androidx.pdf.view.PdfView` для сеанса и binder'а.
 *
 * Продакшн-реализация ([AndroidXPdfViewport]) создаёт настоящий `PdfView`;
 * тестовый шов подменяет только его, оставляя логику binder'а/сеанса.
 */
internal interface PdfViewport {
    val view: View

    /** Привязывает документ и слушателей (вызывается после добавления View в контейнер). */
    fun showDocument(document: PdfDocument)

    /**
     * Применяет последнюю цель и сохранённый масштаб при bind. `zoom == null`
     * означает «масштаб ещё неизвестен» — PdfView сам подберёт fit-to-width.
     */
    fun restore(targetPage: Int, zoom: Float?)

    /** Программный переход к странице (команды сеанса после bind). */
    fun scrollToPage(pageIndex: Int)

    /** Снимает слушателей; View из контейнера удаляет binder. */
    fun close()
}

internal fun interface PdfViewportFactory {
    fun create(context: Context, listener: PdfViewportListener): PdfViewport
}

/**
 * Binder PDF-поверхности: создаёт `PdfView` (через [PdfViewportFactory]),
 * кладёт его в `host.container` с `MATCH_PARENT`, передаёт документ, применяет
 * последнюю цель и масштаб. Слушатели/View снимаются в [BoundSurface.close];
 * сеанс при этом не закрывается.
 *
 * Публичный конструктор без аргументов — продакшн; внутренний конструктор с
 * фабрикой — тестовый шов.
 */
class PdfSurfaceBinder internal constructor(
    private val viewportFactory: PdfViewportFactory,
) : RenderSurfaceBinder {
    constructor() : this(AndroidXPdfViewportFactory)

    override val engineId: EngineId = PdfRenderingEngine.ENGINE_ID

    override fun bind(host: ReaderSurfaceHost, session: RenderSession): BoundSurface {
        check(Looper.myLooper() == Looper.getMainLooper()) {
            "PdfSurfaceBinder.bind должен вызываться на главном потоке"
        }
        require(session.engineId == engineId) {
            "Binder ${engineId.value} не может обслуживать движок ${session.engineId.value}"
        }
        require(session is PdfSession) {
            "PdfSurfaceBinder работает только с PdfSession"
        }

        val container = host.container
        val bound = PdfBoundSurface(session = session, container = container)
        // attachSurface первым проверяет закрытый/неготовый/занятый сеанс,
        // чтобы отказ не создавал и не добавлял лишний PdfView.
        val snapshot = session.attachSurface(bound)
        try {
            val viewport = viewportFactory.create(container.context, bound)
            bound.attachViewport(viewport)
            container.addView(
                viewport.view,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
            viewport.showDocument(session.pdfDocument)
            viewport.restore(snapshot.pageIndex, snapshot.zoom)
            return bound
        } catch (error: Throwable) {
            bound.close()
            throw error
        }
    }
}

/**
 * Привязанная PDF-поверхность. Потокобезопасно закрывается идемпотентно:
 * помечает себя закрытой, отвязывает от сеанса, затем на главном потоке
 * снимает слушателей и убирает View из контейнера.
 */
internal class PdfBoundSurface(
    private val session: PdfSession,
    private val container: FrameLayout,
) : BoundSurface, PdfSurfaceAttachment, PdfViewportListener {
    private val closed = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var viewport: PdfViewport? = null

    internal fun attachViewport(viewport: PdfViewport) {
        this.viewport = viewport
    }

    override fun scrollToPage(pageIndex: Int) {
        if (closed.get()) return
        runOnMain {
            if (!closed.get()) viewport?.scrollToPage(pageIndex)
        }
    }

    override fun onViewportChanged(firstVisiblePage: Int, zoomLevel: Float, userDriven: Boolean) {
        if (closed.get()) return
        session.onViewportChanged(this, firstVisiblePage, zoomLevel, userDriven)
    }

    override fun onExternalLink(url: String) {
        if (closed.get()) return
        session.onExternalLink(this, url)
    }

    override fun onSelectionChanged(text: String?) {
        if (closed.get()) return
        session.onSelectionChanged(this, text)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        val viewport = this.viewport
        this.viewport = null
        session.detachSurface(this)
        runOnMain {
            viewport?.let {
                it.close()
                val parent = it.view.parent
                if (parent === container) {
                    container.removeView(it.view)
                } else {
                    (parent as? ViewGroup)?.removeView(it.view)
                }
            }
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }
}
