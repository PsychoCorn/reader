package io.github.psychocorn.reader.rendering.txt

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** Кодировка, в которой [TxtDecoder] прочитал байты текстового файла. */
internal enum class TxtCharset(val charsetName: String) {
    UTF_8("UTF-8"),
    UTF_16_LE("UTF-16LE"),
    UTF_16_BE("UTF-16BE"),
    WINDOWS_1251("windows-1251"),
}

/** Результат декодирования: текст без BOM и выбранная кодировка. */
internal data class TxtDecoded(val text: String, val charset: TxtCharset)

/**
 * Определение кодировки простого текста по BOM и содержимому.
 *
 * Порядок: BOM UTF-8, UTF-16LE или UTF-16BE (байты BOM не попадают в текст);
 * иначе строгий UTF-8; при ошибке — windows-1251. Кодировки без BOM, отличные
 * от windows-1251 (например, KOI8-R), намеренно не угадываются: эвристика по
 * частотам ненадёжна и может молча испортить текст. Файл с BOM, объявляющим
 * кодировку, но не декодирующийся в ней, считается повреждённым (`null`), а не
 * перечитывается как windows-1251.
 */
internal object TxtDecoder {
    private val UTF8_BOM = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
    private val UTF16_LE_BOM = byteArrayOf(0xFF.toByte(), 0xFE.toByte())
    private val UTF16_BE_BOM = byteArrayOf(0xFE.toByte(), 0xFF.toByte())

    private val WINDOWS_1251: Charset? =
        runCatching { Charset.forName(TxtCharset.WINDOWS_1251.charsetName) }.getOrNull()

    fun decode(bytes: ByteArray): TxtDecoded? = when {
        startsWith(bytes, UTF8_BOM) ->
            decodeStrict(bytes, UTF8_BOM.size, Charsets.UTF_8)
                ?.let { TxtDecoded(it, TxtCharset.UTF_8) }

        startsWith(bytes, UTF16_LE_BOM) ->
            decodeStrict(bytes, UTF16_LE_BOM.size, Charsets.UTF_16LE)
                ?.let { TxtDecoded(it, TxtCharset.UTF_16_LE) }

        startsWith(bytes, UTF16_BE_BOM) ->
            decodeStrict(bytes, UTF16_BE_BOM.size, Charsets.UTF_16BE)
                ?.let { TxtDecoded(it, TxtCharset.UTF_16_BE) }

        else -> {
            decodeStrict(bytes, 0, Charsets.UTF_8)
                ?.let { return TxtDecoded(it, TxtCharset.UTF_8) }
            val fallback = WINDOWS_1251 ?: return null
            decodeLenient(bytes, 0, fallback)
                ?.let { TxtDecoded(it, TxtCharset.WINDOWS_1251) }
        }
    }

    private fun decodeStrict(bytes: ByteArray, offset: Int, charset: Charset): String? =
        decode(bytes, offset, charset, replace = false)

    /**
     * windows-1251 используется только как резервная однобайтовая кодировка:
     * редкий неопределённый байт заменяется, а не делает весь текст нечитаемым.
     */
    private fun decodeLenient(bytes: ByteArray, offset: Int, charset: Charset): String? =
        decode(bytes, offset, charset, replace = true)

    private fun decode(bytes: ByteArray, offset: Int, charset: Charset, replace: Boolean): String? =
        try {
            val decoder = charset.newDecoder()
            if (replace) {
                decoder.onMalformedInput(CodingErrorAction.REPLACE)
                decoder.onUnmappableCharacter(CodingErrorAction.REPLACE)
            } else {
                decoder.onMalformedInput(CodingErrorAction.REPORT)
                decoder.onUnmappableCharacter(CodingErrorAction.REPORT)
            }
            decoder.decode(ByteBuffer.wrap(bytes, offset, bytes.size - offset)).toString()
        } catch (_: CharacterCodingException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }

    private fun startsWith(bytes: ByteArray, prefix: ByteArray): Boolean {
        if (bytes.size < prefix.size) return false
        for (index in prefix.indices) {
            if (bytes[index] != prefix[index]) return false
        }
        return true
    }
}
