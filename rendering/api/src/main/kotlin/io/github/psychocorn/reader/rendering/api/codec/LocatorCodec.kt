package io.github.psychocorn.reader.rendering.api.codec

import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.PositionAnchor
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** Ошибка разбора сохранённого [Locator]. */
class LocatorFormatException(message: String, cause: Throwable? = null) :
    IllegalArgumentException(message, cause)

/**
 * Сериализация общего конверта позиции без знания формата и схемы движка.
 *
 * Кодек сохраняет [PositionAnchor.Flow.scheme] и [PositionAnchor.Flow.value]
 * как непрозрачные строки и не пытается их интерпретировать. Это формат
 * хранения общего слоя, а не формат позиции конкретного движка.
 */
object LocatorCodec {
    const val FORMAT_VERSION: Int = 1

    fun encode(locator: Locator): String = buildJsonObject {
        put("version", FORMAT_VERSION)
        put("documentId", locator.documentId.value)
        locator.progression?.let { put("progression", JsonPrimitive(it)) }
        putJsonObject("anchor") {
            when (val anchor = locator.anchor) {
                is PositionAnchor.Page -> {
                    put("type", "page")
                    put("pageIndex", anchor.pageIndex)
                    anchor.offsetY?.let { put("offsetY", JsonPrimitive(it)) }
                }

                is PositionAnchor.Flow -> {
                    put("type", "flow")
                    put("scheme", anchor.scheme)
                    anchor.sectionId?.let { put("sectionId", it) }
                    put("value", anchor.value)
                }
            }
        }
    }.toString()

    /**
     * Разбирает строку, созданную [encode]. При повреждённых данных,
     * неизвестной версии или неизвестном типе якоря выбрасывает
     * [LocatorFormatException], не подменяя позицию значением по умолчанию.
     */
    fun decode(encoded: String): Locator {
        try {
            val root = Json.parseToJsonElement(encoded) as? JsonObject
                ?: fail("Корень Locator должен быть JSON-объектом")
            if (root.int("version") != FORMAT_VERSION) {
                fail("Неподдерживаемая версия формата Locator")
            }
            val documentId = DocumentId(root.string("documentId"))
            val progression = root.optionalDouble("progression")
            val anchorObject = root["anchor"] as? JsonObject
                ?: fail("Поле anchor должно быть JSON-объектом")
            val anchor = when (anchorObject.string("type")) {
                "page" -> PositionAnchor.Page(
                    pageIndex = anchorObject.int("pageIndex"),
                    offsetY = anchorObject.optionalDouble("offsetY"),
                )

                "flow" -> PositionAnchor.Flow(
                    scheme = anchorObject.string("scheme"),
                    sectionId = anchorObject.optionalString("sectionId"),
                    value = anchorObject.string("value"),
                )

                else -> fail("Неизвестный тип якоря Locator")
            }
            return Locator(
                documentId = documentId,
                anchor = anchor,
                progression = progression,
            )
        } catch (error: LocatorFormatException) {
            throw error
        } catch (error: SerializationException) {
            throw LocatorFormatException("Повреждённый JSON Locator", error)
        } catch (error: IllegalArgumentException) {
            throw LocatorFormatException("Некорректные поля Locator", error)
        } catch (error: ClassCastException) {
            throw LocatorFormatException("Некорректные типы полей Locator", error)
        }
    }

    private fun JsonObject.string(key: String): String {
        val value = this[key] ?: fail("В Locator отсутствует поле $key")
        val primitive = value as? JsonPrimitive ?: fail("Поле $key должно быть строкой")
        if (!primitive.isString) fail("Поле $key должно быть строкой")
        return primitive.content
    }

    private fun JsonObject.optionalString(key: String): String? {
        if (!containsKey(key)) return null
        return string(key)
    }

    private fun JsonObject.int(key: String): Int {
        val value = this[key] ?: fail("В Locator отсутствует поле $key")
        val primitive = value as? JsonPrimitive ?: fail("Поле $key должно быть целым")
        if (primitive.isString) fail("Поле $key должно быть целым")
        return primitive.intOrNull ?: fail("Поле $key должно быть целым")
    }

    private fun JsonObject.optionalDouble(key: String): Double? {
        if (!containsKey(key)) return null
        val value = this[key] ?: fail("Поле $key не может быть null")
        val primitive = value as? JsonPrimitive ?: fail("Поле $key должно быть числом")
        if (primitive.isString) fail("Поле $key должно быть числом")
        val parsed = primitive.doubleOrNull ?: fail("Поле $key должно быть числом")
        if (!parsed.isFinite()) fail("Поле $key должно быть конечным числом")
        return parsed
    }

    private fun fail(message: String): Nothing = throw LocatorFormatException(message)
}
