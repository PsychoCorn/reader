package io.github.psychocorn.reader.rendering.pdf

import android.annotation.SuppressLint
import android.graphics.PointF
import android.net.Uri
import android.util.SparseArray
import androidx.pdf.ExperimentalPdfApi
import androidx.pdf.PdfDocument
import androidx.pdf.PdfFeature
import androidx.pdf.RenderParams
import androidx.pdf.annotation.content.KeyedPdfAnnotation
import androidx.pdf.annotation.content.KeyedPdfObject
import androidx.pdf.annotation.content.PdfObject
import androidx.pdf.content.PageMatchBounds
import androidx.pdf.content.PageSelection
import androidx.pdf.content.SelectionBoundary
import androidx.pdf.models.FormWidgetInfo
import io.github.psychocorn.reader.rendering.api.model.DocumentDescriptor
import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import io.github.psychocorn.reader.rendering.api.model.EngineId
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger

/**
 * Детерминированный двойник `androidx.pdf.PdfDocument` для JVM/Robolectric.
 * Реальный sandbox-сервис и AndroidX PDF в тестах не вызываются: сеанс и
 * binder работают с этим документом через настоящий интерфейс библиотеки.
 */
@SuppressLint("RestrictedApi")
@OptIn(ExperimentalPdfApi::class)
internal class FakePdfDocument(
    override val pageCount: Int = 4,
    private val selectionSupported: Boolean = true,
    private val searchSupported: Boolean = true,
    private val featureFailure: Throwable? = null,
    private val closeFailure: Throwable? = null,
    private val pageWidth: Int = 600,
    private val pageHeight: Int = 800,
) : PdfDocument {
    override val uri: Uri
        get() = error("FakePdfDocument.uri не читается")

    override val linearizationStatus: Int = PdfDocument.LINEARIZATION_STATUS_UNKNOWN

    override val renderParams: RenderParams
        get() = error("FakePdfDocument.renderParams не читается")

    override val formType: Int = PdfDocument.PDF_FORM_TYPE_NONE

    val closeCalls: Int get() = closes.get()
    private val closes = AtomicInteger(0)

    override fun isFeatureSupported(feature: PdfFeature): Boolean {
        featureFailure?.let { throw it }
        return when {
            feature == PdfFeature.TEXT_SELECTION -> selectionSupported
            feature == PdfFeature.SEARCH -> searchSupported
            feature == PdfFeature.LINKS -> true
            else -> false
        }
    }

    override fun close() {
        closes.incrementAndGet()
        closeFailure?.let { throw it }
    }

    override suspend fun getPageInfo(pageNumber: Int): PdfDocument.PageInfo = pageInfo(pageNumber)

    override suspend fun getPageInfo(pageNumber: Int, pageInfoFlags: Long): PdfDocument.PageInfo =
        pageInfo(pageNumber)

    override suspend fun getPageInfos(pageRange: IntRange): List<PdfDocument.PageInfo> =
        pageRange.map(::pageInfo)

    override suspend fun getPageInfos(
        pageRange: IntRange,
        pageInfoFlags: Long,
    ): List<PdfDocument.PageInfo> = pageRange.map(::pageInfo)

    private fun pageInfo(pageNumber: Int): PdfDocument.PageInfo =
        PdfDocument.PageInfo(pageNumber, pageHeight, pageWidth)

    override suspend fun searchDocument(
        query: String,
        pageRange: IntRange,
    ): SparseArray<List<PageMatchBounds>> = SparseArray()

    override suspend fun getSelectionBounds(
        pageNumber: Int,
        start: PointF,
        stop: PointF,
    ): PageSelection? = null

    override suspend fun getSelectionBounds(
        pageNumber: Int,
        start: SelectionBoundary,
        stop: SelectionBoundary,
    ): PageSelection? = null

    override suspend fun getSelectAllSelectionBounds(pageNumber: Int): PageSelection? = null

    override suspend fun getPageContent(pageNumber: Int): PdfDocument.PdfPageContent? = null

    override suspend fun getPageLinks(pageNumber: Int): PdfDocument.PdfPageLinks =
        PdfDocument.PdfPageLinks(gotoLinks = emptyList(), externalLinks = emptyList())

    override suspend fun getAnnotationsForPage(pageNum: Int): List<KeyedPdfAnnotation> = emptyList()

    override suspend fun getPageObjects(pageNum: Int, types: Long): List<KeyedPdfObject> =
        emptyList()

    override fun getPageBitmapSource(pageNumber: Int): PdfDocument.BitmapSource =
        error("FakePdfDocument.getPageBitmapSource не используется")

    override suspend fun getFormWidgetInfos(pageNum: Int, types: Long): List<FormWidgetInfo> =
        emptyList()

    override suspend fun getTopPageObjectAtPosition(pageNum: Int, point: PointF): PdfObject? = null

    override fun addOnPdfContentInvalidatedListener(
        executor: Executor,
        listener: PdfDocument.OnPdfContentInvalidatedListener,
    ) = Unit

    override fun removeOnPdfContentInvalidatedListener(
        listener: PdfDocument.OnPdfContentInvalidatedListener,
    ) = Unit
}

/** Записывающий двойник поверхности для тестов сеанса без Android View. */
internal class RecordingPdfSurface : PdfSurfaceAttachment {
    val scrollRequests = mutableListOf<Int>()
    var closeCalls: Int = 0
        private set

    override fun scrollToPage(pageIndex: Int) {
        scrollRequests += pageIndex
    }

    override fun close() {
        closeCalls += 1
    }
}

/** Источник без Android Uri: подходит для сеанса/мапперов, но не для движка. */
internal class SessionTestSource(
    override val descriptor: DocumentDescriptor,
) : DocumentSource {
    override val file: File = File("unused-${descriptor.id.value}.pdf")
    override val uri: Uri
        get() = error("SessionTestSource.uri не читается сеансом")
}

internal fun testDescriptor(
    id: String = "pdf:test",
    format: DocumentFormat = DocumentFormat.PDF,
): DocumentDescriptor = DocumentDescriptor(
    id = DocumentId(id),
    displayName = "Тестовый PDF",
    format = format,
    sizeBytes = 1024L,
)

internal fun pdfEngineId(): EngineId = PdfRenderingEngine.ENGINE_ID
