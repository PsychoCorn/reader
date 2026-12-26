package io.github.psychocorn.reader.feature.reader

import io.github.psychocorn.reader.design.AppThemeController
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
}

/**
 * Временный хук этапа 1 для запуска оболочки на фейковом документе в APK.
 *
 * Это не выбор файла и не импорт: реализация в [app] создаёт синтетический
 * источник для зарегистрированного фейкового движка. После подключения
 * настоящего выбора документа хук удаляется.
 */
interface ReaderDemoSourceProvider {
    fun createDemoSource(): DocumentSource?
}
