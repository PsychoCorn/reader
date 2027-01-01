package io.github.psychocorn.reader.rendering.txt

/**
 * Приведение декодированного текста к виду, с которым работает разбиение.
 *
 * CRLF и одиночный CR становятся LF, а управляющие символы (NUL, ESC, DEL,
 * управляющие C1 и т. п.) удаляются. Табуляция и перевод строки сохраняются:
 * табуляция позже схлопывается в обычный пробел вместе с остальными пробелами,
 * а перевод строки задаёт границу абзаца или `<br>`.
 */
internal object TxtTextNormalizer {
    fun normalize(text: String): String {
        if (!needsRewrite(text)) return text
        val out = StringBuilder(text.length)
        var index = 0
        while (index < text.length) {
            val char = text[index]
            when {
                char == '\r' -> {
                    out.append('\n')
                    if (index + 1 < text.length && text[index + 1] == '\n') index += 1
                }

                char == '\n' || char == '\t' -> out.append(char)
                !Character.isISOControl(char) -> out.append(char)
                // Остальные ISO-управляющие символы отбрасываются.
            }
            index += 1
        }
        return out.toString()
    }

    private fun needsRewrite(text: String): Boolean {
        for (index in text.indices) {
            val char = text[index]
            if (char == '\r') return true
            if (char != '\n' && char != '\t' && Character.isISOControl(char)) return true
        }
        return false
    }
}
