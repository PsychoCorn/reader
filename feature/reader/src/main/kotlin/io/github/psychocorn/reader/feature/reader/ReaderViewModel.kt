package io.github.psychocorn.reader.feature.reader

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import io.github.psychocorn.reader.core.library.model.BookId
import io.github.psychocorn.reader.core.library.model.Bookmark
import io.github.psychocorn.reader.core.library.model.BookmarkId
import io.github.psychocorn.reader.core.library.model.ContentUri
import io.github.psychocorn.reader.core.library.model.ExternalOpenInspection
import io.github.psychocorn.reader.core.library.model.ExternalPreviewResult
import io.github.psychocorn.reader.core.library.model.ImportFailure
import io.github.psychocorn.reader.core.library.model.ImportMode
import io.github.psychocorn.reader.core.library.model.ImportResult
import io.github.psychocorn.reader.core.library.model.OpenBookResult
import io.github.psychocorn.reader.core.library.model.SourceIssue
import io.github.psychocorn.reader.core.library.model.SourceIssueKind
import io.github.psychocorn.reader.core.library.model.SourceUnavailableReason
import io.github.psychocorn.reader.core.library.port.BookmarkRepository
import io.github.psychocorn.reader.core.library.port.PreferencesRepository
import io.github.psychocorn.reader.core.library.service.LibraryService
import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.PositionAnchor
import io.github.psychocorn.reader.rendering.api.model.ReaderTheme
import io.github.psychocorn.reader.rendering.api.model.ReadingProgress
import io.github.psychocorn.reader.rendering.api.model.RenderPreferences
import io.github.psychocorn.reader.rendering.api.registry.RendererRegistry
import io.github.psychocorn.reader.rendering.api.session.GoToResult
import io.github.psychocorn.reader.rendering.api.session.OpenResult
import io.github.psychocorn.reader.rendering.api.session.RenderEvent
import io.github.psychocorn.reader.rendering.api.session.RenderFailure
import io.github.psychocorn.reader.rendering.api.session.RenderSession
import io.github.psychocorn.reader.rendering.api.session.RenderState
import io.github.psychocorn.reader.rendering.api.surface.BoundSurface
import io.github.psychocorn.reader.rendering.api.surface.ReaderSurfaceHost
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Тонкая оболочка одного активного сеанса чтения.
 *
 * ViewModel не импортирует движки и не различает форматы: движок выбирается
 * реестром по дескриптору источника, поверхность — по [RenderSession.engineId].
 * Сеанс переживает пересоздание View, а окончательное освобождение происходит
 * в [onCleared] или по явному [close].
 *
 * При наличии [libraryService] книга открывается только по [BookId]:
 * ViewModel сама забирает и закрывает lease, сохраняет подтверждённую
 * позицию через [ReadingRecorder] и выбранные настройки чтения.
 */
class ReaderViewModel(
    private val registry: RendererRegistry,
    private val libraryService: LibraryService? = null,
    private val readingRepository: io.github.psychocorn.reader.core.library.port.ReadingRepository? = null,
    private val preferencesRepository: PreferencesRepository? = null,
    private val bookmarkRepository: BookmarkRepository? = null,
    writeScope: CoroutineScope? = null,
    private val clock: () -> Long = { System.currentTimeMillis() },
) : ViewModel() {
    private val _uiState = MutableStateFlow<ReaderUiState>(ReaderUiState.Idle)
    val uiState: StateFlow<ReaderUiState> = _uiState.asStateFlow()

    private val _menuExpanded = MutableStateFlow(true)
    val menuExpanded: StateFlow<Boolean> = _menuExpanded.asStateFlow()

    private val _menuAutoHideMillis = MutableStateFlow(ReaderMenuSettings.DEFAULT_AUTO_HIDE_MILLIS)
    val menuAutoHideMillis: StateFlow<Long> = _menuAutoHideMillis.asStateFlow()

    private val _sourceIssue = MutableStateFlow<SourceIssue?>(null)
    val sourceIssue: StateFlow<SourceIssue?> = _sourceIssue.asStateFlow()

    private val _libraryVisible = MutableStateFlow(false)
    val libraryVisible: StateFlow<Boolean> = _libraryVisible.asStateFlow()

    private val _bookmarks = MutableStateFlow<List<Bookmark>>(emptyList())
    val bookmarks: StateFlow<List<Bookmark>> = _bookmarks.asStateFlow()

    private val _bookmarkMessage = MutableStateFlow<String?>(null)
    val bookmarkMessage: StateFlow<String?> = _bookmarkMessage.asStateFlow()

    private val _linkMessage = MutableStateFlow<String?>(null)
    val linkMessage: StateFlow<String?> = _linkMessage.asStateFlow()

    private val _externalOpenPrompt = MutableStateFlow<ExternalOpenPrompt?>(null)
    val externalOpenPrompt: StateFlow<ExternalOpenPrompt?> = _externalOpenPrompt.asStateFlow()

    private val writerScope: CoroutineScope = writeScope ?: CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val preferencesSequence = AtomicLong(0)
    private val preferencesWriteMutex = Mutex()
    private var preferencesAppliedSequence: Long = 0
    private val recorder: ReadingRecorder? = readingRepository?.let { repository ->
        ReadingRecorder(repository, writerScope, clock)
    }

    private var session: RenderSession? = null
    private var activeLease: AutoCloseable? = null
    private var openJob: Job? = null
    private var observationJob: Job? = null
    private var bookmarksJob: Job? = null
    private var generation: Long = 0
    private var markedGeneration: Long = -1
    private var activeBookId: BookId? = null
    private var activeDocumentId: DocumentId? = null
    private var activeOriginUri: String? = null
    /** Ложное значение — режим просмотра без записи позиции, настроек и закладок. */
    private var persistState: Boolean = true
    private var started: Boolean = false
    private var requestedPreferences: RenderPreferences? = null
    private var selectedText: String? = null
    private var selectionStart: Locator? = null
    private var selectionEnd: Locator? = null
    private var pendingExternalLink: String? = null
    private var pendingExternalLinkBase: String? = null
    private var pendingExternalUri: ContentUri? = null
    private var menuAutoHideJob: Job? = null
    private var menuHoldCount: Int = 0
    private val menuTimerHeld: Boolean
        get() = menuHoldCount > 0

    init {
        scheduleMenuAutoHide()
    }

    /**
     * Холодный старт приложения с библиотекой: открывает последнюю открытую
     * книгу или показывает экран библиотеки. Повторный вызов (например, после
     * пересоздания View при повороте) ничего не меняет.
     */
    fun start() {
        if (started) return
        started = true
        val service = libraryService ?: return
        viewModelScope.launch {
            val entries = try {
                service.observeLibrary().first()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                emptyList()
            }
            if (generation != 0L || activeBookId != null || session != null) return@launch
            val last = entries.filter { it.book.lastOpenedAt != null }
                .maxByOrNull { it.book.lastOpenedAt ?: Long.MIN_VALUE }
            if (last != null) {
                openBook(last.book.id)
            } else {
                _libraryVisible.value = true
            }
        }
    }

    /**
     * Закрывает текущий сеанс (если он есть) и запускает открытие нового по
     * сохранённому источнику. Поздний результат устаревшего поколения не
     * попадает в UI, а его lease/сеанс освобождаются.
     */
    fun openBook(bookId: BookId): Job? {
        val service = libraryService ?: return null
        beginOpenTransition()
        activeBookId = null
        activeDocumentId = null
        _sourceIssue.value = null
        _libraryVisible.value = false
        _uiState.value = ReaderUiState.Loading("Открытие книги…")
        val requestGeneration = generation
        val job = viewModelScope.launch {
            openBookIn(service, bookId, requestGeneration, originUri = null)
        }
        openJob = job
        return job
    }

    /**
     * Общая часть открытия библиотечной книги: используется обычным выбором
     * из библиотеки и сценарием открытия файла извне, где URI-источник нужен
     * как база относительных ссылок.
     */
    private suspend fun openBookIn(
        service: LibraryService,
        bookId: BookId,
        requestGeneration: Long,
        originUri: String?,
        externalUri: ContentUri? = null,
    ) {
        val result = try {
            if (externalUri != null) {
                service.openExternalBook(bookId, externalUri)
            } else {
                service.openBook(bookId)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            OpenBookResult.SourceUnavailable(
                bookId = bookId,
                displayName = "Книга",
                reason = SourceUnavailableReason.UNREADABLE,
            )
        }
        if (!isCurrent(requestGeneration) || !currentCoroutineContext().isActive) {
            if (result is OpenBookResult.Ready) closeQuietly(result.book.lease)
            return
        }
        handleOpenBookResult(bookId, result, requestGeneration, originUri)
    }

    /**
     * Открывает файл, переданный из другого приложения (ACTION_VIEW).
     *
     * Сначала библиотека проверяет, есть ли уже такая запись: совпадение по
     * URI связанного файла или по SHA-256/размеру содержимого. Найденная
     * книга открывается обычным библиотечным путём и получает сохранённые
     * позицию, настройки и закладки. Если записи нет, показывается
     * [externalOpenPrompt]; до выбора пользователя чтение не начинается.
     */
    fun openExternalFile(
        uri: ContentUri,
        @Suppress("UNUSED_PARAMETER") mimeType: String? = null,
    ): Job? {
        val service = libraryService ?: return null
        beginOpenTransition()
        activeBookId = null
        activeDocumentId = null
        _sourceIssue.value = null
        _libraryVisible.value = false
        _uiState.value = ReaderUiState.Loading("Открытие файла…")
        val requestGeneration = generation
        val job = viewModelScope.launch {
            val inspection = try {
                service.inspectExternalDocument(uri)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                ExternalOpenInspection.Unavailable(
                    displayName = "Документ",
                    reason = SourceUnavailableReason.UNREADABLE,
                )
            }
            if (!isCurrent(requestGeneration) || !isActive) return@launch
            when (inspection) {
                is ExternalOpenInspection.InLibrary -> openBookIn(
                    service = service,
                    bookId = inspection.bookId,
                    requestGeneration = requestGeneration,
                    originUri = uri.value,
                    externalUri = uri,
                )

                is ExternalOpenInspection.NotInLibrary -> {
                    pendingExternalUri = uri
                    _externalOpenPrompt.value = ExternalOpenPrompt(inspection.displayName)
                    _uiState.value = ReaderUiState.Loading(inspection.displayName)
                }

                is ExternalOpenInspection.Unavailable -> {
                    _uiState.value = ReaderUiState.Failed(inspection.reason.toExternalFailure())
                }
            }
        }
        openJob = job
        return job
    }

    /**
     * Пользователь согласился добавить внешний файл. Добавляется управляемая
     * копия (не зависит от временного разрешения на исходный URI), после чего
     * открывается уже библиотечная запись — с этого момента позиция, настройки
     * и закладки сохраняются как обычно.
     */
    fun acceptExternalOpen(): Job? {
        val uri = pendingExternalUri ?: return null
        val service = libraryService ?: return null
        pendingExternalUri = null
        _externalOpenPrompt.value = null
        _uiState.value = ReaderUiState.Loading("Добавление в библиотеку…")
        val requestGeneration = generation
        val job = viewModelScope.launch {
            val result = try {
                service.importDocument(uri, ImportMode.MANAGED)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                ImportResult.Rejected(ImportFailure.STORAGE_FAILURE)
            }
            if (!isCurrent(requestGeneration) || !isActive) return@launch
            when (result) {
                is ImportResult.Imported -> openBookIn(
                    service = service,
                    bookId = result.bookId,
                    requestGeneration = requestGeneration,
                    originUri = uri.value,
                )

                is ImportResult.Rejected -> {
                    _uiState.value = ReaderUiState.Failed(result.reason.toExternalFailure())
                }
            }
        }
        openJob = job
        return job
    }

    /**
     * Пользователь не стал добавлять файл в библиотеку: открываем временную
     * копию только для чтения. Позиция, выбранные настройки и закладки в этом
     * режиме не читаются и не записываются.
     */
    fun declineExternalOpen(): Job? {
        val uri = pendingExternalUri ?: return null
        val service = libraryService ?: return null
        pendingExternalUri = null
        _externalOpenPrompt.value = null
        _uiState.value = ReaderUiState.Loading("Открытие файла…")
        val requestGeneration = generation
        val job = viewModelScope.launch {
            val result = try {
                service.prepareExternalPreview(uri)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                ExternalPreviewResult.Rejected(ImportFailure.STORAGE_FAILURE)
            }
            if (!isCurrent(requestGeneration) || !isActive) {
                if (result is ExternalPreviewResult.Ready) closeQuietly(result.lease)
                return@launch
            }
            when (result) {
                is ExternalPreviewResult.Ready -> {
                    // openSource начнёт новое поколение сам; снимаем ссылку на
                    // текущую корутину, чтобы beginOpenTransition не отменила её.
                    openJob = null
                    openSource(
                        source = result.source,
                        lease = result.lease,
                        persist = false,
                        originUri = uri.value,
                    )
                }

                is ExternalPreviewResult.Rejected -> {
                    _uiState.value = ReaderUiState.Failed(result.reason.toExternalFailure())
                }
            }
        }
        openJob = job
        return job
    }

    /**
     * Низкоуровневое открытие готового источника. Используется тестовыми
     * хостами без библиотеки и обратной совместимостью; продакшн-путь —
     * [openBook] по стабильному [BookId].
     */
    fun open(source: DocumentSource, lease: AutoCloseable? = null): Job {
        return openSource(source = source, lease = lease, persist = true, originUri = null)
    }

    /**
     * Открывает локальный источник в режиме только просмотра: настройки
     * применяются к текущему сеансу, но позиция, выбранные настройки и
     * закладки не читаются из библиотеки и не записываются в неё.
     */
    private fun openSource(
        source: DocumentSource,
        lease: AutoCloseable?,
        persist: Boolean,
        originUri: String?,
    ): Job {
        beginOpenTransition()
        activeLease = lease
        activeBookId = null
        activeDocumentId = source.descriptor.id
        activeOriginUri = originUri
        persistState = persist
        _sourceIssue.value = null
        _libraryVisible.value = false
        requestedPreferences = null
        if (persist) {
            recorder?.switchTo(source.descriptor.id)
            observeBookmarks(source.descriptor.id)
        } else {
            stopBookmarks()
        }
        _uiState.value = ReaderUiState.Loading(source.descriptor.displayName)

        val requestGeneration = generation
        val job = viewModelScope.launch {
            val engine = registry.engineFor(source.descriptor.format)
            if (engine == null) {
                if (isCurrent(requestGeneration)) {
                    releaseLease()
                    _uiState.value = ReaderUiState.Failed(RenderFailure.EngineUnavailable)
                }
                return@launch
            }

            val result = try {
                engine.open(source)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                OpenResult.Failed(RenderFailure.Internal)
            }

            if (!isCurrent(requestGeneration) || !isActive) {
                if (result is OpenResult.Opened) result.session.close()
                return@launch
            }
            when (result) {
                is OpenResult.Failed -> {
                    releaseLease()
                    _uiState.value = ReaderUiState.Failed(result.reason)
                }

                is OpenResult.Opened -> attachSession(result.session, requestGeneration)
            }
        }
        openJob = job
        return job
    }

    private fun handleOpenBookResult(
        bookId: BookId,
        result: OpenBookResult,
        requestGeneration: Long,
        originUri: String?,
    ) {
        when (result) {
            is OpenBookResult.Ready -> {
                val opened = result.book
                activeLease = opened.lease
                activeBookId = bookId
                activeDocumentId = opened.source.descriptor.id
                activeOriginUri = originUri ?: opened.originUri?.value
                persistState = true
                requestedPreferences = opened.preferences
                recorder?.switchTo(opened.source.descriptor.id)
                observeBookmarks(opened.source.descriptor.id)
                val engine = registry.engineFor(opened.source.descriptor.format)
                if (engine == null) {
                    releaseLease()
                    _uiState.value = ReaderUiState.Failed(RenderFailure.EngineUnavailable)
                    return
                }
                viewModelScope.launch {
                    val openResult = try {
                        engine.open(opened.source, opened.initialLocator)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Throwable) {
                        OpenResult.Failed(RenderFailure.Internal)
                    }
                    if (!isCurrent(requestGeneration) || !isActive) {
                        if (openResult is OpenResult.Opened) openResult.session.close()
                        closeQuietly(opened.lease)
                        return@launch
                    }
                    when (openResult) {
                        is OpenResult.Failed -> {
                            releaseLease()
                            _uiState.value = ReaderUiState.Failed(openResult.reason)
                        }

                        is OpenResult.Opened -> {
                            // Выбранные настройки применяются до первого кадра Ready;
                            // эффективные значения движка в БД не записываются.
                            try {
                                openResult.session.update(opened.preferences)
                            } catch (error: CancellationException) {
                                throw error
                            } catch (_: Exception) {
                            }
                            if (!isCurrent(requestGeneration)) {
                                openResult.session.close()
                                return@launch
                            }
                            attachSession(openResult.session, requestGeneration)
                        }
                    }
                }
            }

            is OpenBookResult.SourceUnavailable -> {
                _uiState.value = ReaderUiState.Idle
                _sourceIssue.value = SourceIssue(
                    bookId = result.bookId,
                    displayName = result.displayName,
                    kind = SourceIssueKind.Unavailable(result.reason),
                )
            }

            is OpenBookResult.ContentChanged -> {
                _uiState.value = ReaderUiState.Idle
                _sourceIssue.value = SourceIssue(
                    bookId = result.bookId,
                    displayName = result.displayName,
                    kind = SourceIssueKind.ContentChanged,
                )
            }
        }
    }

    /**
     * Привязывает поверхность к текущему готовому сеансу через реестр.
     * Fragment хранит возвращённый [BoundSurface] и закрывает его при
     * уничтожении View; ViewModel Activity дольше поверхности не удерживает.
     */
    fun bindSurface(host: ReaderSurfaceHost): BoundSurface? {
        val current = session ?: return null
        if (current.state.value.phase != RenderState.Phase.READY) return null
        return registry.binderFor(current.engineId)?.bind(host, current)
    }

    fun goTo(locator: Locator): Job? = changeSession { current ->
        current.goTo(locator)
    }

    fun goForward(): Job? = changeSession { current ->
        current.goForward()
    }

    fun goBackward(): Job? = changeSession { current ->
        current.goBackward()
    }

    /**
     * Переход по номеру страницы из UI (с единицы). Работает только когда
     * capability `pageJump` сочетается со страничным прогрессом.
     */
    fun jumpToPage(page: Int): Job? {
        val ready = _uiState.value as? ReaderUiState.Ready ?: return null
        if (!ready.actions.showPageJump) return null
        val pages = ready.progress as? ReadingProgress.Pages ?: return null
        if (page !in 1..pages.total) return null
        val progression = if (pages.total <= 1) {
            0.0
        } else {
            (page - 1).toDouble() / (pages.total - 1)
        }
        return goTo(
            Locator(
                documentId = ready.document.descriptor.id,
                anchor = PositionAnchor.Page(pageIndex = page - 1),
                progression = progression,
            ),
        )
    }

    /** Передаёт движку пожелания; выбранные пользователем значения сохраняются. */
    fun updatePreferences(preferences: RenderPreferences): Job? {
        val current = session ?: return null
        if (current.state.value.phase != RenderState.Phase.READY) return null
        requestedPreferences = preferences
        val repository = preferencesRepository
        if (repository != null && persistState) {
            val sequence = preferencesSequence.incrementAndGet()
            // Настройки, как и позицию, пишем в независимом application-scoped
            // writerScope (в приложении — Dispatchers.IO), чтобы не блокировать
            // main поток и не терять изменение при onCleared. Более старый
            // снимок не должен перезаписать более новый.
            writerScope.launch {
                preferencesWriteMutex.withLock {
                    if (sequence < preferencesAppliedSequence) return@withLock
                    try {
                        repository.save(preferences)
                        preferencesAppliedSequence = maxOf(preferencesAppliedSequence, sequence)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                    }
                }
            }
        }
        return changeSession { it.update(preferences) }
    }

    fun setTheme(theme: ReaderTheme): Job? {
        val ready = _uiState.value as? ReaderUiState.Ready ?: return null
        if (!ready.actions.showTheme) return null
        val base = requestedPreferences ?: ready.preferences
        return updatePreferences(base.copy(theme = theme))
    }

    fun setTextScale(scale: Float): Job? {
        val ready = _uiState.value as? ReaderUiState.Ready ?: return null
        if (!ready.actions.showTextSize) return null
        val base = requestedPreferences ?: ready.preferences
        return updatePreferences(base.copy(textScale = scale))
    }

    fun clearSelection() {
        selectedText = null
        selectionStart = null
        selectionEnd = null
        (_uiState.value as? ReaderUiState.Ready)?.let {
            _uiState.value = it.copy(
                selectedText = null,
                selectionStart = null,
                selectionEnd = null,
            )
        }
    }

    /** Убирает уведомление о внешней ссылке; автоматически она не открывается. */
    fun dismissExternalLink() {
        pendingExternalLink = null
        pendingExternalLinkBase = null
        (_uiState.value as? ReaderUiState.Ready)?.let {
            _uiState.value = it.copy(
                pendingExternalLink = null,
                pendingExternalLinkBase = null,
            )
        }
    }

    /** Показывает сообщение хоста о том, что ссылку не удалось открыть. */
    fun reportLinkMessage(message: String) {
        _linkMessage.value = message
    }

    fun dismissLinkMessage() {
        _linkMessage.value = null
    }

    // --- Закладки ---

    /** Создаёт закладку на подтверждённую позицию или на выделенный диапазон. */
    fun addBookmark(comment: String): Job? {
        if (!persistState) return null
        val ready = _uiState.value as? ReaderUiState.Ready ?: return null
        val repository = bookmarkRepository ?: return null
        val confirmed = ready.locator ?: return null
        val rangeStart = selectionStart?.takeIf {
            selectionEnd != null &&
                it.documentId == confirmed.documentId &&
                selectionEnd?.documentId == confirmed.documentId
        }
        val start = rangeStart ?: confirmed
        val end = if (rangeStart != null) selectionEnd else null
        val quote = selectedText?.takeIf { it.isNotBlank() }
        val now = clock()
        val bookmark = Bookmark(
            id = BookmarkId(UUID.randomUUID().toString()),
            documentId = confirmed.documentId,
            start = start,
            end = end,
            quote = quote,
            comment = comment.trim(),
            createdAt = now,
            updatedAt = now,
        )
        return viewModelScope.launch {
            try {
                repository.add(bookmark)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                _bookmarkMessage.value = "Не удалось сохранить закладку"
            }
        }
    }

    fun updateBookmarkComment(bookmarkId: BookmarkId, comment: String): Job? {
        if (!persistState) return null
        val repository = bookmarkRepository ?: return null
        return viewModelScope.launch {
            try {
                repository.updateComment(bookmarkId, comment.trim(), clock())
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                _bookmarkMessage.value = "Не удалось изменить комментарий"
            }
        }
    }

    fun deleteBookmark(bookmarkId: BookmarkId): Job? {
        if (!persistState) return null
        val repository = bookmarkRepository ?: return null
        return viewModelScope.launch {
            try {
                repository.delete(bookmarkId)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                _bookmarkMessage.value = "Не удалось удалить закладку"
            }
        }
    }

    /**
     * Переход к закладке. Отказ движка не удаляет запись, а показывает
     * сообщение о недоступном месте.
     */
    fun jumpToBookmark(bookmark: Bookmark): Job? {
        val current = session ?: return null
        if (current.state.value.phase != RenderState.Phase.READY) return null
        return viewModelScope.launch {
            val result = try {
                current.goTo(bookmark.start)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            }
            if (result != null && result != GoToResult.Accepted) {
                _bookmarkMessage.value = "Место закладки больше недоступно"
            } else if (result == null) {
                _bookmarkMessage.value = "Место закладки больше недоступно"
            }
        }
    }

    fun dismissBookmarkMessage() {
        _bookmarkMessage.value = null
    }

    /** Сворачивает раскрытое меню или раскрывает его по круглой кнопке в углу. */
    fun toggleMenu() {
        if (_menuExpanded.value) {
            collapseMenu()
        } else {
            _menuExpanded.value = true
            scheduleMenuAutoHide()
        }
    }

    /** Немедленно скрывает меню; используется, в частности, при касании вне панели. */
    fun collapseMenu() {
        _menuExpanded.value = false
        menuAutoHideJob?.cancel()
        menuAutoHideJob = null
    }

    /** Любое взаимодействие с раскрытым меню заново запускает таймер бездействия. */
    fun notifyMenuInteraction() {
        if (_menuExpanded.value && !menuTimerHeld) {
            scheduleMenuAutoHide()
        }
    }

    /**
     * Удерживает меню раскрытым, пока открыт диалог или встроенные настройки.
     * Запросы могут накладываться друг на друга (например, настройки открыты,
     * поверх них открыто оглавление), поэтому удержания считаются: каждый
     * вызов с `true` должен получить парный `false`. Когда счётчик возвращается
     * к нулю, таймер запускается заново со свежей задержкой.
     */
    fun setMenuTimerHeld(held: Boolean) {
        val wasHeld = menuTimerHeld
        menuHoldCount = if (held) {
            menuHoldCount + 1
        } else {
            (menuHoldCount - 1).coerceAtLeast(0)
        }
        val isHeld = menuTimerHeld
        if (wasHeld == isHeld) return
        if (isHeld) {
            menuAutoHideJob?.cancel()
            menuAutoHideJob = null
        } else {
            scheduleMenuAutoHide()
        }
    }

    /**
     * Задаёт задержку автоскрытия в миллисекундах: 0 — никогда, допустимый
     * диапазон 0..[ReaderMenuSettings.MAX_AUTO_HIDE_MILLIS]. Таймер активного
     * меню перезапускается с новой задержкой. Некорректное значение отвергается.
     */
    fun setMenuAutoHideMillis(millis: Long): Boolean {
        if (!ReaderMenuSettings.isValidAutoHideMillis(millis)) return false
        _menuAutoHideMillis.value = millis
        if (_menuExpanded.value && !menuTimerHeld) {
            scheduleMenuAutoHide()
        }
        return true
    }

    // --- Переходы между читалкой и библиотекой ---

    /** Показывает библиотеку, предварительно сбросив позицию и закрыв сеанс. */
    fun openLibrary() {
        recorder?.flush()
        generation += 1
        openJob?.cancel()
        openJob = null
        observationJob?.cancel()
        observationJob = null
        session?.close()
        session = null
        releaseLease()
        stopBookmarks()
        activeBookId = null
        activeDocumentId = null
        activeOriginUri = null
        persistState = true
        requestedPreferences = null
        selectedText = null
        selectionStart = null
        selectionEnd = null
        pendingExternalLink = null
        pendingExternalLinkBase = null
        pendingExternalUri = null
        _externalOpenPrompt.value = null
        _linkMessage.value = null
        _sourceIssue.value = null
        _uiState.value = ReaderUiState.Idle
        _libraryVisible.value = true
    }

    /** Отменяет диалог недоступного источника; запись остаётся в библиотеке. */
    fun dismissSourceIssue() {
        _sourceIssue.value = null
    }

    /** Реакция на удаление записи из библиотеки. */
    fun onBookDeleted(bookId: BookId) {
        if (_sourceIssue.value?.bookId == bookId) _sourceIssue.value = null
        if (activeBookId == bookId) {
            close()
            _libraryVisible.value = true
        }
    }

    /** Немедленный сброс подтверждённой позиции; вызывается хостом в onStop. */
    fun flushReading() {
        recorder?.flush()
    }

    /** Закрывает сеанс и возвращает оболочку в [ReaderUiState.Idle]. */
    fun close() {
        recorder?.flush()
        generation += 1
        openJob?.cancel()
        openJob = null
        observationJob?.cancel()
        observationJob = null
        session?.close()
        session = null
        releaseLease()
        stopBookmarks()
        activeBookId = null
        activeDocumentId = null
        activeOriginUri = null
        persistState = true
        requestedPreferences = null
        selectedText = null
        selectionStart = null
        selectionEnd = null
        pendingExternalLink = null
        pendingExternalLinkBase = null
        pendingExternalUri = null
        _externalOpenPrompt.value = null
        _linkMessage.value = null
        _uiState.value = ReaderUiState.Idle
    }

    /**
     * Показывает ошибку подготовки выбранного файла (например, формат не
     * распознан или файл повреждён до создания сеанса), закрывая прежний.
     */
    fun failOpen(reason: RenderFailure) {
        recorder?.flush()
        generation += 1
        openJob?.cancel()
        openJob = null
        observationJob?.cancel()
        observationJob = null
        session?.close()
        session = null
        releaseLease()
        stopBookmarks()
        activeBookId = null
        activeDocumentId = null
        activeOriginUri = null
        persistState = true
        selectedText = null
        selectionStart = null
        selectionEnd = null
        pendingExternalLink = null
        pendingExternalLinkBase = null
        pendingExternalUri = null
        _externalOpenPrompt.value = null
        _linkMessage.value = null
        _uiState.value = ReaderUiState.Failed(reason)
    }

    override fun onCleared() {
        close()
        super.onCleared()
    }

    private fun beginOpenTransition() {
        recorder?.flush()
        generation += 1
        openJob?.cancel()
        openJob = null
        observationJob?.cancel()
        observationJob = null
        session?.close()
        session = null
        releaseLease()
        stopBookmarks()
        selectedText = null
        selectionStart = null
        selectionEnd = null
        activeOriginUri = null
        persistState = true
        pendingExternalLink = null
        pendingExternalLinkBase = null
        pendingExternalUri = null
        _externalOpenPrompt.value = null
        _linkMessage.value = null
        markedGeneration = -1
    }

    private fun attachSession(opened: RenderSession, requestGeneration: Long) {
        session = opened
        observationJob?.cancel()
        observationJob = viewModelScope.launch {
            launch {
                opened.state.collect { renderState ->
                    if (!isCurrent(requestGeneration) || session !== opened) return@collect
                    if (renderState.phase == RenderState.Phase.READY) {
                        if (markedGeneration != requestGeneration) {
                            markedGeneration = requestGeneration
                            val bookId = activeBookId
                            if (bookId != null) {
                                try {
                                    libraryService?.markOpened(bookId, clock())
                                } catch (error: CancellationException) {
                                    throw error
                                } catch (_: Exception) {
                                }
                            }
                        }
                        renderState.locator?.let { locator ->
                            if (persistState) {
                                recorder?.onConfirmed(locator, progressFraction(renderState.progress, locator))
                            }
                        }
                    }
                    _uiState.value = renderState.toUiState(opened)
                }
            }
            launch {
                opened.events.collect { event ->
                    if (isCurrent(requestGeneration) && session === opened) {
                        applyEvent(event)
                    }
                }
            }
        }
    }

    private fun applyEvent(event: RenderEvent) {
        when (event) {
            is RenderEvent.SelectionChanged -> {
                val currentDocument = activeDocumentId
                val start = event.start?.takeIf { currentDocument != null && it.documentId == currentDocument }
                val end = event.end?.takeIf { currentDocument != null && it.documentId == currentDocument }
                selectedText = event.text
                selectionStart = if (event.text == null) null else start
                selectionEnd = if (event.text == null) null else end
                (_uiState.value as? ReaderUiState.Ready)?.let {
                    _uiState.value = it.copy(
                        selectedText = event.text,
                        selectionStart = selectionStart,
                        selectionEnd = selectionEnd,
                    )
                }
            }

            is RenderEvent.ExternalLink -> {
                pendingExternalLink = event.url
                pendingExternalLinkBase = activeOriginUri
                (_uiState.value as? ReaderUiState.Ready)?.let {
                    _uiState.value = it.copy(
                        pendingExternalLink = event.url,
                        pendingExternalLinkBase = pendingExternalLinkBase,
                    )
                }
            }
        }
    }

    private fun observeBookmarks(documentId: DocumentId) {
        bookmarksJob?.cancel()
        bookmarksJob = null
        _bookmarks.value = emptyList()
        val repository = bookmarkRepository ?: return
        bookmarksJob = viewModelScope.launch {
            try {
                repository.observe(documentId).collect { list ->
                    _bookmarks.value = list
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
            }
        }
    }

    private fun stopBookmarks() {
        bookmarksJob?.cancel()
        bookmarksJob = null
        _bookmarks.value = emptyList()
    }

    private fun changeSession(block: suspend (RenderSession) -> Unit): Job? {
        val current = session ?: return null
        if (current.state.value.phase != RenderState.Phase.READY) return null
        return viewModelScope.launch {
            try {
                block(current)
            } catch (error: CancellationException) {
                throw error
            } catch (error: IllegalStateException) {
                // Сеанс могли закрыть между кликом и выполнением команды.
            }
        }
    }

    private fun RenderState.toUiState(opened: RenderSession): ReaderUiState = when (phase) {
        RenderState.Phase.LOADING -> ReaderUiState.Loading(opened.document.descriptor.displayName)

        RenderState.Phase.READY -> ReaderUiState.Ready(
            document = opened.document,
            title = opened.document.title?.takeIf { it.isNotBlank() }
                ?: opened.document.descriptor.displayName,
            locator = locator,
            progress = progress,
            preferences = preferences,
            actions = ReaderActions.from(opened.document, this),
            selectedText = selectedText,
            pendingExternalLink = pendingExternalLink,
            pendingExternalLinkBase = if (pendingExternalLink != null) pendingExternalLinkBase else null,
            selectionStart = selectionStart,
            selectionEnd = selectionEnd,
            bookmarksAvailable = persistState && bookmarkRepository != null,
        )

        RenderState.Phase.FAILED -> ReaderUiState.Failed(failure ?: RenderFailure.Internal)

        RenderState.Phase.CLOSED -> ReaderUiState.Idle
    }

    private fun progressFraction(progress: ReadingProgress?, locator: Locator): Double {
        val fraction = when (progress) {
            is ReadingProgress.Fraction -> progress.value
            is ReadingProgress.Pages -> if (progress.total <= 0) 0.0
            else progress.current.toDouble() / progress.total.toDouble()

            null -> locator.progression ?: 0.0
        }
        return if (fraction.isFinite()) fraction.coerceIn(0.0, 1.0) else 0.0
    }

    private fun isCurrent(requestGeneration: Long): Boolean = requestGeneration == generation

    private fun releaseLease() {
        val lease = activeLease
        activeLease = null
        closeQuietly(lease)
    }

    private fun closeQuietly(lease: AutoCloseable?) {
        try {
            lease?.close()
        } catch (_: Exception) {
            // Ошибка очистки временного каталога не должна ломать смену сеанса.
        }
    }

    private fun ImportFailure.toExternalFailure(): RenderFailure = when (this) {
        ImportFailure.UNSUPPORTED_FORMAT -> RenderFailure.UnsupportedFormat
        ImportFailure.CORRUPTED -> RenderFailure.CorruptedOrUnreadable
        ImportFailure.ACCESS_DENIED -> RenderFailure.CorruptedOrUnreadable
        ImportFailure.STORAGE_FAILURE -> RenderFailure.Internal
    }

    private fun SourceUnavailableReason.toExternalFailure(): RenderFailure = when (this) {
        SourceUnavailableReason.INTEGRITY_MISMATCH -> RenderFailure.CorruptedOrUnreadable
        SourceUnavailableReason.NOT_FOUND,
        SourceUnavailableReason.ACCESS_LOST,
        SourceUnavailableReason.UNREADABLE,
        -> RenderFailure.CorruptedOrUnreadable
    }

    private fun scheduleMenuAutoHide() {
        menuAutoHideJob?.cancel()
        menuAutoHideJob = null
        if (!_menuExpanded.value || menuTimerHeld) return
        val delayMillis = _menuAutoHideMillis.value
        if (delayMillis <= ReaderMenuSettings.NEVER_MILLIS) return
        menuAutoHideJob = viewModelScope.launch {
            delay(delayMillis)
            if (_menuExpanded.value && !menuTimerHeld) {
                _menuExpanded.value = false
            }
        }
    }

    class Factory(
        private val registry: RendererRegistry,
        private val libraryService: LibraryService? = null,
        private val readingRepository: io.github.psychocorn.reader.core.library.port.ReadingRepository? = null,
        private val preferencesRepository: PreferencesRepository? = null,
        private val bookmarkRepository: BookmarkRepository? = null,
        private val writeScope: CoroutineScope? = null,
        private val clock: () -> Long = { System.currentTimeMillis() },
    ) : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            if (!modelClass.isAssignableFrom(ReaderViewModel::class.java)) {
                throw IllegalArgumentException("Неизвестный класс ViewModel: ${modelClass.name}")
            }
            @Suppress("UNCHECKED_CAST")
            return ReaderViewModel(
                registry = registry,
                libraryService = libraryService,
                readingRepository = readingRepository,
                preferencesRepository = preferencesRepository,
                bookmarkRepository = bookmarkRepository,
                writeScope = writeScope,
                clock = clock,
            ) as T
        }
    }
}
