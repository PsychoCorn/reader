package io.github.psychocorn.reader

import android.content.Intent
import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModelProvider
import io.github.psychocorn.reader.core.library.model.BookId
import io.github.psychocorn.reader.core.library.model.ContentUri
import io.github.psychocorn.reader.core.library.model.SourceIssue
import io.github.psychocorn.reader.design.AppThemeController
import io.github.psychocorn.reader.design.AppThemeDefinition
import io.github.psychocorn.reader.feature.library.LibraryFragment
import io.github.psychocorn.reader.feature.library.LibraryHost
import io.github.psychocorn.reader.feature.reader.ReaderDependencies
import io.github.psychocorn.reader.feature.reader.ReaderExternalLinkOpener
import io.github.psychocorn.reader.feature.reader.ReaderFragment
import io.github.psychocorn.reader.feature.reader.ReaderNavigation
import io.github.psychocorn.reader.feature.reader.ReaderViewModel
import io.github.psychocorn.reader.platform.documents.DocumentOpener
import io.github.psychocorn.reader.rendering.api.registry.RendererRegistry
import kotlinx.coroutines.CoroutineScope

/**
 * Точка сборки и навигации: Activity предоставляет реестр движков, контроллер
 * оформления оболочки и постоянную библиотеку. Экраны читалки и библиотеки
 * не знают друг о друге; переходы между ними выполняет этот хост.
 */
class MainActivity : FragmentActivity(), ReaderDependencies, ReaderNavigation, LibraryHost {
    private val themeViewModel: ReaderThemeViewModel by lazy(LazyThreadSafetyMode.NONE) {
        ViewModelProvider(this)[ReaderThemeViewModel::class.java]
    }

    private val hostViewModel: ReaderHostViewModel by lazy(LazyThreadSafetyMode.NONE) {
        ViewModelProvider(this)[ReaderHostViewModel::class.java]
    }

    private val graph: LibraryGraph
        get() = (application as ReaderApplication).libraryGraph

    private val registry: RendererRegistry by lazy(LazyThreadSafetyMode.NONE) {
        ReaderAssembly.registry(applicationContext)
    }

    private val appDocumentOpener: DocumentOpener by lazy(LazyThreadSafetyMode.NONE) {
        DocumentOpener(applicationContext)
    }

    private val linkOpener: ReaderExternalLinkOpener by lazy(LazyThreadSafetyMode.NONE) {
        ReaderLinkOpener(this)
    }

    override val readerRegistry: RendererRegistry
        get() = registry

    override val readerThemeController: AppThemeController
        get() = themeViewModel.controller

    override val libraryService get() = graph.service

    override val readingRepository get() = graph.readingRepository

    override val preferencesRepository get() = graph.preferencesRepository

    override val bookmarkRepository get() = graph.bookmarkRepository

    override val libraryWriteScope: CoroutineScope get() = graph.writeScope

    override val clock: () -> Long get() = graph.clock

    override val readerNavigation: ReaderNavigation get() = this

    override val externalLinkOpener: ReaderExternalLinkOpener
        get() = linkOpener

    override fun onReaderThemeApplied(theme: AppThemeDefinition) {
        // Оформление оболочки применяется в Compose и системных барах;
        // документные движки получают собственную тему через RenderPreferences.
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val external = externalRequest(intent)
        hostViewModel.queueExternalOnCreate(external)
        if (savedInstanceState == null) {
            // Только холодный старт: при повороте активный сеанс и его
            // временные файлы живут в пережившем пересоздание ViewModel.
            appDocumentOpener.cleanupStaleSessions()
            if (external == null) {
                supportFragmentManager.beginTransaction()
                    .replace(android.R.id.content, ReaderFragment.newInstance())
                    .commit()
            }
        }
        deliverPendingExternalOpen()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val external = externalRequest(intent) ?: return
        // Явное повторное открытие того же URI снова обслуживается, даже если
        // предыдущий запрос уже был обработан.
        hostViewModel.queueExternalOnNewIntent(external)
        deliverPendingExternalOpen()
    }

    override fun onResume() {
        super.onResume()
        deliverPendingExternalOpen()
    }

    /**
     * Открывает ACTION_VIEW-запрос ровно один раз на жизнь Activity: при
     * повороте активный ViewModel и экран сохраняются, а после смерти
     * процесса запрос поднимается заново из исходного Intent.
     */
    private fun deliverPendingExternalOpen() {
        val request = hostViewModel.takeExternalForDelivery(supportFragmentManager.isStateSaved)
            ?: return
        hostViewModel.pendingSourceIssue = null
        val current = supportFragmentManager.findFragmentById(android.R.id.content)
        if (current !is ReaderFragment) {
            supportFragmentManager.beginTransaction()
                .replace(android.R.id.content, ReaderFragment.newInstance())
                .commit()
        }
        readerViewModel().openExternalFile(ContentUri(request.uri), request.mimeType)
    }

    private fun externalRequest(intent: Intent?): ExternalOpenRequest? {
        if (intent?.action != Intent.ACTION_VIEW) return null
        val data = intent.data ?: return null
        if (data.scheme != "content" && data.scheme != "file") return null
        return ExternalOpenRequest(uri = data.toString(), mimeType = intent.type)
    }

    override fun openLibrary() {
        if (supportFragmentManager.isStateSaved) return
        if (supportFragmentManager.findFragmentById(android.R.id.content) is LibraryFragment) return
        supportFragmentManager.beginTransaction()
            .replace(android.R.id.content, LibraryFragment())
            .commit()
    }

    override fun onSourceIssue(issue: SourceIssue) {
        hostViewModel.pendingSourceIssue = issue
        openLibrary()
    }

    override fun openBook(bookId: BookId) {
        hostViewModel.pendingSourceIssue = null
        if (supportFragmentManager.isStateSaved) return
        supportFragmentManager.beginTransaction()
            .replace(android.R.id.content, ReaderFragment.newInstance(bookId))
            .commit()
    }

    override fun consumePendingSourceIssue(): SourceIssue? = hostViewModel.consumePendingSourceIssue()

    override fun onBookDeleted(bookId: BookId) {
        if (hostViewModel.pendingSourceIssue?.bookId == bookId) {
            hostViewModel.pendingSourceIssue = null
        }
        // Если книга была активна в читалке, закрываем её сеанс/lease и
        // возвращаемся к библиотеке; при обычном сценарии (библиотека уже
        // открыта) ReaderViewModel просто остаётся в Idle.
        readerViewModel().onBookDeleted(bookId)
    }

    private fun readerViewModel(): ReaderViewModel = ViewModelProvider(
        this,
        ReaderViewModel.Factory(
            registry = registry,
            libraryService = libraryService,
            readingRepository = readingRepository,
            preferencesRepository = preferencesRepository,
            bookmarkRepository = bookmarkRepository,
            writeScope = libraryWriteScope,
            clock = clock,
        ),
    )[ReaderViewModel::class.java]
}
