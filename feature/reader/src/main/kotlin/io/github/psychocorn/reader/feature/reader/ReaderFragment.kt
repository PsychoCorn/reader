package io.github.psychocorn.reader.feature.reader

import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsetsController
import android.widget.FrameLayout
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.github.psychocorn.reader.design.AppThemeController
import io.github.psychocorn.reader.design.AppThemeDefinition
import io.github.psychocorn.reader.core.library.model.BookId
import io.github.psychocorn.reader.rendering.api.surface.BoundSurface
import io.github.psychocorn.reader.rendering.api.surface.ReaderSurfaceHost
import io.github.psychocorn.reader.rendering.api.session.RenderFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Тонкий Android-хост: плавающая стеклянная Compose-оболочка поверх
 * полноэкранного контейнера поверхности.
 *
 * [BoundSurface] принадлежит view lifecycle и закрывается в [onDestroyView].
 * [ReaderViewModel] и его сеанс переживают пересоздание View при повороте;
 * новая поверхность получает последнюю позицию и настройки из сеанса.
 * Оформление оболочки хранится отдельно в [AppThemeController] и не меняет
 * `RenderPreferences` документа.
 */
class ReaderFragment : Fragment() {
    private lateinit var viewModel: ReaderViewModel
    private lateinit var themeController: AppThemeController
    private lateinit var readerDependencies: ReaderDependencies
    private var rootView: FrameLayout? = null
    private var surfaceContainer: FrameLayout? = null
    private var composeView: ComposeView? = null
    private var boundSurface: BoundSurface? = null

    private val openDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) prepareAndOpen(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val hostActivity = requireActivity()
        val dependencies = hostActivity as? ReaderDependencies
            ?: error("Activity оболочки должна реализовать ReaderDependencies")
        readerDependencies = dependencies
        themeController = dependencies.readerThemeController
        viewModel = ViewModelProvider(
            hostActivity,
            ReaderViewModel.Factory(
                registry = dependencies.readerRegistry,
                libraryService = dependencies.libraryService,
                readingRepository = dependencies.readingRepository,
                preferencesRepository = dependencies.preferencesRepository,
                bookmarkRepository = dependencies.bookmarkRepository,
                writeScope = dependencies.libraryWriteScope,
                clock = dependencies.clock,
            ),
        )[ReaderViewModel::class.java]
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val context = requireContext()
        val createdCompose = ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        }
        val frame = FrameLayout(context)
        val initialMenuHeight = if (viewModel.menuExpanded.value) {
            ViewGroup.LayoutParams.MATCH_PARENT
        } else {
            ViewGroup.LayoutParams.WRAP_CONTENT
        }
        val initialMenuExpanded = viewModel.menuExpanded.value
        val root = FrameLayout(context).apply {
            addView(
                frame,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
            addView(
                createdCompose,
                FrameLayout.LayoutParams(
                    if (initialMenuExpanded) {
                        ViewGroup.LayoutParams.MATCH_PARENT
                    } else {
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    },
                    initialMenuHeight,
                    if (initialMenuExpanded) Gravity.TOP or Gravity.START else Gravity.TOP or Gravity.END,
                ),
            )
        }
        rootView = root
        surfaceContainer = frame
        composeView = createdCompose

        createdCompose.setContent {
            val state by viewModel.uiState.collectAsStateWithLifecycle()
            val themeState by themeController.state.collectAsStateWithLifecycle()
            val menuExpanded by viewModel.menuExpanded.collectAsStateWithLifecycle()
            val menuAutoHideMillis by viewModel.menuAutoHideMillis.collectAsStateWithLifecycle()
            val bookmarks by viewModel.bookmarks.collectAsStateWithLifecycle()
            val bookmarkMessage by viewModel.bookmarkMessage.collectAsStateWithLifecycle()
            val linkMessage by viewModel.linkMessage.collectAsStateWithLifecycle()
            val externalOpenPrompt by viewModel.externalOpenPrompt.collectAsStateWithLifecycle()
            val navigation = readerDependencies.readerNavigation
            val callbacks = ReaderChromeCallbacks(
                onGoBackward = { viewModel.goBackward() },
                onGoForward = { viewModel.goForward() },
                onGoTo = { target -> viewModel.goTo(target) },
                onJumpToPage = { page -> viewModel.jumpToPage(page) },
                onThemeSelected = { theme -> viewModel.setTheme(theme) },
                onTextScaleChange = { scale -> viewModel.setTextScale(scale) },
                onClearSelection = { viewModel.clearSelection() },
                onDismissExternalLink = { viewModel.dismissExternalLink() },
                onOpenExternalLink = { url, baseUri ->
                    viewModel.dismissExternalLink()
                    // Подготовка локальной копии идёт в IO-диспетчере
                    // лаунчера; результат возвращается в Main и не блокирует
                    // кадры/касания читалки.
                    viewLifecycleOwner.lifecycleScope.launch {
                        val opener = readerDependencies.externalLinkOpener
                        val result = if (opener == null) {
                            ReaderLinkOpenResult.UNAVAILABLE
                        } else {
                            try {
                                opener.open(url, baseUri)
                            } catch (error: CancellationException) {
                                throw error
                            } catch (_: Exception) {
                                ReaderLinkOpenResult.UNAVAILABLE
                            }
                        }
                        when (result) {
                            ReaderLinkOpenResult.OPENED -> viewModel.dismissLinkMessage()
                            ReaderLinkOpenResult.NO_HANDLER -> viewModel.reportLinkMessage(
                                "Не удалось открыть ссылку: подходящее приложение не найдено",
                            )
                            ReaderLinkOpenResult.TOO_LARGE -> viewModel.reportLinkMessage(
                                "Файл слишком большой, чтобы открыть его по ссылке",
                            )
                            ReaderLinkOpenResult.UNAVAILABLE -> viewModel.reportLinkMessage(
                                "Не удалось открыть ссылку или файл",
                            )
                        }
                    }
                },
                onDismissLinkMessage = { viewModel.dismissLinkMessage() },
                onAcceptExternalOpen = { viewModel.acceptExternalOpen() },
                onDeclineExternalOpen = { viewModel.declineExternalOpen() },
                onOpenDocument = readerDependencies.documentOpener?.let {
                    { openDocumentPicker() }
                },
                onOpenLibrary = if (navigation != null && readerDependencies.libraryService != null) {
                    { viewModel.openLibrary() }
                } else {
                    null
                },
                onAddBookmark = { comment -> viewModel.addBookmark(comment) },
                onUpdateBookmarkComment = { id, comment -> viewModel.updateBookmarkComment(id, comment) },
                onDeleteBookmark = { id -> viewModel.deleteBookmark(id) },
                onJumpToBookmark = { bookmark -> viewModel.jumpToBookmark(bookmark) },
                onDismissBookmarkMessage = { viewModel.dismissBookmarkMessage() },
                onAppThemeSelected = { id -> themeController.selectTheme(id) },
                onGlassTintChanged = { tint -> themeController.setGlassTint(tint) },
                onButtonTintChanged = { tint -> themeController.setButtonTint(tint) },
                onAccentChanged = { color -> themeController.setAccent(color) },
                onFontFamilySelected = { id -> themeController.setFontFamily(id) },
                onFontScaleChanged = { scale -> themeController.setFontScale(scale) },
                onResetTypography = { themeController.resetTypographyOverrides() },
                onBackgroundSelected = { id -> themeController.setBackground(id) },
                onResetDesign = { themeController.resetToDefault() },
                onMenuToggle = { viewModel.toggleMenu() },
                onMenuOutsideTap = { viewModel.collapseMenu() },
                onMenuInteraction = { viewModel.notifyMenuInteraction() },
                onMenuHoldChanged = { held -> viewModel.setMenuTimerHeld(held) },
                onMenuAutoHideChanged = { millis -> viewModel.setMenuAutoHideMillis(millis) },
                onMenuLayoutExpandedChanged = { expanded -> updateComposeHeight(expanded) },
            )
            ReaderChrome(
                state = state,
                callbacks = callbacks,
                themeState = themeState,
                menuExpanded = menuExpanded,
                menuAutoHideMillis = menuAutoHideMillis,
                bookmarks = bookmarks,
                bookmarkMessage = bookmarkMessage,
                linkMessage = linkMessage,
                externalOpenPrompt = externalOpenPrompt,
            )
        }
        return root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        applyTheme(themeController.state.value.effectiveTheme)
        ensureInitialBookOpened(savedInstanceState)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    themeController.state.collect { themeState ->
                        applyTheme(themeState.effectiveTheme)
                    }
                }
                launch {
                    viewModel.uiState.collect { state -> syncSurface(state) }
                }
                launch {
                    viewModel.libraryVisible.collect { visible ->
                        if (visible) {
                            readerDependencies.readerNavigation?.openLibrary()
                        }
                    }
                }
                launch {
                    viewModel.sourceIssue.collect { issue ->
                        if (issue != null) {
                            readerDependencies.readerNavigation?.onSourceIssue(issue)
                            viewModel.dismissSourceIssue()
                        }
                    }
                }
            }
        }
    }

    override fun onStop() {
        if (::viewModel.isInitialized) viewModel.flushReading()
        super.onStop()
    }

    override fun onDestroyView() {
        closeBoundSurface()
        surfaceContainer = null
        composeView = null
        rootView = null
        super.onDestroyView()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        // Закрываем поверхность до того, как FragmentManager сохранит
        // состояние childFragmentManager. Readium-навигатор создаётся только
        // через EpubNavigatorFactory и не имеет публичного конструктора без
        // аргументов; без этого при повороте FragmentManager пытается
        // восстановить его отражением и падает. Новая поверхность будет
        // создана из текущего сеанса при следующем STARTED.
        closeBoundSurface()
        super.onSaveInstanceState(outState)
    }

    /**
     * В свёрнутом виде Compose-хост занимает только область круглой кнопки,
     * пропуская касания к документу; в раскрытом — весь экран, чтобы ловить
     * касание вне панели и плавно анимировать меню. Вызывается из Compose
     * после завершения exit-анимации (а не в начале сворачивания), чтобы
     * кнопка не смещалась, пока панель ещё исчезает.
     */
    private fun updateComposeHeight(expanded: Boolean) {
        val view = composeView ?: return
        val params = view.layoutParams as? FrameLayout.LayoutParams ?: return
        val width = if (expanded) {
            ViewGroup.LayoutParams.MATCH_PARENT
        } else {
            ViewGroup.LayoutParams.WRAP_CONTENT
        }
        val height = if (expanded) {
            ViewGroup.LayoutParams.MATCH_PARENT
        } else {
            ViewGroup.LayoutParams.WRAP_CONTENT
        }
        val gravity = if (expanded) Gravity.TOP or Gravity.START else Gravity.TOP or Gravity.END
        if (params.width != width || params.height != height || params.gravity != gravity) {
            params.width = width
            params.height = height
            params.gravity = gravity
            view.layoutParams = params
        }
    }

    private fun syncSurface(state: ReaderUiState) {
        if (state !is ReaderUiState.Ready) {
            closeBoundSurface()
            return
        }
        if (boundSurface != null) return
        val frame = surfaceContainer ?: return
        boundSurface = viewModel.bindSurface(FragmentSurfaceHost(frame))
    }

    private fun closeBoundSurface() {
        boundSurface?.close()
        boundSurface = null
    }

    private fun openDocumentPicker() {
        openDocumentLauncher.launch(arrayOf("*/*"))
    }

    /**
     * Холодный старт: последняя книга открывается по BookId из сохранённого
     * состояния библиотеки; при переходе из библиотеки передаётся явный
     * BookId. После пересоздания View активный ViewModel уже имеет состояние.
     */
    private fun ensureInitialBookOpened(savedInstanceState: Bundle?) {
        if (readerDependencies.libraryService == null) return
        if (savedInstanceState != null && viewModel.uiState.value !is ReaderUiState.Idle) return
        val initial = arguments?.getString(ARG_BOOK_ID)?.let(::BookId)
        val state = viewModel.uiState.value
        if (initial != null) {
            if (state is ReaderUiState.Idle) viewModel.openBook(initial)
        } else if (state is ReaderUiState.Idle && !viewModel.libraryVisible.value) {
            viewModel.start()
        }
    }

    private fun prepareAndOpen(uri: Uri) {
        val opener = readerDependencies.documentOpener ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            val prepared = try {
                opener.prepare(uri)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                ReaderPreparedDocument.Failed(RenderFailure.Internal)
            }
            when (prepared) {
                is ReaderPreparedDocument.Ready -> viewModel.open(prepared.source, prepared.lease)
                is ReaderPreparedDocument.Failed -> viewModel.failOpen(prepared.reason)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun applyTheme(theme: AppThemeDefinition) {
        val top = theme.colors.backgroundTop.toArgb()
        val bottom = theme.colors.backgroundBottom.toArgb()
        rootView?.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(top, bottom),
        )
        val window = activity?.window
        if (window != null) {
            window.statusBarColor = top
            window.navigationBarColor = bottom
            val lightBars = !theme.isDark
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                window.insetsController?.setSystemBarsAppearance(
                    if (lightBars) mask else 0,
                    mask,
                )
            } else {
                val lightMask = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or
                    View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                var flags = window.decorView.systemUiVisibility
                flags = if (lightBars) flags or lightMask else flags and lightMask.inv()
                window.decorView.systemUiVisibility = flags
            }
        }
        readerDependencies.onReaderThemeApplied(theme)
    }

    private inner class FragmentSurfaceHost(
        private val frame: FrameLayout,
    ) : ReaderSurfaceHost {
        override val activity: FragmentActivity
            get() = requireActivity()

        override val fragmentManager: FragmentManager
            get() = childFragmentManager

        override val container: FrameLayout
            get() = frame

        override val viewLifecycleOwner: LifecycleOwner
            get() = this@ReaderFragment.viewLifecycleOwner
    }

    companion object {
        private const val ARG_BOOK_ID: String = "reader.book_id"

        fun newInstance(bookId: BookId? = null): ReaderFragment = ReaderFragment().apply {
            if (bookId != null) {
                arguments = Bundle().apply { putString(ARG_BOOK_ID, bookId.value) }
            }
        }
    }
}
