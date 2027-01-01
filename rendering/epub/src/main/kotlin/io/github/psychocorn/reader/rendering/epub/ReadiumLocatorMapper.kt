package io.github.psychocorn.reader.rendering.epub

import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.PositionAnchor
import org.json.JSONObject
import org.readium.r2.shared.publication.Locator as ReadiumLocator

/**
 * Переводит нативный [ReadiumLocator] в общий конверт позиции и обратно.
 *
 * Значение якоря — JSON-представление Readium Locator (`Locator.toJSON()`),
 * поэтому общий слой не зависит от типов Readium, а адаптер может восстановить
 * позицию после перезапуска. [SCHEME] — версия этого формата.
 */
internal object ReadiumLocatorMapper {
    const val SCHEME: String = "readium-3"

    fun fromReadium(
        documentId: DocumentId,
        locator: ReadiumLocator,
        progressionHint: Double? = null,
    ): Locator = Locator(
        documentId = documentId,
        anchor = PositionAnchor.Flow(
            scheme = SCHEME,
            sectionId = locator.href.toString(),
            value = encode(locator),
        ),
        progression = progressionHint,
    )

    fun encode(locator: ReadiumLocator): String = locator.toJSON().toString()

    fun decode(value: String): ReadiumLocator? = try {
        ReadiumLocator.fromJSON(JSONObject(value))
    } catch (_: Exception) {
        null
    }

    /**
     * Возвращает Readium Locator только для нашего Flow-якоря с разбираемым
     * значением. Любой другой якорь или повреждённое значение — `null`.
     */
    fun toReadium(locator: Locator): ReadiumLocator? {
        val anchor = locator.anchor as? PositionAnchor.Flow ?: return null
        if (anchor.scheme != SCHEME) return null
        return decode(anchor.value)
    }
}
