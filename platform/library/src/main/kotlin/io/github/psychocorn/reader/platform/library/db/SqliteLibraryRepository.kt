package io.github.psychocorn.reader.platform.library.db

import io.github.psychocorn.reader.core.library.model.Book
import io.github.psychocorn.reader.core.library.model.BookId
import io.github.psychocorn.reader.core.library.model.ContentUri
import io.github.psychocorn.reader.core.library.model.LibraryDocument
import io.github.psychocorn.reader.core.library.model.LibraryEntry
import io.github.psychocorn.reader.core.library.model.SourceBinding
import io.github.psychocorn.reader.core.library.port.LibraryRepository
import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.rendering.api.model.DocumentId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * SQL-репозиторий книг, документов и источников.
 *
 * Каждая изменяющая операция выполняется в одной транзакции, после чего
 * перечитывает публичный снимок библиотеки. Сортировка — по последнему
 * открытию, затем по дате добавления.
 */
class SqliteLibraryRepository(
    private val database: SqlDatabase,
    private val clock: () -> Long = { System.currentTimeMillis() },
) : LibraryRepository {
    private val _library = MutableStateFlow<List<LibraryEntry>>(emptyList())

    override fun observeLibrary(): Flow<List<LibraryEntry>> = _library.asStateFlow()

    override suspend fun refresh(): List<LibraryEntry> {
        val entries = database.read(::queryEntries)
        _library.value = entries
        return entries
    }

    /**
     * Обновление публичного снимка после уже закоммиченной записи. Сбой
     * чтения не должен превращать успешный COMMIT в отказ операции (иначе
     * сервис удалил бы уже установленный файл или освободил разрешение).
     * Кэш останется прежним; следующий refresh/observe повторит чтение.
     */
    private suspend fun refreshQuietly() {
        try {
            refresh()
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (_: Exception) {
        }
    }

    override suspend fun getBook(bookId: BookId): LibraryEntry? = database.read { connection ->
        queryEntries(connection, "WHERE b.id = ?", listOf(bookId.value)).firstOrNull()
    }

    override suspend fun insert(book: Book, document: LibraryDocument, source: SourceBinding) {
        database.write { connection ->
            connection.execSQL(
                "INSERT INTO books(id, title, created_at, updated_at, last_opened_at) VALUES(?, ?, ?, ?, ?)",
                listOf(book.id.value, book.title, book.createdAt, book.updatedAt, book.lastOpenedAt),
            )
            connection.execSQL(
                "INSERT INTO documents(id, book_id, format, sha256, size_bytes, imported_at) VALUES(?, ?, ?, ?, ?, ?)",
                listOf(
                    document.id.value,
                    document.bookId.value,
                    document.format.name,
                    document.sha256,
                    document.sizeBytes,
                    document.importedAt,
                ),
            )
            insertSource(connection, document.id, source)
        }
        refreshQuietly()
    }

    override suspend fun updateSource(documentId: DocumentId, source: SourceBinding): Boolean {
        val updated = database.write { connection ->
            val exists = connection.query(
                "SELECT 1 AS present FROM documents WHERE id = ?",
                listOf(documentId.value),
            ).isNotEmpty()
            if (!exists) return@write false
            updateSourceRow(connection, documentId, source)
            connection.execSQL(
                "UPDATE books SET updated_at = ? WHERE id = (SELECT book_id FROM documents WHERE id = ?)",
                listOf(clock(), documentId.value),
            )
            true
        }
        if (updated) refreshQuietly()
        return updated
    }

    override suspend fun replaceDocument(
        bookId: BookId,
        document: LibraryDocument,
        source: SourceBinding,
    ): Boolean {
        if (document.bookId != bookId) return false
        val replaced = database.write { connection ->
            val bookExists = connection.query(
                "SELECT 1 AS present FROM books WHERE id = ?",
                listOf(bookId.value),
            ).isNotEmpty()
            if (!bookExists) return@write false
            // Каскад удаляет чтение, закладки и старый источник.
            connection.execSQL("DELETE FROM documents WHERE book_id = ?", listOf(bookId.value))
            connection.execSQL(
                "INSERT INTO documents(id, book_id, format, sha256, size_bytes, imported_at) VALUES(?, ?, ?, ?, ?, ?)",
                listOf(
                    document.id.value,
                    bookId.value,
                    document.format.name,
                    document.sha256,
                    document.sizeBytes,
                    document.importedAt,
                ),
            )
            insertSource(connection, document.id, source)
            connection.execSQL(
                "UPDATE books SET updated_at = ? WHERE id = ?",
                listOf(document.importedAt, bookId.value),
            )
            true
        }
        if (replaced) refreshQuietly()
        return replaced
    }

    override suspend fun delete(bookId: BookId): Boolean {
        val existed = database.write { connection ->
            val present = connection.query(
                "SELECT 1 AS present FROM books WHERE id = ?",
                listOf(bookId.value),
            ).isNotEmpty()
            if (present) {
                connection.execSQL("DELETE FROM books WHERE id = ?", listOf(bookId.value))
            }
            present
        }
        if (existed) refreshQuietly()
        return existed
    }

    override suspend fun markOpened(bookId: BookId, at: Long): Boolean {
        val existed = database.write { connection ->
            val present = connection.query(
                "SELECT 1 AS present FROM books WHERE id = ?",
                listOf(bookId.value),
            ).isNotEmpty()
            if (present) {
                connection.execSQL(
                    "UPDATE books SET last_opened_at = ? WHERE id = ?",
                    listOf(at, bookId.value),
                )
            }
            present
        }
        if (existed) refreshQuietly()
        return existed
    }

    override suspend fun linkedContentUris(): Set<String> = database.read { connection ->
        connection.query(
            "SELECT content_uri FROM document_sources WHERE storage_kind = 'LINKED' AND content_uri IS NOT NULL",
        ).mapNotNull { it.stringOrNull("content_uri") }.toSet()
    }

    override suspend fun countLinkedReferences(contentUri: String): Int = database.read { connection ->
        connection.query(
            "SELECT COUNT(*) AS total FROM document_sources WHERE storage_kind = 'LINKED' AND content_uri = ?",
            listOf(contentUri),
        ).firstOrNull()?.long("total")?.toInt() ?: 0
    }

    private fun queryEntries(
        connection: SqlConnection,
        whereClause: String = "",
        args: List<Any?> = emptyList(),
    ): List<LibraryEntry> {
        val rows = connection.query(
            """
            SELECT b.id AS book_id, b.title AS title, b.created_at AS created_at,
                   b.updated_at AS updated_at, b.last_opened_at AS last_opened_at,
                   d.id AS document_id, d.format AS format, d.sha256 AS sha256,
                   d.size_bytes AS size_bytes, d.imported_at AS imported_at,
                   s.storage_kind AS storage_kind, s.relative_path AS relative_path,
                   s.content_uri AS content_uri, s.display_name AS display_name,
                   r.progress_fraction AS progress_fraction
            FROM books b
            JOIN documents d ON d.book_id = b.id
            JOIN document_sources s ON s.document_id = d.id
            LEFT JOIN reading_states r ON r.document_id = d.id
            $whereClause
            ORDER BY CASE WHEN b.last_opened_at IS NULL THEN 1 ELSE 0 END,
                     b.last_opened_at DESC, b.created_at DESC, b.id ASC
            """.trimIndent(),
            args,
        )
        return rows.mapNotNull { row -> row.toEntry() }
    }

    private fun SqlRow.toEntry(): LibraryEntry? {
        val format = runCatching { DocumentFormat.valueOf(string("format")) }.getOrNull() ?: return null
        val source = when (val kind = string("storage_kind")) {
            "MANAGED" -> SourceBinding.Managed(
                displayName = string("display_name"),
                relativePath = string("relative_path"),
            )

            "LINKED" -> SourceBinding.Linked(
                displayName = string("display_name"),
                contentUri = ContentUri(string("content_uri")),
            )

            else -> error("Неизвестный storage_kind: $kind")
        }
        return LibraryEntry(
            book = Book(
                id = BookId(string("book_id")),
                title = string("title"),
                createdAt = long("created_at"),
                updatedAt = long("updated_at"),
                lastOpenedAt = longOrNull("last_opened_at"),
            ),
            document = LibraryDocument(
                id = DocumentId(string("document_id")),
                bookId = BookId(string("book_id")),
                format = format,
                sha256 = string("sha256"),
                sizeBytes = long("size_bytes"),
                importedAt = long("imported_at"),
            ),
            source = source,
            progressFraction = doubleOrNull("progress_fraction"),
        )
    }

    private fun insertSource(connection: SqlConnection, documentId: DocumentId, source: SourceBinding) {
        connection.execSQL(
            "INSERT INTO document_sources(document_id, storage_kind, relative_path, content_uri, display_name) VALUES(?, ?, ?, ?, ?)",
            listOf(documentId.value) + source.toColumns(),
        )
    }

    private fun updateSourceRow(connection: SqlConnection, documentId: DocumentId, source: SourceBinding) {
        val columns = source.toColumns()
        connection.execSQL(
            "UPDATE document_sources SET storage_kind = ?, relative_path = ?, content_uri = ?, display_name = ? WHERE document_id = ?",
            columns + documentId.value,
        )
    }

    /** Возвращает [storage_kind, relative_path, content_uri, display_name]. */
    private fun SourceBinding.toColumns(): List<Any?> = when (this) {
        is SourceBinding.Managed -> listOf("MANAGED", relativePath, null, displayName)
        is SourceBinding.Linked -> listOf("LINKED", null, contentUri.value, displayName)
    }
}
