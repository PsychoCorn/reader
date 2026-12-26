package io.github.psychocorn.reader.testing.rendering

import io.github.psychocorn.reader.rendering.api.model.AppearanceOption
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.PositionAnchor
import io.github.psychocorn.reader.rendering.api.model.ReadingProgress
import io.github.psychocorn.reader.rendering.api.model.RenderedDocument
import io.github.psychocorn.reader.rendering.api.model.RenderPreferences
import io.github.psychocorn.reader.rendering.api.model.TocEntry
import io.github.psychocorn.reader.rendering.api.model.ZoomMode
import io.github.psychocorn.reader.rendering.api.session.GoToResult
import io.github.psychocorn.reader.rendering.api.session.RenderEvent
import io.github.psychocorn.reader.rendering.api.session.RenderFailure
import io.github.psychocorn.reader.rendering.api.session.RenderSession
import io.github.psychocorn.reader.rendering.api.session.RenderState
import io.github.psychocorn.reader.rendering.api.model.EngineId
import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import io.github.psychocorn.reader.rendering.api.surface.ReaderSurfaceHost
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Потокобезопасная фейковая сессия для проверки контракта и оболочки.
 *
 * Логическая позиция меняется сразу при принятом [goTo] или шаге. Реальная
 * поверхность может применить позицию асинхронно; фейк нужен для детерминированных
 * тестов без движков и форматных библиотек.
 */
class FakeRenderSession internal constructor(
    override val engineId: EngineId,
    source: DocumentSource,
    internal val spec: FakeDocumentSpec,
    initial: Locator?,
    private val eventBufferCapacity: Int = 64,
) : RenderSession {
    private val lock = Any()
    private val anchors: List<PositionAnchor> = spec.anchors
    private val documentId = source.descriptor.id
    private val locators: List<Locator> = anchors.mapIndexed { index, anchor ->
        Locator(
            documentId = documentId,
            anchor = anchor,
            progression = progressionFor(index),
        )
    }

    override val document: RenderedDocument = RenderedDocument(
        descriptor = source.descriptor,
        title = spec.title,
        authors = spec.authors,
        capabilities = spec.capabilities,
        toc = mapToc(spec.tocNodes, parentId = "toc"),
    )

    private var index: Int = resolveInitialIndex(initial)
    private var activeSurface: FakeBoundSurface? = null
    private var closed: Boolean = false

    private val _state = MutableStateFlow(readyState(RenderPreferences()))
    override val state: StateFlow<RenderState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<RenderEvent>(
        extraBufferCapacity = eventBufferCapacity,
    )
    override val events: Flow<RenderEvent> = _events.asSharedFlow()

    val isClosed: Boolean
        get() = synchronized(lock) { closed }

    override suspend fun goTo(locator: Locator): GoToResult = synchronized(lock) {
        checkOperational()
        val rejection = rejectionFor(locator)
        if (rejection != null) return rejection
        index = anchors.indexOf(locator.anchor)
        _state.value = readyState(_state.value.preferences)
        GoToResult.Accepted
    }

    override suspend fun goForward(): Boolean = synchronized(lock) {
        checkOperational()
        if (!document.capabilities.stepNavigation || index >= anchors.lastIndex) {
            return false
        }
        index += 1
        _state.value = readyState(_state.value.preferences)
        true
    }

    override suspend fun goBackward(): Boolean = synchronized(lock) {
        checkOperational()
        if (!document.capabilities.stepNavigation || index <= 0) {
            return false
        }
        index -= 1
        _state.value = readyState(_state.value.preferences)
        true
    }

    override suspend fun update(preferences: RenderPreferences) = synchronized(lock) {
        checkOperational()
        val effective = effectivePreferences(
            requested = preferences,
            current = _state.value.preferences,
        )
        // Смысловая позиция не зависит от вёрстки: индекс якоря не меняется.
        _state.value = readyState(effective)
    }

    override fun close() {
        val surfaceToClose = synchronized(lock) {
            if (closed) return
            closed = true
            val surface = activeSurface
            activeSurface = null
            _state.value = _state.value.copy(
                phase = RenderState.Phase.CLOSED,
                canGoForward = false,
                canGoBackward = false,
                failure = null,
            )
            surface
        }
        surfaceToClose?.close()
    }

    /**
     * Симулирует ошибку после успешного открытия. Терминальное состояние
     * остаётся доступным для чтения, команды после него запрещены.
     */
    fun fail(reason: RenderFailure): Unit = synchronized(lock) {
        if (closed || _state.value.phase != RenderState.Phase.READY) return
        _state.value = _state.value.copy(
            phase = RenderState.Phase.FAILED,
            canGoForward = false,
            canGoBackward = false,
            failure = reason,
        )
    }

    /** Публикует краткоживущее событие, как это сделал бы реальный адаптер. */
    fun emitEvent(event: RenderEvent): Boolean = synchronized(lock) {
        if (closed) return false
        _events.tryEmit(event)
    }

    internal fun attachSurface(host: ReaderSurfaceHost): FakeBoundSurface = synchronized(lock) {
        check(activeSurface == null) {
            "У сеанса уже есть активная поверхность"
        }
        check(!closed && _state.value.phase == RenderState.Phase.READY) {
            "Нельзя привязать поверхность к закрытому или неготовому сеансу"
        }
        FakeBoundSurface(
            session = this,
            host = host,
            locatorAtBind = _state.value.locator,
        ).also { activeSurface = it }
    }

    internal fun detachSurface(surface: FakeBoundSurface) = synchronized(lock) {
        if (activeSurface === surface) {
            activeSurface = null
        }
    }

    /**
     * Принимает наблюдение поверхности о позиции. Неизвестный якорь и поздние
     * наблюдения после закрытия игнорируются.
     */
    internal fun applyObservation(anchor: PositionAnchor): Boolean = synchronized(lock) {
        if (closed || _state.value.phase != RenderState.Phase.READY) return false
        val observedIndex = anchors.indexOf(anchor)
        if (observedIndex < 0) return false
        index = observedIndex
        _state.value = readyState(_state.value.preferences)
        true
    }

    private fun checkOperational() {
        check(!closed) { "Сеанс закрыт" }
        check(_state.value.phase == RenderState.Phase.READY) {
            "Сеанс не готов к командам: ${_state.value.phase}"
        }
    }

    private fun rejectionFor(locator: Locator): GoToResult? {
        if (locator.documentId != documentId) return GoToResult.WrongDocument
        if (locator.anchor in anchors) return null
        return when (val anchor = locator.anchor) {
            is PositionAnchor.Page -> {
                if (anchor.pageIndex !in anchors.indices) {
                    GoToResult.OutOfRange
                } else {
                    GoToResult.UnsupportedAnchor
                }
            }

            is PositionAnchor.Flow -> GoToResult.UnsupportedAnchor
        }
    }

    private fun resolveInitialIndex(initial: Locator?): Int {
        if (initial == null || initial.documentId != documentId) return 0
        return anchors.indexOf(initial.anchor).takeIf { it >= 0 } ?: 0
    }

    private fun readyState(preferences: RenderPreferences): RenderState {
        val capabilities = document.capabilities
        return RenderState(
            phase = RenderState.Phase.READY,
            locator = locators[index],
            progress = progressFor(index),
            canGoForward = capabilities.stepNavigation && index < anchors.lastIndex,
            canGoBackward = capabilities.stepNavigation && index > 0,
            preferences = preferences,
            failure = null,
        )
    }

    private fun progressionFor(positionIndex: Int): Double =
        if (anchors.size <= 1) 0.0 else positionIndex.toDouble() / (anchors.size - 1)

    private fun progressFor(positionIndex: Int): ReadingProgress = when (spec.progressMode) {
        FakeProgressMode.FRACTION -> ReadingProgress.Fraction(progressionFor(positionIndex))
        FakeProgressMode.PAGES -> ReadingProgress.Pages(
            current = positionIndex + 1,
            total = anchors.size,
        )
    }

    private fun mapToc(nodes: List<FakeTocNode>, parentId: String): List<TocEntry> =
        nodes.mapIndexed { position, node ->
            val id = "$parentId-$position"
            TocEntry(
                id = id,
                title = node.title,
                target = locators[node.anchorIndex],
                children = mapToc(node.children, id),
            )
        }

    private fun effectivePreferences(
        requested: RenderPreferences,
        current: RenderPreferences,
    ): RenderPreferences {
        val capabilities = document.capabilities
        val supportsTextScale = ZoomMode.TEXT_SIZE in capabilities.zoom
        val supportsTheme = AppearanceOption.THEME in capabilities.appearance
        val supportsFont = AppearanceOption.FONT_FAMILY in capabilities.appearance
        val supportsLineHeight = AppearanceOption.LINE_HEIGHT in capabilities.appearance
        val supportsMargins = AppearanceOption.MARGINS in capabilities.appearance
        val requestedLineHeight = requested.lineHeight
        val requestedMargins = requested.margins

        return RenderPreferences(
            textScale = if (supportsTextScale && requested.textScale.isPositiveFinite()) {
                requested.textScale
            } else {
                current.textScale
            },
            theme = if (supportsTheme) requested.theme else current.theme,
            fontFamily = if (supportsFont) {
                requested.fontFamily
            } else {
                current.fontFamily
            },
            lineHeight = if (supportsLineHeight) {
                when {
                    requestedLineHeight == null -> null
                    requestedLineHeight.isPositiveFinite() -> requestedLineHeight
                    else -> current.lineHeight
                }
            } else {
                current.lineHeight
            },
            margins = if (supportsMargins) {
                when {
                    requestedMargins == null -> null
                    requestedMargins.isPositiveFinite() -> requestedMargins
                    else -> current.margins
                }
            } else {
                current.margins
            },
        )
    }

    private fun Float.isPositiveFinite(): Boolean = isFinite() && this > 0f
}
