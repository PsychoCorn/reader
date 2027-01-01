package io.github.psychocorn.reader.platform.documents

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import io.github.psychocorn.reader.rendering.api.model.DocumentDescriptor
import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import io.github.psychocorn.reader.rendering.api.session.RenderFailure
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

sealed interface PreparedDocument {
    data class Ready(val source: DocumentSource, val lease: DocumentLease) : PreparedDocument

    data class Failed(val reason: RenderFailure) : PreparedDocument
}

/**
 * Временная копия выбранного документа на время сеанса.
 *
 * Принадлежит оболочке: движок лишь читает [source], а закрытие lease
 * удаляет каталог сеанса. Повторное закрытие безопасно.
 */
class DocumentLease internal constructor(
    val source: DocumentSource,
    internal val directory: File,
) : AutoCloseable {
    private val closed = AtomicBoolean(false)

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        directory.deleteRecursively()
    }
}

/**
 * Потоково копирует выбранный через SAF файл во временный каталог cacheDir,
 * определяет формат по содержимому и выдаёт [DocumentSource] с FileProvider-URI.
 *
 * Имя исходного файла используется только как подпись и не участвует в пути.
 */
class DocumentOpener(
    context: Context,
    private val baseDirectory: File = File(context.applicationContext.cacheDir, STORAGE_DIRECTORY),
) {
    private val appContext = context.applicationContext
    private val authority: String = resolveAuthority(appContext)

    suspend fun prepare(uri: Uri): PreparedDocument = withContext(Dispatchers.IO) {
        val displayName = resolveDisplayName(uri)
        val token = UUID.randomUUID().toString().replace("-", "")
        baseDirectory.mkdirs()
        val directory = File(baseDirectory, token)
        if (!directory.exists() && !directory.mkdirs()) {
            return@withContext PreparedDocument.Failed(RenderFailure.Internal)
        }
        val file = File(directory, "document")
        val copied = try {
            appContext.contentResolver.openInputStream(uri)?.use { input ->
                file.outputStream().buffered().use { output -> input.copyTo(output, 64 * 1024) }
                true
            } ?: false
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        }
        if (!copied) {
            directory.deleteRecursively()
            return@withContext PreparedDocument.Failed(RenderFailure.CorruptedOrUnreadable)
        }
        val detected = when (val detection = FormatDetector.detect(file, displayName)) {
            is FormatDetection.Detected -> detection.format
            FormatDetection.Unsupported -> {
                directory.deleteRecursively()
                return@withContext PreparedDocument.Failed(RenderFailure.UnsupportedFormat)
            }

            FormatDetection.Corrupted -> {
                directory.deleteRecursively()
                return@withContext PreparedDocument.Failed(RenderFailure.CorruptedOrUnreadable)
            }
        }
        val descriptor = DocumentDescriptor(
            id = DocumentId("doc-$token"),
            displayName = displayName,
            format = detected,
            sizeBytes = file.length(),
        )
        val contentUri = try {
            FileProvider.getUriForFile(appContext, authority, file)
        } catch (_: IllegalArgumentException) {
            directory.deleteRecursively()
            return@withContext PreparedDocument.Failed(RenderFailure.Internal)
        }
        val source = object : DocumentSource {
            override val descriptor: DocumentDescriptor = descriptor
            override val file: File = file
            override val uri: Uri = contentUri
        }
        PreparedDocument.Ready(source, DocumentLease(source, directory))
    }

    /**
     * Удаляет каталоги прошлых сеансов. Вызывать только при холодном старте,
     * когда активного сеанса нет: при повороте ViewModel и его файлы ещё живы.
     */
    fun cleanupStaleSessions() {
        baseDirectory.listFiles()?.forEach { directory ->
            if (directory.isDirectory) directory.deleteRecursively()
        }
    }

    private fun resolveDisplayName(uri: Uri): String {
        val queried = try {
            appContext.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) cursor.getString(index) else null
                } else {
                    null
                }
            }
        } catch (_: Exception) {
            null
        }
        return queried?.trim()?.takeIf { it.isNotEmpty() }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.trim()?.takeIf { it.isNotEmpty() }
            ?: "Документ"
    }

    private fun resolveAuthority(context: Context): String {
        return try {
            val providers = context.packageManager
                .getPackageInfo(context.packageName, PackageManager.GET_PROVIDERS)
                .providers
                ?.filter { it.authority?.endsWith(AUTHORITY_SUFFIX) == true }
            providers?.firstOrNull()?.authority ?: (context.packageName + AUTHORITY_SUFFIX)
        } catch (_: Exception) {
            context.packageName + AUTHORITY_SUFFIX
        }
    }

    companion object {
        const val AUTHORITY_SUFFIX: String = ".reader.documents"
        const val STORAGE_DIRECTORY: String = "reader-documents"
        const val FILE_PROVIDER_PATH_NAME: String = "reader_documents"
    }
}
