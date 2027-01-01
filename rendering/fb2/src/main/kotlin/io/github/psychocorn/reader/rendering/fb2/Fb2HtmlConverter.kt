package io.github.psychocorn.reader.rendering.fb2

import io.github.psychocorn.reader.rendering.webflow.FlowBlock
import io.github.psychocorn.reader.rendering.webflow.FlowContentKind
import io.github.psychocorn.reader.rendering.webflow.FlowDocumentModel
import io.github.psychocorn.reader.rendering.webflow.FlowOptions
import io.github.psychocorn.reader.rendering.webflow.FlowTocEntry
import java.net.URI
import java.net.URISyntaxException
import java.util.Base64
import org.jsoup.nodes.DataNode
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Entities
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

/**
 * Возможности FB2-рендеринга, честно подтверждённые общим webflow.
 *
 * Текстовая версия — готовый HTML, поэтому доступны масштаб текста, тема,
 * семейство шрифта, межстрочный интервал, поля, выделение и внутренние
 * ссылки. Поиск в webflow не реализован — `false`.
 */
internal val FB2_FLOW_OPTIONS: FlowOptions = FlowOptions(
    textScale = true,
    theme = true,
    fontFamily = true,
    lineHeight = true,
    margins = true,
    selection = true,
    search = false,
    internalLinks = true,
    stepChars = 900,
)

/**
 * Конвертер FictionBook 2 в очищенный HTML + логические блоки + оглавление.
 *
 * HTML строится с нуля из белого списка тегов и атрибутов, а не фильтруется
 * после сериализации: текст и атрибуты источника никогда не попадают в
 * разметку без экранирования jsoup. Опасные элементы (`script`, `style`,
 * `iframe`, `object`, `embed`, `svg`, формы и т.п.) отбрасываются целиком
 * вместе с содержимым, неизвестные безопасные обёртки разворачиваются.
 *
 * Блоки (`data-flow-block`) — только листовые элементы: заголовки секций,
 * абзацы, подзаголовки, строки стихов, авторы/даты, пустые строки, таблицы
 * и отдельные изображения. Контейнеры секций, эпиграфов, цитат и строф
 * разметку блока не получают, поэтому дублей текста нет.
 *
 * Тела `<body name="notes">`/`comments` и прочие именованные тела
 * рендерятся после основного с собственным заголовком («Примечания»,
 * «Комментарии» или имя тела) и рабочими якорями `id` секций: ссылки
 * `<a l:href="#note1">` ведут на соответствующие примечания.
 */
internal class Fb2HtmlConverter(
    private val bodies: List<Element>,
    binaries: Map<String, Element>,
) {
    private val output: Document = Document("")
    private val root: Element = Element("body")
    private val blocksMutable: MutableList<FlowBlock> = ArrayList()
    private val tocRoots: MutableList<MutableToc> = ArrayList()
    private val usedHtmlIds: MutableSet<String> = HashSet()
    private val usedTocIds: MutableSet<String> = HashSet()
    private val images: Fb2ImageStore = Fb2ImageStore(binaries)
    private var generatedTocCounter: Int = 0
    private var generatedExtraCounter: Int = 0

    fun convert(title: String?, authors: List<String>): FlowDocumentModel {
        output.appendChild(root)
        output.outputSettings()
            .prettyPrint(false)
            .syntax(Document.OutputSettings.Syntax.html)
            .charset(Charsets.UTF_8)
            .escapeMode(Entities.EscapeMode.base)
        root.appendChild(styleElement())

        val mainBody = bodies.firstOrNull { it.attrByLocal("name").isNullOrBlank() }
        val ordered = if (mainBody != null) listOf(mainBody) + bodies.filter { it !== mainBody } else bodies
        for (body in ordered) {
            if (body === mainBody) renderMainBody(body) else renderAdditionalBody(body)
        }

        return FlowDocumentModel(
            kind = FlowContentKind.HTML,
            blocks = blocksMutable.toList(),
            htmlBody = root.html(),
            toc = tocRoots.map { it.freeze() },
            title = title,
            authors = authors,
            options = FB2_FLOW_OPTIONS,
        )
    }

    // ----- тела книги -----

    private fun renderMainBody(source: Element) {
        val container = Element("section")
            .attr("class", "fb2-body")
            .attr("data-fb2-body", "main")
        claimSourceHtmlId(source.attrByLocal("id"))?.let { container.id(it) }
        root.appendChild(container)
        for (child in source.children()) {
            when (child.localName()) {
                "section" -> renderSection(child, 1, container, tocRoots)
                "title" -> renderSectionTitle(child, 1, container, tocRoots, null)
                else -> renderBlock(child, container, 1, tocRoots)
            }
        }
    }

    private fun renderAdditionalBody(source: Element) {
        if (!hasRenderableContent(source)) return
        val rawName = source.attrByLocal("name")?.trim().orEmpty()
        val headingText = when (rawName.lowercase()) {
            "notes" -> "Примечания"
            "comments" -> "Комментарии"
            "" -> "Дополнительный раздел"
            else -> normalizeFlowText(rawName).ifEmpty { "Дополнительный раздел" }
        }
        val container = Element("section").attr("class", "fb2-body fb2-extra-body")
        if (rawName.isNotEmpty()) container.attr("data-fb2-body", rawName)
        claimSourceHtmlId(source.attrByLocal("id"))?.let { container.id(it) }
        root.appendChild(container)

        val heading = Element("h1").attr("class", "fb2-body-title")
        val headingId = claimGeneratedHtmlId(
            when (rawName.lowercase()) {
                "notes" -> "fb2-body-notes"
                "comments" -> "fb2-body-comments"
                else -> "fb2-body-extra-${++generatedExtraCounter}"
            },
        )
        heading.id(headingId)
        heading.appendText(headingText)
        val headingIndex = appendBlock(heading, container, allowEmpty = false) ?: return
        val tocNode = MutableToc(tocId(headingId), headingText, headingIndex)
        tocRoots += tocNode

        for (child in source.children()) {
            when (child.localName()) {
                "section" -> renderSection(child, 2, container, tocNode.children)
                "title" -> renderSectionTitle(child, 2, container, tocNode.children, null)
                else -> renderBlock(child, container, 2, tocNode.children)
            }
        }
    }

    private fun hasRenderableContent(source: Element): Boolean =
        source.text().isNotBlank() || source.select("image, empty-line, table").isNotEmpty()

    // ----- секции и заголовки -----

    private fun renderSection(
        source: Element,
        depth: Int,
        parent: Element,
        tocParent: MutableList<MutableToc>,
    ) {
        val container = Element("section").attr("class", "fb2-section")
        val sectionId = claimSourceHtmlId(source.attrByLocal("id"))
        if (sectionId != null) container.id(sectionId)
        parent.appendChild(container)

        var childToc: MutableList<MutableToc> = tocParent
        for (child in source.children()) {
            when (child.localName()) {
                "title" -> {
                    val node = renderSectionTitle(child, depth, container, tocParent, sectionId)
                    if (node != null) childToc = node.children
                }
                "section" -> renderSection(child, depth + 1, container, childToc)
                else -> renderBlock(child, container, depth, childToc)
            }
        }
    }

    /**
     * `<title>` секции (или тела) → `h1..h6` по вложенности. Заголовок без
     * текста не попадает в оглавление; заголовок только с изображением
     * остаётся блоком, но не записью оглавления.
     */
    private fun renderSectionTitle(
        title: Element,
        depth: Int,
        parent: Element,
        tocParent: MutableList<MutableToc>,
        sectionHtmlId: String?,
    ): MutableToc? {
        val heading = Element(headingTag(depth)).attr("class", "fb2-heading")
        val titleId = claimSourceHtmlId(title.attrByLocal("id"))
        if (titleId != null) heading.id(titleId)
        appendTitleContent(title, heading)
        val text = normalizeFlowText(heading.rawTextContent())
        if (text.isEmpty() && !hasImage(heading)) return null
        val index = appendBlock(heading, parent, allowEmpty = false) ?: return null
        if (text.isEmpty()) return null
        val node = MutableToc(tocId(titleId ?: sectionHtmlId), text, index)
        tocParent += node
        return node
    }

    private fun renderTitledBlock(source: Element, parent: Element, cssClass: String) {
        val paragraph = Element("p").attr("class", cssClass)
        claimSourceHtmlId(source.attrByLocal("id"))?.let { paragraph.id(it) }
        appendTitleContent(source, paragraph)
        appendBlock(paragraph, parent, allowEmpty = false)
    }

    /** Содержимое `<title>`: его `<p>` разворачиваются в строку заголовка через пробел. */
    private fun appendTitleContent(title: Element, target: Element) {
        for (node in title.childNodes()) {
            when (node) {
                is TextNode -> target.appendText(node.getWholeText())
                is Element -> {
                    val name = node.localName()
                    if (name in DANGEROUS_TAGS) continue
                    when (name) {
                        "p", "subtitle" -> {
                            appendInlineContent(node, target)
                            target.appendText(" ")
                        }
                        else -> appendInlineNode(node, target)
                    }
                }
                else -> Unit
            }
        }
    }

    // ----- блочные элементы -----

    private fun renderBlock(
        source: Element,
        container: Element,
        depth: Int,
        tocParent: MutableList<MutableToc>,
    ) {
        when (source.localName()) {
            "p" -> renderParagraph(source, container, null)
            "subtitle" -> renderParagraph(source, container, "fb2-subtitle")
            "text-author" -> renderParagraph(source, container, "fb2-text-author")
            "date" -> renderParagraph(source, container, "fb2-date")
            "v" -> renderParagraph(source, container, "fb2-verse")
            "empty-line" -> renderEmptyLine(source, container)
            "epigraph" -> renderEpigraph(source, container, depth, tocParent)
            "cite" -> renderCite(source, container, depth, tocParent)
            "poem" -> renderPoem(source, container, depth, tocParent)
            "stanza" -> renderStanza(source, container, depth, tocParent)
            "table" -> renderTable(source, container)
            "image" -> renderStandaloneImage(source, container)
            "title" -> renderSectionTitle(source, depth, container, tocParent, null)
            "section" -> renderSection(source, depth + 1, container, tocParent)
            in DANGEROUS_TAGS -> Unit
            else -> renderUnknownBlock(source, container, depth, tocParent)
        }
    }

    private fun renderParagraph(source: Element, container: Element, cssClass: String?) {
        val paragraph = Element("p")
        if (cssClass != null) paragraph.attr("class", cssClass)
        claimSourceHtmlId(source.attrByLocal("id"))?.let { paragraph.id(it) }
        appendInlineContent(source, paragraph)
        appendBlock(paragraph, container, allowEmpty = false)
    }

    private fun renderEmptyLine(source: Element, container: Element) {
        val empty = Element("div")
            .attr("class", "fb2-empty-line")
            .attr("aria-hidden", "true")
        claimSourceHtmlId(source.attrByLocal("id"))?.let { empty.id(it) }
        appendBlock(empty, container, allowEmpty = true)
    }

    private fun renderEpigraph(
        source: Element,
        container: Element,
        depth: Int,
        tocParent: MutableList<MutableToc>,
    ) {
        val quote = Element("blockquote").attr("class", "fb2-epigraph")
        claimSourceHtmlId(source.attrByLocal("id"))?.let { quote.id(it) }
        container.appendChild(quote)
        for (child in source.children()) {
            when (child.localName()) {
                "p" -> renderParagraph(child, quote, null)
                "subtitle" -> renderParagraph(child, quote, "fb2-subtitle")
                "poem" -> renderPoem(child, quote, depth, tocParent)
                "cite" -> renderCite(child, quote, depth, tocParent)
                "text-author" -> renderParagraph(child, quote, "fb2-text-author")
                "date" -> renderParagraph(child, quote, "fb2-date")
                "empty-line" -> renderEmptyLine(child, quote)
                "image" -> renderStandaloneImage(child, quote)
                "table" -> renderTable(child, quote)
                in DANGEROUS_TAGS -> Unit
                else -> renderUnknownBlock(child, quote, depth, tocParent)
            }
        }
    }

    private fun renderCite(
        source: Element,
        container: Element,
        depth: Int,
        tocParent: MutableList<MutableToc>,
    ) {
        val quote = Element("blockquote").attr("class", "fb2-cite")
        claimSourceHtmlId(source.attrByLocal("id"))?.let { quote.id(it) }
        container.appendChild(quote)
        for (child in source.children()) {
            when (child.localName()) {
                "p" -> renderParagraph(child, quote, null)
                "subtitle" -> renderParagraph(child, quote, "fb2-subtitle")
                "poem" -> renderPoem(child, quote, depth, tocParent)
                "epigraph" -> renderEpigraph(child, quote, depth, tocParent)
                "text-author" -> renderParagraph(child, quote, "fb2-text-author")
                "date" -> renderParagraph(child, quote, "fb2-date")
                "empty-line" -> renderEmptyLine(child, quote)
                "image" -> renderStandaloneImage(child, quote)
                "table" -> renderTable(child, quote)
                in DANGEROUS_TAGS -> Unit
                else -> renderUnknownBlock(child, quote, depth, tocParent)
            }
        }
    }

    private fun renderPoem(
        source: Element,
        container: Element,
        depth: Int,
        tocParent: MutableList<MutableToc>,
    ) {
        val poem = Element("div").attr("class", "fb2-poem")
        claimSourceHtmlId(source.attrByLocal("id"))?.let { poem.id(it) }
        container.appendChild(poem)
        for (child in source.children()) {
            when (child.localName()) {
                "title" -> renderTitledBlock(child, poem, "fb2-poem-title")
                "epigraph" -> renderEpigraph(child, poem, depth, tocParent)
                "cite" -> renderCite(child, poem, depth, tocParent)
                "stanza" -> renderStanza(child, poem, depth, tocParent)
                "v" -> renderParagraph(child, poem, "fb2-verse")
                "subtitle" -> renderParagraph(child, poem, "fb2-subtitle")
                "text-author" -> renderParagraph(child, poem, "fb2-text-author")
                "date" -> renderParagraph(child, poem, "fb2-date")
                "empty-line" -> renderEmptyLine(child, poem)
                "image" -> renderStandaloneImage(child, poem)
                "table" -> renderTable(child, poem)
                in DANGEROUS_TAGS -> Unit
                else -> renderUnknownBlock(child, poem, depth, tocParent)
            }
        }
    }

    private fun renderStanza(
        source: Element,
        container: Element,
        depth: Int,
        tocParent: MutableList<MutableToc>,
    ) {
        val stanza = Element("div").attr("class", "fb2-stanza")
        claimSourceHtmlId(source.attrByLocal("id"))?.let { stanza.id(it) }
        container.appendChild(stanza)
        for (child in source.children()) {
            when (child.localName()) {
                "title" -> renderTitledBlock(child, stanza, "fb2-poem-title")
                "v" -> renderParagraph(child, stanza, "fb2-verse")
                "subtitle" -> renderParagraph(child, stanza, "fb2-subtitle")
                "text-author" -> renderParagraph(child, stanza, "fb2-text-author")
                "date" -> renderParagraph(child, stanza, "fb2-date")
                "empty-line" -> renderEmptyLine(child, stanza)
                "image" -> renderStandaloneImage(child, stanza)
                "epigraph" -> renderEpigraph(child, stanza, depth, tocParent)
                "cite" -> renderCite(child, stanza, depth, tocParent)
                "table" -> renderTable(child, stanza)
                in DANGEROUS_TAGS -> Unit
                else -> renderUnknownBlock(child, stanza, depth, tocParent)
            }
        }
    }

    private fun renderTable(source: Element, container: Element) {
        val table = Element("table").attr("class", "fb2-table")
        claimSourceHtmlId(source.attrByLocal("id"))?.let { table.id(it) }
        for (child in source.children()) {
            when (child.localName()) {
                "tr" -> appendRow(child, table)
                "thead", "tbody", "tfoot" -> {
                    for (nested in child.children()) {
                        if (nested.localName() == "tr") appendRow(nested, table)
                    }
                }
                else -> Unit
            }
        }
        if (table.select("tr").isEmpty()) return
        appendBlock(table, container, allowEmpty = true)
    }

    private fun appendRow(source: Element, table: Element) {
        val row = Element("tr")
        claimSourceHtmlId(source.attrByLocal("id"))?.let { row.id(it) }
        for (cell in source.children()) {
            val name = cell.localName()
            if (name != "td" && name != "th") continue
            row.appendChild(buildCell(cell, name))
            // Пробел между ячейками делает textContent таблицы читаемым; это
            // обычный пробельный текстовый узел, браузер сохраняет его в tr.
            row.appendText(" ")
        }
        if (row.childNodeSize() > 0) table.appendChild(row)
    }

    private fun buildCell(source: Element, tag: String): Element {
        val cell = Element(tag)
        claimSourceHtmlId(source.attrByLocal("id"))?.let { cell.id(it) }
        source.attrByLocal("colspan")?.trim()?.toIntOrNull()?.let {
            if (it in 1..100) cell.attr("colspan", it.toString())
        }
        source.attrByLocal("rowspan")?.trim()?.toIntOrNull()?.let {
            if (it in 1..100) cell.attr("rowspan", it.toString())
        }
        source.attrByLocal("align")?.trim()?.lowercase()?.takeIf { it in TABLE_ALIGN }?.let {
            cell.attr("align", it)
        }
        source.attrByLocal("valign")?.trim()?.lowercase()?.takeIf { it in TABLE_VALIGN }?.let {
            cell.attr("valign", it)
        }
        for (node in source.childNodes()) {
            when (node) {
                is TextNode -> cell.appendText(node.getWholeText())
                is Element -> when (node.localName()) {
                    "p" -> {
                        val paragraph = Element("p")
                        appendInlineContent(node, paragraph)
                        cell.appendChild(paragraph)
                        // Абзацы ячейки не должны «склеиваться» в textContent.
                        cell.appendText(" ")
                    }
                    "image" -> appendImage(node, cell)
                    "empty-line" -> cell.appendChild(Element("br"))
                    in DANGEROUS_TAGS -> Unit
                    else -> appendInlineNode(node, cell)
                }
                else -> Unit
            }
        }
        return cell
    }

    private fun renderStandaloneImage(source: Element, container: Element) {
        val paragraph = Element("p").attr("class", "fb2-image-block")
        appendImage(source, paragraph)
        if (!hasImage(paragraph)) return
        appendBlock(paragraph, container, allowEmpty = false)
    }

    private fun renderUnknownBlock(
        source: Element,
        container: Element,
        depth: Int,
        tocParent: MutableList<MutableToc>,
    ) {
        if (source.localName() in DANGEROUS_TAGS) return
        val hasBlockChildren = source.children().any { it.localName() in BLOCK_ELEMENTS }
        if (!hasBlockChildren) {
            renderParagraph(source, container, null)
            return
        }
        for (child in source.children()) {
            when (child.localName()) {
                "section" -> renderSection(child, depth + 1, container, tocParent)
                else -> renderBlock(child, container, depth, tocParent)
            }
        }
    }

    // ----- встроенное содержимое -----

    private fun appendInlineContent(source: Element, target: Element) {
        for (node in source.childNodes()) appendInlineNode(node, target)
    }

    private fun appendInlineNode(node: Node, target: Element) {
        when (node) {
            is TextNode -> target.appendText(node.getWholeText())
            is Element -> {
                val name = node.localName()
                if (name in DANGEROUS_TAGS) return
                when (name) {
                    "emphasis" -> appendInlineWrapper(node, target, "em")
                    "strong" -> appendInlineWrapper(node, target, "strong")
                    "strikethrough" -> appendInlineWrapper(node, target, "s")
                    "code" -> appendInlineWrapper(node, target, "code")
                    "sup" -> appendInlineWrapper(node, target, "sup")
                    "sub" -> appendInlineWrapper(node, target, "sub")
                    "a" -> appendLink(node, target)
                    "image" -> appendImage(node, target)
                    "br" -> target.appendChild(Element("br"))
                    else -> appendInlineContent(node, target)
                }
            }
            else -> Unit
        }
    }

    private fun appendInlineWrapper(source: Element, target: Element, tag: String) {
        val wrapper = Element(tag)
        target.appendChild(wrapper)
        appendInlineContent(source, wrapper)
    }

    private fun appendLink(source: Element, target: Element) {
        val href = safeHref(source.hrefAttr())
        if (href == null) {
            appendInlineContent(source, target)
            return
        }
        val link = Element("a").attr("href", href)
        if (!href.startsWith("#")) link.attr("rel", "noopener noreferrer")
        appendInlineContent(source, link)
        if (link.childNodeSize() == 0) return
        if (normalizeFlowText(link.rawTextContent()).isEmpty() && !hasImage(link) && link.select("br").isEmpty()) return
        claimSourceHtmlId(source.attrByLocal("id"))?.let { link.id(it) }
        target.appendChild(link)
    }

    private fun appendImage(source: Element, target: Element) {
        val href = source.hrefAttr()?.trim() ?: return
        if (!href.startsWith("#")) return
        val binaryId = href.substring(1).trim()
        if (binaryId.isEmpty() || binaryId.length > 256) return
        val dataUri = images.resolve(binaryId) ?: return
        val alt = source.attrByLocal("alt")?.let(::normalizeFlowText)?.take(200).orEmpty()
        val image = Element("img")
            .attr("src", dataUri)
            .attr("alt", alt)
            .attr("class", "fb2-image")
        claimSourceHtmlId(source.attrByLocal("id"))?.let { image.id(it) }
        target.appendChild(image)
    }

    /**
     * Допустимые ссылки:
     * - внутренние `#id` (без пробелов/управляющих символов);
     * - внешние только `http://`, `https://`, `mailto:`.
     *
     * `javascript:`, `data:`, `file:`, относительные URL и прочее не дают
     * атрибута `href` — остаётся только текст ссылки.
     */
    private fun safeHref(rawValue: String?): String? {
        val raw = rawValue?.trim() ?: return null
        if (raw.isEmpty() || raw.length > 2048) return null
        if (raw.any { it.isWhitespace() || it.isISOControl() }) return null
        if (raw.startsWith("#")) {
            return if (isValidFragmentId(raw.substring(1))) raw else null
        }
        val lower = raw.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://") && !lower.startsWith("mailto:")) {
            return null
        }
        return try {
            val uri = URI(raw)
            val scheme = uri.scheme?.lowercase()
            val accepted = when (scheme) {
                "http", "https" -> !uri.host.isNullOrBlank()
                "mailto" -> !uri.schemeSpecificPart.isNullOrBlank()
                else -> false
            }
            if (accepted) raw else null
        } catch (_: URISyntaxException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    // ----- блоки, id и оглавление -----

    private fun appendBlock(element: Element, container: Element, allowEmpty: Boolean): Int? {
        val text = normalizeFlowText(element.rawTextContent())
        if (text.isEmpty() && !allowEmpty && !hasImage(element)) return null
        val index = blocksMutable.size
        element.attr("data-flow-block", index.toString())
        container.appendChild(element)
        val hint = element.id().takeIf { it.isNotEmpty() } ?: "fb2-block-$index"
        blocksMutable += FlowBlock(hint, text)
        return index
    }

    private fun hasImage(element: Element): Boolean = element.getElementsByTag("img").isNotEmpty()

    private fun headingTag(depth: Int): String = "h${depth.coerceIn(1, 6)}"

    private fun isValidFragmentId(id: String): Boolean =
        id.isNotEmpty() && id.length <= 512 && id.none { it.isWhitespace() || it.isISOControl() }

    /** Уникальный id для HTML-элемента из исходника; дубликат не попадает в вывод. */
    private fun claimSourceHtmlId(rawValue: String?): String? {
        val id = rawValue?.trim() ?: return null
        if (!isValidFragmentId(id)) return null
        return if (usedHtmlIds.add(id)) id else null
    }

    private fun claimGeneratedHtmlId(preferred: String): String {
        var candidate = preferred
        var suffix = 2
        while (!usedHtmlIds.add(candidate)) {
            candidate = "$preferred-$suffix"
            suffix += 1
        }
        return candidate
    }

    private fun tocId(preferred: String?): String {
        val base = preferred?.takeIf { it.isNotBlank() } ?: "fb2-toc-${++generatedTocCounter}"
        if (usedTocIds.add(base)) return base
        var suffix = 2
        while (true) {
            val candidate = "$base-$suffix"
            if (usedTocIds.add(candidate)) return candidate
            suffix += 1
        }
    }

    private fun styleElement(): Element {
        val style = Element("style")
        style.appendChild(DataNode(FB2_STYLE))
        return style
    }

    private class MutableToc(
        val id: String,
        val title: String,
        val blockIndex: Int,
    ) {
        val children: MutableList<MutableToc> = ArrayList()

        fun freeze(): FlowTocEntry = FlowTocEntry(
            id = id,
            title = title,
            blockIndex = blockIndex,
            charOffset = 0,
            children = children.map { it.freeze() },
        )
    }

    private companion object {
        /**
         * Опасные и активные элементы: выбрасываются вместе с поддеревом.
         * `style` источника тоже отбрасывается — стили FB2 в WebView не
         * переносятся; оформление задаёт только статический [FB2_STYLE].
         */
        val DANGEROUS_TAGS: Set<String> = setOf(
            "script", "style", "iframe", "frame", "frameset", "object", "embed", "applet", "param",
            "form", "input", "button", "textarea", "select", "option", "optgroup", "label", "fieldset",
            "svg", "math", "video", "audio", "source", "track", "canvas", "template", "noscript",
            "link", "meta", "base", "portal", "dialog", "slot",
        )

        val BLOCK_ELEMENTS: Set<String> = setOf(
            "p", "subtitle", "empty-line", "epigraph", "cite", "poem", "stanza", "v", "table",
            "section", "title", "text-author", "date", "image",
        )

        val TABLE_ALIGN: Set<String> = setOf("left", "center", "right", "justify")
        val TABLE_VALIGN: Set<String> = setOf("top", "middle", "bottom", "baseline")

        const val FB2_STYLE: String = """
            .fb2-empty-line { height: 1em; }
            .fb2-subtitle { font-weight: 600; text-align: center; }
            .fb2-epigraph { font-style: italic; }
            .fb2-cite { font-style: normal; }
            .fb2-poem { margin: 0.8em 0 1em 0; }
            .fb2-poem-title { font-weight: 600; font-style: italic; margin: 0.8em 0 0.4em 0; }
            .fb2-stanza { margin: 0 0 0.6em 0; }
            .fb2-verse { margin: 0 0 0.15em 0; white-space: pre-wrap; }
            .fb2-text-author { text-align: right; font-style: italic; margin: 0.3em 0 0.8em 0; }
            .fb2-date { text-align: right; color: var(--reader-muted); font-size: 0.9em; }
            .fb2-heading { margin-top: 1.2em; }
            .fb2-body-title { margin-top: 1.4em; }
            .fb2-image-block { text-align: center; margin: 0.9em 0; }
            .fb2-image { max-width: 100%; height: auto; }
            .fb2-table p { margin: 0 0 0.3em 0; }
        """.trimIndent()
    }
}

/**
 * Безопасное встраивание встроенных изображений FB2 (`<binary>`).
 *
 * Разрешены только растровые `image/png`, `image/jpeg`, `image/gif`,
 * `image/webp` с совпадающей сигнатурой байтов. SVG, HTML, неизвестный MIME,
 * невалидный base64 и слишком большие данные пропускаются: изображение не
 * попадает в HTML, а текст книги продолжает открываться.
 *
 * Лимиты: не более [MAX_IMAGE_BYTES] байт на изображение и не более
 * [MAX_TOTAL_IMAGE_BYTES] байт суммарно на все вставленные `data:`-URI
 * (повторные ссылки на один binary учитываются в общем бюджете).
 */
internal class Fb2ImageStore(private val binaries: Map<String, Element>) {
    private data class CachedImage(val dataUri: String, val bytes: Int)

    private val cache: HashMap<String, CachedImage> = HashMap()
    private val rejected: HashSet<String> = HashSet()
    private var emittedBytes: Long = 0L

    fun resolve(id: String): String? {
        if (id in rejected) return null
        val cached = cache[id]
        if (cached != null) {
            if (emittedBytes + cached.bytes > MAX_TOTAL_IMAGE_BYTES) return null
            emittedBytes += cached.bytes
            return cached.dataUri
        }
        val binary = binaries[id] ?: return null
        val decoded = decode(binary)
        if (decoded == null) {
            rejected += id
            return null
        }
        if (emittedBytes + decoded.bytes > MAX_TOTAL_IMAGE_BYTES) {
            rejected += id
            return null
        }
        cache[id] = decoded
        emittedBytes += decoded.bytes
        return decoded.dataUri
    }

    private fun decode(binary: Element): CachedImage? {
        val declared = binary.attrByLocal("content-type")
            ?.substringBefore(';')
            ?.trim()
            ?.lowercase()
            ?: return null
        val canonical = when (declared) {
            "image/png" -> "image/png"
            "image/jpeg", "image/jpg", "image/pjpeg" -> "image/jpeg"
            "image/gif" -> "image/gif"
            "image/webp" -> "image/webp"
            else -> return null
        }
        val raw = binary.rawTextContent()
        val clean = buildString(raw.length) {
            for (char in raw) if (!char.isWhitespace()) append(char)
        }
        if (clean.isEmpty()) return null
        if ((clean.length * 3L) / 4L > MAX_IMAGE_BYTES) return null
        val padded = when (clean.length % 4) {
            0 -> clean
            2 -> "$clean=="
            3 -> "$clean="
            else -> return null
        }
        val bytes = try {
            Base64.getDecoder().decode(padded)
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (bytes.isEmpty() || bytes.size > MAX_IMAGE_BYTES) return null
        val sniffed = sniffImage(bytes) ?: return null
        if (sniffed != canonical) return null
        val dataUri = "data:$sniffed;base64," + Base64.getEncoder().encodeToString(bytes)
        return CachedImage(dataUri, bytes.size)
    }

    private fun sniffImage(bytes: ByteArray): String? {
        if (bytes.size >= 8 &&
            bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte() &&
            bytes[4] == 0x0D.toByte() && bytes[5] == 0x0A.toByte() &&
            bytes[6] == 0x1A.toByte() && bytes[7] == 0x0A.toByte()
        ) {
            return "image/png"
        }
        if (bytes.size >= 3 &&
            bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()
        ) {
            return "image/jpeg"
        }
        if (bytes.size >= 6) {
            val header = ascii(bytes, 0, 6)
            if (header == "GIF87a" || header == "GIF89a") return "image/gif"
        }
        if (bytes.size >= 12 && ascii(bytes, 0, 4) == "RIFF" && ascii(bytes, 8, 4) == "WEBP") {
            return "image/webp"
        }
        return null
    }

    private fun ascii(bytes: ByteArray, offset: Int, length: Int): String =
        String(bytes, offset, length, Charsets.US_ASCII)

    companion object {
        const val MAX_IMAGE_BYTES: Int = 4 * 1024 * 1024
        const val MAX_TOTAL_IMAGE_BYTES: Long = 24L * 1024 * 1024
    }
}
