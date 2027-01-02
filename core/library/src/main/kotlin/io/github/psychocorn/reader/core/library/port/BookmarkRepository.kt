package io.github.psychocorn.reader.core.library.port

import io.github.psychocorn.reader.core.library.model.Bookmark
import io.github.psychocorn.reader.core.library.model.BookmarkId
import io.github.psychocorn.reader.rendering.api.model.DocumentId
import kotlinx.coroutines.flow.Flow

interface BookmarkRepository {
    fun observe(documentId: DocumentId): Flow<List<Bookmark>>

    suspend fun list(documentId: DocumentId): List<Bookmark>

    suspend fun add(bookmark: Bookmark)

    suspend fun updateComment(bookmarkId: BookmarkId, comment: String, at: Long): Boolean

    suspend fun delete(bookmarkId: BookmarkId): Boolean
}
