package io.github.psychocorn.reader.rendering.markdown

import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import io.github.psychocorn.reader.rendering.api.model.EngineId
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.session.OpenResult
import io.github.psychocorn.reader.rendering.api.session.RenderFailure
import io.github.psychocorn.reader.rendering.api.session.RenderingEngine
import io.github.psychocorn.reader.rendering.webflow.FlowSession
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Markdown-движок (CommonMark + GFM-таблицы/зачёркивание/задачи/автолинки)
 * поверх общего WebView-потока. Математика KaTeX и диаграммы Mermaid
 * подключаются в уже отрисованном DOM оболочкой webflow; движок создаёт
 * безопасный HTML с блоками и оглавлением заранее, чтобы позиция и TOC не
 * зависели от асинхронного рендера формул/диаграмм.
 */
class MarkdownRenderingEngine internal constructor(
    private val ioDispatcher: CoroutineDispatcher,
) : RenderingEngine {
    constructor() : this(Dispatchers.IO)

    override val id: EngineId = ENGINE_ID

    override fun supports(format: DocumentFormat): Boolean = format == DocumentFormat.MD

    override suspend fun open(source: DocumentSource, initial: Locator?): OpenResult =
        withContext(ioDispatcher) {
            if (!supports(source.descriptor.format)) {
                return@withContext OpenResult.Failed(RenderFailure.UnsupportedFormat)
            }
            try {
                openLocal(source, initial)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                OpenResult.Failed(RenderFailure.Internal)
            }
        }

    private fun openLocal(source: DocumentSource, initial: Locator?): OpenResult {
        val file: File = source.file
        if (!file.isFile || !file.canRead()) {
            return OpenResult.Failed(RenderFailure.CorruptedOrUnreadable)
        }
        val bytes = try {
            file.readBytes()
        } catch (_: Exception) {
            return OpenResult.Failed(RenderFailure.CorruptedOrUnreadable)
        }
        if (bytes.isEmpty()) {
            // Пустой Markdown — корректный пустой документ с одним блоком.
        } else if (bytes.any { it == 0.toByte() }) {
            return OpenResult.Failed(RenderFailure.CorruptedOrUnreadable)
        }
        val text = MarkdownTextDecoder.decode(bytes)
            ?: return OpenResult.Failed(RenderFailure.CorruptedOrUnreadable)
        val conversion = MarkdownConverter.convert(text)
        val model = conversion.model
        return OpenResult.Opened(
            FlowSession(
                engineId = ENGINE_ID,
                source = source,
                model = model,
                scheme = ANCHOR_SCHEME,
                initial = initial,
            ),
        )
    }

    companion object {
        const val ENGINE_ID_VALUE: String = "markdown-web"
        val ENGINE_ID: EngineId = EngineId(ENGINE_ID_VALUE)
        const val ANCHOR_SCHEME: String = "md-flow-1"
    }
}

/** Декодирование Markdown: UTF-8 (с BOM или без), fallback windows-1251. */
internal object MarkdownTextDecoder {
    fun decode(bytes: ByteArray): String? {
        if (bytes.isEmpty()) return ""
        val start = if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            3
        } else {
            0
        }
        val payload = bytes.copyOfRange(start, bytes.size)
        val utf8 = try {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(payload)).toString()
        } catch (_: CharacterCodingException) {
            null
        }
        val decoded = utf8 ?: try {
            val decoder = Charset.forName("windows-1251").newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE)
            decoder.decode(ByteBuffer.wrap(payload)).toString()
        } catch (_: Exception) {
            return null
        }
        return decoded
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .filter { ch -> ch == '\n' || ch == '\t' || (ch >= ' ' && ch != '\u007F') }
    }
}
