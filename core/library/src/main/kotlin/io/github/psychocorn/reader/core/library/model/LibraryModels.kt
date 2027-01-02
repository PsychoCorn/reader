package io.github.psychocorn.reader.core.library.model

import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.RenderPreferences

data class Book(
    val id: BookId,
    val title: String,
    val createdAt: Long,
    val updatedAt: Long,
    val lastOpenedAt: Long? = null,
)

/** Текущая версия содержимого книги. */
data class LibraryDocument(
    val id: DocumentId,
    val bookId: BookId,
    val format: DocumentFormat,
    val sha256: String,
    val sizeBytes: Long,
    val importedAt: Long,
)

/** Способ владения источником. */
sealed interface SourceBinding {
    val displayName: String

    /** Управляемая неизменяемая копия внутри приватного каталога библиотеки. */
    data class Managed(
        override val displayName: String,
        val relativePath: String,
    ) : SourceBinding

    /** Файл пользователя, связанный сохраняемым разрешением на чтение. */
    data class Linked(
        override val displayName: String,
        val contentUri: ContentUri,
    ) : SourceBinding
}

data class LibraryEntry(
    val book: Book,
    val document: LibraryDocument,
    val source: SourceBinding,
    val progressFraction: Double? = null,
)

data class ReadingSnapshot(
    val locator: Locator,
    val progressFraction: Double,
    val updatedAt: Long,
)

data class Bookmark(
    val id: BookmarkId,
    val documentId: DocumentId,
    val start: Locator,
    val end: Locator? = null,
    val quote: String? = null,
    val comment: String = "",
    val createdAt: Long,
    val updatedAt: Long,
)

/** Книга, открытая для движка; lease принадлежит владельцу сеанса. */
data class OpenedBook(
    val bookId: BookId,
    val title: String,
    val source: DocumentSource,
    val lease: AutoCloseable,
    val initialLocator: Locator?,
    val preferences: RenderPreferences,
    /**
     * Внешний URI, по которому фактически открыто содержимое: сохранённый
     * contentUri LINKED-записи или входящий URI временной сессионной копии.
     * Служит базой относительных ссылок; для MANAGED — null.
     */
    val originUri: ContentUri? = null,
)

enum class ImportMode { MANAGED, LINKED }

enum class ImportFailure {
    UNSUPPORTED_FORMAT,
    CORRUPTED,
    ACCESS_DENIED,
    STORAGE_FAILURE,
}

sealed interface ImportResult {
    data class Imported(val bookId: BookId) : ImportResult

    data class Rejected(val reason: ImportFailure) : ImportResult
}

enum class SourceUnavailableReason {
    NOT_FOUND,
    ACCESS_LOST,
    UNREADABLE,
    INTEGRITY_MISMATCH,
}

sealed interface OpenBookResult {
    data class Ready(val book: OpenedBook) : OpenBookResult

    data class SourceUnavailable(
        val bookId: BookId,
        val displayName: String,
        val reason: SourceUnavailableReason,
    ) : OpenBookResult

    data class ContentChanged(
        val bookId: BookId,
        val displayName: String,
    ) : OpenBookResult
}

/** Причина, по которой сохранённый источник нельзя открыть прямо сейчас. */
sealed interface SourceIssueKind {
    data class Unavailable(val reason: SourceUnavailableReason) : SourceIssueKind

    data object ContentChanged : SourceIssueKind
}

/**
 * Событие для UI: книгу нельзя открыть, запись остаётся в библиотеке.
 * Показывается модальным диалогом с восстановлением/удалением/отменой.
 */
data class SourceIssue(
    val bookId: BookId,
    val displayName: String,
    val kind: SourceIssueKind,
)

enum class RelinkFailure {
    UNSUPPORTED_FORMAT,
    CORRUPTED,
    ACCESS_DENIED,
    STORAGE_FAILURE,
    UNKNOWN_BOOK,
    CANCELLED,
}

sealed interface RelinkResult {
    data class RelinkedSameContent(val bookId: BookId) : RelinkResult

    data class ConfirmationRequired(val candidate: RelinkCandidate) : RelinkResult

    data class ReplacedContent(
        val bookId: BookId,
        val documentId: DocumentId,
    ) : RelinkResult

    data object StaleCandidate : RelinkResult

    data class Rejected(val reason: RelinkFailure) : RelinkResult
}

sealed interface DeleteResult {
    /** [existed] позволяет отличить удаление от идемпотентного повтора. */
    data class Deleted(val existed: Boolean) : DeleteResult
}

/**
 * Кандидат на восстановление/замену источника.
 *
 * Не меняет БД до [LibraryService.commitRelink]. Владеет временным файлом:
 * [close] идемпотентно освобождает его; успешный commit закрывает кандидата
 * во всех исходах.
 */
class RelinkCandidate(
    val id: String,
    val bookId: BookId,
    val expectedDocumentId: DocumentId,
    val expectedFormat: DocumentFormat,
    val expectedSha256: String,
    val candidateSha256: String,
    val format: DocumentFormat,
    val sizeBytes: Long,
    val displayName: String,
    val mode: ImportMode,
    private val onClose: () -> Unit,
) : AutoCloseable {
    private val closed = java.util.concurrent.atomic.AtomicBoolean(false)

    val isClosed: Boolean
        get() = closed.get()

    override fun close() {
        if (closed.compareAndSet(false, true)) onClose()
    }
}
