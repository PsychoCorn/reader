package io.github.psychocorn.reader.rendering.api.model

sealed interface PositionAnchor {
    /** Физическая страница; [pageIndex] отсчитывается с нуля. */
    data class Page(
        val pageIndex: Int,
        val offsetY: Double? = null,
    ) : PositionAnchor

    /**
     * Позиция перетекаемого или потокового документа.
     *
     * [scheme] и [value] принадлежат движку и общим слоем не интерпретируются.
     * [sectionId] — необязательная подсказка для отладки и миграции, а не
     * идентичность позиции.
     */
    data class Flow(
        val scheme: String,
        val sectionId: String?,
        val value: String,
    ) : PositionAnchor
}

/**
 * Общий конверт позиции чтения.
 *
 * [progression] — только подсказка и отображение (диапазон 0..1). Источник
 * истины для восстановления — [anchor].
 */
data class Locator(
    val documentId: DocumentId,
    val anchor: PositionAnchor,
    val progression: Double? = null,
)

sealed interface ReadingProgress {
    /** [current] — с единицы для UI, [total] — число физических страниц. */
    data class Pages(val current: Int, val total: Int) : ReadingProgress

    /** Текущая доля документа в диапазоне 0..1. */
    data class Fraction(val value: Double) : ReadingProgress
}
