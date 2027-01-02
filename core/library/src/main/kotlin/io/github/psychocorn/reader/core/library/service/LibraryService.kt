package io.github.psychocorn.reader.core.library.service

import io.github.psychocorn.reader.core.library.model.BookId
import io.github.psychocorn.reader.core.library.model.ContentUri
import io.github.psychocorn.reader.core.library.model.DeleteResult
import io.github.psychocorn.reader.core.library.model.ExternalOpenInspection
import io.github.psychocorn.reader.core.library.model.ExternalPreviewResult
import io.github.psychocorn.reader.core.library.model.ImportMode
import io.github.psychocorn.reader.core.library.model.ImportResult
import io.github.psychocorn.reader.core.library.model.LibraryEntry
import io.github.psychocorn.reader.core.library.model.OpenBookResult
import io.github.psychocorn.reader.core.library.model.RelinkCandidate
import io.github.psychocorn.reader.core.library.model.RelinkResult
import kotlinx.coroutines.flow.Flow

/**
 * Единственный фасад библиотеки для UI и читалки.
 *
 * Все операции, касающиеся файлов, lease и разрешений, сериализуются одной
 * очередью; восстановление выполняется первым. Движок здесь не выбирается.
 */
interface LibraryService {
    fun observeLibrary(): Flow<List<LibraryEntry>>

    suspend fun importDocument(
        uri: ContentUri,
        mode: ImportMode = ImportMode.MANAGED,
    ): ImportResult

    suspend fun openBook(bookId: BookId): OpenBookResult

    suspend fun prepareRelink(bookId: BookId, uri: ContentUri): RelinkResult

    /**
     * Применяет подтверждение кандидата. [replaceContent] = false безопасно
     * закрывает кандидата и не меняет запись. Кандидат закрывается всегда.
     */
    suspend fun commitRelink(
        candidate: RelinkCandidate,
        replaceContent: Boolean = true,
    ): RelinkResult

    suspend fun discardRelink(candidate: RelinkCandidate)

    suspend fun deleteBook(bookId: BookId): DeleteResult

    suspend fun markOpened(bookId: BookId, at: Long): Boolean

    /**
     * Проверяет файл из внешнего приложения: не добавлен ли он уже в библиотеку.
     *
     * Сначала ищет LINKED-запись с тем же URI (без чтения файла, чтобы
     * изменённый или исчезнувший связанный файл открывался как та же книга и
     * штатно показывал `SourceIssue`). Иначе читает поток, считает SHA-256 и
     * размер и сверяет с документами любых записей (MANAGED и LINKED).
     * Не меняет БД и не берёт lease.
     */
    suspend fun inspectExternalDocument(uri: ContentUri): ExternalOpenInspection

    /**
     * Готовит временную сессионную копию для просмотра файла, которого нет в
     * библиотеке (пользователь отказался добавлять его). Не пишет в
     * books/documents/reading_states/reader_preferences/bookmarks.
     *
     * [ExternalPreviewResult.Ready.lease] освобождает копию идемпотентно;
     * если вызывающая корутина отменена и результат не доставлен, сервис
     * освобождает копию сам.
     */
    suspend fun prepareExternalPreview(uri: ContentUri): ExternalPreviewResult

    /**
     * Открывает запись [bookId] с учётом файла [uri], пришедшего из другого
     * приложения.
     *
     * Сначала используется штатный путь записи (сохранённые позиция и
     * настройки, источник записи). Если он вернул SourceUnavailable или
     * ContentChanged, а содержимое [uri] совпало с документом записи по
     * SHA-256 и размеру, возвращается Ready с временной сессионной копией под
     * тем же DocumentId и `originUri = uri`. Иначе возвращается исходный
     * результат штатного открытия. БД, источник записи и разрешения не
     * меняются.
     */
    suspend fun openExternalBook(bookId: BookId, uri: ContentUri): OpenBookResult
}
