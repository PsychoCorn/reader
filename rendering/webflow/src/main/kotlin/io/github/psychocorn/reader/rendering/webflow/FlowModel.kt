package io.github.psychocorn.reader.rendering.webflow

/** Способ доставки содержимого в общий WebView-слой. */
enum class FlowContentKind {
    /** Готовый очищенный HTML-фрагмент; блоки помечены атрибутом `data-flow-block`. */
    HTML,

    /** DOCX-байты из [io.github.psychocorn.reader.rendering.api.model.DocumentSource.file], которые разбирает docx-preview. */
    DOCX,
}

/**
 * Клиентские улучшения содержимого, которые shell включает после загрузки.
 * Сами библиотеки (KaTeX/Mermaid) лежат в assets модуля, который их использует;
 * общий webflow только вызывает их для помеченных элементов.
 */
enum class FlowEnhancement {
    MATH,
    MERMAID,
}

/**
 * Логический блок потока. [id] — стабильная подсказка (например, id заголовка),
 * а позиция в контракте кодируется порядковым номером блока и смещением в
 * тексте, поэтому блоки не должны переупорядочиваться между вёрстками.
 */
data class FlowBlock(val id: String, val text: String)

data class FlowTocEntry(
    val id: String,
    val title: String,
    val blockIndex: Int,
    val charOffset: Int = 0,
    val children: List<FlowTocEntry> = emptyList(),
)

/**
 * Честные возможности конкретного документа. WebView-слой всегда умеет
 * прокручивать поток и сообщать позицию; остальное включается конвертером
 * формата только тогда, когда вёрстка действительно это поддерживает.
 */
data class FlowOptions(
    val textScale: Boolean = true,
    val theme: Boolean = true,
    val fontFamily: Boolean = false,
    val lineHeight: Boolean = false,
    val margins: Boolean = false,
    val selection: Boolean = true,
    val search: Boolean = false,
    val internalLinks: Boolean = true,
    /** Размер порции чтения (в символах текста) для шагов вперёд/назад. */
    val stepChars: Int = 900,
)

data class FlowDocumentModel(
    val kind: FlowContentKind,
    val blocks: List<FlowBlock>,
    /** Для [FlowContentKind.HTML]: безопасный HTML-фрагмент тела без html/head/script. */
    val htmlBody: String = "",
    val toc: List<FlowTocEntry> = emptyList(),
    val title: String? = null,
    val authors: List<String> = emptyList(),
    val options: FlowOptions = FlowOptions(),
    val enhancements: Set<FlowEnhancement> = emptySet(),
)

/** Позиция в потоке: номер блока (с нуля) и смещение в его тексте. */
data class FlowPosition(
    val blockIndex: Int,
    val charOffset: Int,
) : Comparable<FlowPosition> {
    override fun compareTo(other: FlowPosition): Int {
        val byBlock = blockIndex.compareTo(other.blockIndex)
        return if (byBlock != 0) byBlock else charOffset.compareTo(other.charOffset)
    }
}

/**
 * Диапазон выделения в координатах потока: номер блока и смещение в его
 * нормализованном тексте (UTF-16 code units, как [String.length]).
 *
 * Смещение [start] указывает на первый выделенный символ, смещение [end] —
 * на позицию сразу после последнего (как в DOM Range). Оба смещения лежат в
 * `0..length` нормализованного текста блока; [FlowSession] дополнительно
 * требует, чтобы [start] не был позже [end].
 */
internal data class FlowSelectionRange(
    val start: FlowPosition,
    val end: FlowPosition,
)

/**
 * Кодирование якоря схемы `*-flow-1` в непрозрачную строку [FlowAnchorCodec].
 *
 * Строка намеренно простая и версионируется схемой движка: общий слой её не
 * интерпретирует, а движок разбирает строго и отвергает мусор как
 * `UnsupportedAnchor`, не подменяя позицию началом документа.
 */
object FlowAnchorCodec {
    private val pattern = Regex("""^(\d{1,9}):(\d{1,9})$""")

    fun encode(position: FlowPosition): String = "${position.blockIndex}:${position.charOffset}"

    fun decode(value: String): FlowPosition? {
        val match = pattern.matchEntire(value) ?: return null
        val block = match.groupValues[1].toIntOrNull() ?: return null
        val offset = match.groupValues[2].toIntOrNull() ?: return null
        return FlowPosition(block, offset)
    }
}
