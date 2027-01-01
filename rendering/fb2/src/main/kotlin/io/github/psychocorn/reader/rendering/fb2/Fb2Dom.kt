package io.github.psychocorn.reader.rendering.fb2

import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

/**
 * Пробельные символы, которые схлопывает JS-функция нормализации webflow
 * (`textContent.replace(/\s+/g, ' ').trim()`). Java/Kotlin `\s` не включает
 * NBSP и часть Unicode-пробелов, поэтому перечисляем их явно: текст блока
 * в модели обязан совпадать с текстом элемента после загрузки HTML в WebView.
 */
private val FLOW_WHITESPACE = Regex("[\\s\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF]+")

internal fun normalizeFlowText(text: String): String = text.replace(FLOW_WHITESPACE, " ").trim()

/**
 * Аналог DOM `textContent`: конкатенация текстовых узлов без разделителей,
 * которые добавляет `Element.text()` на границах блоков. Именно так webflow
 * считает длину и смещение блока.
 */
internal fun Element.rawTextContent(): String {
    val out = StringBuilder()
    appendRawText(this, out)
    return out.toString()
}

private fun appendRawText(node: Node, out: StringBuilder) {
    when (node) {
        is TextNode -> out.append(node.getWholeText())
        is Element -> for (child in node.childNodes()) appendRawText(child, out)
        else -> Unit
    }
}

/** Локальное имя тега без префикса пространства имён. */
internal fun Element.localName(): String = tagName().substringAfter(':')

/** Значение атрибута по локальному имени, в том числе `l:href`/`xml:id`. */
internal fun Element.attrByLocal(name: String): String? =
    attributes().firstOrNull { it.key.substringAfter(':').equals(name, ignoreCase = true) }?.value

/** Ссылка FB2: предпочитаем `l:href`, затем `href` и любой префиксованный `href`. */
internal fun Element.hrefAttr(): String? {
    val attrs = attributes()
    attrs.firstOrNull { it.key == "l:href" || it.key == "href" }?.let { return it.value }
    return attrs.firstOrNull { it.key.substringAfter(':').equals("href", ignoreCase = true) }?.value
}

internal fun Element.directChildren(localName: String): List<Element> =
    children().filter { it.localName().equals(localName, ignoreCase = true) }

internal fun Element.directChild(localName: String): Element? =
    children().firstOrNull { it.localName().equals(localName, ignoreCase = true) }
