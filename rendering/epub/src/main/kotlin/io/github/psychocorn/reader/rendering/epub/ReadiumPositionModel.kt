package io.github.psychocorn.reader.rendering.epub

import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.Locator as ReadiumLocator
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.mediatype.MediaType

/**
 * Модель смысловых позиций документа.
 *
 * Основа — `publication.positions()`: единицы, которые Readium рассчитывает
 * по длине ресурсов, а не по текущей вёрстке. Поэтому шаг вперёд/назад и
 * границы не зависят от размера экрана, шрифта и темы. Если сервис позиций
 * недоступен, единицами становятся ресурсы reading order.
 *
 * Индекс позиции — единственный источник для `canGoForward`/`canGoBackward`.
 * Сырой `progression` навигатора может немного «плавать» после перевёрстки,
 * поэтому при программном шаге индекс не откатывается назад.
 */
internal class ReadiumPositionModel(
    readingOrder: List<Link>,
    positions: List<ReadiumLocator>,
) {
    private val resourceUrls: List<Url> = readingOrder.map { it.url().removeFragment() }

    /** Есть ли у публикации настоящие позиции Readium (а не fallback по ресурсам). */
    val hasPublishedPositions: Boolean = positions.isNotEmpty()

    val steps: List<ReadiumLocator> =
        (positions.ifEmpty { fallbackSteps(readingOrder) }).sortedBy { progressOf(it) }

    val firstIndex: Int = 0

    val lastIndex: Int get() = steps.lastIndex

    fun stepAt(index: Int): ReadiumLocator? = steps.getOrNull(index)

    fun containsHref(href: Url): Boolean = resourceIndex(href) >= 0

    /**
     * Доля документа (0..1) по позиции внутри reading order.
     *
     * Сначала используется `locations.progression` вместе с номером ресурса,
     * затем `locations.totalProgression`, затем начало ресурса. Это даёт 0 в
     * начале и 1 в конце последнего ресурса, не будучи номером экрана.
     */
    fun progressOf(locator: ReadiumLocator): Double {
        val index = resourceIndex(locator.href)
        val inResource = locator.locations.progression
        if (index >= 0 && inResource != null && inResource.isFinite()) {
            val clamped = inResource.coerceIn(0.0, 1.0)
            return ((index + clamped) / resourceUrls.size).coerceIn(0.0, 1.0)
        }
        locator.locations.totalProgression
            ?.takeIf { it.isFinite() }
            ?.let { return it.coerceIn(0.0, 1.0) }
        if (index >= 0) {
            return (index.toDouble() / resourceUrls.size).coerceIn(0.0, 1.0)
        }
        return 0.0
    }

    /**
     * Индекс единицы, к которой относится позиция. Сначала используется
     * глобальный `locations.position` (он есть у позиций Readium), затем
     * ближайшая единица с долей не больше доли позиции.
     */
    fun indexOf(locator: ReadiumLocator): Int {
        val position = locator.locations.position
        if (position != null && position in 1..steps.size) {
            val candidate = steps[position - 1]
            if (candidate.locations.position == position && sameResource(candidate.href, locator.href)) {
                return position - 1
            }
        }
        val key = progressOf(locator)
        var result = 0
        for (index in steps.indices) {
            if (progressOf(steps[index]) <= key + EPSILON) {
                result = index
            } else {
                break
            }
        }
        return result
    }

    private fun resourceIndex(href: Url): Int =
        resourceUrls.indexOfFirst { sameResource(it, href) }

    private fun sameResource(left: Url, right: Url): Boolean {
        val a = left.removeFragment()
        val b = right.removeFragment()
        if (a.isEquivalent(b)) return true
        return a.toString().trimStart('/') == b.toString().trimStart('/')
    }

    private fun fallbackSteps(readingOrder: List<Link>): List<ReadiumLocator> =
        readingOrder.map { link ->
            ReadiumLocator(
                href = link.url().removeFragment(),
                mediaType = link.mediaType ?: MediaType.XHTML,
                title = link.title,
                locations = ReadiumLocator.Locations(progression = 0.0),
            )
        }

    private companion object {
        const val EPSILON: Double = 1e-9
    }
}
