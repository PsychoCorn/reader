package io.github.psychocorn.reader.core.library.port

import io.github.psychocorn.reader.core.library.model.ReadingSnapshot
import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.Locator

interface ReadingRepository {
    /** Повреждённый/чужой locator_json не возвращается: книга начнётся с начала. */
    suspend fun load(documentId: DocumentId): ReadingSnapshot?

    suspend fun save(
        documentId: DocumentId,
        locator: Locator,
        progressFraction: Double,
        at: Long,
    )
}
