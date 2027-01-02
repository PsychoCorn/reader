package io.github.psychocorn.reader.platform.library.files

import android.net.Uri
import io.github.psychocorn.reader.core.library.model.LibraryEntry
import io.github.psychocorn.reader.core.library.model.OpenedBook
import io.github.psychocorn.reader.core.library.model.OpenBookResult
import io.github.psychocorn.reader.core.library.model.SourceBinding
import io.github.psychocorn.reader.core.library.model.SourceUnavailableReason
import io.github.psychocorn.reader.rendering.api.model.DocumentDescriptor
import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.RenderPreferences
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Превращает запись библиотеки в DocumentSource для движка.
 *
 * MANAGED: проверяет канонический путь, размер и SHA-256, выдаёт постоянный
 * файл и удерживающую lease. LINKED: проверяет сохранённое разрешение,
 * копирует URI в cacheDir с подсчётом SHA-256 и выдаёт удаляемую lease.
 *
 * Это единственное место, где различаются два способа хранения; движки и
 * ReaderViewModel выбора не видят.
 */
class LibrarySessionSourceFactory(
    private val fileStore: ManagedFileStore,
    private val gateway: ExternalSourceGateway,
    private val uriBuilder: (File) -> Uri,
    private val cacheDirectory: File,
    private val scheduleRelease: (suspend () -> Unit) -> Unit,
) {
    private val holdCounts = mutableMapOf<String, Int>()
    private val pendingDeletes = mutableSetOf<String>()
    private val pendingReplacements = mutableMapOf<String, StagedFile>()

    fun open(
        entry: LibraryEntry,
        initialLocator: Locator?,
        preferences: RenderPreferences,
    ): OpenBookResult {
        val initial = initialLocator?.takeIf { it.documentId == entry.document.id }
        return when (val source = entry.source) {
            is SourceBinding.Managed -> openManaged(entry, source, initial, preferences)
            is SourceBinding.Linked -> openLinked(entry, source, initial, preferences)
        }
    }

    /**
     * Устанавливает управляемую копию. Если старый объект удерживает активный
     * сеанс, замена откладывается до освобождения последней lease.
     */
    fun installManaged(relativePath: String, staged: StagedFile) {
        if ((holdCounts[relativePath] ?: 0) > 0) {
            pendingReplacements.remove(relativePath)?.let(fileStore::discard)
            pendingReplacements[relativePath] = staged
        } else {
            fileStore.installAt(relativePath, staged)
        }
    }

    /** Помечает управляемый файл на удаление; удерживаемая копия ждёт lease. */
    fun requestDeleteManaged(relativePath: String) {
        pendingDeletes += relativePath
        if ((holdCounts[relativePath] ?: 0) == 0) {
            pendingDeletes.remove(relativePath)
            fileStore.deleteObject(relativePath)
        }
    }

    private fun openManaged(
        entry: LibraryEntry,
        source: SourceBinding.Managed,
        initial: Locator?,
        preferences: RenderPreferences,
    ): OpenBookResult {
        val document = entry.document
        val verification = fileStore.verifyManaged(
            documentId = document.id,
            relativePath = source.relativePath,
            expectedSha256 = document.sha256,
            expectedSize = document.sizeBytes,
        )
        when (verification) {
            ManagedVerification.NOT_FOUND -> return unavailable(entry, SourceUnavailableReason.NOT_FOUND)
            ManagedVerification.UNREADABLE -> return unavailable(entry, SourceUnavailableReason.UNREADABLE)
            ManagedVerification.MISMATCH -> return unavailable(entry, SourceUnavailableReason.INTEGRITY_MISMATCH)
            ManagedVerification.OK -> Unit
        }
        val file = fileStore.resolveObject(source.relativePath)
            ?: return unavailable(entry, SourceUnavailableReason.INTEGRITY_MISMATCH)
        val contentUri = try {
            uriBuilder(file)
        } catch (_: Exception) {
            return unavailable(entry, SourceUnavailableReason.UNREADABLE)
        }
        holdCounts[source.relativePath] = (holdCounts[source.relativePath] ?: 0) + 1
        val documentSource = documentSource(
            id = document.id,
            displayName = source.displayName,
            format = document.format,
            sizeBytes = document.sizeBytes,
            file = file,
            uri = contentUri,
        )
        return OpenBookResult.Ready(
            OpenedBook(
                bookId = entry.book.id,
                title = entry.book.title,
                source = documentSource,
                lease = ManagedHoldingLease(source.relativePath),
                initialLocator = initial,
                preferences = preferences,
            ),
        )
    }

    private fun openLinked(
        entry: LibraryEntry,
        source: SourceBinding.Linked,
        initial: Locator?,
        preferences: RenderPreferences,
    ): OpenBookResult {
        val document = entry.document
        if (!gateway.hasPersistedReadPermission(source.contentUri)) {
            return unavailable(entry, SourceUnavailableReason.ACCESS_LOST)
        }
        val opened = when (val result = gateway.openInput(source.contentUri)) {
            is UriOpenResult.Failed -> when (result.failure) {
                UriFailure.NOT_FOUND -> return unavailable(entry, SourceUnavailableReason.NOT_FOUND)
                UriFailure.ACCESS_LOST -> return unavailable(entry, SourceUnavailableReason.ACCESS_LOST)
                UriFailure.UNREADABLE -> return unavailable(entry, SourceUnavailableReason.UNREADABLE)
            }

            is UriOpenResult.Opened -> result
        }
        if (!cacheDirectory.isDirectory && !cacheDirectory.mkdirs()) {
            try {
                opened.stream.close()
            } catch (_: IOException) {
            }
            return unavailable(entry, SourceUnavailableReason.UNREADABLE)
        }
        val sessionDirectory = File(cacheDirectory, "linked-" + UUID.randomUUID().toString().replace("-", ""))
        if (!sessionDirectory.mkdirs()) {
            try {
                opened.stream.close()
            } catch (_: IOException) {
            }
            return unavailable(entry, SourceUnavailableReason.UNREADABLE)
        }
        val file = File(sessionDirectory, "document")
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        val copied = try {
            opened.stream.use { input ->
                FileOutputStream(file).buffered(64 * 1024).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        size += read
                    }
                }
            }
            true
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        }
        if (!copied) {
            sessionDirectory.deleteRecursively()
            return unavailable(entry, SourceUnavailableReason.UNREADABLE)
        }
        val sha256 = hex(digest.digest())
        if (sha256 != document.sha256 || size != document.sizeBytes) {
            sessionDirectory.deleteRecursively()
            return OpenBookResult.ContentChanged(entry.book.id, source.displayName)
        }
        val contentUri = try {
            uriBuilder(file)
        } catch (_: Exception) {
            sessionDirectory.deleteRecursively()
            return unavailable(entry, SourceUnavailableReason.UNREADABLE)
        }
        val documentSource = documentSource(
            id = document.id,
            displayName = source.displayName,
            format = document.format,
            sizeBytes = document.sizeBytes,
            file = file,
            uri = contentUri,
        )
        return OpenBookResult.Ready(
            OpenedBook(
                bookId = entry.book.id,
                title = entry.book.title,
                source = documentSource,
                lease = LinkedSessionLease(sessionDirectory),
                initialLocator = initial,
                preferences = preferences,
                originUri = source.contentUri,
            ),
        )
    }

    private fun releaseManagedHold(relativePath: String) {
        val count = holdCounts[relativePath] ?: return
        if (count > 1) {
            holdCounts[relativePath] = count - 1
            return
        }
        holdCounts.remove(relativePath)
        pendingReplacements.remove(relativePath)?.let { staged ->
            try {
                fileStore.installAt(relativePath, staged)
            } catch (_: Exception) {
                fileStore.discard(staged)
            }
        }
        if (pendingDeletes.remove(relativePath)) {
            fileStore.deleteObject(relativePath)
        }
    }

    private fun unavailable(entry: LibraryEntry, reason: SourceUnavailableReason): OpenBookResult =
        OpenBookResult.SourceUnavailable(
            bookId = entry.book.id,
            displayName = entry.source.displayName,
            reason = reason,
        )

    private fun documentSource(
        id: io.github.psychocorn.reader.rendering.api.model.DocumentId,
        displayName: String,
        format: io.github.psychocorn.reader.rendering.api.model.DocumentFormat,
        sizeBytes: Long,
        file: File,
        uri: Uri,
    ): DocumentSource {
        val descriptor = DocumentDescriptor(
            id = id,
            displayName = displayName,
            format = format,
            sizeBytes = sizeBytes,
        )
        return object : DocumentSource {
            override val descriptor: DocumentDescriptor = descriptor
            override val file: File = file
            override val uri: Uri = uri
        }
    }

    private inner class ManagedHoldingLease(private val relativePath: String) : AutoCloseable {
        private val closed = AtomicBoolean(false)

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            scheduleRelease { releaseManagedHold(relativePath) }
        }
    }

    private inner class LinkedSessionLease(private val directory: File) : AutoCloseable {
        private val closed = AtomicBoolean(false)

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            scheduleRelease {
                try {
                    directory.deleteRecursively()
                } catch (_: Exception) {
                }
            }
        }
    }
}

internal fun hex(bytes: ByteArray): String {
    val digits = "0123456789abcdef"
    val result = CharArray(bytes.size * 2)
    bytes.forEachIndexed { index, value ->
        val unsigned = value.toInt() and 0xFF
        result[index * 2] = digits[unsigned ushr 4]
        result[index * 2 + 1] = digits[unsigned and 0x0F]
    }
    return String(result)
}
