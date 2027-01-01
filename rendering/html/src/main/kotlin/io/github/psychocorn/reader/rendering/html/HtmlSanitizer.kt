package io.github.psychocorn.reader.rendering.html

import io.github.psychocorn.reader.rendering.webflow.FlowBlock
import io.github.psychocorn.reader.rendering.webflow.FlowContentKind
import io.github.psychocorn.reader.rendering.webflow.FlowDocumentModel
import io.github.psychocorn.reader.rendering.webflow.FlowOptions
import io.github.psychocorn.reader.rendering.webflow.FlowTocEntry
import java.util.Locale
import org.jsoup.Jsoup
import org.jsoup.nodes.Comment
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.safety.Safelist

/**
 * Санитизация исходного HTML и построение модели общего WebView-потока.
 *
 * Исходный документ никогда не попадает в WebView: наружу отдаётся только
 * очищенный фрагмент тела, собранный заново jsoup. Опасные элементы
 * вырезаются целиком (вместе с содержимым), у остальных остаётся белый список
 * тегов/атрибутов. Ссылки и изображения дополнительно проверяются вручную:
 * `Safelist` без протоколов сам по себе пропустил бы `javascript:` и
 * относительные URL.
 *
 * Блоки: листовые логические единицы потока. Контейнеры (`div`, `section`,
 * списки, цитата с абзацами и т.п.) не размечаются; текст, оказавшийся
 * непосредственно в контейнере или рядом с вложенным блоком, оборачивается в
 * `p`. Поэтому `[data-flow-block]` в `htmlBody` идут строго 0..N-1 в порядке
 * документа и однозначно соответствуют `blocks`.
 */
internal object HtmlSanitizer {
    /** Максимальная длина одного `src` с data-картинкой (в символах). */
    const val MAX_IMAGE_DATA_URL_LENGTH: Int = 2 * 1024 * 1024

    /**
     * Возможности HTML-документа после санитизации: общий слой применяет всё,
     * что реально поддержано shell'ом (масштаб текста, темы, шрифт, интерлиньяж,
     * поля, выделение, внутренние ссылки). Поиск не реализован.
     */
    val FLOW_OPTIONS: FlowOptions = FlowOptions(
        textScale = true,
        theme = true,
        fontFamily = true,
        lineHeight = true,
        margins = true,
        selection = true,
        search = false,
        internalLinks = true,
    )

    private val REMOVED_TAGS: Array<String> = arrayOf(
        "script", "style", "iframe", "object", "embed", "form", "input", "button",
        "select", "textarea", "option", "optgroup", "datalist", "output", "progress", "meter",
        "meta", "link", "base", "title", "svg", "math", "template", "noscript",
        "video", "audio", "source", "track", "canvas", "frame", "frameset", "applet",
        "param", "portal", "xmp", "noembed", "noframes", "plaintext",
    )

    private val REMOVED_SELECTOR: String = REMOVED_TAGS.joinToString(", ")

    private val SAFE_TAGS: Array<String> = arrayOf(
        "h1", "h2", "h3", "h4", "h5", "h6",
        "p", "div", "span", "br", "hr", "blockquote", "pre", "code",
        "em", "strong", "b", "i", "u", "s", "strike", "sub", "sup", "small", "mark",
        "del", "ins", "q", "cite", "abbr", "kbd", "samp", "var", "time",
        "ruby", "rt", "rp", "bdi", "bdo", "wbr",
        "ul", "ol", "li", "dl", "dt", "dd",
        "table", "caption", "colgroup", "col", "thead", "tbody", "tfoot", "tr", "th", "td",
        "figure", "figcaption", "a", "img",
        "section", "article", "main", "header", "footer", "aside", "nav", "address",
    )

    private val SAFE_LIST: Safelist = Safelist()
        .addTags(*SAFE_TAGS)
        .addAttributes(":all", "id", "title", "lang", "dir")
        .addAttributes("a", "href")
        .addAttributes("img", "src", "alt")
        .addAttributes("ol", "start", "reversed", "type")
        .addAttributes("ul", "type")
        .addAttributes("li", "value")
        .addAttributes("td", "colspan", "rowspan")
        .addAttributes("th", "colspan", "rowspan", "scope")
        .addAttributes("col", "span")
        .addAttributes("colgroup", "span")
        .addAttributes("time", "datetime")

    private val HEADING_TAGS: Set<String> = setOf("h1", "h2", "h3", "h4", "h5", "h6")

    /** Блоки, которые всегда являются листовыми: их внутренности не размечаются. */
    private val ATOMIC_BLOCK_TAGS: Set<String> = setOf("p", "pre", "table") + HEADING_TAGS

    /** Блоки, которые становятся листовыми, только если внутри нет других блоков. */
    private val FLEXIBLE_BLOCK_TAGS: Set<String> = setOf(
        "li", "blockquote", "figure", "figcaption", "dt", "dd", "address",
    )

    /** Контейнеры: сами не размечаются, только их дочерние блоки/текстовые серии. */
    private val CONTAINER_TAGS: Set<String> = setOf(
        "div", "section", "article", "main", "header", "footer", "aside", "nav",
        "ul", "ol", "dl", "tr", "thead", "tbody", "tfoot", "td", "th", "caption", "colgroup",
    )

    private val BLOCK_LEVEL_TAGS: Set<String> =
        ATOMIC_BLOCK_TAGS + FLEXIBLE_BLOCK_TAGS + CONTAINER_TAGS + "hr"
    private val BLOCK_LEVEL_SELECTOR: String = BLOCK_LEVEL_TAGS.joinToString(", ")

    private val DATA_IMAGE = Regex(
        """^data:image/(png|jpeg|gif|webp);base64,([A-Za-z0-9+/=\s]+)$""",
        RegexOption.IGNORE_CASE,
    )

    // Классы пробельных символов как в JavaScript-нормализации webflow.js:
    // Java/Kotlin \s не включает NBSP и прочие Unicode-пробелы, а JS \s включает.
    private val WHITESPACE = Regex(
        "[\\s\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF]+",
    )

    /**
     * Разбирает исходную HTML-строку и возвращает готовую модель потока.
     *
     * [fallbackTitle] используется, если в документе нет непустого `<title>`
     * (движок передаёт `source.descriptor.displayName`).
     */
    fun sanitize(html: String, fallbackTitle: String? = null): FlowDocumentModel {
        val document = Jsoup.parse(html)
        document.outputSettings().prettyPrint(false).charset(Charsets.UTF_8)

        val extractedTitle = extractTitle(document)
        val fallback = fallbackTitle?.trim().orEmpty()
        val title: String? = extractedTitle.ifBlank { fallback }.takeIf { it.isNotBlank() }
        val authors = extractAuthors(document)

        val body = document.body()
        body.select(REMOVED_SELECTOR).remove()
        removeComments(body)
        stripForbiddenAttributes(body)

        val cleaned = Jsoup.clean(body.html(), "", SAFE_LIST, outputSettings())
        val cleanDocument = Jsoup.parseBodyFragment(cleaned, "")
        cleanDocument.outputSettings().prettyPrint(false).charset(Charsets.UTF_8)
        val cleanBody = cleanDocument.body()

        filterLinks(cleanBody)
        filterImages(cleanBody)

        val blockElements = ArrayList<Element>()
        normalizeContainer(cleanBody, blockElements)

        val usedIds = HashSet<String>()
        for (element in cleanBody.allElements) {
            if (element === cleanBody) continue
            if (element.hasAttr("id")) {
                val base = sanitizeId(element.attr("id"))
                if (base.isEmpty()) {
                    element.removeAttr("id")
                } else {
                    element.attr("id", uniqueId(base, usedIds))
                }
            }
        }

        val blocks = ArrayList<FlowBlock>(blockElements.size)
        var generatedIdCounter = 0
        for ((index, element) in blockElements.withIndex()) {
            if (element.normalName() in HEADING_TAGS && !element.hasAttr("id")) {
                var generated: String
                do {
                    generatedIdCounter += 1
                    generated = "section-$generatedIdCounter"
                } while (!usedIds.add(generated))
                element.attr("id", generated)
            }
            val text = normalizeText(rawTextContent(element))
            val id = element.id().ifEmpty { "block-$index" }
            blocks.add(FlowBlock(id = id, text = text))
        }

        val toc = buildToc(blockElements, blocks)
        val htmlBody: String
        if (blocks.isEmpty()) {
            val empty = Element(org.jsoup.parser.Tag.valueOf("p"), "").attr("data-flow-block", "0")
            cleanBody.appendChild(empty)
            blocks.add(FlowBlock(id = "block-0", text = ""))
            htmlBody = cleanBody.html()
        } else {
            blockElements.forEachIndexed { index, element ->
                element.attr("data-flow-block", index.toString())
            }
            htmlBody = cleanBody.html()
        }

        return FlowDocumentModel(
            kind = FlowContentKind.HTML,
            blocks = blocks,
            htmlBody = htmlBody,
            toc = toc,
            title = title,
            authors = authors,
            options = FLOW_OPTIONS,
        )
    }

    // ----- заголовок и авторы (до санитизации) -----

    private fun extractTitle(document: Document): String {
        val titleElement = document.selectFirst("title") ?: return ""
        return normalizeText(titleElement.text())
    }

    private fun extractAuthors(document: Document): List<String> {
        val authors = LinkedHashSet<String>()
        for (meta in document.select("meta[name]")) {
            if (!meta.attr("name").trim().equals("author", ignoreCase = true)) continue
            val author = normalizeText(meta.attr("content"))
            if (author.isNotEmpty()) authors.add(author)
        }
        return authors.toList()
    }

    // ----- очистка -----

    private fun outputSettings(): Document.OutputSettings = Document.OutputSettings()
        .prettyPrint(false)
        .charset(Charsets.UTF_8)

    private fun removeComments(node: Node) {
        for (child in node.childNodes().toList()) {
            if (child is Comment) {
                child.remove()
            } else {
                removeComments(child)
            }
        }
    }

    private fun stripForbiddenAttributes(body: Element) {
        for (element in body.allElements) {
            for (attribute in element.attributes().asList()) {
                val key = attribute.key
                if (key.equals("style", ignoreCase = true) ||
                    key.equals("class", ignoreCase = true) ||
                    key.startsWith("on", ignoreCase = true)
                ) {
                    element.removeAttr(key)
                }
            }
        }
    }

    private fun filterLinks(body: Element) {
        for (anchor in body.select("a").toList()) {
            if (!anchor.hasAttr("href")) {
                replaceAnchorWithSpan(anchor)
                continue
            }
            val href = anchor.attr("href")
            if (isSafeHref(href)) {
                anchor.attr("href", href.trim())
            } else {
                replaceAnchorWithSpan(anchor)
            }
        }
    }

    /**
     * Ссылка без разрешённого href остаётся обычным текстом, но `id` (и
     * прочие безопасные атрибуты) сохраняются на `span`: иначе якорь-цель
     * `<a id="...">` перестал бы работать для внутренних ссылок.
     */
    private fun replaceAnchorWithSpan(anchor: Element) {
        val span = Element(org.jsoup.parser.Tag.valueOf("span"), "")
        for (attribute in anchor.attributes().asList()) {
            if (attribute.key.equals("href", ignoreCase = true)) continue
            span.attr(attribute.key, attribute.value)
        }
        for (child in anchor.childNodes().toList()) span.appendChild(child)
        anchor.replaceWith(span)
    }

    /**
     * Разрешены только `#fragment`, `http://`, `https://` и `mailto:`.
     * Перед проверкой из строки удаляются пробелы и управляющие символы:
     * браузеры игнорируют их внутри схемы (`java\nscript:`), и такой обход
     * не должен проходить. Относительные, protocol-relative и прочие схемы
     * (`javascript:`, `data:`, `file:`, `blob:` и т.д.) не допускаются.
     */
    private fun isSafeHref(raw: String): Boolean {
        val value = raw.trim()
        if (value.isEmpty()) return false
        if (value.startsWith("#")) return true
        val probe = buildString {
            for (character in value) {
                if (character.code <= 0x20 || character.code == 0x7F || character.isWhitespace()) continue
                append(character)
            }
        }.lowercase(Locale.ROOT)
        return when {
            probe.startsWith("http://") -> probe.length > "http://".length
            probe.startsWith("https://") -> probe.length > "https://".length
            probe.startsWith("mailto:") -> probe.length > "mailto:".length
            else -> false
        }
    }

    /**
     * Изображения: только встроенные data-URL растровых форматов
     * (png/jpeg/gif/webp) в base64. Внешние, относительные, `file:`, `blob:`,
     * `data:image/svg+xml` и слишком большие data-URL удаляются вместе с тегом.
     */
    private fun filterImages(body: Element) {
        for (image in body.select("img").toList()) {
            val source = image.attr("src").trim()
            val match = DATA_IMAGE.matchEntire(source)
            if (match == null) {
                image.remove()
                continue
            }
            val payload = match.groupValues[2]
            val payloadLength = payload.count { !it.isWhitespace() }
            if (payloadLength == 0 || source.length > MAX_IMAGE_DATA_URL_LENGTH) {
                image.remove()
                continue
            }
            image.attr("src", source)
        }
    }

    // ----- блоки -----

    /**
     * Перестраивает содержимое контейнера: серии инлайновых узлов становятся
     * `p`, вложенные контейнеры обрабатываются рекурсивно, листовые блоки
     * попадают в [blocks] в порядке документа.
     */
    private fun normalizeContainer(container: Element, blocks: MutableList<Element>) {
        val oldChildren = container.childNodes().toList()
        container.empty()
        val newChildren = ArrayList<Node>()
        val inlineRun = ArrayList<Node>()

        fun isWhitespaceOnlyRun(): Boolean = inlineRun.all { node ->
            node is TextNode && normalizeText(node.wholeText).isEmpty()
        }

        fun flushRun() {
            if (inlineRun.isEmpty()) return
            if (isWhitespaceOnlyRun()) {
                inlineRun.clear()
                return
            }
            val paragraph = Element(org.jsoup.parser.Tag.valueOf("p"), "")
            for (node in inlineRun) paragraph.appendChild(node)
            inlineRun.clear()
            newChildren.add(paragraph)
            blocks.add(paragraph)
        }

        fun handle(node: Node) {
            when (node) {
                is TextNode -> inlineRun.add(node)
                is Element -> {
                    val tag = node.normalName()
                    when {
                        tag == "hr" -> {
                            flushRun()
                            newChildren.add(node)
                        }

                        tag in ATOMIC_BLOCK_TAGS -> {
                            flushRun()
                            newChildren.add(node)
                            blocks.add(node)
                        }

                        tag in FLEXIBLE_BLOCK_TAGS -> {
                            flushRun()
                            if (hasBlockLevelDescendant(node)) {
                                normalizeContainer(node, blocks)
                                newChildren.add(node)
                            } else {
                                newChildren.add(node)
                                blocks.add(node)
                            }
                        }

                        tag in CONTAINER_TAGS -> {
                            flushRun()
                            normalizeContainer(node, blocks)
                            newChildren.add(node)
                        }

                        // Инлайновый элемент (span, a, em...), внутри которого
                        // оказался блочный элемент: сохраняем обёртку, но
                        // содержимое раскладываем как контейнер.
                        hasBlockLevelDescendant(node) -> {
                            flushRun()
                            normalizeContainer(node, blocks)
                            newChildren.add(node)
                        }

                        else -> inlineRun.add(node)
                    }
                }

                else -> Unit
            }
        }

        for (child in oldChildren) handle(child)
        flushRun()
        for (child in newChildren) container.appendChild(child)
    }

    private fun hasBlockLevelDescendant(element: Element): Boolean =
        element.select(BLOCK_LEVEL_SELECTOR).any { it !== element }

    /** Нормализация текста, совпадающая с `normalize(textContent)` в webflow.js. */
    private fun normalizeText(raw: String): String = WHITESPACE.replace(raw, " ").trim()

    /**
     * `textContent` в терминах DOM: конкатенация текстовых узлов без
     * добавления пробелов за `<br>`/блочные теги (в отличие от `Element.text()`).
     */
    private fun rawTextContent(element: Element): String {
        val builder = StringBuilder()
        fun visit(node: Node) {
            when (node) {
                is TextNode -> builder.append(node.wholeText)
                is Element -> for (child in node.childNodes()) visit(child)
            }
        }
        visit(element)
        return builder.toString()
    }

    // ----- id и оглавление -----

    private fun sanitizeId(raw: String): String {
        val builder = StringBuilder(raw.trim().length)
        for (character in raw.trim()) {
            when {
                character.isWhitespace() || character.isISOControl() -> builder.append('-')
                else -> builder.append(character)
            }
        }
        return builder.toString().trim('-').take(256)
    }

    private fun uniqueId(base: String, used: MutableSet<String>): String {
        if (used.add(base)) return base
        var suffix = 2
        while (true) {
            val candidate = "$base-$suffix"
            if (used.add(candidate)) return candidate
            suffix += 1
        }
    }

    private fun buildToc(blockElements: List<Element>, blocks: List<FlowBlock>): List<FlowTocEntry> {
        val roots = ArrayList<TocNode>()
        val stack = ArrayDeque<TocNode>()
        for ((index, element) in blockElements.withIndex()) {
            val tag = element.normalName()
            if (tag !in HEADING_TAGS) continue
            val title = blocks[index].text
            if (title.isEmpty()) continue
            val id = element.id()
            if (id.isEmpty()) continue
            val level = tag.removePrefix("h").toIntOrNull() ?: continue
            val node = TocNode(level, id, title, index)
            while (stack.isNotEmpty() && stack.last().level >= level) stack.removeLast()
            if (stack.isEmpty()) roots.add(node) else stack.last().children.add(node)
            stack.addLast(node)
        }
        return roots.map { it.freeze() }
    }

    private class TocNode(
        val level: Int,
        val id: String,
        val title: String,
        val blockIndex: Int,
    ) {
        val children: MutableList<TocNode> = ArrayList()

        fun freeze(): FlowTocEntry = FlowTocEntry(
            id = id,
            title = title,
            blockIndex = blockIndex,
            charOffset = 0,
            children = children.map { it.freeze() },
        )
    }
}
