package io.github.psychocorn.reader.feature.reader

import io.github.psychocorn.reader.design.AppThemeController
import io.github.psychocorn.reader.design.AppThemeDefinition
import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import io.github.psychocorn.reader.rendering.api.registry.RendererRegistry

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

    /**
     * Вызывается на главном потоке после применения очередного эффективного
     * оформления оболочки (включая стартовое и каждое переключение темы).
     * Точка сборки может синхронизировать зависящие от темы поверхности.
     */
    fun onReaderThemeApplied(theme: AppThemeDefinition)
}
