package io.github.psychocorn.reader.rendering.webflow

import io.github.psychocorn.reader.rendering.api.model.AppearanceOption
import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import io.github.psychocorn.reader.rendering.api.model.EngineId
import io.github.psychocorn.reader.rendering.api.model.LayoutKind
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.NavigationMode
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/** Внутренний канал сеанса к привязанной WebView-поверхности. */
internal interface FlowSurface {
    fun onCommandPosition(position: FlowPosition)

    fun onPreferencesChanged(preferences: RenderPreferences)

    fun close()
}

/** Фильтрация пожеланий оболочки по возможностям конкретного формата. */
object FlowPreferences {
    fun effective(
        requested: RenderPreferences,
        current: RenderPreferences,
        options: FlowOptions,
    ): RenderPreferences {
        val lineHeight = requested.lineHeight
        val margins = requested.margins
        return RenderPreferences(
            textScale = if (options.textScale && requested.textScale.isFinite() && requested.textScale > 0f) {
                requested.textScale
            } else {
                current.textScale
            },
            theme = if (options.theme) requested.theme else current.theme,
            fontFamily = if (options.fontFamily) requested.fontFamily else current.fontFamily,
            lineHeight = if (options.lineHeight) {
                when {
                    lineHeight == null -> null
                    lineHeight.isFinite() && lineHeight > 0f -> lineHeight
                    else -> current.lineHeight
                }
            } else {
                current.lineHeight
            },
            margins = if (options.margins) {
                when {
                    margins == null -> null
                    margins.isFinite() && margins > 0f -> margins
                    else -> current.margins
                }
            } else {
                current.margins
            },
        )
    }
}

/**
 * Сеанс потокового WebView-документа (DOCX, FB2, HTML, TXT).
 *
 * Логическая позиция и порции чтения детерминированы моделью [FlowNavigation]
 * и не зависят от готовности WebView: команды работают до привязки, а
 * поверхность применяет последнюю цель. Наблюдения пользователя (прокрутка)
 * приходят из JS-моста через [onUserPosition]; программные прокрутки помечены
 * в JS отдельно и не откатывают подтверждённую цель.
 */
class FlowSession(
    override val engineId: EngineId,
    private val source: DocumentSource,
    internal val model: FlowDocumentModel,
    internal val scheme: String,
    initial: Locator? = null,
) : RenderSession {
    private val lock = Any()
    private val documentId = source.descriptor.id

    private var blocks: List<FlowBlock> = model.blocks.ifEmpty {
        listOf(FlowBlock("empty", ""))
    }
    private var navigation: FlowNavigation = FlowNavigation(blocks, model.options.stepChars)

    private var current: FlowPosition = resolveInitial(initial)
    private var closed: Boolean = false
    private var activeSurface: FlowSurface? = null

    override val document: RenderedDocument = buildDocument()

    private val _state = MutableStateFlow(buildState(RenderPreferences()))
    override val state: StateFlow<RenderState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<RenderEvent>(extraBufferCapacity = 64)
    override val events: Flow<RenderEvent> = _events.asSharedFlow()

    // ----- внутренние данные для binder -----

    internal val content: FlowDocumentModel get() = model

    internal val sourceFile get() = source.file

    internal fun preferencesSnapshot(): RenderPreferences = synchronized(lock) { _state.value.preferences }

    internal fun positionSnapshot(): FlowPosition = synchronized(lock) { current }

    internal fun blocksSnapshot(): List<FlowBlock> = synchronized(lock) { blocks }

    internal fun attachSurface(surface: FlowSurface) {
        synchronized(lock) {
            check(!closed && _state.value.phase == RenderState.Phase.READY) {
                "Нельзя привязать поверхность к закрытому или неготовому сеансу"
            }
            check(activeSurface == null) { "У сеанса уже есть активная поверхность" }
            activeSurface = surface
        }
    }

    internal fun detachSurface(surface: FlowSurface) {
        synchronized(lock) {
            if (activeSurface === surface) activeSurface = null
        }
    }

    // ----- RenderSession -----

    override suspend fun goTo(locator: Locator): GoToResult {
        val (result, surface, position) = synchronized(lock) {
            checkOperationalLocked()
            if (locator.documentId != documentId) {
                return@synchronized Triple(GoToResult.WrongDocument, null, current)
            }
            val anchor = locator.anchor as? PositionAnchor.Flow
                ?: return@synchronized Triple(GoToResult.UnsupportedAnchor, null, current)
            if (anchor.scheme != scheme) {
                return@synchronized Triple(GoToResult.UnsupportedAnchor, null, current)
            }
            val decoded = FlowAnchorCodec.decode(anchor.value)
                ?: return@synchronized Triple(GoToResult.UnsupportedAnchor, null, current)
            if (!navigation.contains(decoded)) {
                return@synchronized Triple(GoToResult.OutOfRange, null, current)
            }
            current = decoded
            publishPositionLocked()
            Triple(GoToResult.Accepted, activeSurface, current)
        }
        surface?.onCommandPosition(position)
        return result
    }

    override suspend fun goForward(): Boolean {
        val (moved, surface, position) = synchronized(lock) {
            checkOperationalLocked()
            val next = navigation.next(current)
                ?: return@synchronized Triple(false, null, current)
            current = next
            publishPositionLocked()
            Triple(true, activeSurface, current)
        }
        if (moved) surface?.onCommandPosition(position)
        return moved
    }

    override suspend fun goBackward(): Boolean {
        val (moved, surface, position) = synchronized(lock) {
            checkOperationalLocked()
            val previous = navigation.previous(current)
                ?: return@synchronized Triple(false, null, current)
            current = previous
            publishPositionLocked()
            Triple(true, activeSurface, current)
        }
        if (moved) surface?.onCommandPosition(position)
        return moved
    }

    override suspend fun update(preferences: RenderPreferences) {
        val (surface, effective, position) = synchronized(lock) {
            checkOperationalLocked()
            val filtered = FlowPreferences.effective(
                requested = preferences,
                current = _state.value.preferences,
                options = model.options,
            )
            _state.value = _state.value.copy(preferences = filtered)
            Triple(activeSurface, filtered, current)
        }
        surface?.onPreferencesChanged(effective)
        surface?.onCommandPosition(position)
    }

    override fun close() {
        val surface = synchronized(lock) {
            if (closed) return
            closed = true
            val bound = activeSurface
            activeSurface = null
            _state.value = _state.value.copy(
                phase = RenderState.Phase.CLOSED,
                canGoForward = false,
                canGoBackward = false,
                failure = null,
            )
            bound
        }
        surface?.close()
    }

    // ----- сообщения JS-моста -----

    internal fun onUserPosition(blockIndex: Int, charOffset: Int) {
        synchronized(lock) {
            if (closed || _state.value.phase != RenderState.Phase.READY) return
            val block = blocks.getOrNull(blockIndex) ?: return
            val position = FlowPosition(blockIndex, charOffset.coerceIn(0, block.text.length))
            if (position == current) return
            current = position
            publishPositionLocked()
        }
    }

    internal fun onBridgeError(@Suppress("UNUSED_PARAMETER") message: String) {
        fail(RenderFailure.CorruptedOrUnreadable)
    }

    internal fun fail(reason: RenderFailure) {
        synchronized(lock) {
            if (closed || _state.value.phase != RenderState.Phase.READY) return
            _state.value = _state.value.copy(
                phase = RenderState.Phase.FAILED,
                failure = reason,
                canGoForward = false,
                canGoBackward = false,
            )
        }
    }

    /**
     * JS может прислать фактический список блоков после вёрстки DOCX. Для
     * подготовленного HTML блоки задаёт конвертер и синхронизация не нужна.
     */
    internal fun onRuntimeBlocks(rawTexts: List<String>) {
        synchronized(lock) {
            if (closed || _state.value.phase != RenderState.Phase.READY) return
            if (model.kind != FlowContentKind.DOCX || model.toc.isNotEmpty()) return
            val texts = rawTexts.map { normalizeBlockText(it) }
            if (texts.isEmpty() || texts.all { it.isEmpty() } && blocks.all { it.text.isEmpty() }) return
            val newBlocks = texts.mapIndexed { index, text -> FlowBlock("block-$index", text) }
            if (newBlocks.map { it.text } == blocks.map { it.text }) return
            val progression = navigation.progression(current)
            blocks = newBlocks
            navigation = FlowNavigation(newBlocks, model.options.stepChars)
            current = navigation.positionAtProgression(progression)
            publishPositionLocked()
        }
    }

    internal fun onExternalLink(url: String) {
        val safeUrl = FlowLinkPolicy.sanitizeExternalLink(url) ?: return
        if (!closed) _events.tryEmit(RenderEvent.ExternalLink(safeUrl))
    }

    internal fun onSelectionChanged(text: String?, range: FlowSelectionRange? = null) {
        val visibleText = text?.takeIf { it.isNotBlank() }
        val locators = synchronized(lock) {
            if (closed) return
            if (visibleText == null) {
                null
            } else {
                range?.let { selectionLocatorsLocked(it) }
            }
        }
        _events.tryEmit(
            RenderEvent.SelectionChanged(
                text = visibleText,
                start = locators?.first,
                end = locators?.second,
            ),
        )
    }

    /**
     * Переводит координаты выделения в якоря той же схемы и формата value,
     * которыми пользуются позиция чтения и оглавление. Диапазон с чужим
     * блоком, смещением вне текста или обратным порядком концов отвергается
     * целиком: частично достоверный диапазон хуже отсутствующего.
     */
    private fun selectionLocatorsLocked(range: FlowSelectionRange): Pair<Locator, Locator>? {
        if (!navigation.contains(range.start) || !navigation.contains(range.end)) return null
        if (range.start > range.end) return null
        return locatorFor(range.start) to locatorFor(range.end)
    }

    // ----- построение состояния -----

    private fun resolveInitial(initial: Locator?): FlowPosition {
        if (initial == null || initial.documentId != documentId) return navigation.start
        val anchor = initial.anchor as? PositionAnchor.Flow ?: return navigation.start
        if (anchor.scheme != scheme) return navigation.start
        val decoded = FlowAnchorCodec.decode(anchor.value) ?: return navigation.start
        if (!navigation.contains(decoded)) return navigation.start
        return decoded
    }

    private fun buildDocument(): RenderedDocument {
        val options = model.options
        val toc = mapToc(model.toc)
        val capabilities = io.github.psychocorn.reader.rendering.api.model.RenderCapabilities(
            layout = LayoutKind.FLOW,
            navigation = buildSet {
                add(NavigationMode.SCROLL)
                if (options.internalLinks) add(NavigationMode.INTERNAL_LINKS)
            },
            toc = toc.isNotEmpty(),
            selection = options.selection,
            search = options.search,
            zoom = if (options.textScale) setOf(ZoomMode.TEXT_SIZE) else emptySet(),
            appearance = buildSet {
                if (options.theme) add(AppearanceOption.THEME)
                if (options.fontFamily) add(AppearanceOption.FONT_FAMILY)
                if (options.lineHeight) add(AppearanceOption.LINE_HEIGHT)
                if (options.margins) add(AppearanceOption.MARGINS)
            },
            pageJump = false,
            stepNavigation = true,
        )
        return RenderedDocument(
            descriptor = source.descriptor,
            title = model.title,
            authors = model.authors,
            capabilities = capabilities,
            toc = toc,
        )
    }

    private fun mapToc(entries: List<FlowTocEntry>): List<TocEntry> {
        var counter = 0
        fun map(list: List<FlowTocEntry>): List<TocEntry> = list.mapNotNull { entry ->
            val block = blocks.getOrNull(entry.blockIndex) ?: return@mapNotNull null
            val offset = entry.charOffset.coerceIn(0, block.text.length)
            val position = FlowPosition(entry.blockIndex, offset)
            val title = entry.title.trim().ifBlank { "Раздел" }
            val id = entry.id.trim().ifBlank { "toc-${counter}" }.also { counter += 1 }
            TocEntry(
                id = id,
                title = title,
                target = locatorFor(position),
                children = map(entry.children),
            )
        }
        return map(entries)
    }

    private fun locatorFor(position: FlowPosition): Locator {
        val block = blocks.getOrNull(position.blockIndex)
        return Locator(
            documentId = documentId,
            anchor = PositionAnchor.Flow(
                scheme = scheme,
                sectionId = block?.id,
                value = FlowAnchorCodec.encode(position),
            ),
            progression = navigation.progression(position),
        )
    }

    private fun buildState(preferences: RenderPreferences): RenderState {
        val progression = navigation.progression(current)
        return RenderState(
            phase = RenderState.Phase.READY,
            locator = locatorFor(current),
            progress = ReadingProgress.Fraction(progression),
            canGoForward = navigation.next(current) != null,
            canGoBackward = navigation.previous(current) != null,
            preferences = preferences,
            failure = null,
        )
    }

    private fun publishPositionLocked() {
        val progression = navigation.progression(current)
        _state.value = _state.value.copy(
            phase = RenderState.Phase.READY,
            locator = locatorFor(current),
            progress = ReadingProgress.Fraction(progression),
            canGoForward = navigation.next(current) != null,
            canGoBackward = navigation.previous(current) != null,
            failure = null,
        )
    }

    private fun checkOperationalLocked() {
        check(!closed) { "Сеанс закрыт" }
        check(_state.value.phase == RenderState.Phase.READY) {
            "Сеанс не готов к командам: ${_state.value.phase}"
        }
    }

    private fun normalizeBlockText(raw: String): String =
        raw.replace(Regex("""\s+"""), " ").trim()
}
