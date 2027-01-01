package io.github.psychocorn.reader.rendering.pdf

import android.content.Context
import android.net.Uri
import androidx.pdf.PdfDocument
import androidx.pdf.PdfLoader
import androidx.pdf.PdfPasswordException
import androidx.pdf.SandboxedPdfLoader
import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import io.github.psychocorn.reader.rendering.api.model.EngineId
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.session.OpenResult
import io.github.psychocorn.reader.rendering.api.session.RenderFailure
import io.github.psychocorn.reader.rendering.api.session.RenderingEngine
import java.io.Closeable
import java.io.FileInputStream
import java.io.IOException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * PDF-движок на AndroidX PDF (`androidx.pdf:pdf-viewer` + `pdf-document-service`).
 *
 * Открытие выполняется на [ioDispatcher] (по умолчанию [Dispatchers.IO]):
 * проверяется формат/файл, затем документ загружается через
 * [SandboxedPdfLoader] (sandbox-сервис из AAR). Наружу ошибки не бросаются,
 * кроме отмены корутины: штатные сбои кодируются [OpenResult.Failed].
 *
 * [DocumentSource.uri] — `content://` нашего FileProvider; библиотека открывает
 * его через [android.content.ContentResolver.openFileDescriptor].
 */
class PdfRenderingEngine internal constructor(
    private val opener: PdfDocumentOpener,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : RenderingEngine {
    /** Продакшн-конструктор: получает application context. */
    constructor(context: Context) : this(SandboxedPdfDocumentOpener(context.applicationContext))

    override val id: EngineId = ENGINE_ID

    override fun supports(format: DocumentFormat): Boolean = format == DocumentFormat.PDF

    override suspend fun open(source: DocumentSource, initial: Locator?): OpenResult {
        if (!supports(source.descriptor.format)) {
            return OpenResult.Failed(RenderFailure.UnsupportedFormat)
        }
        var handle: PdfDocumentHandle? = null
        return try {
            withContext(ioDispatcher) {
                val validationFailure = PdfFileValidator.validate(source)
                if (validationFailure != null) {
                    return@withContext OpenResult.Failed(validationFailure)
                }
                val opened = opener.open(source.uri)
                handle = opened
                val pageCount = opened.document.pageCount
                if (pageCount <= 0) {
                    opened.close()
                    handle = null
                    return@withContext OpenResult.Failed(RenderFailure.CorruptedOrUnreadable)
                }
                OpenResult.Opened(
                    PdfSession(
                        engineId = id,
                        source = source,
                        handle = opened,
                        initial = initial,
                    ),
                )
            }
        } catch (error: CancellationException) {
            handle?.close()
            throw error
        } catch (_: PdfPasswordException) {
            handle?.close()
            OpenResult.Failed(RenderFailure.PasswordRequired)
        } catch (_: IOException) {
            handle?.close()
            OpenResult.Failed(RenderFailure.CorruptedOrUnreadable)
        } catch (_: Throwable) {
            handle?.close()
            OpenResult.Failed(RenderFailure.Internal)
        }
    }

    companion object {
        /** Строковое значение фиксированного [EngineId]. */
        const val ENGINE_ID_VALUE: String = "androidx-pdf"

        /** Фиксированный идентификатор движка для реестра и `ReaderAssembly`. */
        val ENGINE_ID: EngineId = EngineId(ENGINE_ID_VALUE)
    }
}

/**
 * Тестовый шов между движком и AndroidX PDF: в продакшне открывает документ
 * через sandbox-сервис, в тестах может вернуть детерминированный документ.
 */
internal fun interface PdfDocumentOpener {
    suspend fun open(uri: Uri): PdfDocumentHandle
}

/** Продакшн-реализация: [SandboxedPdfLoader] + [PdfDocumentHandle]. */
internal class SandboxedPdfDocumentOpener(context: Context) : PdfDocumentOpener {
    private val appContext: Context = context.applicationContext

    override suspend fun open(uri: Uri): PdfDocumentHandle {
        val loader = SandboxedPdfLoader(appContext)
        val document: PdfDocument = loader.openDocument(uri)
        return PdfDocumentHandle(
            document = document,
            loader = loader,
            closeExecutor = CLOSE_EXECUTOR,
        )
    }

    private companion object {
        /**
         * `SandboxedPdfDocument.close()` помечен `@WorkerThread` (IPC в
         * sandbox-сервис), поэтому реальное закрытие уходит с главного потока.
         */
        val CLOSE_EXECUTOR: Executor by lazy {
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "reader-pdf-close").apply { isDaemon = true }
            }
        }
    }
}

/**
 * Владелец [PdfDocument] и загрузчика. [close] закрывает документ ровно один
 * раз; повторные вызовы игнорируются. В продакшне [closeExecutor] фоновый,
 * в тестах по умолчанию закрытие выполняется синхронно.
 */
internal class PdfDocumentHandle(
    val document: PdfDocument,
    @Suppress("unused") private val loader: PdfLoader? = null,
    private val closeExecutor: Executor = Executor { it.run() },
) : Closeable {
    private val closed = AtomicBoolean(false)

    val isClosed: Boolean get() = closed.get()

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        val closeAction = Runnable {
            try {
                document.close()
            } catch (_: Throwable) {
                // close обязан быть безопасным: ошибка освобождения не должна
                // превращать уже закрытый сеанс в исключение.
            }
        }
        try {
            closeExecutor.execute(closeAction)
        } catch (_: Throwable) {
            closeAction.run()
        }
    }
}

/**
 * Дешёвая проверка локального файла до обращения к sandbox-сервису.
 *
 * Формат уже выбран [DocumentFormat.PDF]; содержимое обязано начинаться
 * PDF-сигнатурой в первых 1024 байтах (PDF ISO 32000 допускает мусор перед
 * заголовком в этом окне). Иначе документ считается повреждённым.
 */
internal object PdfFileValidator {
    private val HEADER = "%PDF-".toByteArray(Charsets.US_ASCII)
    private const val HEADER_WINDOW = 1024

    fun validate(source: DocumentSource): RenderFailure? {
        if (source.descriptor.format != DocumentFormat.PDF) {
            return RenderFailure.UnsupportedFormat
        }
        val file = try {
            source.file
        } catch (_: Throwable) {
            return RenderFailure.CorruptedOrUnreadable
        }
        return try {
            if (!file.isFile || !file.canRead() || file.length() <= 0L) {
                return RenderFailure.CorruptedOrUnreadable
            }
            FileInputStream(file).use { input ->
                val buffer = ByteArray(HEADER_WINDOW)
                var total = 0
                while (total < HEADER_WINDOW) {
                    val read = input.read(buffer, total, HEADER_WINDOW - total)
                    if (read < 0) break
                    total += read
                }
                if (containsHeader(buffer, total)) {
                    null
                } else {
                    RenderFailure.CorruptedOrUnreadable
                }
            }
        } catch (_: IOException) {
            RenderFailure.CorruptedOrUnreadable
        } catch (_: SecurityException) {
            RenderFailure.CorruptedOrUnreadable
        }
    }

    private fun containsHeader(bytes: ByteArray, length: Int): Boolean {
        if (length < HEADER.size) return false
        outer@ for (start in 0..(length - HEADER.size)) {
            for (offset in HEADER.indices) {
                if (bytes[start + offset] != HEADER[offset]) continue@outer
            }
            return true
        }
        return false
    }
}
