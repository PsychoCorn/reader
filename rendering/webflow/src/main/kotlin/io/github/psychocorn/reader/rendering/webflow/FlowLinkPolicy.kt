package io.github.psychocorn.reader.rendering.webflow

import java.util.Locale

/**
 * Единые правила допустимых ссылок для webflow-документов.
 *
 * Разрешены внутренние `#fragment`, `http://`, `https://`, `mailto:`,
 * `file:`, `content:` и относительные ссылки без схемы. Protocol-relative
 * (`//`), обратные слэши и управляющие/пробельные символы внутри URL
 * отклоняются: браузеры умеют игнорировать часть таких символов в схеме
 * (`java\nscript:`), поэтому проверка должна быть строгой до навигации.
 *
 * Политика описывает только безопасность значения `href`. Она не загружает
 * ресурсы и не отменяет сетевые, CSP- и file/content-ограничения WebView:
 * решение, как открыть разрешённую ссылку, принимает интерфейс.
 */
object FlowLinkPolicy {
    /**
     * Проверяет и нормализует значение `href` для готового HTML.
     *
     * Возвращает обрезанное значение без изменений схемы/регистра либо null,
     * если ссылка небезопасна. Для `file:`/`content:` требуется содержательная
     * часть после схемы, для `http(s)://` — непустой authority.
     */
    fun sanitizeHref(raw: String?): String? {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty() || hasUnsafeCharacters(value)) return null
        if (value.startsWith("#")) return value
        return sanitizeNonFragment(value)
    }

    /**
     * Проверяет ссылку, которую можно передать из сеанса как внешнюю/локальную.
     *
     * В отличие от [sanitizeHref], внутренние `#fragment` не считаются
     * внешней ссылкой: их обрабатывает поверхность документа.
     */
    fun sanitizeExternalLink(raw: String?): String? {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty() || value.startsWith("#") || hasUnsafeCharacters(value)) return null
        return sanitizeNonFragment(value)
    }

    private fun sanitizeNonFragment(value: String): String? {
        if (value.startsWith("//")) return null
        // Браузеры могут трактовать '\' как '/' в специальных URL, поэтому
        // обратный слэш не даём превратить путь в protocol-relative.
        if (value.indexOf('\\') >= 0) return null
        val scheme = schemeOf(value) ?: return value
        val remainder = value.substring(scheme.length + 1)
        return when (scheme.lowercase(Locale.ROOT)) {
            "http", "https" -> value.takeIf {
                remainder.startsWith("//") && authorityOf(remainder.substring(2)).isNotEmpty()
            }

            "mailto" -> value.takeIf { remainder.isNotEmpty() }
            "file", "content" -> value.takeIf { remainder.any { character -> character != '/' } }
            else -> null
        }
    }

    private fun schemeOf(value: String): String? {
        val colon = value.indexOf(':')
        if (colon <= 0) return null
        val prefix = value.substring(0, colon)
        if (!prefix[0].isAsciiLetter()) return null
        for (index in 1 until prefix.length) {
            val character = prefix[index]
            if (!character.isAsciiLetter() &&
                character !in '0'..'9' &&
                character != '+' &&
                character != '-' &&
                character != '.'
            ) {
                return null
            }
        }
        return prefix
    }

    private fun authorityOf(remainder: String): String {
        val end = remainder.indexOfFirst { it == '/' || it == '?' || it == '#' }
        return if (end < 0) remainder else remainder.substring(0, end)
    }

    private fun hasUnsafeCharacters(value: String): Boolean {
        var index = 0
        while (index < value.length) {
            val codePoint = value.codePointAt(index)
            index += Character.charCount(codePoint)
            if (codePoint <= 0x20 ||
                codePoint == 0x7F ||
                Character.isWhitespace(codePoint) ||
                Character.isSpaceChar(codePoint) ||
                Character.isISOControl(codePoint) ||
                Character.getType(codePoint) == Character.FORMAT.toInt()
            ) {
                return true
            }
        }
        return false
    }

    private fun Char.isAsciiLetter(): Boolean =
        this in 'a'..'z' || this in 'A'..'Z'
}
