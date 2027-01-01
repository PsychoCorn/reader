package io.github.psychocorn.reader

import android.net.Uri
import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModelProvider
import io.github.psychocorn.reader.design.AppThemeController
import io.github.psychocorn.reader.design.AppThemeDefinition
import io.github.psychocorn.reader.feature.reader.ReaderDependencies
import io.github.psychocorn.reader.feature.reader.ReaderDocumentOpener
import io.github.psychocorn.reader.feature.reader.ReaderFragment
import io.github.psychocorn.reader.feature.reader.ReaderPreparedDocument
import io.github.psychocorn.reader.platform.documents.DocumentOpener
import io.github.psychocorn.reader.platform.documents.PreparedDocument
import io.github.psychocorn.reader.rendering.api.registry.RendererRegistry

/**
 * Точка сборки: Activity предоставляет реестр движков, контроллер
 * оформления оболочки и порт выбора локального документа, затем показывает
 * тонкий [ReaderFragment]. Форматных ветвей и импортов UI здесь нет.
 */
class MainActivity : FragmentActivity(), ReaderDependencies {
    private val themeViewModel: ReaderThemeViewModel by lazy(LazyThreadSafetyMode.NONE) {
        ViewModelProvider(this)[ReaderThemeViewModel::class.java]
    }

    private val registry: RendererRegistry by lazy(LazyThreadSafetyMode.NONE) {
        ReaderAssembly.registry(applicationContext)
    }

    private val appDocumentOpener: DocumentOpener by lazy(LazyThreadSafetyMode.NONE) {
        DocumentOpener(applicationContext)
    }

    override val readerRegistry: RendererRegistry
        get() = registry

    override val readerThemeController: AppThemeController
        get() = themeViewModel.controller

    override val documentOpener: ReaderDocumentOpener = ReaderDocumentOpener { uri: Uri ->
        when (val prepared = appDocumentOpener.prepare(uri)) {
            is PreparedDocument.Ready -> ReaderPreparedDocument.Ready(prepared.source, prepared.lease)
            is PreparedDocument.Failed -> ReaderPreparedDocument.Failed(prepared.reason)
        }
    }

    override fun onReaderThemeApplied(theme: AppThemeDefinition) {
        // Оформление оболочки применяется в Compose и системных барах;
        // документные движки получают собственную тему через RenderPreferences.
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            // Только холодный старт: при повороте активный сеанс и его
            // временные файлы живут в пережившем пересоздание ViewModel.
            appDocumentOpener.cleanupStaleSessions()
            supportFragmentManager.beginTransaction()
                .replace(android.R.id.content, ReaderFragment())
                .commit()
        }
    }
}
