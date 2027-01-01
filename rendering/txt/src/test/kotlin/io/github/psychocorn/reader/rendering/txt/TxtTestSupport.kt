package io.github.psychocorn.reader.rendering.txt

import io.github.psychocorn.reader.rendering.webflow.FlowDocumentModel

/** Общие проверки HTML-разметки TXT и разбиения текста для тестов модуля. */
internal object TxtTestSupport {
    private val BLOCK_PATTERN = Regex("""<p data-flow-block="(\d+)">(.*?)</p>""", RegexOption.DOT_MATCHES_ALL)
    private val ENTITY_PATTERN = Regex("&(amp|lt|gt|quot|#39);")
    private val ALLOWED_TAG_PATTERN = Regex("""<(?:p data-flow-block="\d+"|/p|br)>""")

    fun buildModel(text: String): FlowDocumentModel =
        TxtDocumentModelBuilder.build(TxtTextNormalizer.normalize(text))

    fun blockIndices(htmlBody: String): List<Int> =
        BLOCK_PATTERN.findAll(htmlBody).map { it.groupValues[1].toInt() }.toList()

    fun blockInnerHtml(htmlBody: String): List<String> =
        BLOCK_PATTERN.findAll(htmlBody).map { it.groupValues[2] }.toList()

    /**
     * Текст, каким его увидит `webflow.js`: `<br>` превращается в пробел,
     * сущности раскрываются, пробелы схлопываются как `replace(/\s+/g, ' ')`.
     */
    fun renderedText(innerHtml: String): String {
        val withBreaks = innerHtml.replace("<br> ", " ")
        val decoded = ENTITY_PATTERN.replace(withBreaks) { match ->
            when (match.groupValues[1]) {
                "amp" -> "&"
                "lt" -> "<"
                "gt" -> ">"
                "quot" -> "\""
                "#39" -> "'"
                else -> match.value
            }
        }
        return collapseWhitespace(decoded)
    }

    fun collapseWhitespace(value: String): String {
        val out = StringBuilder(value.length)
        var pendingSpace = false
        for (char in value) {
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

    /** В htmlBody допустимы только теги, которые генерирует построитель. */
    fun assertOnlyGeneratedTags(htmlBody: String) {
        val leftover = ALLOWED_TAG_PATTERN.replace(htmlBody, "")
        if (leftover.contains('<') || leftover.contains('>')) {
            throw AssertionError("В htmlBody остался неэкранированный тег: $leftover")
        }
    }
}
