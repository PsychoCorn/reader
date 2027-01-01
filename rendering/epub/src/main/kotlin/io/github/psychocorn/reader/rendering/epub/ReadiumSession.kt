@file:OptIn(org.readium.r2.shared.ExperimentalReadiumApi::class)

package io.github.psychocorn.reader.rendering.epub

import android.os.SystemClock
import io.github.psychocorn.reader.rendering.api.model.EngineId
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.PositionAnchor
import io.github.psychocorn.reader.rendering.api.model.ReadingProgress
import io.github.psychocorn.reader.rendering.api.model.RenderPreferences
import io.github.psychocorn.reader.rendering.api.model.RenderedDocument
import io.github.psychocorn.reader.rendering.api.session.GoToResult
import io.github.psychocorn.reader.rendering.api.session.RenderEvent
import io.github.psychocorn.reader.rendering.api.session.RenderSession
import io.github.psychocorn.reader.rendering.api.session.RenderState
import io.github.psychocorn.reader.rendering.api.surface.ReaderSurfaceHost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.readium.r2.navigator.epub.EpubPreferences
import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.Locator as ReadiumLocator
import org.readium.r2.shared.publication.Publication

/**
 * Сеанс EPUB: владеет Publication, логической позицией, настройками и
 * активной поверхностью. Навигатор — только представление; его
 * `currentLocator` обновляет сеанс, а команды сеанса применяются к нему,
 * когда поверхность привязана.
 *
 * Все изменяющие методы синхронизированы, кроме вызовов навигатора: они
 * выполняются на главном потоке вне блокировки, чтобы не держать её во время
 * Fragment/WebView-операций и обратных наблюдений.
 */
class ReadiumSession internal constructor(
    override val engineId: EngineId,
    internal val publication: Publication,
    readingOrder: List<Link>,
    positions: List<ReadiumLocator>,
    override val document: RenderedDocument,
    initial: Locator?,
) : RenderSession {

    internal val positionModel: ReadiumPositionModel =
        ReadiumPositionModel(readingOrder = readingOrder, positions = positions)

    private val lock = Any()
    private val documentId = document.descriptor.id

    private var currentReadium: ReadiumLocator
    private var currentLocator: Locator
    private var stepIndex: Int
    private var pendingStepIndex: Int? = null
    private var pendingStepDirection: Int = 0
    private var preferences: RenderPreferences = RenderPreferences()
    private var closed: Boolean = false
    private var ignoreObservationsUntil: Long = 0L
    private var activeSurface: ReadiumBoundSurface? = null

    private val _state = MutableStateFlow(RenderState())
    override val state: StateFlow<RenderState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<RenderEvent>(extraBufferCapacity = 64)
    override val events: Flow<RenderEvent> = _events.asSharedFlow()

    init {
        val resolved = resolveInitial(initial)
        currentReadium = resolved.readium
        currentLocator = resolved.locator
        stepIndex = resolved.stepIndex
        _state.value = readyState()
    }

    override suspend fun goTo(locator: Locator): GoToResult {
        var surface: ReadiumBoundSurface? = null
        var target: ReadiumLocator
        synchronized(lock) {
            checkOperational()
            if (locator.documentId != documentId) return GoToResult.WrongDocument
            val anchor = locator.anchor as? PositionAnchor.Flow ?: return GoToResult.UnsupportedAnchor
            if (anchor.scheme != ReadiumLocatorMapper.SCHEME) return GoToResult.UnsupportedAnchor
            target = ReadiumLocatorMapper.decode(anchor.value) ?: return GoToResult.UnsupportedAnchor
            rejectionFor(target)?.let { return it }

            currentReadium = target
            // Якорь из запроса сохраняется дословно: подтверждённая позиция
            // обязана совпасть с принятым якорем.
            currentLocator = locator
            stepIndex = positionModel.indexOf(target)
            pendingStepIndex = stepIndex
            pendingStepDirection = 0
            ignoreObservationsUntil = 0L
            _state.value = readyState()
            surface = activeSurface
        }
        applyToSurface(surface) { it.go(target) }
        return GoToResult.Accepted
    }

    override suspend fun goForward(): Boolean = step(forward = true)

    override suspend fun goBackward(): Boolean = step(forward = false)

    private suspend fun step(forward: Boolean): Boolean {
        var surface: ReadiumBoundSurface? = null
        val targetIndex: Int
        synchronized(lock) {
            checkOperational()
            if (!document.capabilities.stepNavigation) return false
            targetIndex = if (forward) stepIndex + 1 else stepIndex - 1
            if (targetIndex !in 0..positionModel.lastIndex) return false
            val target = positionModel.stepAt(targetIndex) ?: return false

            currentReadium = target
            currentLocator = ReadiumLocatorMapper.fromReadium(
                documentId = documentId,
                locator = target,
                progressionHint = positionModel.progressOf(target),
            )
            stepIndex = targetIndex
            pendingStepIndex = targetIndex
            pendingStepDirection = if (forward) 1 else -1
            ignoreObservationsUntil = 0L
            _state.value = readyState()
            surface = activeSurface
        }
        val target = positionModel.stepAt(targetIndex) ?: return false
        applyToSurface(surface) { it.go(target) }
        return true
    }

    override suspend fun update(preferences: RenderPreferences) {
        val effective: RenderPreferences
        val surface: ReadiumBoundSurface?
        val target: ReadiumLocator
        synchronized(lock) {
            checkOperational()
            effective = ReadiumSettingsMapper.effective(
                requested = preferences,
                current = this.preferences,
                capabilities = document.capabilities,
            )
            this.preferences = effective
            _state.value = _state.value.copy(preferences = effective)
            surface = activeSurface
            target = currentReadium
            if (surface != null) {
                // Перевёрстка меняет сырой progression. Смысловой якорь после
                // смены настроек не должен уехать: наблюдения навигатора в
                // коротком окне не перетирают его, а позиция восстанавливается.
                ignoreObservationsUntil = SystemClock.uptimeMillis() + REFLOW_GRACE_MILLIS
            }
        }
        if (surface != null) {
            val epubPreferences = ReadiumSettingsMapper.toEpubPreferences(effective)
            withContext(Dispatchers.Main.immediate) {
                if (surface.isAttached) {
                    surface.applyPreferences(epubPreferences)
                    surface.go(target)
                }
            }
        }
    }

    /**
     * Наблюдение навигатора о текущей позиции. Поздние наблюдения закрытой
     * поверхности и чужие ресурсы игнорируются.
     */
    internal fun onNavigatorLocator(surface: ReadiumBoundSurface, locator: ReadiumLocator) {
        synchronized(lock) {
            if (closed || activeSurface !== surface) return
            if (_state.value.phase != RenderState.Phase.READY) return
            if (!positionModel.containsHref(locator.href)) return
            if (SystemClock.uptimeMillis() < ignoreObservationsUntil) return

            val observedIndex = positionModel.indexOf(locator)
            val pending = pendingStepIndex
            if (pending != null) {
                // Промежуточное наблюдение старой страницы не должно откатить
                // уже подтверждённый шаг назад или вперёд.
                if (pendingStepDirection > 0 && observedIndex < pending) return
                if (pendingStepDirection < 0 && observedIndex > pending) return
                stepIndex = when {
                    pendingStepDirection > 0 -> maxOf(observedIndex, pending)
                    pendingStepDirection < 0 -> minOf(observedIndex, pending)
                    else -> observedIndex
                }
                pendingStepIndex = null
                pendingStepDirection = 0
            } else {
                stepIndex = observedIndex
            }

            currentReadium = locator
            currentLocator = ReadiumLocatorMapper.fromReadium(
                documentId = documentId,
                locator = locator,
                progressionHint = positionModel.progressOf(locator),
            )
            _state.value = readyState()
        }
    }

    internal fun attachSurface(
        host: ReaderSurfaceHost,
        attacher: ReadiumNavigatorAttacher,
    ): ReadiumBoundSurface {
        val surface: ReadiumBoundSurface
        synchronized(lock) {
            check(!closed) { "Сеанс закрыт" }
            check(_state.value.phase == RenderState.Phase.READY) {
                "Сеанс не готов к привязке поверхности: ${_state.value.phase}"
            }
            check(activeSurface == null) { "У сеанса уже есть активная поверхность" }

            pendingStepIndex = null
            pendingStepDirection = 0
            ignoreObservationsUntil = 0L
            surface = ReadiumBoundSurface(
                session = this,
                host = host,
                attacher = attacher,
                initialLocator = currentReadium,
                initialPreferences = ReadiumSettingsMapper.toEpubPreferences(preferences),
            )
            activeSurface = surface
        }
        surface.start()
        return surface
    }

    internal fun detachSurface(surface: ReadiumBoundSurface) {
        synchronized(lock) {
            if (activeSurface === surface) {
                activeSurface = null
            }
        }
    }

    internal fun emitExternalLink(url: String) {
        synchronized(lock) {
            if (!closed) {
                _events.tryEmit(RenderEvent.ExternalLink(url))
            }
        }
    }

    override fun close() {
        val surface: ReadiumBoundSurface?
        val publicationToClose: Publication
        synchronized(lock) {
            if (closed) return
            closed = true
            surface = activeSurface
            activeSurface = null
            pendingStepIndex = null
            pendingStepDirection = 0
            _state.value = _state.value.copy(
                phase = RenderState.Phase.CLOSED,
                canGoForward = false,
                canGoBackward = false,
                failure = null,
            )
            publicationToClose = publication
        }
        try {
            surface?.close()
        } catch (_: Throwable) {
            // Закрытие поверхности не должно мешать освобождению Publication.
        }
        try {
            publicationToClose.close()
        } catch (_: Throwable) {
            // Повторное закрытие безопасно.
        }
    }

    private fun checkOperational() {
        check(!closed) { "Сеанс закрыт" }
        check(_state.value.phase == RenderState.Phase.READY) {
            "Сеанс не готов к командам: ${_state.value.phase}"
        }
    }

    private fun rejectionFor(locator: ReadiumLocator): GoToResult? {
        if (!positionModel.containsHref(locator.href)) return GoToResult.UnsupportedAnchor
        val position = locator.locations.position
        if (positionModel.hasPublishedPositions && position != null &&
            position !in 1..positionModel.steps.size
        ) {
            return GoToResult.OutOfRange
        }
        val progression = locator.locations.progression
        if (progression != null && (!progression.isFinite() || progression < 0.0 || progression > 1.0)) {
            return GoToResult.OutOfRange
        }
        val totalProgression = locator.locations.totalProgression
        if (totalProgression != null && (!totalProgression.isFinite() || totalProgression < 0.0 || totalProgression > 1.0)) {
            return GoToResult.OutOfRange
        }
        return null
    }

    private fun readyState(): RenderState = RenderState(
        phase = RenderState.Phase.READY,
        locator = currentLocator,
        progress = ReadingProgress.Fraction(positionModel.progressOf(currentReadium)),
        canGoForward = stepIndex < positionModel.lastIndex,
        canGoBackward = stepIndex > 0,
        preferences = preferences,
        failure = null,
    )

    private fun resolveInitial(initial: Locator?): ResolvedInitial {
        if (initial != null && initial.documentId == documentId) {
            val readium = ReadiumLocatorMapper.toReadium(initial)
            if (readium != null && rejectionFor(readium) == null) {
                return ResolvedInitial(
                    readium = readium,
                    locator = initial.copy(progression = positionModel.progressOf(readium)),
                    stepIndex = positionModel.indexOf(readium),
                )
            }
        }
        val first = positionModel.stepAt(positionModel.firstIndex)
            ?: error("У публикации нет ни одной позиции")
        return ResolvedInitial(
            readium = first,
            locator = ReadiumLocatorMapper.fromReadium(
                documentId = documentId,
                locator = first,
                progressionHint = positionModel.progressOf(first),
            ),
            stepIndex = positionModel.firstIndex,
        )
    }

    private suspend fun applyToSurface(
        surface: ReadiumBoundSurface?,
        block: (ReadiumBoundSurface) -> Unit,
    ) {
        if (surface == null) return
        withContext(Dispatchers.Main.immediate) {
            if (surface.isAttached) block(surface)
        }
    }

    private data class ResolvedInitial(
        val readium: ReadiumLocator,
        val locator: Locator,
        val stepIndex: Int,
    )

    private companion object {
        const val REFLOW_GRACE_MILLIS: Long = 700L
    }
}
