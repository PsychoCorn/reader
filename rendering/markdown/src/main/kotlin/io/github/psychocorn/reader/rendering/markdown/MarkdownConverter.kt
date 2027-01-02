package io.github.psychocorn.reader.rendering.markdown

import io.github.psychocorn.reader.rendering.webflow.FlowBlock
import io.github.psychocorn.reader.rendering.webflow.FlowContentKind
import io.github.psychocorn.reader.rendering.webflow.FlowDocumentModel
import io.github.psychocorn.reader.rendering.webflow.FlowEnhancement
import io.github.psychocorn.reader.rendering.webflow.FlowLinkPolicy
import io.github.psychocorn.reader.rendering.webflow.FlowOptions
import io.github.psychocorn.reader.rendering.webflow.FlowTocEntry
import java.util.Locale
import org.commonmark.ext.autolink.AutolinkExtension
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.ext.task.list.items.TaskListItemsExtension
import org.commonmark.parser.Parser
import org.commonmark.renderer.html.HtmlRenderer
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Tag

internal data class MarkdownConversion(
    val model: FlowDocumentModel,
    val title: String?,
)

/**
 * Markdown → безопасный HTML для webflow.
 *
 * CommonMark (с GFM-таблицами, зачёркиванием, задачами и автолинками)
 * выполняет разметку; математика защищается до разбора плейсхолдерами и
 * превращается в `<span class="md-math-*" data-tex="…">` для KaTeX, а блоки
 * ```mermaid — в `<div class="md-mermaid">` для Mermaid. Сырой HTML источника
 * экранируется, ссылки и изображения дополнительно проверяются, блоки
 * размечаются в порядке документа, заголовки дают вложенное оглавление.
 */
internal object MarkdownConverter {
    private val EXTENSIONS = listOf(
        TablesExtension.create(),
        StrikethroughExtension.create(),
        TaskListItemsExtension.create(),
        AutolinkExtension.create(),
    )

    val FLOW_OPTIONS: FlowOptions = FlowOptions(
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

    private val HEADINGS = setOf("h1", "h2", "h3", "h4", "h5", "h6")
    private val ATOMIC_BLOCKS = HEADINGS + setOf("p", "pre", "table")
    private val BLOCK_DESCENDANT_SELECTOR =
        "p, h1, h2, h3, h4, h5, h6, pre, table, blockquote, ul, ol, div.md-mermaid"
    private val WHITESPACE = Regex("""\s+""")
    private val SAFE_IMAGE = Regex(
        """^data:image/(png|jpeg|gif|webp);base64,[A-Za-z0-9+/=\s]+$""",
        RegexOption.IGNORE_CASE,
    )
    private const val MAX_IMAGE_DATA_URL_LENGTH = 2 * 1024 * 1024
    private const val MAX_TOKENS = 100_000

    fun convert(markdown: String): MarkdownConversion {
        val tokens = ArrayList<MathToken>()
        val protector = MathProtector(tokens)
        val protectedSource = protector.protect(markdown)

        val parser = Parser.builder().extensions(EXTENSIONS).build()
        val renderer = HtmlRenderer.builder()
            .extensions(EXTENSIONS)
            .escapeHtml(true)
            // Ссылки и картинки проверяются ниже при пересборке атрибутов.
            .sanitizeUrls(false)
            .build()
        val rendered = renderer.render(parser.parse(protectedSource))

        val document = Jsoup.parseBodyFragment(rendered)
        document.outputSettings().prettyPrint(false)
        val body = document.body()

        // mermaid-блоки находятся до очистки class-атрибутов commonmark.
        val mermaidCodes = body.select("pre > code")
            .filter { it.hasClass("language-mermaid") }
            .toList()

        replaceTaskCheckboxes(body)
        sanitizeAttributes(body)
        replaceMermaidBlocks(mermaidCodes)
        replaceMathTokens(body, tokens, protector.tokenRegex)
        val usedIds = assignHeadingIds(body)

        val blockElements = ArrayList<Element>()
        normalizeContainer(body, blockElements)
        if (blockElements.isEmpty()) {
            val empty = Element(Tag.valueOf("p"), "")
            body.appendChild(empty)
            blockElements.add(empty)
        }
        val texts = blockElements.map { normalizeText(rawTextContent(it)) }

        blockElements.forEachIndexed { index, element ->
            if (element.id().isEmpty()) {
                element.attr("id", uniqueId("md-block-$index", usedIds))
            }
            element.attr("data-flow-block", index.toString())
        }

        val blocks = blockElements.mapIndexed { index, element ->
            FlowBlock(
                id = element.id().ifEmpty { "md-block-$index" },
                text = texts[index],
            )
        }
        val toc = buildToc(blockElements, texts)
        val firstH1 = blockElements.withIndex()
            .firstOrNull { it.value.normalName() == "h1" && texts[it.index].isNotBlank() }
            ?.index ?: -1
        val title = if (firstH1 >= 0) texts[firstH1].takeIf { it.isNotBlank() } else null
        val finalHtml = body.html()
        val model = FlowDocumentModel(
            kind = FlowContentKind.HTML,
            blocks = blocks,
            htmlBody = finalHtml,
            toc = toc,
            title = title,
            authors = emptyList(),
            options = FLOW_OPTIONS,
            enhancements = if (tokens.isEmpty() && mermaidCodes.isEmpty()) emptySet() else buildSet {
                add(FlowEnhancement.MATH)
                add(FlowEnhancement.MERMAID)
            },
        )
        return MarkdownConversion(model = model, title = title)
    }

    // ----- математика: защита до Markdown -----

    private data class MathToken(val display: Boolean, val tex: String)

    private class MathProtector(private val tokens: MutableList<MathToken>) {
        private var actualPrefix: String = "READERMATHPLACEHOLDER"

        val tokenRegex: Regex get() = Regex(Regex.escape(actualPrefix) + """([IB])(\d+)X""")

        fun protect(source: String): String {
            var candidate = "READERMATHPLACEHOLDER"
            while (source.contains(candidate)) candidate += "X"
            actualPrefix = candidate
            val lines = source.split('\n')
            val out = ArrayList<String>(lines.size)
            var index = 0
            var fenceChar: Char? = null
            var fenceLength = 0
            while (index < lines.size) {
                val line = lines[index]
                val trimmed = line.trimStart()
                val fence = fenceStart(trimmed)
                if (fenceChar != null) {
                    out.add(line)
                    if (fence != null && fence.first == fenceChar && fence.second >= fenceLength) {
                        fenceChar = null
                        fenceLength = 0
                    }
                    index += 1
                    continue
                }
                if (fence != null) {
                    fenceChar = fence.first
                    fenceLength = fence.second
                    out.add(line)
                    index += 1
                    continue
                }
                if (line.startsWith("    ") || line.startsWith("\t")) {
                    out.add(line)
                    index += 1
                    continue
                }
                if (trimmed.startsWith("$$") && tokens.size < MAX_TOKENS) {
                    val afterOpen = trimmed.substring(2)
                    val sameLineClose = afterOpen.indexOf("$$")
                    if (sameLineClose >= 0) {
                        val tex = afterOpen.substring(0, sameLineClose).trim()
                        val rest = afterOpen.substring(sameLineClose + 2).trim()
                        if (tex.isNotEmpty() && rest.isEmpty()) {
                            out.add(token(display = true, tex = tex))
                            index += 1
                            continue
                        }
                    } else {
                        var end = index + 1
                        var found = -1
                        while (end < lines.size) {
                            val candidate = lines[end]
                            val close = candidate.indexOf("$$")
                            if (close >= 0) {
                                found = end
                                val before = candidate.substring(0, close)
                                val tex = (afterOpen + "\n" + lines.subList(index + 1, end).joinToString("\n") +
                                    if (before.isNotEmpty()) "\n$before" else "").trim()
                                if (tex.isNotEmpty()) {
                                    out.add(token(display = true, tex = tex))
                                    index = end + 1
                                    found = -2
                                }
                                break
                            }
                            end += 1
                        }
                        if (found == -2) continue
                        // Закрывающего $$ нет — оставляем строки как текст.
                        out.add(line)
                        index += 1
                        continue
                    }
                }
                out.add(protectInline(line))
                index += 1
            }
            return out.joinToString("\n")
        }

        private fun token(display: Boolean, tex: String): String {
            tokens.add(MathToken(display, tex))
            val kind = if (display) "B" else "I"
            return "$actualPrefix$kind${tokens.size - 1}X"
        }

        private fun fenceStart(trimmed: String): Pair<Char, Int>? {
            val char = trimmed.firstOrNull() ?: return null
            if (char != '`' && char != '~') return null
            var count = 0
            while (count < trimmed.length && trimmed[count] == char) count += 1
            if (count < 3) return null
            return char to count
        }

        private fun protectInline(line: String): String {
            val out = StringBuilder(line.length + 16)
            var index = 0
            while (index < line.length) {
                val char = line[index]
                if (char == '`') {
                    var run = 0
                    while (index + run < line.length && line[index + run] == '`') run += 1
                    val marker = "`".repeat(run)
                    val end = line.indexOf(marker, index + run)
                    if (end >= 0) {
                        out.append(line, index, end + run)
                        index = end + run
                    } else {
                        out.append(marker)
                        index += run
                    }
                    continue
                }
                if (char == '\\' && index + 1 < line.length) {
                    val next = line[index + 1]
                    if (next == '(' || next == '[') {
                        val close = if (next == '(') "\\)" else "\\]"
                        val end = line.indexOf(close, index + 2)
                        if (end >= 0 && tokens.size < MAX_TOKENS) {
                            val tex = line.substring(index + 2, end).trim()
                            if (tex.isNotEmpty()) {
                                out.append(token(display = next == '[', tex = tex))
                                index = end + 2
                                continue
                            }
                        }
                    }
                    out.append(char).append(next)
                    index += 2
                    continue
                }
                if (char == '$') {
                    if (index + 1 < line.length && line[index + 1] == '$') {
                        val end = line.indexOf("$$", index + 2)
                        if (end > index + 2 && tokens.size < MAX_TOKENS) {
                            val tex = line.substring(index + 2, end).trim()
                            if (tex.isNotEmpty()) {
                                out.append(token(display = true, tex = tex))
                                index = end + 2
                                continue
                            }
                        }
                        out.append("$$")
                        index += 2
                        continue
                    }
                    if (index + 1 < line.length && !line[index + 1].isWhitespace() && tokens.size < MAX_TOKENS) {
                        var scan = index + 1
                        var closing = -1
                        while (scan < line.length) {
                            val current = line[scan]
                            if (current == '\\') {
                                scan += 2
                                continue
                            }
                            if (current == '$' && !line[scan - 1].isWhitespace()) {
                                closing = scan
                                break
                            }
                            scan += 1
                        }
                        if (closing > index + 1) {
                            val tex = line.substring(index + 1, closing).trim()
                            if (tex.isNotEmpty()) {
                                out.append(token(display = false, tex = tex))
                                index = closing + 1
                                continue
                            }
                        }
                    }
                    out.append('$')
                    index += 1
                    continue
                }
                out.append(char)
                index += 1
            }
            return out.toString()
        }
    }

    // ----- DOM post-processing -----

    private fun replaceTaskCheckboxes(body: Element) {
        val inputs = body.select("input[type=checkbox]").toList()
        for (input in inputs) {
            val checked = input.hasAttr("checked")
            input.replaceWith(TextNode(if (checked) "☑ " else "☐ "))
        }
    }

    private fun sanitizeAttributes(body: Element) {
        val elements = body.select("*").toList()
        for (element in elements) {
            val tag = element.normalName()
            val attributes = element.attributes().asList().associate { it.key to it.value }
            element.clearAttributes()
            when (tag) {
                "a" -> {
                    FlowLinkPolicy.sanitizeHref(attributes["href"])?.let { href ->
                        element.attr("href", href)
                        if (href.startsWith("http://", true) ||
                            href.startsWith("https://", true) ||
                            href.startsWith("mailto:", true)
                        ) {
                            element.attr("rel", "noopener noreferrer")
                        }
                    }
                    attributes["title"]?.let { element.attr("title", it) }
                }

                "img" -> {
                    val src = attributes["src"]
                    if (src != null && isSafeImageData(src)) {
                        element.attr("src", src)
                        attributes["alt"]?.let { element.attr("alt", it) }
                        attributes["title"]?.let { element.attr("title", it) }
                    } else {
                        val alt = attributes["alt"].orEmpty()
                        element.replaceWith(TextNode(alt))
                    }
                }

                "ol" -> attributes["start"]?.takeIf { it.toIntOrNull() != null }?.let { element.attr("start", it) }
                "th", "td" -> attributes["align"]?.takeIf { it in setOf("left", "center", "right") }?.let {
                    element.attr("align", it)
                }

                else -> Unit
            }
        }
    }

    private fun isSafeImageData(src: String): Boolean =
        src.length <= MAX_IMAGE_DATA_URL_LENGTH && SAFE_IMAGE.matches(src)

    private fun replaceMermaidBlocks(codes: List<Element>) {
        for (code in codes) {
            val pre = code.parent() ?: continue
            if (pre.normalName() != "pre") continue
            val source = code.wholeText()
            val div = Element(Tag.valueOf("div"), "")
            div.addClass("md-mermaid")
            div.appendChild(TextNode(source))
            pre.replaceWith(div)
        }
    }

    private fun replaceMathTokens(body: Element, tokens: List<MathToken>, regex: Regex) {
        if (tokens.isEmpty()) return
        val textNodes = ArrayList<TextNode>()
        fun collect(node: Node) {
            for (child in node.childNodes().toList()) {
                if (child is TextNode) {
                    textNodes.add(child)
                } else if (child is Element) {
                    // Внутри кода и уже созданных формул плейсхолдеров быть не должно,
                    // но на всякий случай не трогаем <code>/<pre>.
                    if (child.normalName() == "code" || child.normalName() == "pre") continue
                    collect(child)
                }
            }
        }
        collect(body)
        for (textNode in textNodes) {
            val raw = textNode.wholeText
            if (!raw.contains(regex.prefixLiteral)) continue
            val matches = regex.findAll(raw).toList()
            if (matches.isEmpty()) continue
            var cursor = 0
            for (match in matches) {
                if (match.range.first > cursor) {
                    textNode.before(TextNode(raw.substring(cursor, match.range.first)))
                }
                val index = match.groupValues[2].toIntOrNull()
                val token = index?.let { tokens.getOrNull(it) }
                if (token == null) {
                    textNode.before(TextNode(match.value))
                } else {
                    val display = match.groupValues[1] == "B"
                    val span = Element(Tag.valueOf("span"), "")
                    span.addClass(if (display) "md-math-block" else "md-math-inline")
                    span.attr("data-tex", token.tex)
                    span.appendChild(TextNode(token.tex))
                    textNode.before(span)
                }
                cursor = match.range.last + 1
            }
            if (cursor < raw.length) textNode.before(TextNode(raw.substring(cursor)))
            textNode.remove()
        }
    }

    private val Regex.prefixLiteral: String
        get() = pattern.removePrefix("\\Q").substringBefore("\\E")

    /**
     * Назначает заголовкам уникальные slug-id в стиле GitHub, сохраняя
     * исходный текст заголовка в оглавлении и fallback только для пустого
     * slug (например, заголовка из одной пунктуации).
     */
    private fun assignHeadingIds(body: Element): MutableSet<String> {
        val usedIds = HashSet<String>()
        var fallbackCounter = 0
        for (heading in body.select("h1, h2, h3, h4, h5, h6")) {
            fallbackCounter += 1
            val text = normalizeText(rawTextContent(heading))
            val slug = githubSlug(text)
            val base = slug.ifEmpty { "md-heading-$fallbackCounter" }
            heading.attr("id", uniqueId(base, usedIds))
        }
        return usedIds
    }

    /**
     * Нижний регистр, Unicode-буквы/цифры и комбинирующие знаки сохраняются,
     * пунктуация и символы удаляются, пробелы становятся дефисами. Дефис и
     * подчёркивание, как и на GitHub, остаются частью slug; несколько
     * пробелов после удаления знаков могут дать несколько дефисов.
     */
    private fun githubSlug(text: String): String {
        val lower = text.lowercase(Locale.ROOT)
        val slug = StringBuilder(lower.length)
        var index = 0
        while (index < lower.length) {
            val codePoint = lower.codePointAt(index)
            index += Character.charCount(codePoint)
            when {
                codePoint == '-'.code || codePoint == '_'.code -> slug.appendCodePoint(codePoint)
                Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint) -> slug.append('-')
                isSlugLetterOrNumber(codePoint) -> slug.appendCodePoint(codePoint)
            }
        }
        return slug.toString()
    }

    private fun isSlugLetterOrNumber(codePoint: Int): Boolean {
        if (Character.isLetterOrDigit(codePoint)) return true
        val type = Character.getType(codePoint)
        return type == Character.NON_SPACING_MARK.toInt() ||
            type == Character.COMBINING_SPACING_MARK.toInt() ||
            type == Character.ENCLOSING_MARK.toInt() ||
            type == Character.LETTER_NUMBER.toInt() ||
            type == Character.OTHER_NUMBER.toInt()
    }

    private fun uniqueId(base: String, used: MutableSet<String>): String {
        if (used.add(base)) return base
        var suffix = 1
        while (!used.add("$base-$suffix")) suffix += 1
        return "$base-$suffix"
    }

    // ----- блоки и оглавление -----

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
            val paragraph = Element(Tag.valueOf("p"), "")
            for (node in inlineRun) paragraph.appendChild(node)
            inlineRun.clear()
            newChildren.add(paragraph)
            blocks.add(paragraph)
        }

        for (node in oldChildren) {
            when (node) {
                is TextNode -> inlineRun.add(node)
                is Element -> {
                    val tag = node.normalName()
                    when {
                        tag == "hr" -> {
                            flushRun()
                            newChildren.add(node)
                        }

                        tag in ATOMIC_BLOCKS -> {
                            flushRun()
                            newChildren.add(node)
                            blocks.add(node)
                        }

                        tag == "li" -> {
                            flushRun()
                            if (hasBlockDescendant(node)) {
                                normalizeContainer(node, blocks)
                            } else {
                                blocks.add(node)
                            }
                            newChildren.add(node)
                        }

                        tag == "blockquote" -> {
                            flushRun()
                            normalizeContainer(node, blocks)
                            newChildren.add(node)
                        }

                        tag == "ul" || tag == "ol" -> {
                            flushRun()
                            normalizeContainer(node, blocks)
                            newChildren.add(node)
                        }

                        tag == "div" && node.hasClass("md-mermaid") -> {
                            flushRun()
                            newChildren.add(node)
                            blocks.add(node)
                        }

                        else -> inlineRun.add(node)
                    }
                }

                else -> Unit
            }
        }
        flushRun()
        for (child in newChildren) container.appendChild(child)
    }

    private fun hasBlockDescendant(element: Element): Boolean =
        element.select(BLOCK_DESCENDANT_SELECTOR).any { it !== element }

    private fun normalizeText(raw: String): String = WHITESPACE.replace(raw, " ").trim()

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

    private class MutableToc(
        val level: Int,
        val id: String,
        val title: String,
        val blockIndex: Int,
        val children: MutableList<MutableToc> = mutableListOf(),
    ) {
        fun freeze(): FlowTocEntry = FlowTocEntry(
            id = id,
            title = title,
            blockIndex = blockIndex,
            charOffset = 0,
            children = children.map { it.freeze() },
        )
    }

    private fun buildToc(blockElements: List<Element>, texts: List<String>): List<FlowTocEntry> {
        val roots = ArrayList<MutableToc>()
        val stack = ArrayList<MutableToc>()
        for ((index, element) in blockElements.withIndex()) {
            val name = element.normalName()
            if (name !in HEADINGS) continue
            val title = texts[index]
            if (title.isBlank()) continue
            val level = name.substring(1).toInt()
            val node = MutableToc(
                level = level,
                id = element.id().ifEmpty { "md-heading-block-$index" },
                title = title,
                blockIndex = index,
            )
            while (stack.isNotEmpty() && stack.last().level >= level) stack.removeAt(stack.lastIndex)
            if (stack.isEmpty()) roots.add(node) else stack.last().children.add(node)
            stack.add(node)
        }
        return roots.map { it.freeze() }
    }
}
