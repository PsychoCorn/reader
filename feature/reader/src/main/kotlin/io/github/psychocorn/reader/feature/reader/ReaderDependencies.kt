package io.github.psychocorn.reader.feature.reader

import io.github.psychocorn.reader.design.AppThemeController
import io.github.psychocorn.reader.design.AppThemeDefinition
import io.github.psychocorn.reader.core.library.port.BookmarkRepository
import io.github.psychocorn.reader.core.library.port.PreferencesRepository
import io.github.psychocorn.reader.core.library.port.ReadingRepository
import io.github.psychocorn.reader.core.library.service.LibraryService
import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import io.github.psychocorn.reader.rendering.api.registry.RendererRegistry
import kotlinx.coroutines.CoroutineScope
import io.github.psychocorn.reader.core.library.model.SourceIssue

/** Результат попытки открыть ссылку во внешнем приложении. */
enum class ReaderLinkOpenResult {
    OPENED,
    NO_HANDLER,
    UNAVAILABLE,
    TOO_LARGE,
}

/**
 * Порт запуска внешних ссылок. Реализация в `:app` формирует неявный
 * `ACTION_VIEW`: система сама выбирает приложение по умолчанию или показывает
 * стандартный выбор приложения.
 */
fun interface ReaderExternalLinkOpener {
    suspend fun open(url: String, baseUri: String?): ReaderLinkOpenResult
}

/**
 * Навигационные события читалки для приложения-хоста.
 * Feature-модули не знают экраны друг друга: переход выполняет точка сборки.
 */
interface ReaderNavigation {
    fun openLibrary()

    /** Показать библиотеку с диалогом недоступного источника для [issue]. */
    fun onSourceIssue(issue: SourceIssue)
}

/**
 * Зависимости, которые Activity предоставляет оболочке.
 *
 * Реестр собирается в модуле `:app` и содержит реализации движков; сама оболочка
 * импортирует только контракт.
 */
interface ReaderDependencies {
    val readerRegistry: RendererRegistry

    /** Состояние оформления оболочки; не является темой документа движка. */
    val readerThemeController: AppThemeController

    /**
     * Необязательный порт выбора/подготовки локального документа. Если он
     * не задан (например, в изолированном тестовом хосте), кнопка открытия
     * файла не показывается.
     */
    val documentOpener: ReaderDocumentOpener?
        get() = null

    /** Необязательный лаунчер внешних ссылок; в приложении задан. */
    val externalLinkOpener: ReaderExternalLinkOpener?
        get() = null

    /**
     * Вызывается на главном потоке после применения очередного эффективного
     * оформления оболочки (включая стартовое и каждое переключение темы).
     * Точка сборки может синхронизировать зависящие от темы поверхности.
     */
    fun onReaderThemeApplied(theme: AppThemeDefinition)

    /**
     * Постоянная библиотека приложения. В изолированных тестовых хостах может
     * отсутствовать: тогда работает низкоуровневое открытие готового источника.
     */
    val libraryService: LibraryService?
        get() = null

    val readingRepository: ReadingRepository?
        get() = null

    val preferencesRepository: PreferencesRepository?
        get() = null

    val bookmarkRepository: BookmarkRepository?
        get() = null

    /** Независимый от ViewModel scope для последней записи позиции/настроек. */
    val libraryWriteScope: CoroutineScope?
        get() = null

    /** Инжектируемые часы для тестов и единого времени библиотеки. */
    val clock: () -> Long
        get() = { System.currentTimeMillis() }

    /** Хост-навигация к библиотеке; null в изолированном каркасе. */
    val readerNavigation: ReaderNavigation?
        get() = null
}
