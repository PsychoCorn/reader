package io.github.psychocorn.reader.feature.reader

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.PositionAnchor
import io.github.psychocorn.reader.rendering.api.model.ReadingProgress
import io.github.psychocorn.reader.rendering.api.model.ReaderTheme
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
import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Тонкая оболочка одного активного сеанса чтения.
 *
 * ViewModel не импортирует движки и не различает форматы: движок выбирается
 * реестром по дескриптору источника, поверхность — по [RenderSession.engineId].
 * Сеанс переживает пересоздание View, а окончательное освобождение происходит
 * в [onCleared] или по явному [close].
 */
class ReaderViewModel(
    private val registry: RendererRegistry,
) : ViewModel() {
    private val _uiState = MutableStateFlow<ReaderUiState>(ReaderUiState.Idle)
    val uiState: StateFlow<ReaderUiState> = _uiState.asStateFlow()

    private val _menuExpanded = MutableStateFlow(true)
    val menuExpanded: StateFlow<Boolean> = _menuExpanded.asStateFlow()

    private val _menuAutoHideMillis = MutableStateFlow(ReaderMenuSettings.DEFAULT_AUTO_HIDE_MILLIS)
    val menuAutoHideMillis: StateFlow<Long> = _menuAutoHideMillis.asStateFlow()

    private var session: RenderSession? = null
    private var activeLease: AutoCloseable? = null
    private var openJob: Job? = null
    private var observationJob: Job? = null
    private var generation: Long = 0
    private var selectedText: String? = null
    private var pendingExternalLink: String? = null
    private var menuAutoHideJob: Job? = null
    private var menuHoldCount: Int = 0
    private val menuTimerHeld: Boolean
        get() = menuHoldCount > 0

    init {
        scheduleMenuAutoHide()
    }

    /**
     * Закрывает текущий сеанс (если он есть) и запускает открытие нового.
     * Предыдущее открытие отменяется; его поздний результат не попадёт в UI.
     */
    fun open(source: DocumentSource, lease: AutoCloseable? = null): Job {
        generation += 1
        val requestGeneration = generation
        openJob?.cancel()
        observationJob?.cancel()
        observationJob = null
        session?.close()
        session = null
        releaseLease()
        activeLease = lease
        selectedText = null
        pendingExternalLink = null
        _uiState.value = ReaderUiState.Loading(source.descriptor.displayName)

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

    /** Передаёт движку пожелания; эффективные значения вернутся через state. */
    fun updatePreferences(preferences: RenderPreferences): Job? =
        changeSession { it.update(preferences) }

    fun setTheme(theme: ReaderTheme): Job? {
        val ready = _uiState.value as? ReaderUiState.Ready ?: return null
        if (!ready.actions.showTheme) return null
        return updatePreferences(ready.preferences.copy(theme = theme))
    }

    fun setTextScale(scale: Float): Job? {
        val ready = _uiState.value as? ReaderUiState.Ready ?: return null
        if (!ready.actions.showTextSize) return null
        return updatePreferences(ready.preferences.copy(textScale = scale))
    }

    fun clearSelection() {
        selectedText = null
        (_uiState.value as? ReaderUiState.Ready)?.let { _uiState.value = it.copy(selectedText = null) }
    }

    /** Убирает уведомление о внешней ссылке; автоматически она не открывается. */
    fun dismissExternalLink() {
        pendingExternalLink = null
        (_uiState.value as? ReaderUiState.Ready)?.let { _uiState.value = it.copy(pendingExternalLink = null) }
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

    /** Закрывает сеанс и возвращает оболочку в [ReaderUiState.Idle]. */
    fun close() {
        generation += 1
        openJob?.cancel()
        openJob = null
        observationJob?.cancel()
        observationJob = null
        session?.close()
        session = null
        releaseLease()
        selectedText = null
        pendingExternalLink = null
        _uiState.value = ReaderUiState.Idle
    }

    /**
     * Показывает ошибку подготовки выбранного файла (например, формат не
     * распознан или файл повреждён до создания сеанса), закрывая прежний.
     */
    fun failOpen(reason: RenderFailure) {
        generation += 1
        openJob?.cancel()
        openJob = null
        observationJob?.cancel()
        observationJob = null
        session?.close()
        session = null
        releaseLease()
        selectedText = null
        pendingExternalLink = null
        _uiState.value = ReaderUiState.Failed(reason)
    }

    override fun onCleared() {
        close()
        super.onCleared()
    }

    private fun attachSession(opened: RenderSession, requestGeneration: Long) {
        session = opened
        observationJob?.cancel()
        observationJob = viewModelScope.launch {
            launch {
                opened.state.collect { renderState ->
                    if (isCurrent(requestGeneration) && session === opened) {
                        _uiState.value = renderState.toUiState(opened)
                    }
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
                selectedText = event.text
                (_uiState.value as? ReaderUiState.Ready)?.let {
                    _uiState.value = it.copy(selectedText = event.text)
                }
            }

            is RenderEvent.ExternalLink -> {
                pendingExternalLink = event.url
                (_uiState.value as? ReaderUiState.Ready)?.let {
                    _uiState.value = it.copy(pendingExternalLink = event.url)
                }
            }
        }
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
        )

        RenderState.Phase.FAILED -> ReaderUiState.Failed(failure ?: RenderFailure.Internal)

        RenderState.Phase.CLOSED -> ReaderUiState.Idle
    }

    private fun isCurrent(requestGeneration: Long): Boolean = requestGeneration == generation

    private fun releaseLease() {
        val lease = activeLease
        activeLease = null
        try {
            lease?.close()
        } catch (_: Exception) {
            // Ошибка удаления временного каталога не должна ломать смену сеанса.
        }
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
    ) : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            if (!modelClass.isAssignableFrom(ReaderViewModel::class.java)) {
                throw IllegalArgumentException("Неизвестный класс ViewModel: ${modelClass.name}")
            }
            @Suppress("UNCHECKED_CAST")
            return ReaderViewModel(registry) as T
        }
    }
}
