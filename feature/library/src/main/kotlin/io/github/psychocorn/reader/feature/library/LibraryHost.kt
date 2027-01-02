package io.github.psychocorn.reader.feature.library

import io.github.psychocorn.reader.core.library.model.BookId
import io.github.psychocorn.reader.core.library.model.SourceIssue
import io.github.psychocorn.reader.core.library.service.LibraryService
import io.github.psychocorn.reader.design.AppThemeController

/**
 * Возможности Activity, которые нужны экрану библиотеки.
 *
 * Реализация живёт в `:app`: она предоставляет сервис библиотеки и тему
 * оболочки, а также выполняет навигацию в читалку и хранит отложенное
 * событие отсутствующего источника.
 */
interface LibraryHost {
    val libraryService: LibraryService
    val readerThemeController: AppThemeController

    fun openBook(bookId: BookId)

    fun consumePendingSourceIssue(): SourceIssue?

    fun onBookDeleted(bookId: BookId)
}
