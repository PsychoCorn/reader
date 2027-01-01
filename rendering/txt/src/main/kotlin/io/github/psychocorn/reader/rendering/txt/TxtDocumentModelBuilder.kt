package io.github.psychocorn.reader.rendering.txt

import io.github.psychocorn.reader.rendering.webflow.FlowBlock
import io.github.psychocorn.reader.rendering.webflow.FlowContentKind
import io.github.psychocorn.reader.rendering.webflow.FlowDocumentModel
import io.github.psychocorn.reader.rendering.webflow.FlowOptions

/**
 * Внутренний блок TXT: нормализованный текст для [FlowBlock] и уже
 * экранированная HTML-разметка абзаца (без внешнего `<p>`).
 */
internal data class TxtBlock(
    val id: String,
    val text: String,
    val html: String,
)

/**
 * Сборка [FlowDocumentModel] для простого текста.
 *
 * Абзацы разделяются строками, состоящими только из пробельных символов;
 * одиночные переводы строк внутри абзаца становятся `<br>`. Слишком длинный
 * абзац (в TXT он нередко занимает весь файл) режется на порции примерно
 * 800–1200 символов: по границе предложения, затем слова/строки, в крайнем
 * случае — по жёсткому пределу. Алгоритм линейный по тексту (поиск границы
 * смотрит не дальше 1200 символов), без квадратичных склеек.
 *
 * Весь пользовательский текст попадает в HTML только через [appendEscaped];
 * теги `<p data-flow-block="i">`, `</p>` и `<br>` генерируются самим
 * построителем. Пробел после `<br>` нужен, чтобы `textContent` элемента после
 * нормализации (так его читает `webflow.js`) совпадал с `blocks[i].text`:
 * сам по себе `<br>` не добавляет пробел в DOM-текст.
 */
internal object TxtDocumentModelBuilder {
    /** Минимальная длина порции длинного абзаца (последняя порция может быть короче). */
    const val MIN_BLOCK_CHARS: Int = 800

    /** Максимальная длина порции длинного абзаца. */
    const val MAX_BLOCK_CHARS: Int = 1200

    const val BLOCK_ID_PREFIX: String = "txt-block-"

    /** Возможности TXT: всё, что контролирует наш HTML, и шаги по 900 символов. */
    val OPTIONS: FlowOptions = FlowOptions(
        textScale = true,
        theme = true,
        fontFamily = true,
        lineHeight = true,
        margins = true,
        selection = true,
        search = false,
        internalLinks = false,
        stepChars = 900,
    )

    /**
     * Строит модель по уже нормализованному [TxtTextNormalizer.normalize] тексту.
     * Заголовок документа не выдумывается (`title = null`, оболочка покажет
     * `displayName`), оглавление отсутствует.
     */
    fun build(normalizedText: String): FlowDocumentModel {
        val blocks = splitIntoBlocks(normalizedText)
        val htmlBody = StringBuilder(normalizedText.length + blocks.size * 24)
        val flowBlocks = ArrayList<FlowBlock>(blocks.size)
        blocks.forEachIndexed { index, block ->
            htmlBody.append("<p data-flow-block=\"").append(index).append("\">")
                .append(block.html).append("</p>")
            flowBlocks.add(FlowBlock(block.id, block.text))
        }
        return FlowDocumentModel(
            kind = FlowContentKind.HTML,
            blocks = flowBlocks,
            htmlBody = htmlBody.toString(),
            toc = emptyList(),
            title = null,
            authors = emptyList(),
            options = OPTIONS,
        )
    }

    /**
     * Режет нормализованный текст на абзацы и их порции.
     *
     * Пустой (или состоящий только из пробелов и переводов строк) документ даёт
     * ровно один пустой блок: `FlowSession` и `FlowNavigation` требуют хотя бы
     * один блок и честно сообщают на нём нулевой прогресс и отсутствие шагов.
     */
    fun splitIntoBlocks(normalizedText: String): List<TxtBlock> {
        val blocks = ArrayList<TxtBlock>()
        val paragraphLines = ArrayList<String>()
        var lineStart = 0
        while (lineStart <= normalizedText.length) {
            val newline = normalizedText.indexOf('\n', lineStart)
            val lineEnd = if (newline < 0) normalizedText.length else newline
            val line = normalizeLine(normalizedText, lineStart, lineEnd)
            if (line.isEmpty()) {
                flushParagraph(paragraphLines, blocks)
            } else {
                paragraphLines.add(line)
            }
            if (newline < 0) break
            lineStart = newline + 1
        }
        flushParagraph(paragraphLines, blocks)
        if (blocks.isEmpty()) {
            blocks.add(TxtBlock(blockId(0), "", ""))
        }
        return blocks
    }

    private fun flushParagraph(lines: MutableList<String>, out: MutableList<TxtBlock>) {
        if (lines.isEmpty()) return
        appendParagraphChunks(lines, out)
        lines.clear()
    }

    /**
     * Строка абзаца без ведущих/замыкающих пробелов и с одиночными пробелами
     * внутри — так же, как её схлопывает браузер и `normalize` в webflow.js.
     */
    private fun normalizeLine(text: String, start: Int, end: Int): String {
        val out = StringBuilder(end - start)
        var pendingSpace = false
        for (index in start until end) {
            val char = text[index]
            if (isFlowWhitespace(char)) {
                if (out.isNotEmpty()) pendingSpace = true
            } else {
                if (pendingSpace) {
                    out.append(' ')
                    pendingSpace = false
                }
                out.append(char)
            }
        }
        return out.toString()
    }

    private fun appendParagraphChunks(lines: List<String>, out: MutableList<TxtBlock>) {
        val paragraph = buildString {
            for (index in lines.indices) {
                if (index > 0) append(' ')
                append(lines[index])
            }
        }
        val lineBreakAt = BooleanArray(paragraph.length)
        var cursor = 0
        for (index in lines.indices) {
            if (index > 0) {
                lineBreakAt[cursor] = true
                cursor += 1
            }
            cursor += lines[index].length
        }

        val length = paragraph.length
        var start = 0
        while (start < length) {
            val cut = if (length - start <= MAX_BLOCK_CHARS) length else findCut(paragraph, start)
            val text = paragraph.substring(start, cut).trim()
            val html = buildString(text.length + 16) {
                for (index in start until cut) {
                    if (lineBreakAt[index]) append("<br> ") else appendEscaped(this, paragraph[index])
                }
            }
            out.add(TxtBlock(blockId(out.size), text, html))
            start = if (cut < length && paragraph[cut] == ' ') cut + 1 else cut
        }
    }

    /**
     * Возвращает индекс, на котором заканчивается очередная порция (сам
     * пробел-разделитель в порцию не входит). Приоритет: конец предложения,
     * затем пробел (граница слова или строки), затем жёсткий разрез.
     */
    private fun findCut(paragraph: String, start: Int): Int {
        val minCut = start + MIN_BLOCK_CHARS
        val maxCut = start + MAX_BLOCK_CHARS

        for (cut in maxCut downTo minCut) {
            if (paragraph[cut] == ' ' && endsSentence(paragraph, cut)) return cut
        }
        for (cut in maxCut downTo minCut) {
            if (paragraph[cut] == ' ') return cut
        }

        var cut = maxCut
        if (cut > minCut && paragraph[cut - 1].isHighSurrogate() && paragraph[cut].isLowSurrogate()) {
            cut -= 1
        }
        return cut
    }

    /** Проверяет, что перед пробелом в позиции [cut] заканчивается предложение. */
    private fun endsSentence(paragraph: String, cut: Int): Boolean {
        var index = cut - 1
        while (index >= 0 && paragraph[index] in CLOSING_CHARS) index -= 1
        if (index < 0) return false
        return paragraph[index] in SENTENCE_ENDINGS
    }

    private fun blockId(index: Int): String = "$BLOCK_ID_PREFIX$index"

    private fun appendEscaped(out: StringBuilder, char: Char) {
        when (char) {
            '&' -> out.append("&amp;")
            '<' -> out.append("&lt;")
            '>' -> out.append("&gt;")
            '"' -> out.append("&quot;")
            '\'' -> out.append("&#39;")
            else -> out.append(char)
        }
    }

    private const val SENTENCE_ENDINGS = ".!?…"
    private const val CLOSING_CHARS = "\"»”)]}'"
}

/**
 * Пробельный символ в том же смысле, в каком его понимают `normalize` в
 * webflow.js и HTML-схлопывание: включает неразрывные и типографские пробелы,
 * которых нет в `Char.isWhitespace()`.
 */
internal fun isFlowWhitespace(char: Char): Boolean =
    char.isWhitespace() || Character.isSpaceChar(char) || char == '\uFEFF'
