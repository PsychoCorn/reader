package io.github.psychocorn.reader.feature.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import io.github.psychocorn.reader.core.library.model.BookId
import io.github.psychocorn.reader.core.library.model.ContentUri
import io.github.psychocorn.reader.core.library.model.DeleteResult
import io.github.psychocorn.reader.core.library.model.ImportFailure
import io.github.psychocorn.reader.core.library.model.ImportMode
import io.github.psychocorn.reader.core.library.model.ImportResult
import io.github.psychocorn.reader.core.library.model.LibraryEntry
import io.github.psychocorn.reader.core.library.model.RelinkCandidate
import io.github.psychocorn.reader.core.library.model.RelinkFailure
import io.github.psychocorn.reader.core.library.model.RelinkResult
import io.github.psychocorn.reader.core.library.service.LibraryService
import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Кандидат на новую версию, ожидающий подтверждения пользователя. */
data class PendingRelink(
    val candidate: RelinkCandidate,
    val previousFormat: DocumentFormat,
)

/**
 * Состояние экрана библиотеки.
 *
 * [loading] относится только к первому снимку из [LibraryService.observeLibrary]:
 * до него нельзя показывать пустую библиотеку. [busy] — выполняемая операция
 * импорта, восстановления или удаления.
 */
data class LibraryUiState(
    val entries: List<LibraryEntry> = emptyList(),
    val loading: Boolean = true,
    val busy: Boolean = false,
    val message: String? = null,
    val pendingDelete: LibraryEntry? = null,
    val pendingRelink: PendingRelink? = null,
)

/** Намерения навигации, которые ViewModel передаёт Android-хосту. */
sealed interface LibraryEvent {
    data class OpenBook(val bookId: BookId) : LibraryEvent

    data class BookDeleted(val bookId: BookId) : LibraryEvent
}

/**
 * Владелец состояния экрана входа в библиотеку.
 *
 * ViewModel не читает файлы, не получает lease и не работает с SAF: он только
 * вызывает [LibraryService] и публикует намерение открыть книгу или сообщает,
 * что запись удалена. Сам [BookId] читалка открывает через сервис.
 */
class LibraryViewModel(
    private val service: LibraryService,
    @Suppress("unused")
    private val clock: () -> Long = { System.currentTimeMillis() },
) : ViewModel() {
    private val _state = MutableStateFlow(LibraryUiState())
    val state: StateFlow<LibraryUiState> = _state.asStateFlow()

    /** Псевдоним [state] в стиле остальных ViewModel оболочки. */
    val uiState: StateFlow<LibraryUiState> = state

    private val _events = MutableSharedFlow<LibraryEvent>(extraBufferCapacity = 16)
    val events: Flow<LibraryEvent> = _events.asSharedFlow()

    /**
     * Навигационные намерения, переживающие остановку/пересоздание View:
     * SharedFlow без replay теряет событие, если в момент завершения операции
     * не было активного коллектора (поворот экрана/уход в фон). Fragment
     * наблюдает эти StateFlow в RESUMED и явно забирает намерение.
     */
    private val _pendingOpenBook = MutableStateFlow<BookId?>(null)
    val pendingOpenBook: StateFlow<BookId?> = _pendingOpenBook.asStateFlow()
    private val _pendingDeletedBook = MutableStateFlow<BookId?>(null)
    val pendingDeletedBook: StateFlow<BookId?> = _pendingDeletedBook.asStateFlow()

    /**
     * Идентификатор удаления, запрошенного из диалога отсутствующего
     * источника до первого снимка библиотеки. Разрешается, когда запись
     * появится в [LibraryUiState.entries].
     */
    private var pendingDeleteBookId: BookId? = null

    init {
        viewModelScope.launch {
            try {
                service.observeLibrary().collect { entries ->
                    applyObservedEntries(entries)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                _state.update {
                    it.copy(
                        loading = false,
                        message = LIBRARY_LOAD_FAILED_MESSAGE,
                    )
                }
            }
        }
    }

    /**
     * Перечитывает снимок библиотеки при возврате на экран: прогресс из
     * reading_states мог измениться, пока был открыт экран читалки.
     * Существующий сбор observeLibrary продолжит получать обновления.
     */
    fun refreshLibrary() {
        viewModelScope.launch {
            try {
                service.observeLibrary().first()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                // Ошибка фонового обновления не должна затирать уже показанный список.
            }
        }
    }

    /**
     * Импортирует выбранный файл. После успеха публикует [LibraryEvent.OpenBook],
     * чтобы хост открыл книгу; отклонение оставляет библиотеку без изменений.
     */
    fun importBook(uri: ContentUri, mode: ImportMode) {
        if (!startBusy()) return
        viewModelScope.launch {
            try {
                when (val result = service.importDocument(uri, mode)) {
                    is ImportResult.Imported -> {
                        emitEvent(LibraryEvent.OpenBook(result.bookId))
                    }

                    is ImportResult.Rejected -> {
                        showMessage(importFailureMessage(result.reason))
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                showMessage(IMPORT_FAILED_MESSAGE)
            } finally {
                finishBusy()
            }
        }
    }

    /**
     * Готовит восстановление источника. Файл с тем же содержимым сразу
     * открывает книгу, другое содержимое ждёт подтверждения в [PendingRelink].
     */
    fun relinkBook(bookId: BookId, uri: ContentUri) {
        if (!startBusy()) return
        viewModelScope.launch {
            try {
                when (val result = service.prepareRelink(bookId, uri)) {
                    is RelinkResult.RelinkedSameContent -> {
                        emitEvent(LibraryEvent.OpenBook(result.bookId))
                    }

                    is RelinkResult.ConfirmationRequired -> {
                        val previousFormat = _state.value.entries
                            .firstOrNull { it.book.id == bookId }
                            ?.document
                            ?.format
                            ?: result.candidate.expectedFormat
                        setPendingRelink(
                            PendingRelink(
                                candidate = result.candidate,
                                previousFormat = previousFormat,
                            ),
                        )
                    }

                    is RelinkResult.ReplacedContent -> {
                        // Штатный prepareRelink не заменяет запись, но если
                        // сервис всё же вернул готовый результат, открываем книгу.
                        emitEvent(LibraryEvent.OpenBook(result.bookId))
                    }

                    RelinkResult.StaleCandidate -> showMessage(STALE_CANDIDATE_MESSAGE)
                    is RelinkResult.Rejected -> showMessage(relinkFailureMessage(result.reason))
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                showMessage(RELINK_PREPARE_FAILED_MESSAGE)
            } finally {
                finishBusy()
            }
        }
    }

    /**
     * Подтверждает замену содержимого. Диалог закрывается сразу, а кандидат
     * передаётся сервису, который закрывает его во всех исходах commit.
     */
    fun confirmRelink() {
        val current = _state.value
        if (current.busy) return
        val pending = current.pendingRelink ?: return
        if (!_state.compareAndSet(
                current,
                current.copy(
                    busy = true,
                    pendingRelink = null,
                    message = null,
                ),
            )
        ) {
            return
        }
        val candidate = pending.candidate
        viewModelScope.launch {
            try {
                when (val result = service.commitRelink(candidate, replaceContent = true)) {
                    is RelinkResult.ReplacedContent -> {
                        emitEvent(LibraryEvent.OpenBook(result.bookId))
                    }

                    is RelinkResult.RelinkedSameContent -> {
                        emitEvent(LibraryEvent.OpenBook(result.bookId))
                    }

                    RelinkResult.StaleCandidate -> showMessage(STALE_CANDIDATE_MESSAGE)
                    is RelinkResult.Rejected -> showMessage(relinkFailureMessage(result.reason))
                    is RelinkResult.ConfirmationRequired -> {
                        // Для replaceContent = true этот результат не является
                        // штатным; не оставляем владельца кандидата без закрытия.
                        runCatching { result.candidate.close() }
                        showMessage(RELINK_COMMIT_FAILED_MESSAGE)
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                showMessage(RELINK_COMMIT_FAILED_MESSAGE)
            } finally {
                finishBusy()
            }
        }
    }

    /** Отменяет подтверждение и освобождает временного кандидата. */
    fun cancelRelink() {
        val pending = _state.value.pendingRelink ?: return
        _state.update { it.copy(pendingRelink = null) }
        val candidate = pending.candidate
        viewModelScope.launch {
            try {
                runCatching { service.discardRelink(candidate) }
            } finally {
                runCatching { candidate.close() }
            }
        }
    }

    /** Запрашивает подтверждение удаления конкретной записи. */
    fun requestDelete(entry: LibraryEntry) {
        pendingDeleteBookId = null
        _state.update { it.copy(pendingDelete = entry) }
    }

    /**
     * Запрашивает удаление по [BookId] из диалога отсутствующего источника.
     * Если снимок библиотеки ещё не пришёл, запрос ждёт первую загрузку;
     * отсутствующая запись не создаёт диалог.
     */
    fun requestDeleteForBook(bookId: BookId) {
        val current = _state.value
        if (current.pendingDelete != null) return
        val entry = current.entries.firstOrNull { it.book.id == bookId }
        when {
            entry != null -> {
                pendingDeleteBookId = null
                _state.update { it.copy(pendingDelete = entry) }
            }

            current.loading -> pendingDeleteBookId = bookId
            else -> pendingDeleteBookId = null
        }
    }

    /** Подтверждает удаление выбранной записи. */
    fun confirmDelete() {
        val current = _state.value
        if (current.busy) return
        val entry = current.pendingDelete ?: return
        pendingDeleteBookId = null
        if (!_state.compareAndSet(
                current,
                current.copy(
                    busy = true,
                    pendingDelete = null,
                    message = null,
                ),
            )
        ) {
            return
        }
        val bookId = entry.book.id
        viewModelScope.launch {
            try {
                val result = service.deleteBook(bookId)
                if (result is DeleteResult.Deleted && result.existed) {
                        emitEvent(LibraryEvent.BookDeleted(bookId))
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                showMessage(DELETE_FAILED_MESSAGE)
            } finally {
                finishBusy()
            }
        }
    }

    fun cancelDelete() {
        pendingDeleteBookId = null
        _state.update { it.copy(pendingDelete = null) }
    }

    fun dismissMessage() {
        _state.update { it.copy(message = null) }
    }

    override fun onCleared() {
        val pending = _state.value.pendingRelink
        if (pending != null) {
            _state.update { it.copy(pendingRelink = null) }
            runCatching { pending.candidate.close() }
        }
        super.onCleared()
    }

    private fun applyObservedEntries(entries: List<LibraryEntry>) {
        val requestedId = pendingDeleteBookId
        val requestedEntry = requestedId?.let { bookId ->
            entries.firstOrNull { it.book.id == bookId }
        }
        _state.update { current ->
            current.copy(
                entries = entries,
                loading = false,
                pendingDelete = current.pendingDelete ?: requestedEntry,
            )
        }
        if (requestedId != null) pendingDeleteBookId = null
    }

    private fun setPendingRelink(pending: PendingRelink) {
        val previous = _state.value.pendingRelink?.candidate
        _state.update { it.copy(pendingRelink = pending) }
        if (previous != null && previous !== pending.candidate) {
            runCatching { previous.close() }
        }
    }

    /**
     * Атомарно занимает флаг busy и очищает прежнее сообщение. Возвращает
     * false, если операция уже идёт: UI-кнопки блокируются, но ViewModel
     * также защищает себя от повторного вызова.
     */
    private fun startBusy(): Boolean {
        while (true) {
            val current = _state.value
            if (current.busy) return false
            val next = current.copy(busy = true, message = null)
            if (_state.compareAndSet(current, next)) return true
        }
    }

    private fun finishBusy() {
        _state.update { it.copy(busy = false) }
    }

    private fun showMessage(text: String) {
        _state.update { it.copy(message = text) }
    }

    private suspend fun emitEvent(event: LibraryEvent) {
        when (event) {
            is LibraryEvent.OpenBook -> _pendingOpenBook.value = event.bookId
            is LibraryEvent.BookDeleted -> _pendingDeletedBook.value = event.bookId
        }
        _events.emit(event)
    }

    fun consumePendingOpenBook(): BookId? {
        val id = _pendingOpenBook.value ?: return null
        _pendingOpenBook.value = null
        return id
    }

    fun consumePendingDeletedBook(): BookId? {
        val id = _pendingDeletedBook.value ?: return null
        _pendingDeletedBook.value = null
        return id
    }

    class Factory(
        private val service: LibraryService,
    ) : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            if (!modelClass.isAssignableFrom(LibraryViewModel::class.java)) {
                throw IllegalArgumentException("Неизвестный класс ViewModel: ${modelClass.name}")
            }
            @Suppress("UNCHECKED_CAST")
            return LibraryViewModel(service) as T
        }
    }
}

private const val LIBRARY_LOAD_FAILED_MESSAGE =
    "Не удалось загрузить библиотеку. Попробуйте перезапустить приложение."

private const val IMPORT_FAILED_MESSAGE =
    "Не удалось добавить книгу. Попробуйте ещё раз."

private const val RELINK_PREPARE_FAILED_MESSAGE =
    "Не удалось подготовить файл. Попробуйте ещё раз."

private const val RELINK_COMMIT_FAILED_MESSAGE =
    "Не удалось заменить файл. Попробуйте ещё раз."

private const val DELETE_FAILED_MESSAGE =
    "Не удалось удалить книгу. Попробуйте ещё раз."

private const val STALE_CANDIDATE_MESSAGE =
    "Запись уже изменилась — выберите файл заново"

private fun importFailureMessage(reason: ImportFailure): String = when (reason) {
    ImportFailure.UNSUPPORTED_FORMAT ->
        "Этот формат файла не поддерживается."

    ImportFailure.CORRUPTED ->
        "Файл повреждён или не удалось его прочитать."

    ImportFailure.ACCESS_DENIED ->
        "Нет доступа к выбранному файлу."

    ImportFailure.STORAGE_FAILURE ->
        "Не удалось сохранить книгу в библиотеке. Проверьте свободное место и попробуйте ещё раз."
}

private fun relinkFailureMessage(reason: RelinkFailure): String = when (reason) {
    RelinkFailure.UNSUPPORTED_FORMAT ->
        "Этот формат файла не поддерживается. Запись не изменена."

    RelinkFailure.CORRUPTED ->
        "Файл повреждён или не удалось его прочитать. Запись не изменена."

    RelinkFailure.ACCESS_DENIED ->
        "Нет доступа к выбранному файлу. Запись не изменена."

    RelinkFailure.STORAGE_FAILURE ->
        "Не удалось сохранить новую версию файла. Запись не изменена."

    RelinkFailure.UNKNOWN_BOOK ->
        "Книга не найдена в библиотеке. Возможно, запись уже удалена."

    RelinkFailure.CANCELLED ->
        "Выбор файла отменён. Запись не изменена."
}
