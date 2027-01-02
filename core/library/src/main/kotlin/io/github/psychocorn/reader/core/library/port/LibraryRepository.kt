package io.github.psychocorn.reader.core.library.port

import io.github.psychocorn.reader.core.library.model.Book
import io.github.psychocorn.reader.core.library.model.BookId
import io.github.psychocorn.reader.core.library.model.LibraryDocument
import io.github.psychocorn.reader.core.library.model.LibraryEntry
import io.github.psychocorn.reader.core.library.model.SourceBinding
import io.github.psychocorn.reader.rendering.api.model.DocumentId
import kotlinx.coroutines.flow.Flow

/**
 * Доступ к books/documents/document_sources. Хранит инвариант «книга + один
 * текущий документ + один источник» в транзакции.
 */
interface LibraryRepository {
    fun observeLibrary(): Flow<List<LibraryEntry>>

    /** Перечитывает снимок библиотеки и публикует его в observeLibrary(). */
    suspend fun refresh(): List<LibraryEntry>

    suspend fun getBook(bookId: BookId): LibraryEntry?

    suspend fun insert(book: Book, document: LibraryDocument, source: SourceBinding)

    suspend fun updateSource(documentId: DocumentId, source: SourceBinding): Boolean

    suspend fun replaceDocument(
        bookId: BookId,
        document: LibraryDocument,
        source: SourceBinding,
    ): Boolean

    suspend fun delete(bookId: BookId): Boolean

    suspend fun markOpened(bookId: BookId, at: Long): Boolean

    suspend fun linkedContentUris(): Set<String>

    suspend fun countLinkedReferences(contentUri: String): Int
}
