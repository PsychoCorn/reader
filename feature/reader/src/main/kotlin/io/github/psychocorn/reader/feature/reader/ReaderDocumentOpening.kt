package io.github.psychocorn.reader.feature.reader

import android.net.Uri
import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import io.github.psychocorn.reader.rendering.api.session.RenderFailure

/**
 * Порт подготовки выбранного пользователем файла.
 *
 * Оболочка не знает, как копировать SAF-URI и определять формат; это делает
 * точка сборки через `platform:documents`. Отмена выбора сюда не попадает.
 */
fun interface ReaderDocumentOpener {
    suspend fun prepare(uri: Uri): ReaderPreparedDocument
}

sealed interface ReaderPreparedDocument {
    data class Ready(
        val source: DocumentSource,
        val lease: AutoCloseable,
    ) : ReaderPreparedDocument

    data class Failed(val reason: RenderFailure) : ReaderPreparedDocument
}
