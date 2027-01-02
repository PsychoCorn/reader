package io.github.psychocorn.reader.platform.library.db

import io.github.psychocorn.reader.core.library.model.Bookmark
import io.github.psychocorn.reader.core.library.model.BookmarkId
import io.github.psychocorn.reader.core.library.port.BookmarkRepository
import io.github.psychocorn.reader.rendering.api.codec.LocatorCodec
import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.PositionAnchor
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/**
 * Закладки привязаны к конкретной версии документа и её Locator.
 *
 * Доменные инварианты (общий documentId, совместимая схема Flow-диапазона,
 * непустая цитата при наличии end) проверяются до SQL и дополнительно
 * ограничениями схемы.
 */
class SqliteBookmarkRepository(
    private val database: SqlDatabase,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : BookmarkRepository {
    private val version = MutableStateFlow(0L)

    override fun observe(documentId: DocumentId): Flow<List<Bookmark>> =
        version.map { listInternal(documentId) }
            .flowOn(ioDispatcher)
            .distinctUntilChanged()

    override suspend fun list(documentId: DocumentId): List<Bookmark> = withContext(ioDispatcher) {
        listInternal(documentId)
    }

    override suspend fun add(bookmark: Bookmark) {
        validate(bookmark)
        val quote = bookmark.quote?.takeIf { it.isNotBlank() }
        withContext(ioDispatcher) {
            database.write { connection ->
                connection.execSQL(
                    """
                    INSERT INTO bookmarks(
                        id, document_id, start_locator_json, end_locator_json,
                        quote, comment, created_at, updated_at
                    ) VALUES(?, ?, ?, ?, ?, ?, ?, ?)
                    """.trimIndent(),
                    listOf(
                        bookmark.id.value,
                        bookmark.documentId.value,
                        LocatorCodec.encode(bookmark.start),
                        bookmark.end?.let(LocatorCodec::encode),
                        quote,
                        bookmark.comment,
                        bookmark.createdAt,
                        bookmark.updatedAt,
                    ),
                )
            }
        }
        bumpVersion()
    }

    override suspend fun updateComment(bookmarkId: BookmarkId, comment: String, at: Long): Boolean {
        val updated = withContext(ioDispatcher) {
            database.write { connection ->
                val exists = connection.query(
                    "SELECT 1 AS present FROM bookmarks WHERE id = ?",
                    listOf(bookmarkId.value),
                ).isNotEmpty()
                if (exists) {
                    connection.execSQL(
                        "UPDATE bookmarks SET comment = ?, updated_at = ? WHERE id = ?",
                        listOf(comment, at, bookmarkId.value),
                    )
                }
                exists
            }
        }
        if (updated) bumpVersion()
        return updated
    }

    override suspend fun delete(bookmarkId: BookmarkId): Boolean {
        val deleted = withContext(ioDispatcher) {
            database.write { connection ->
                val exists = connection.query(
                    "SELECT 1 AS present FROM bookmarks WHERE id = ?",
                    listOf(bookmarkId.value),
                ).isNotEmpty()
                if (exists) {
                    connection.execSQL("DELETE FROM bookmarks WHERE id = ?", listOf(bookmarkId.value))
                }
                exists
            }
        }
        if (deleted) bumpVersion()
        return deleted
    }

    private fun bumpVersion() {
        // Изменения закладок могут запускаться из независимых корутин
        // (Dispatchers.IO по умолчанию), поэтому счётчик версии обновляется
        // атомарно, иначе два одновременных изменения теряли бы одно уведомление.
        version.update { it + 1 }
    }

    private fun validate(bookmark: Bookmark) {
        require(bookmark.start.documentId == bookmark.documentId) {
            "Стартовый Locator относится к другому документу"
        }
        val end = bookmark.end
        if (end != null) {
            require(end.documentId == bookmark.documentId) {
                "Конечный Locator относится к другому документу"
            }
            require(!bookmark.quote.isNullOrBlank()) {
                "Для диапазона нужна непустая цитата"
            }
            val startAnchor = bookmark.start.anchor
            val endAnchor = end.anchor
            if (startAnchor is PositionAnchor.Flow && endAnchor is PositionAnchor.Flow) {
                require(startAnchor.scheme == endAnchor.scheme) {
                    "Диапазон закладки должен использовать одну схему якоря"
                }
            }
        }
    }

    private fun listInternal(documentId: DocumentId): List<Bookmark> = database.read { connection ->
        connection.query(
            """
            SELECT id, document_id, start_locator_json, end_locator_json,
                   quote, comment, created_at, updated_at
            FROM bookmarks
            WHERE document_id = ?
            ORDER BY created_at ASC, id ASC
            """.trimIndent(),
            listOf(documentId.value),
        ).mapNotNull { row -> row.toBookmark(documentId) }
    }

    private fun SqlRow.toBookmark(documentId: DocumentId): Bookmark? {
        return try {
            val start = LocatorCodec.decode(string("start_locator_json"))
            val end = stringOrNull("end_locator_json")?.let(LocatorCodec::decode)
            if (start.documentId != documentId) return null
            if (end != null && end.documentId != documentId) return null
            Bookmark(
                id = BookmarkId(string("id")),
                documentId = documentId,
                start = start,
                end = end,
                quote = stringOrNull("quote"),
                comment = string("comment"),
                createdAt = long("created_at"),
                updatedAt = long("updated_at"),
            )
        } catch (_: Exception) {
            // Повреждённая закладка не роняет список и не подменяется другой позицией.
            null
        }
    }
}
