package io.github.psychocorn.reader.feature.library

import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsetsController
import android.widget.FrameLayout
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.github.psychocorn.reader.core.library.model.BookId
import io.github.psychocorn.reader.core.library.model.ContentUri
import io.github.psychocorn.reader.core.library.model.ImportMode
import io.github.psychocorn.reader.core.library.model.SourceIssue
import io.github.psychocorn.reader.core.library.model.SourceIssueKind
import io.github.psychocorn.reader.core.library.model.SourceUnavailableReason
import io.github.psychocorn.reader.design.AppThemeDefinition
import io.github.psychocorn.reader.design.ReaderDesignTheme
import kotlinx.coroutines.launch

/**
 * Тонкий Android-хост экрана библиотеки.
 *
 * [LibraryViewModel] имеет область Activity и переживает пересоздание View.
 * Fragment только принимает результат SAF, собирает события навигации в
 * пределах STARTED и показывает отложенный [SourceIssue] поверх списка.
 */
class LibraryFragment : Fragment() {
    private lateinit var host: LibraryHost
    private lateinit var viewModel: LibraryViewModel
    private var rootView: FrameLayout? = null
    private var composeView: ComposeView? = null
    private val sourceIssueState = mutableStateOf<SourceIssue?>(null)
    private var pendingImportMode: ImportMode? = null
    private var pendingRelinkBookId: BookId? = null

    private val importLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        val mode = pendingImportMode
        pendingImportMode = null
        if (uri != null && mode != null && ::viewModel.isInitialized) {
            viewModel.importBook(ContentUri(uri.toString()), mode)
        }
    }

    private val relinkLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        val bookId = pendingRelinkBookId
        pendingRelinkBookId = null
        if (uri != null && bookId != null && ::viewModel.isInitialized) {
            viewModel.relinkBook(bookId, ContentUri(uri.toString()))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val hostActivity = requireActivity()
        host = hostActivity as? LibraryHost
            ?: error("Activity библиотеки должна реализовать LibraryHost")
        viewModel = ViewModelProvider(
            hostActivity,
            LibraryViewModel.Factory(host.libraryService),
        )[LibraryViewModel::class.java]
        if (savedInstanceState != null) {
            pendingImportMode = savedInstanceState
                .getString(STATE_PENDING_IMPORT_MODE)
                ?.let { name -> runCatching { ImportMode.valueOf(name) }.getOrNull() }
            pendingRelinkBookId = savedInstanceState
                .getString(STATE_PENDING_RELINK_BOOK_ID)
                ?.let(::BookId)
            sourceIssueState.value = restoreSourceIssue(savedInstanceState)
        }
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
        val root = FrameLayout(context).apply {
            addView(
                createdCompose,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
        }
        rootView = root
        composeView = createdCompose

        createdCompose.setContent {
            val state by viewModel.uiState.collectAsStateWithLifecycle()
            val themeState by host.readerThemeController.state.collectAsStateWithLifecycle()
            val issue = sourceIssueState.value
            ReaderDesignTheme(themeState) {
                LibraryScreen(
                    state = state,
                    themeState = themeState,
                    callbacks = LibraryScreenCallbacks(
                        onOpenBook = { bookId -> host.openBook(bookId) },
                        onPickImport = { mode ->
                            pendingImportMode = mode
                            importLauncher.launch(arrayOf("*/*"))
                        },
                        onRequestDelete = { entry -> viewModel.requestDelete(entry) },
                        onConfirmDelete = { viewModel.confirmDelete() },
                        onCancelDelete = { viewModel.cancelDelete() },
                        onConfirmRelink = { viewModel.confirmRelink() },
                        onCancelRelink = { viewModel.cancelRelink() },
                        onDismissMessage = { viewModel.dismissMessage() },
                    ),
                )
                if (issue != null) {
                    MissingSourceDialog(
                        issue = issue,
                        onRelink = {
                            sourceIssueState.value = null
                            pendingRelinkBookId = issue.bookId
                            relinkLauncher.launch(arrayOf("*/*"))
                        },
                        onDelete = {
                            sourceIssueState.value = null
                            viewModel.requestDeleteForBook(issue.bookId)
                        },
                        onCancel = { sourceIssueState.value = null },
                    )
                }
            }
        }
        return root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        applyTheme(host.readerThemeController.state.value.effectiveTheme)
        consumePendingSourceIssue()
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    host.readerThemeController.state.collect { themeState ->
                        applyTheme(themeState.effectiveTheme)
                    }
                }
            }
        }
        // Навигационные намерения забираем только в RESUMED: в STARTED после
        // onSaveInstanceState хост уже не может безопасно выполнить replace,
        // а намерение должно пережить поворот/уход в фон и не потеряться.
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                launch {
                    viewModel.pendingOpenBook.collect { pending ->
                        if (pending != null) {
                            val bookId = viewModel.consumePendingOpenBook() ?: return@collect
                            host.openBook(bookId)
                        }
                    }
                }
                launch {
                    viewModel.pendingDeletedBook.collect { pending ->
                        if (pending != null) {
                            val bookId = viewModel.consumePendingDeletedBook() ?: return@collect
                            if (sourceIssueState.value?.bookId == bookId) {
                                sourceIssueState.value = null
                            }
                            host.onBookDeleted(bookId)
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::host.isInitialized) {
            consumePendingSourceIssue()
            if (::viewModel.isInitialized) viewModel.refreshLibrary()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(STATE_PENDING_IMPORT_MODE, pendingImportMode?.name)
        outState.putString(STATE_PENDING_RELINK_BOOK_ID, pendingRelinkBookId?.value)
        saveSourceIssue(outState, sourceIssueState.value)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroyView() {
        rootView = null
        composeView = null
        super.onDestroyView()
    }

    private fun consumePendingSourceIssue() {
        val issue = host.consumePendingSourceIssue() ?: return
        sourceIssueState.value = issue
    }

    private fun saveSourceIssue(outState: Bundle, issue: SourceIssue?) {
        if (issue == null) return
        outState.putString(STATE_SOURCE_ISSUE_BOOK_ID, issue.bookId.value)
        outState.putString(STATE_SOURCE_ISSUE_DISPLAY_NAME, issue.displayName)
        when (val kind = issue.kind) {
            is SourceIssueKind.Unavailable -> {
                outState.putString(STATE_SOURCE_ISSUE_KIND, KIND_UNAVAILABLE)
                outState.putString(STATE_SOURCE_ISSUE_REASON, kind.reason.name)
            }

            SourceIssueKind.ContentChanged -> {
                outState.putString(STATE_SOURCE_ISSUE_KIND, KIND_CONTENT_CHANGED)
            }
        }
    }

    private fun restoreSourceIssue(state: Bundle): SourceIssue? {
        val bookId = state.getString(STATE_SOURCE_ISSUE_BOOK_ID) ?: return null
        val displayName = state.getString(STATE_SOURCE_ISSUE_DISPLAY_NAME) ?: return null
        val kind = when (state.getString(STATE_SOURCE_ISSUE_KIND)) {
            KIND_CONTENT_CHANGED -> SourceIssueKind.ContentChanged
            KIND_UNAVAILABLE -> {
                val reason = state.getString(STATE_SOURCE_ISSUE_REASON)
                    ?.let { name ->
                        runCatching { SourceUnavailableReason.valueOf(name) }.getOrNull()
                    }
                    ?: return null
                SourceIssueKind.Unavailable(reason)
            }

            else -> return null
        }
        return SourceIssue(
            bookId = BookId(bookId),
            displayName = displayName,
            kind = kind,
        )
    }

    @Suppress("DEPRECATION")
    private fun applyTheme(theme: AppThemeDefinition) {
        val top = theme.colors.backgroundTop.toArgb()
        val bottom = theme.colors.backgroundBottom.toArgb()
        rootView?.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(top, bottom),
        )
        val window = activity?.window ?: return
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

    companion object {
        private const val STATE_PENDING_IMPORT_MODE: String = "library.pending_import_mode"
        private const val STATE_PENDING_RELINK_BOOK_ID: String = "library.pending_relink_book_id"
        private const val STATE_SOURCE_ISSUE_BOOK_ID: String = "library.source_issue.book_id"
        private const val STATE_SOURCE_ISSUE_DISPLAY_NAME: String = "library.source_issue.display_name"
        private const val STATE_SOURCE_ISSUE_KIND: String = "library.source_issue.kind"
        private const val STATE_SOURCE_ISSUE_REASON: String = "library.source_issue.reason"
        private const val KIND_UNAVAILABLE: String = "unavailable"
        private const val KIND_CONTENT_CHANGED: String = "content_changed"
    }
}
