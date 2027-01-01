package io.github.psychocorn.reader.rendering.pdf

import androidx.pdf.PdfDocument
import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import io.github.psychocorn.reader.rendering.api.model.EngineId
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.PositionAnchor
import io.github.psychocorn.reader.rendering.api.model.RenderCapabilities
import io.github.psychocorn.reader.rendering.api.model.RenderedDocument
import io.github.psychocorn.reader.rendering.api.model.RenderPreferences
import io.github.psychocorn.reader.rendering.api.session.GoToResult
import io.github.psychocorn.reader.rendering.api.session.RenderEvent
import io.github.psychocorn.reader.rendering.api.session.RenderSession
import io.github.psychocorn.reader.rendering.api.session.RenderState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * То, что сеансу нужно от привязанной поверхности: попросить прокрутиться
 * к странице и освободить её. Реализуется binder'ом; в тестах — записывающим
 * двойником.
 */
internal interface PdfSurfaceAttachment {
    fun scrollToPage(pageIndex: Int)
    fun close()
}

/** Последняя цель и масштаб, которые новая поверхность применяет при bind. */
internal data class PdfSurfaceSnapshot(
    val pageIndex: Int,
    val zoom: Float?,
)

/**
 * Сеанс PDF-документа.
 *
 * Логическая позиция (страница), прогресс и флаги меняются сразу при
 * принятой команде и не зависят от наличия поверхности. Поверхность — только
 * представление: она получает `scrollToPage`, а её наблюдения firstVisiblePage
 * обновляют состояние, когда это не промежуточный callback программной
 * прокрутки.
 *
 * Состояние и события потокобезопасны (один lock на все переходы).
 * [PdfDocument] находится во владении [handle] и закрывается ровно один раз.
 */
class PdfSession internal constructor(
    override val engineId: EngineId,
    source: DocumentSource,
    internal val handle: PdfDocumentHandle,
    initial: Locator?,
    capabilities: RenderCapabilities = PdfCapabilities.from(handle.document),
    eventBufferCapacity: Int = 64,
) : RenderSession {
    private val lock = Any()
    private val pageCount: Int = handle.document.pageCount
    private val documentId: DocumentId = source.descriptor.id

    override val document: RenderedDocument = RenderedDocument(
        descriptor = source.descriptor,
        title = null,
        authors = emptyList(),
        capabilities = capabilities,
        toc = emptyList(),
    )

    private var pageIndex: Int = PdfLocatorMapper.resolveInitialPage(initial, documentId, pageCount)
    private var activeSurface: PdfSurfaceAttachment? = null

    /**
     * Страница последней команды, ещё не подтверждённая поверхностью.
     * Пока она задана, viewport-callback с другой страницей при
     * `userDriven == false` — промежуточный и не должен откатывать цель.
     */
    private var pendingTarget: Int? = null
    private var closed: Boolean = false
    private var lastZoom: Float? = null

    private val _state = MutableStateFlow(readyStateLocked(RenderPreferences()))
    override val state: StateFlow<RenderState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<RenderEvent>(extraBufferCapacity = eventBufferCapacity)
    override val events: Flow<RenderEvent> = _events.asSharedFlow()

    /** Внутренний документ AndroidX PDF; читает только binder. */
    internal val pdfDocument: PdfDocument get() = handle.document

    /**
     * Последний фактический масштаб, сообщённый поверхностью (включая
     * fit-to-width после `scrollToPage`), либо `null`, пока поверхность не
     * сообщала масштаб. Хранится отдельно от [Locator] и не влияет на него.
     */
    val zoom: Float?
        get() = synchronized(lock) { lastZoom }

    val isClosed: Boolean
        get() = synchronized(lock) { closed }

    override suspend fun goTo(locator: Locator): GoToResult {
        var surface: PdfSurfaceAttachment? = null
        var target = 0
        synchronized(lock) {
            checkOperationalLocked()
            val rejection = PdfLocatorMapper.rejectionFor(locator, documentId, pageCount)
            if (rejection != null) return rejection
            target = (locator.anchor as PositionAnchor.Page).pageIndex
            publishPageLocked(target)
            surface = activeSurface
        }
        surface?.scrollToPage(target)
        return GoToResult.Accepted
    }

    override suspend fun goForward(): Boolean {
        var surface: PdfSurfaceAttachment? = null
        var target = 0
        synchronized(lock) {
            checkOperationalLocked()
            if (!PdfLocatorMapper.canGoForward(pageIndex, pageCount, document.capabilities.stepNavigation)) {
                return false
            }
            target = pageIndex + 1
            publishPageLocked(target)
            surface = activeSurface
        }
        surface?.scrollToPage(target)
        return true
    }

    override suspend fun goBackward(): Boolean {
        var surface: PdfSurfaceAttachment? = null
        var target = 0
        synchronized(lock) {
            checkOperationalLocked()
            if (!PdfLocatorMapper.canGoBackward(pageIndex, pageCount, document.capabilities.stepNavigation)) {
                return false
            }
            target = pageIndex - 1
            publishPageLocked(target)
            surface = activeSurface
        }
        surface?.scrollToPage(target)
        return true
    }

    override suspend fun update(preferences: RenderPreferences) {
        synchronized(lock) {
            checkOperationalLocked()
            val effective = PdfPreferencesMapper.effectivePreferences(
                requested = preferences,
                current = _state.value.preferences,
                capabilities = document.capabilities,
            )
            _state.value = _state.value.copy(preferences = effective)
        }
    }

    override fun close() {
        var surface: PdfSurfaceAttachment? = null
        synchronized(lock) {
            if (closed) return
            closed = true
            surface = activeSurface
            activeSurface = null
            pendingTarget = null
            _state.value = _state.value.copy(
                phase = RenderState.Phase.CLOSED,
                canGoForward = false,
                canGoBackward = false,
                failure = null,
            )
        }
        try {
            surface?.close()
        } finally {
            handle.close()
        }
    }

    /**
     * Регистрирует поверхность и возвращает снимок последней цели/масштаба.
     * Закрытый, неготовый сеанс или уже занятая поверхность — ошибка
     * состояния (так binder сообщает об отказе bind).
     */
    internal fun attachSurface(surface: PdfSurfaceAttachment): PdfSurfaceSnapshot = synchronized(lock) {
        check(!closed) { "Нельзя привязать поверхность к закрытому сеансу" }
        check(_state.value.phase == RenderState.Phase.READY) {
            "Нельзя привязать поверхность к неготовому сеансу: ${_state.value.phase}"
        }
        check(activeSurface == null) { "У сеанса уже есть активная поверхность" }
        activeSurface = surface
        pendingTarget = pageIndex
        PdfSurfaceSnapshot(pageIndex = pageIndex, zoom = lastZoom)
    }

    /** Отвязывает поверхность; поздние callback'и этой поверхности игнорируются. */
    internal fun detachSurface(surface: PdfSurfaceAttachment) {
        synchronized(lock) {
            if (activeSurface === surface) {
                activeSurface = null
                pendingTarget = null
            }
        }
    }

    /**
     * Наблюдение поверхности за viewport.
     *
     * Пока после программной команды цель не подтверждена ([pendingTarget]),
     * callback'и с другой страницей при `userDriven == false` игнорируются
     * (это промежуточные состояния `scrollToPage`, загрузки размеров и т.п.).
     * Как только поверхность сообщает целевую страницу, цель подтверждена и
     * дальнейшие наблюдения снова принимаются. Пользовательский жест
     * (`userDriven == true`) имеет приоритет и снимает ожидание цели.
     *
     * Масштаб обновляется независимо от того, принята ли страница.
     *
     * @return `true`, если изменилась опубликованная позиция.
     */
    internal fun onViewportChanged(
        surface: PdfSurfaceAttachment,
        firstVisiblePage: Int,
        zoomLevel: Float,
        userDriven: Boolean,
    ): Boolean = synchronized(lock) {
        if (surface !== activeSurface || closed || _state.value.phase != RenderState.Phase.READY) {
            return false
        }
        if (zoomLevel.isFinite() && zoomLevel > 0f) {
            lastZoom = zoomLevel
        }
        if (firstVisiblePage !in 0 until pageCount) return false

        val pending = pendingTarget
        val accepted = userDriven || pending == null || firstVisiblePage == pending
        if (!accepted) return false
        pendingTarget = null
        if (pageIndex == firstVisiblePage) return false
        pageIndex = firstVisiblePage
        _state.value = readyStateLocked(_state.value.preferences)
        true
    }

    /** Внешняя ссылка: только событие, никакого открытия. */
    internal fun onExternalLink(surface: PdfSurfaceAttachment, url: String) {
        synchronized(lock) {
            if (surface !== activeSurface || closed || _state.value.phase != RenderState.Phase.READY) return
            _events.tryEmit(RenderEvent.ExternalLink(url))
        }
    }

    /** Изменение выделения: только событие; текст `null` — выделения нет. */
    internal fun onSelectionChanged(surface: PdfSurfaceAttachment, text: String?) {
        synchronized(lock) {
            if (surface !== activeSurface || closed || _state.value.phase != RenderState.Phase.READY) return
            _events.tryEmit(RenderEvent.SelectionChanged(text))
        }
    }

    private fun publishPageLocked(target: Int) {
        pageIndex = target
        pendingTarget = if (activeSurface != null) target else null
        _state.value = readyStateLocked(_state.value.preferences)
    }

    private fun checkOperationalLocked() {
        check(!closed) { "Сеанс закрыт" }
        check(_state.value.phase == RenderState.Phase.READY) {
            "Сеанс не готов к командам: ${_state.value.phase}"
        }
    }

    private fun readyStateLocked(preferences: RenderPreferences): RenderState {
        val step = document.capabilities.stepNavigation
        return RenderState(
            phase = RenderState.Phase.READY,
            locator = PdfLocatorMapper.locator(documentId, pageIndex, pageCount),
            progress = PdfLocatorMapper.progress(pageIndex, pageCount),
            canGoForward = PdfLocatorMapper.canGoForward(pageIndex, pageCount, step),
            canGoBackward = PdfLocatorMapper.canGoBackward(pageIndex, pageCount, step),
            preferences = preferences,
            failure = null,
        )
    }
}
