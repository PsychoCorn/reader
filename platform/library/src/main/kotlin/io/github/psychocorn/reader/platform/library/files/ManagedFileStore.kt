package io.github.psychocorn.reader.platform.library.files

import io.github.psychocorn.reader.rendering.api.model.DocumentId
import java.io.File
import java.io.InputStream

data class StagedFile(
    val token: String,
    val file: File,
    val sha256: String,
    val sizeBytes: Long,
)

sealed interface StageResult {
    data class Staged(val staged: StagedFile) : StageResult

    /** Ошибка чтения входного потока (SAF/провайдер). */
    data object InputFailure : StageResult

    /** Ошибка записи во внутреннее хранилище: нет места/прав/каталога. */
    data object StorageFailure : StageResult
}

enum class ManagedVerification {
    OK,
    NOT_FOUND,
    UNREADABLE,
    MISMATCH,
}

/**
 * Файловый порт платформенного слоя. Не знает о книгах, позициях и БД.
 * Все относительные пути нормализуются и обязаны оставаться внутри корня
 * библиотеки; пользовательское имя файла в путь не попадает.
 */
interface ManagedFileStore {
    val root: File

    fun stage(input: InputStream): StageResult

    /** Атомарно переносит staged-файл в objects/<...> с заменой существующего. */
    fun installAt(relativePath: String, staged: StagedFile)

    fun discard(staged: StagedFile)

    fun verifyManaged(
        documentId: DocumentId,
        relativePath: String,
        expectedSha256: String,
        expectedSize: Long,
    ): ManagedVerification

    fun resolveObject(relativePath: String): File?

    fun deleteObject(relativePath: String): Boolean

    fun listObjectPaths(): Set<String>

    fun cleanupTmp(): Int
}
