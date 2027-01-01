package io.github.psychocorn.reader.rendering.pdf

import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.PositionAnchor
import io.github.psychocorn.reader.rendering.api.model.ReadingProgress
import io.github.psychocorn.reader.rendering.api.session.GoToResult

/**
 * Чистые правила отображения между страницами PDF и контрактной моделью.
 *
 * Позиция PDF — только номер физической страницы (0-based); `offsetY`
 * принимается в `goTo`, но не сохраняется: библиотека не даёт публичного
 * способа надёжно читать/восстанавливать смещение внутри страницы, поэтому
 * точность позиции — страница. [Locator.progression] — подсказка
 * `pageIndex / (pageCount - 1)`; прогресс для UI — [ReadingProgress.Pages]
 * с единицы.
 */
internal object PdfLocatorMapper {
    fun resolveInitialPage(initial: Locator?, documentId: DocumentId, pageCount: Int): Int {
        if (pageCount <= 0) return 0
        if (initial == null || initial.documentId != documentId) return 0
        val anchor = initial.anchor as? PositionAnchor.Page ?: return 0
        return if (anchor.pageIndex in 0 until pageCount) anchor.pageIndex else 0
    }

    /**
     * Отказ `goTo` без изменения состояния либо `null`, если переход
     * допустим. Порядок проверок важен: чужой документ важнее типа якоря.
     */
    fun rejectionFor(locator: Locator, documentId: DocumentId, pageCount: Int): GoToResult? {
        if (locator.documentId != documentId) return GoToResult.WrongDocument
        val anchor = locator.anchor
        if (anchor !is PositionAnchor.Page) return GoToResult.UnsupportedAnchor
        if (anchor.pageIndex !in 0 until pageCount) return GoToResult.OutOfRange
        return null
    }

    fun progression(pageIndex: Int, pageCount: Int): Double {
        if (pageCount <= 1) return 0.0
        return pageIndex.coerceIn(0, pageCount - 1).toDouble() / (pageCount - 1).toDouble()
    }

    fun progress(pageIndex: Int, pageCount: Int): ReadingProgress.Pages =
        ReadingProgress.Pages(current = pageIndex + 1, total = pageCount)

    fun locator(documentId: DocumentId, pageIndex: Int, pageCount: Int): Locator =
        Locator(
            documentId = documentId,
            anchor = PositionAnchor.Page(pageIndex = pageIndex),
            progression = progression(pageIndex, pageCount),
        )

    fun canGoForward(pageIndex: Int, pageCount: Int, stepNavigation: Boolean): Boolean =
        stepNavigation && pageIndex >= 0 && pageIndex < pageCount - 1

    fun canGoBackward(pageIndex: Int, pageCount: Int, stepNavigation: Boolean): Boolean =
        stepNavigation && pageIndex > 0 && pageIndex < pageCount

    /** Следующая/предыдущая страница или `null`, если шаг недоступен. */
    fun stepTarget(
        pageIndex: Int,
        delta: Int,
        pageCount: Int,
        stepNavigation: Boolean,
    ): Int? {
        if (!stepNavigation || delta == 0) return null
        if (delta > 0 && !canGoForward(pageIndex, pageCount, stepNavigation)) return null
        if (delta < 0 && !canGoBackward(pageIndex, pageCount, stepNavigation)) return null
        val target = pageIndex + delta
        return if (target in 0 until pageCount) target else null
    }
}
