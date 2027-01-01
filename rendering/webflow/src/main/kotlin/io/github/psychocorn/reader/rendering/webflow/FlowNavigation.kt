package io.github.psychocorn.reader.rendering.webflow

/**
 * Детерминированная модель навигации по потоку.
 *
 * Не зависит от Android и от реального размера экрана: шаги — фиксированные
 * порции текста (по умолчанию около [FlowOptions.stepChars] символов, для
 * коротких документов шаг дробится, чтобы всё равно было несколько позиций).
 * Благодаря этому команды сеанса работают до привязки поверхности и в тестах
 * без WebView, а поверхность лишь догоняет опубликованную логическую позицию.
 */
class FlowNavigation(
    val blocks: List<FlowBlock>,
    stepChars: Int,
) {
    init {
        require(blocks.isNotEmpty()) { "Поток должен содержать хотя бы один блок" }
    }

    private val lengths: IntArray = IntArray(blocks.size) { blocks[it].text.length }
    private val prefix: LongArray = LongArray(blocks.size)
    val totalChars: Long

    init {
        var sum = 0L
        for (index in blocks.indices) {
            prefix[index] = sum
            sum += lengths[index]
        }
        totalChars = sum
    }

    val effectiveStepChars: Int = when {
        totalChars <= 0L -> 1
        totalChars <= 4L -> 1
        totalChars <= stepChars.coerceAtLeast(1).toLong() -> maxOf(1, (totalChars / 4L).toInt())
        else -> stepChars.coerceAtLeast(1)
    }

    val steps: List<FlowPosition> = buildList {
        if (totalChars <= 0L) {
            add(FlowPosition(0, 0))
            return@buildList
        }
        var global = 0L
        var previous: FlowPosition? = null
        fun addIfNew(position: FlowPosition) {
            if (position != previous) {
                add(position)
                previous = position
            }
        }
        while (global < totalChars) {
            addIfNew(positionForGlobal(global))
            global += effectiveStepChars
        }
        addIfNew(positionForGlobal(totalChars))
    }

    val start: FlowPosition = steps.first()
    val end: FlowPosition = steps.last()

    /** Каноническая позиция для глобального смещения в тексте блоков. */
    fun positionForGlobal(global: Long): FlowPosition {
        if (totalChars <= 0L) return FlowPosition(0, 0)
        if (global <= 0L) {
            val firstNonEmpty = lengths.indexOfFirst { it > 0 }
            return FlowPosition(if (firstNonEmpty < 0) 0 else firstNonEmpty, 0)
        }
        if (global >= totalChars) {
            for (index in blocks.indices.reversed()) {
                if (lengths[index] > 0) return FlowPosition(index, lengths[index])
            }
            return FlowPosition(blocks.lastIndex, 0)
        }
        for (index in blocks.indices) {
            val end = prefix[index] + lengths[index]
            if (global >= prefix[index] && global < end) {
                return FlowPosition(index, (global - prefix[index]).toInt())
            }
        }
        return FlowPosition(blocks.lastIndex, lengths.last())
    }

    fun globalFor(position: FlowPosition): Long {
        if (position.blockIndex !in blocks.indices) return 0L
        return prefix[position.blockIndex] + position.charOffset.coerceIn(0, lengths[position.blockIndex])
    }

    fun contains(position: FlowPosition): Boolean =
        position.blockIndex in blocks.indices &&
            position.charOffset in 0..lengths[position.blockIndex]

    fun clamp(position: FlowPosition): FlowPosition {
        val index = position.blockIndex.coerceIn(0, blocks.lastIndex)
        return FlowPosition(index, position.charOffset.coerceIn(0, lengths[index]))
    }

    fun progression(position: FlowPosition): Double {
        if (totalChars <= 0L) return 0.0
        return (globalFor(position).toDouble() / totalChars.toDouble()).coerceIn(0.0, 1.0)
    }

    fun positionAtProgression(progression: Double): FlowPosition {
        if (totalChars <= 0L) return FlowPosition(0, 0)
        val clamped = progression.coerceIn(0.0, 1.0)
        val global = (clamped * totalChars).toLong().coerceIn(0L, totalChars)
        return positionForGlobal(global)
    }

    /** Следующая позиция-порция строго после [position] либо null на конце. */
    fun next(position: FlowPosition): FlowPosition? = steps.firstOrNull { it > position }

    /** Предыдущая позиция-порция строго до [position] либо null в начале. */
    fun previous(position: FlowPosition): FlowPosition? = steps.lastOrNull { it < position }
}
