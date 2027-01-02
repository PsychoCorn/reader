package io.github.psychocorn.reader.platform.library.files

import io.github.psychocorn.reader.core.library.model.ContentUri
import java.io.InputStream

enum class UriFailure { NOT_FOUND, ACCESS_LOST, UNREADABLE }

sealed interface UriOpenResult {
    data class Opened(val stream: InputStream) : UriOpenResult

    data class Failed(val failure: UriFailure) : UriOpenResult
}

/**
 * Шлюз к внешним content://-источникам. Не решает судьбу записи в БД,
 * а только читает поток и управляет persistable-разрешениями.
 */
interface ExternalSourceGateway {
    fun displayName(uri: ContentUri): String

    fun openInput(uri: ContentUri): UriOpenResult

    fun hasPersistedReadPermission(uri: ContentUri): Boolean

    /** Запрашивает и проверяет реально сохранённое разрешение на чтение. */
    fun retainReadPermission(uri: ContentUri): Boolean

    fun releaseReadPermission(uri: ContentUri)

    fun persistedReadUris(): Set<String>
}
