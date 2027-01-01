package io.github.psychocorn.reader.rendering.pdf

import android.content.Context
import android.graphics.RectF
import android.os.Looper
import android.util.SparseArray
import androidx.pdf.PdfDocument
import androidx.pdf.PdfPoint
import androidx.pdf.content.ExternalLink
import androidx.pdf.selection.Selection
import androidx.pdf.selection.model.TextSelection
import androidx.pdf.view.PdfView
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Продакшн-фабрика viewport'а: настоящий `PdfView`. */
internal object AndroidXPdfViewportFactory : PdfViewportFactory {
    override fun create(context: Context, listener: PdfViewportListener): PdfViewport =
        AndroidXPdfViewport(context, listener)
}

/**
 * Обёртка над `androidx.pdf.view.PdfView` на публичном API библиотеки.
 *
 * - viewport: `OnViewportChangedListener` → firstVisiblePage/zoom; признак
 *   пользовательского жеста берётся из `OnGestureStateChangedListener`;
 * - внутренние ссылки библиотека обрабатывает сама; внешние перехватываются
 *   `LinkClickListener`, который всегда возвращает `true` (иначе PdfView
 *   запустит `ACTION_VIEW`) и только сообщает URL слушателю;
 * - выделение: публичные `OnSelectionChangedListener` +
 *   `androidx.pdf.selection.model.TextSelection.text`; для не-текстового
 *   выделения/снятия передаётся `null`;
 * - масштаб: `PdfView.zoom`; при bind сохранённый масштаб применяется после
 *   того, как `scrollToPage` довёл до целевой страницы. `scrollToPage`
 *   библиотеки сам выставляет fit-to-width zoom, поэтому восстановление
 *   масштаба делает одну повторную центровку целевой страницы через
 *   публичный `scrollToPosition(PdfPoint)` (по размерам из `getPageInfo`).
 *   Все промежуточные callback'и этого восстановления наружу не отдаются,
 *   чтобы не откатывать подтверждённую цель; при сбое/таймауте подавление
 *   снимается.
 */
internal class AndroidXPdfViewport(
    context: Context,
    private val listener: PdfViewportListener,
) : PdfViewport {
    private val pdfView = PdfView(context)
    override val view: PdfView get() = pdfView

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var document: PdfDocument? = null
    private var gestureActive = false
    private var targetPage: Int? = null
    private var pendingZoomRestore: Float? = null
    private var restoreScrollIssued = false
    private var restoreAttempts = 0
    private var timeoutJob: Job? = null
    private var recenterJob: Job? = null
    private var closed = false
    private val pageSizes = mutableMapOf<Int, Pair<Float, Float>>()

    private val viewportListener = object : PdfView.OnViewportChangedListener {
        override fun onViewportChanged(
            firstVisiblePage: Int,
            visiblePagesCount: Int,
            pageLocations: SparseArray<RectF>,
            zoomLevel: Float,
        ) {
            handleRawViewport(firstVisiblePage, zoomLevel)
        }
    }

    private val gestureListener = object : PdfView.OnGestureStateChangedListener {
        override fun onGestureStateChanged(newState: Int) {
            if (closed) return
            gestureActive = newState != PdfView.GESTURE_STATE_IDLE
            if (gestureActive && (pendingZoomRestore != null || targetPage != null)) {
                // Пользователь взял управление: прекращаем подавление и
                // восстановление масштаба, дальше его scroll важнее.
                abandonRestore()
            }
        }
    }

    private val selectionListener = object : PdfView.OnSelectionChangedListener {
        override fun onSelectionChanged(newSelection: Selection?) {
            if (closed) return
            listener.onSelectionChanged((newSelection as? TextSelection)?.text?.toString())
        }
    }

    private val linkListener = object : PdfView.LinkClickListener {
        override fun onLinkClicked(externalLink: ExternalLink): Boolean {
            if (!closed) {
                listener.onExternalLink(externalLink.uri.toString())
            }
            // true обязателен: false означает для PdfView запуск ACTION_VIEW.
            return true
        }
    }

    override fun showDocument(document: PdfDocument) {
        checkMainThread()
        if (closed) return
        this.document = document
        // Слушатели — до pdfDocument, чтобы не пропустить первые сообщения.
        pdfView.addOnViewportChangedListener(viewportListener)
        pdfView.addOnGestureStateChangedListener(gestureListener)
        pdfView.addOnSelectionChangedListener(selectionListener)
        pdfView.setLinkClickListener(linkListener)
        pdfView.pdfDocument = document
    }

    override fun restore(targetPage: Int, zoom: Float?) {
        checkMainThread()
        if (closed) return
        this.targetPage = targetPage
        restoreAttempts = 0
        cancelRestoreJobs()
        val validZoom = zoom != null && zoom.isFinite() && zoom > 0f
        if (validZoom) {
            pendingZoomRestore = zoom
            restoreScrollIssued = false
            // Callback этого setter'а относится к ещё не выполненному scrollToPage.
            pdfView.zoom = zoom
            restoreScrollIssued = true
            timeoutJob = scope.launch {
                delay(RESTORE_TIMEOUT_MS)
                if (!closed && pendingZoomRestore != null) {
                    finishRestore(pdfView.firstVisiblePage, pdfView.zoom)
                }
            }
        } else {
            pendingZoomRestore = null
            restoreScrollIssued = true
        }
        pdfView.scrollToPage(targetPage)
    }

    override fun scrollToPage(pageIndex: Int) {
        checkMainThread()
        if (closed) return
        targetPage = pageIndex
        pendingZoomRestore = null
        restoreScrollIssued = true
        restoreAttempts = 0
        cancelRestoreJobs()
        pdfView.scrollToPage(pageIndex)
    }

    override fun close() {
        if (closed) return
        closed = true
        cancelRestoreJobs()
        scope.cancel()
        document = null
        pdfView.removeOnViewportChangedListener(viewportListener)
        pdfView.removeOnGestureStateChangedListener(gestureListener)
        pdfView.removeOnSelectionChangedListener(selectionListener)
        pdfView.setLinkClickListener(null)
    }

    /**
     * Сырой viewport-callback PdfView. При активном восстановлении масштаба
     * поглощаем промежуточные состояния; наружу отдаём только финальное.
     */
    private fun handleRawViewport(firstVisiblePage: Int, zoomLevel: Float) {
        if (closed) return
        val desired = pendingZoomRestore
        val target = targetPage
        if (desired != null && target != null) {
            if (!restoreScrollIssued) return
            if (zoomMatches(zoomLevel, desired) && firstVisiblePage == target) {
                finishRestore(firstVisiblePage, zoomLevel)
                return
            }
            if (firstVisiblePage == target) {
                // scrollToPage дошёл до цели, но выставил fit-to-width zoom.
                applyZoomAndRecenter(target, desired)
            }
            return
        }
        listener.onViewportChanged(firstVisiblePage, zoomLevel, gestureActive)
    }

    private fun applyZoomAndRecenter(target: Int, desired: Float) {
        restoreAttempts += 1
        if (restoreAttempts > MAX_RESTORE_ATTEMPTS) {
            finishRestore(pdfView.firstVisiblePage, pdfView.zoom)
            return
        }
        if (!zoomMatches(pdfView.zoom, desired)) {
            pdfView.zoom = desired
        }
        if (pendingZoomRestore == null || targetPage != target) return
        val size = pageSizes[target]
        if (size != null) {
            pdfView.scrollToPosition(PdfPoint(target, size.first / 2f, size.second / 2f))
            return
        }
        if (recenterJob?.isActive == true) return
        val document = document
        if (document == null) {
            finishRestore(pdfView.firstVisiblePage, pdfView.zoom)
            return
        }
        recenterJob = scope.launch {
            val info = runCatching {
                withContext(Dispatchers.IO) { document.getPageInfo(target) }
            }.getOrNull()
            if (closed || pendingZoomRestore == null || targetPage != target) return@launch
            if (info == null || info.width <= 0 || info.height <= 0) {
                finishRestore(pdfView.firstVisiblePage, pdfView.zoom)
                return@launch
            }
            pageSizes[target] = info.width.toFloat() to info.height.toFloat()
            // Публичный scrollToPosition центрирует страницу, не меняя zoom.
            pdfView.scrollToPosition(PdfPoint(target, info.width / 2f, info.height / 2f))
        }
    }

    /** Завершает восстановление и отдаёт наружу итоговое состояние. */
    private fun finishRestore(firstVisiblePage: Int, zoomLevel: Float) {
        pendingZoomRestore = null
        targetPage = null
        restoreScrollIssued = false
        restoreAttempts = 0
        cancelRestoreJobs()
        listener.onViewportChanged(firstVisiblePage, zoomLevel, gestureActive)
    }

    /** Снимает подавление без дополнительного события: следующий callback пройдёт. */
    private fun abandonRestore() {
        pendingZoomRestore = null
        targetPage = null
        restoreScrollIssued = false
        restoreAttempts = 0
        cancelRestoreJobs()
    }

    private fun cancelRestoreJobs() {
        timeoutJob?.cancel()
        timeoutJob = null
        recenterJob?.cancel()
        recenterJob = null
    }

    private fun zoomMatches(actual: Float, expected: Float): Boolean =
        abs(actual - expected) <= 0.01f * expected

    private fun checkMainThread() {
        check(Looper.myLooper() == Looper.getMainLooper()) {
            "PdfView можно изменять только на главном потоке"
        }
    }

    private companion object {
        const val RESTORE_TIMEOUT_MS: Long = 2_500L
        const val MAX_RESTORE_ATTEMPTS: Int = 3
    }
}
