package io.github.psychocorn.reader.platform.library.db

import io.github.psychocorn.reader.core.library.model.ReadingSnapshot
import io.github.psychocorn.reader.core.library.port.ReadingRepository
import io.github.psychocorn.reader.rendering.api.codec.LocatorCodec
import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.Locator

/**
 * Состояние чтения хранится только как подтверждённый Locator.
 *
 * Повреждённый JSON или чужой documentId не возвращаются движку: load()
 * отдаёт null, книга открывается с начала. Старая строка остаётся до
 * следующего подтверждённого сохранения или удаления.
 */
class SqliteReadingRepository(
    private val database: SqlDatabase,
) : ReadingRepository {
    override suspend fun load(documentId: DocumentId): ReadingSnapshot? = database.read { connection ->
        val row = connection.query(
            "SELECT locator_json, progress_fraction, updated_at FROM reading_states WHERE document_id = ?",
            listOf(documentId.value),
        ).firstOrNull() ?: return@read null
        val locator = try {
            LocatorCodec.decode(row.string("locator_json"))
        } catch (_: Exception) {
            return@read null
        }
        if (locator.documentId != documentId) return@read null
        ReadingSnapshot(
            locator = locator,
            progressFraction = row.double("progress_fraction").coerceIn(0.0, 1.0),
            updatedAt = row.long("updated_at"),
        )
    }

    override suspend fun save(
        documentId: DocumentId,
        locator: Locator,
        progressFraction: Double,
        at: Long,
    ) {
        require(locator.documentId == documentId) { "Locator относится к другому документу" }
        val progress = if (progressFraction.isFinite()) {
            progressFraction.coerceIn(0.0, 1.0)
        } else {
            0.0
        }
        val encoded = LocatorCodec.encode(locator)
        database.write { connection ->
            connection.execSQL(
                "INSERT OR REPLACE INTO reading_states(document_id, locator_json, progress_fraction, updated_at) VALUES(?, ?, ?, ?)",
                listOf(documentId.value, encoded, progress, at),
            )
        }
    }
}
