package io.github.psychocorn.reader.feature.reader

import android.net.Uri
import io.github.psychocorn.reader.core.library.model.BookId
import io.github.psychocorn.reader.core.library.model.Bookmark
import io.github.psychocorn.reader.core.library.model.BookmarkId
import io.github.psychocorn.reader.core.library.model.ContentUri
import io.github.psychocorn.reader.core.library.model.DeleteResult
import io.github.psychocorn.reader.core.library.model.ExternalOpenInspection
import io.github.psychocorn.reader.core.library.model.ExternalPreviewResult
import io.github.psychocorn.reader.core.library.model.ImportFailure
import io.github.psychocorn.reader.core.library.model.ImportMode
import io.github.psychocorn.reader.core.library.model.ImportResult
import io.github.psychocorn.reader.core.library.model.LibraryEntry
import io.github.psychocorn.reader.core.library.model.OpenedBook
import io.github.psychocorn.reader.core.library.model.OpenBookResult
import io.github.psychocorn.reader.core.library.model.RelinkCandidate
import io.github.psychocorn.reader.core.library.model.RelinkResult
import io.github.psychocorn.reader.core.library.model.SourceUnavailableReason
import io.github.psychocorn.reader.core.library.port.BookmarkRepository
import io.github.psychocorn.reader.core.library.port.PreferencesRepository
import io.github.psychocorn.reader.core.library.port.ReadingRepository
import io.github.psychocorn.reader.core.library.model.ReadingSnapshot
import io.github.psychocorn.reader.core.library.service.LibraryService
import io.github.psychocorn.reader.rendering.api.model.DocumentDescriptor
import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.RenderPreferences
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

class TrackingLease : AutoCloseable {
    private val closed = AtomicBoolean(false)
    val isClosed: Boolean get() = closed.get()

    override fun close() {
        closed.set(true)
    }
}

data class SavedReading(
    val documentId: DocumentId,
    val locator: Locator,
    val progressFraction: Double,
    val at: Long,
)

class FakeReadingRepository : ReadingRepository {
    val saved = mutableListOf<SavedReading>()
    val stored = mutableMapOf<DocumentId, ReadingSnapshot>()

    override suspend fun load(documentId: DocumentId): ReadingSnapshot? = stored[documentId]

    override suspend fun save(
        documentId: DocumentId,
        locator: Locator,
        progressFraction: Double,
        at: Long,
    ) {
        saved += SavedReading(documentId, locator, progressFraction, at)
        stored[documentId] = ReadingSnapshot(locator, progressFraction, at)
    }
}

class FakePreferencesRepository(initial: RenderPreferences = RenderPreferences()) : PreferencesRepository {
    var stored: RenderPreferences = initial
    val saved = mutableListOf<RenderPreferences>()

    override suspend fun load(): RenderPreferences = stored

    override suspend fun save(preferences: RenderPreferences) {
        stored = preferences
        saved += preferences
    }
}

class FakeBookmarkRepository : BookmarkRepository {
    val flow = MutableStateFlow<List<Bookmark>>(emptyList())
    val commentsUpdated = mutableListOf<Pair<BookmarkId, String>>()

    override fun observe(documentId: DocumentId): Flow<List<Bookmark>> =
        flow.map { all -> all.filter { it.documentId == documentId } }

    override suspend fun list(documentId: DocumentId): List<Bookmark> =
        flow.value.filter { it.documentId == documentId }

    override suspend fun add(bookmark: Bookmark) {
        flow.value = flow.value + bookmark
    }

    override suspend fun updateComment(bookmarkId: BookmarkId, comment: String, at: Long): Boolean {
        var found = false
        flow.value = flow.value.map { bookmark ->
            if (bookmark.id == bookmarkId) {
                found = true
                bookmark.copy(comment = comment, updatedAt = at)
            } else {
                bookmark
            }
        }
        if (found) commentsUpdated += bookmarkId to comment
        return found
    }

    override suspend fun delete(bookmarkId: BookmarkId): Boolean {
        val before = flow.value.size
        flow.value = flow.value.filterNot { it.id == bookmarkId }
        return flow.value.size != before
    }
}

class FakeLibraryService : LibraryService {
    data class Plan(
        val documentId: DocumentId,
        val displayName: String,
        val format: DocumentFormat = DocumentFormat.TXT,
        val initialLocator: Locator? = null,
        val preferences: RenderPreferences = RenderPreferences(),
        val originUri: ContentUri? = null,
    )

    val entries = MutableStateFlow<List<LibraryEntry>>(emptyList())
    val plans = mutableMapOf<BookId, Plan>()
    val openedBookIds = mutableListOf<BookId>()
    val externalOpenedRequests = mutableListOf<Pair<BookId, ContentUri>>()
    val markedOpened = mutableListOf<Pair<BookId, Long>>()
    val leases = mutableListOf<TrackingLease>()
    var openGate: CompletableDeferred<Unit>? = null
    var openInterceptor: ((BookId) -> OpenBookResult?)? = null
    var inspection: ExternalOpenInspection? = null
    var inspectGate: CompletableDeferred<Unit>? = null
    var previewResult: ExternalPreviewResult? = null
    var importResult: ImportResult? = null
    val inspectedUris = mutableListOf<ContentUri>()
    val previewedUris = mutableListOf<ContentUri>()
    val importedRequests = mutableListOf<Pair<ContentUri, ImportMode>>()

    fun addPlan(bookId: BookId, plan: Plan) {
        plans[bookId] = plan
    }

    override fun observeLibrary(): Flow<List<LibraryEntry>> = entries

    override suspend fun importDocument(uri: ContentUri, mode: ImportMode): ImportResult {
        importedRequests += uri to mode
        return importResult ?: ImportResult.Rejected(ImportFailure.STORAGE_FAILURE)
    }

    override suspend fun inspectExternalDocument(uri: ContentUri): ExternalOpenInspection {
        inspectedUris += uri
        inspectGate?.await()
        return inspection ?: ExternalOpenInspection.NotInLibrary("Документ")
    }

    override suspend fun prepareExternalPreview(uri: ContentUri): ExternalPreviewResult {
        previewedUris += uri
        return previewResult ?: ExternalPreviewResult.Rejected(ImportFailure.UNSUPPORTED_FORMAT)
    }

    override suspend fun openBook(bookId: BookId): OpenBookResult = withContext(NonCancellable) {
        openedBookIds += bookId
        // Имитируем невозвратную сервисную операцию: отмена ожидания в
        // ViewModel не должна отменять уже начатое чтение внутри библиотеки.
        // Поздний OpenedBook обязан быть освобождён вызывающим.
        openGate?.await()
        openInterceptor?.invoke(bookId)?.let { return@withContext it }
        val plan = plans[bookId]
            ?: return@withContext OpenBookResult.SourceUnavailable(
                bookId,
                "Неизвестная книга",
                SourceUnavailableReason.NOT_FOUND,
            )
        val lease = TrackingLease()
        leases += lease
        val descriptor = DocumentDescriptor(
            id = plan.documentId,
            displayName = plan.displayName,
            format = plan.format,
            sizeBytes = 10,
        )
        val source = object : DocumentSource {
            override val descriptor: DocumentDescriptor = descriptor
            override val file: File = File("unused-${plan.documentId.value}.fake")
            override val uri: Uri
                get() = error("Фейковый движок не читает Uri")
        }
        OpenBookResult.Ready(
            OpenedBook(
                bookId = bookId,
                title = plan.displayName,
                source = source,
                lease = lease,
                initialLocator = plan.initialLocator,
                preferences = plan.preferences,
                originUri = plan.originUri,
            ),
        )
    }

    override suspend fun openExternalBook(bookId: BookId, uri: ContentUri): OpenBookResult {
        externalOpenedRequests += bookId to uri
        return openBook(bookId)
    }

    override suspend fun prepareRelink(bookId: BookId, uri: ContentUri): RelinkResult =
        RelinkResult.Rejected(io.github.psychocorn.reader.core.library.model.RelinkFailure.UNKNOWN_BOOK)

    override suspend fun commitRelink(candidate: RelinkCandidate, replaceContent: Boolean): RelinkResult =
        RelinkResult.StaleCandidate

    override suspend fun discardRelink(candidate: RelinkCandidate) {
        candidate.close()
    }

    override suspend fun deleteBook(bookId: BookId): DeleteResult = DeleteResult.Deleted(false)

    override suspend fun markOpened(bookId: BookId, at: Long): Boolean {
        markedOpened += bookId to at
        entries.value = entries.value.map { entry ->
            if (entry.book.id == bookId) entry.copy(book = entry.book.copy(lastOpenedAt = at)) else entry
        }
        return true
    }
}
