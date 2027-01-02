package io.github.psychocorn.reader.core.library.model

import io.github.psychocorn.reader.rendering.api.model.DocumentSource

/**
 * Результат проверки файла, открываемого из другого приложения.
 *
 * Проверка ничего не меняет в библиотеке и не берёт lease: она только
 * сообщает, какая запись уже соответствует этому файлу, либо что файла в
 * библиотеке нет, либо что прочитать его сейчас нельзя.
 */
sealed interface ExternalOpenInspection {
    /** Файл уже представлен записью [bookId]. */
    data class InLibrary(val bookId: BookId) : ExternalOpenInspection

    /** Файла в библиотеке нет; [displayName] — имя для диалога добавления. */
    data class NotInLibrary(val displayName: String) : ExternalOpenInspection

    /** Входной поток не удалось открыть/прочитать по причине [reason]. */
    data class Unavailable(
        val displayName: String,
        val reason: SourceUnavailableReason,
    ) : ExternalOpenInspection
}

/**
 * Результат подготовки внешнего файла к просмотру без записи в библиотеку.
 *
 * [Ready] владеет временной сессионной копией: [Ready.lease] идемпотентно
 * освобождает её, а вызывающая сторона обязана закрыть lease при завершении
 * просмотра, отмене или замене сеанса.
 */
sealed interface ExternalPreviewResult {
    data class Ready(
        val source: DocumentSource,
        val lease: AutoCloseable,
        val displayName: String,
    ) : ExternalPreviewResult

    data class Rejected(val reason: ImportFailure) : ExternalPreviewResult
}
