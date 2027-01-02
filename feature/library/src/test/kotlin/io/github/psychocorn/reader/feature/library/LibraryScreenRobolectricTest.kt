package io.github.psychocorn.reader.feature.library

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.psychocorn.reader.core.library.model.Book
import io.github.psychocorn.reader.core.library.model.BookId
import io.github.psychocorn.reader.core.library.model.ContentUri
import io.github.psychocorn.reader.core.library.model.ImportMode
import io.github.psychocorn.reader.core.library.model.LibraryDocument
import io.github.psychocorn.reader.core.library.model.LibraryEntry
import io.github.psychocorn.reader.core.library.model.RelinkCandidate
import io.github.psychocorn.reader.core.library.model.SourceBinding
import io.github.psychocorn.reader.core.library.model.SourceIssue
import io.github.psychocorn.reader.core.library.model.SourceIssueKind
import io.github.psychocorn.reader.core.library.model.SourceUnavailableReason
import io.github.psychocorn.reader.design.AppThemeState
import io.github.psychocorn.reader.design.ReaderDesignTheme
import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.rendering.api.model.DocumentId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Robolectric-проверка Compose-семантики экрана библиотеки и диалогов.
 * Проверяются пользовательские тексты, состояния выбора и колбэки; реальный
 * SAF и Android-хост проверяются отдельно на устройстве.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w480dp-h1200dp")
@Suppress("DEPRECATION")
class LibraryScreenRobolectricTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun emptyLibraryShowsTitleAndEmptyStateWithoutAlwaysVisibleAddControls() {
        setLibrary(LibraryUiState(loading = false))

        compose.onNodeWithText("Библиотека").assertIsDisplayed()
        compose.onAllNodesWithText("Добавить копию в библиотеку").assertCountEquals(0)
        compose.onAllNodesWithText("Связать с файлом").assertCountEquals(0)
        compose.onAllNodesWithText("Добавить книгу").assertCountEquals(0)
        compose.onAllNodesWithText("Открыть").assertCountEquals(0)
        compose.onNodeWithContentDescription("Добавить книгу").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithText("Загрузка…").assertDoesNotExist()

        compose.onNodeWithTag(LIBRARY_LIST_TEST_TAG)
            .performScrollToNode(hasText("Библиотека пока пуста"))
        compose.onNodeWithText("Библиотека пока пуста").assertIsDisplayed()
        compose.onNodeWithText("Добавьте первую книгу: сохраните копию внутри приложения или свяжите файл с устройства.")
            .assertIsDisplayed()
    }

    @Test
    fun plusOpensAddFormWithDefaultManagedMode() {
        setLibrary(LibraryUiState(loading = false))

        compose.onNodeWithText("Новая книга").assertDoesNotExist()
        compose.onNodeWithContentDescription("Добавить книгу").assertIsDisplayed().performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Новая книга").assertIsDisplayed()
        compose.onNodeWithText("Выберите, как хранить файл.").assertIsDisplayed()
        compose.onNodeWithText("Добавить копию в библиотеку").assertIsDisplayed().assertIsSelected()
        compose.onNodeWithText("Связать с файлом").assertIsDisplayed()
        compose.onNodeWithText("Файл сохранится внутри приложения").assertIsDisplayed()
        compose.onNodeWithText("Выбрать файл").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithText("Отмена").assertIsDisplayed()
    }

    @Test
    fun libraryListShowsBothModesProgressWithoutInlineOpenOrDeleteButtons() {
        val managed = entry(
            bookId = "managed",
            title = "Копия в приложении",
            format = DocumentFormat.PDF,
            linked = false,
            progress = 0.42,
        )
        val linked = entry(
            bookId = "linked",
            title = "Связанная книга",
            format = DocumentFormat.EPUB,
            linked = true,
            progress = null,
        )
        setLibrary(
            LibraryUiState(
                entries = listOf(managed, linked),
                loading = false,
            ),
        )

        compose.onNodeWithTag(LIBRARY_LIST_TEST_TAG)
            .performScrollToNode(hasText("Копия в приложении"))
        compose.onNodeWithText("Копия в приложении").assertIsDisplayed()
        compose.onNodeWithText("Копия в библиотеке").assertIsDisplayed()
        compose.onNodeWithText("Прочитано 42%").assertIsDisplayed()
        compose.onAllNodesWithText("Открыть").assertCountEquals(0)
        compose.onAllNodesWithText("Удалить").assertCountEquals(0)
        compose.onAllNodesWithText("Добавить книгу").assertCountEquals(0)

        compose.onNodeWithTag(LIBRARY_LIST_TEST_TAG)
            .performScrollToNode(hasText("Связанная книга"))
        compose.onNodeWithText("Связанная книга").assertIsDisplayed()
        compose.onNodeWithText("Связанный файл").assertIsDisplayed()
        compose.onNodeWithText("Прогресс не сохранён").assertIsDisplayed()
        compose.onAllNodesWithText("Открыть").assertCountEquals(0)
        compose.onAllNodesWithText("Удалить").assertCountEquals(0)
        compose.onNodeWithContentDescription("Добавить книгу").assertIsDisplayed()
    }

    @Test
    fun importModeSelectionDefaultsToManagedAndSendsSelectedMode() {
        val pickedModes = mutableListOf<ImportMode>()
        setLibrary(
            state = LibraryUiState(loading = false),
            callbacks = LibraryScreenCallbacks(onPickImport = { mode -> pickedModes += mode }),
        )

        compose.onNodeWithContentDescription("Добавить книгу").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Добавить копию в библиотеку").assertIsSelected()
        compose.onNodeWithText("Файл сохранится внутри приложения").assertIsDisplayed()
        compose.onNodeWithText("Выбрать файл").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Новая книга").assertDoesNotExist()
        assertEquals(listOf(ImportMode.MANAGED), pickedModes)

        compose.onNodeWithContentDescription("Добавить книгу").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Добавить копию в библиотеку").assertIsSelected()
        compose.onNodeWithText("Связать с файлом").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Связать с файлом").assertIsSelected()
        compose.onNodeWithText("Файл останется у вас; при перемещении или удалении его нужно будет указать заново")
            .assertIsDisplayed()
        compose.onNodeWithText("Файл сохранится внутри приложения").assertDoesNotExist()
        compose.onNodeWithText("Выбрать файл").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Новая книга").assertDoesNotExist()

        compose.onNodeWithContentDescription("Добавить книгу").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Добавить копию в библиотеку").assertIsSelected()
        compose.onNodeWithText("Файл сохранится внутри приложения").assertIsDisplayed()

        assertEquals(
            listOf(ImportMode.MANAGED, ImportMode.LINKED),
            pickedModes,
        )
    }

    @Test
    fun cancelClosesAddFormWithoutPickingAndReopeningResetsModeToManaged() {
        val pickedModes = mutableListOf<ImportMode>()
        setLibrary(
            state = LibraryUiState(loading = false),
            callbacks = LibraryScreenCallbacks(onPickImport = { mode -> pickedModes += mode }),
        )

        compose.onNodeWithContentDescription("Добавить книгу").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Связать с файлом").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Связать с файлом").assertIsSelected()

        compose.onNodeWithText("Отмена").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Новая книга").assertDoesNotExist()
        compose.onNodeWithText("Выбрать файл").assertDoesNotExist()
        assertEquals(emptyList<ImportMode>(), pickedModes)

        compose.onNodeWithContentDescription("Добавить книгу").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Добавить копию в библиотеку").assertIsSelected()
        compose.onNodeWithText("Файл сохранится внутри приложения").assertIsDisplayed()
    }

    @Test
    fun busyStateShowsLoadingAndDisablesAddButton() {
        setLibrary(
            LibraryUiState(
                loading = false,
                busy = true,
            ),
        )

        compose.onNodeWithContentDescription("Добавить книгу").assertIsNotEnabled()
        compose.onAllNodesWithText("Добавить книгу").assertCountEquals(0)
        compose.onNodeWithTag(LIBRARY_LIST_TEST_TAG)
            .performScrollToNode(hasText("Загрузка…"))
        compose.onNodeWithText("Загрузка…").assertIsDisplayed()
        compose.onNodeWithText("Библиотека пока пуста").assertDoesNotExist()
    }

    @Test
    fun busyFormDisablesFileSelectionAndShowsLoading() {
        var state by mutableStateOf(LibraryUiState(loading = false))
        compose.setContent {
            LibraryScreen(
                state = state,
                themeState = AppThemeState.default(),
                callbacks = LibraryScreenCallbacks(),
            )
        }
        compose.waitForIdle()

        compose.onNodeWithContentDescription("Добавить книгу").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Выбрать файл").assertIsEnabled()
        compose.onNodeWithTag(LIBRARY_ADD_LOADING_TEST_TAG).assertDoesNotExist()

        state = state.copy(busy = true)
        compose.waitForIdle()

        compose.onNodeWithText("Новая книга").assertIsDisplayed()
        compose.onNodeWithText("Выбрать файл").assertIsNotEnabled()
        compose.onNodeWithTag(LIBRARY_ADD_LOADING_TEST_TAG).assertIsDisplayed()

        state = state.copy(busy = false)
        compose.waitForIdle()
        compose.onNodeWithText("Выбрать файл").assertIsEnabled()
        compose.onNodeWithTag(LIBRARY_ADD_LOADING_TEST_TAG).assertDoesNotExist()
    }

    @Test
    fun messageBannerShowsMessageAndDismissCallback() {
        var dismissed = 0
        setLibrary(
            state = LibraryUiState(
                loading = false,
                message = "Не удалось добавить книгу. Попробуйте ещё раз.",
            ),
            callbacks = LibraryScreenCallbacks(onDismissMessage = { dismissed += 1 }),
        )

        compose.onNodeWithTag(LIBRARY_LIST_TEST_TAG)
            .performScrollToNode(hasText("Не удалось добавить книгу. Попробуйте ещё раз."))
        compose.onNodeWithText("Не удалось добавить книгу. Попробуйте ещё раз.")
            .assertIsDisplayed()
        compose.onNodeWithText("Понятно").assertIsDisplayed().performClick()
        compose.waitForIdle()

        assertEquals(1, dismissed)
    }

    @Test
    fun clickingBookCardTitleOpensBookWithoutInlineOpenButton() {
        val managed = entry(
            bookId = "managed",
            title = "Книга для открытия",
            linked = false,
        )
        var openedBookId: BookId? = null
        var deleteRequests = 0
        setLibrary(
            state = LibraryUiState(entries = listOf(managed), loading = false),
            callbacks = LibraryScreenCallbacks(
                onOpenBook = { bookId -> openedBookId = bookId },
                onRequestDelete = { deleteRequests += 1 },
            ),
        )

        compose.onNodeWithTag(LIBRARY_LIST_TEST_TAG)
            .performScrollToNode(hasText("Книга для открытия"))
        compose.onAllNodesWithText("Открыть").assertCountEquals(0)
        compose.onAllNodesWithText("Удалить").assertCountEquals(0)
        compose.onNodeWithText("Книга для открытия")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .performClick()
        compose.waitForIdle()

        assertEquals(managed.book.id, openedBookId)
        assertEquals(0, deleteRequests)
    }

    @Test
    fun ellipsisOpensDeleteMenuAndDeleteRequestsConfirmationWithoutOpeningBook() {
        val managed = entry(
            bookId = "managed",
            title = "Книга для действий",
            linked = false,
        )
        var state by mutableStateOf(
            LibraryUiState(entries = listOf(managed), loading = false),
        )
        var openedBookId: BookId? = null
        var requestedEntry: LibraryEntry? = null
        var confirmCalls = 0
        var cancelCalls = 0
        compose.setContent {
            LibraryScreen(
                state = state,
                themeState = AppThemeState.default(),
                callbacks = LibraryScreenCallbacks(
                    onOpenBook = { bookId -> openedBookId = bookId },
                    onRequestDelete = { entry ->
                        requestedEntry = entry
                        state = state.copy(pendingDelete = entry)
                    },
                    onConfirmDelete = { confirmCalls += 1 },
                    onCancelDelete = {
                        cancelCalls += 1
                        state = state.copy(pendingDelete = null)
                    },
                ),
            )
        }
        compose.waitForIdle()
        compose.onNodeWithTag(LIBRARY_LIST_TEST_TAG)
            .performScrollToNode(hasText("Книга для действий"))

        compose.onNodeWithContentDescription("Действия с книгой")
            .assertIsDisplayed()
            .performClick()
        compose.waitForIdle()

        assertNull(openedBookId)
        compose.onNodeWithText("Удалить").assertIsDisplayed()
        compose.onNodeWithTag(LIBRARY_DELETE_MENU_ITEM_TEST_TAG)
            .assertIsDisplayed()
            .performClick()
        compose.waitForIdle()

        assertEquals(managed, requestedEntry)
        assertNull(openedBookId)
        assertEquals(0, confirmCalls)
        compose.onNodeWithTag(LIBRARY_DELETE_MENU_ITEM_TEST_TAG).assertDoesNotExist()
        compose.onNodeWithText("Удалить из библиотеки?").assertIsDisplayed()
        compose.onNodeWithText("Отмена").assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(1, cancelCalls)
        compose.onNodeWithText("Удалить из библиотеки?").assertDoesNotExist()
        assertNull(openedBookId)

        compose.onNodeWithContentDescription("Действия с книгой").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(LIBRARY_DELETE_MENU_ITEM_TEST_TAG).assertIsDisplayed()
        compose.onNodeWithText("Удалить").assertIsDisplayed()
        assertNull(openedBookId)
    }

    @Test
    fun deleteConfirmationShowsModeSpecificExplanationAndHandlesConfirmAndCancel() {
        val managed = entry(
            bookId = "managed",
            title = "Книга-копия",
            linked = false,
        )
        val linked = entry(
            bookId = "linked",
            title = "Книга-ссылка",
            linked = true,
        )
        var pending by mutableStateOf<LibraryEntry?>(managed)
        var confirms = 0
        var cancels = 0
        compose.setContent {
            LibraryScreen(
                state = LibraryUiState(
                    loading = false,
                    pendingDelete = pending,
                ),
                themeState = AppThemeState.default(),
                callbacks = LibraryScreenCallbacks(
                    onConfirmDelete = {
                        confirms += 1
                        pending = null
                    },
                    onCancelDelete = {
                        cancels += 1
                        pending = null
                    },
                ),
            )
        }
        compose.waitForIdle()

        compose.onNodeWithText("Удалить из библиотеки?").assertIsDisplayed()
        compose.onNodeWithText("Книга-копия").assertIsDisplayed()
        compose.onNodeWithText("Внутренняя копия будет удалена").assertIsDisplayed()
        compose.onNodeWithText("Удалить").assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(1, confirms)
        compose.onNodeWithText("Удалить из библиотеки?").assertDoesNotExist()

        pending = linked
        compose.waitForIdle()
        compose.onNodeWithText("Удалить из библиотеки?").assertIsDisplayed()
        compose.onNodeWithText("Книга-ссылка").assertIsDisplayed()
        compose.onNodeWithText("Запись будет удалена; файл на устройстве останется").assertIsDisplayed()
        compose.onNodeWithText("Отмена").assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(1, cancels)
        compose.onNodeWithText("Удалить из библиотеки?").assertDoesNotExist()
    }

    @Test
    fun relinkDialogShowsWarningFormatChangeAndHandlesButtons() {
        val changed = relinkCandidate(
            expectedFormat = DocumentFormat.PDF,
            format = DocumentFormat.EPUB,
        )
        var pending by mutableStateOf<PendingRelink?>(
            PendingRelink(candidate = changed, previousFormat = DocumentFormat.PDF),
        )
        var confirms = 0
        var cancels = 0
        compose.setContent {
            LibraryScreen(
                state = LibraryUiState(
                    loading = false,
                    pendingRelink = pending,
                ),
                themeState = AppThemeState.default(),
                callbacks = LibraryScreenCallbacks(
                    onConfirmRelink = {
                        confirms += 1
                        pending = null
                    },
                    onCancelRelink = {
                        cancels += 1
                        pending = null
                    },
                ),
            )
        }
        compose.waitForIdle()

        compose.onNodeWithText("Это другая версия файла").assertIsDisplayed()
        compose.onNodeWithText("Прогресс и закладки текущей версии будут удалены.")
            .assertIsDisplayed()
        compose.onNodeWithText("Формат изменится: PDF → EPUB").assertIsDisplayed()
        compose.onNodeWithText("Заменить").assertIsDisplayed()
        compose.onNodeWithText("Отмена").assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(1, cancels)
        compose.onNodeWithText("Это другая версия файла").assertDoesNotExist()

        val same = relinkCandidate(
            expectedFormat = DocumentFormat.PDF,
            format = DocumentFormat.PDF,
        )
        pending = PendingRelink(candidate = same, previousFormat = DocumentFormat.PDF)
        compose.waitForIdle()
        compose.onNodeWithText("Это другая версия файла").assertIsDisplayed()
        compose.onNodeWithText("Формат изменится", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Заменить").assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(1, confirms)
    }

    @Test
    fun missingSourceDialogShowsEveryCauseAndAllActions() {
        val bookId = BookId("book-1")
        val cases = listOf(
            SourceIssue(
                bookId,
                "source.pdf",
                SourceIssueKind.Unavailable(SourceUnavailableReason.NOT_FOUND),
            ) to "Файл не найден",
            SourceIssue(
                bookId,
                "source.pdf",
                SourceIssueKind.Unavailable(SourceUnavailableReason.ACCESS_LOST),
            ) to "Нет доступа к файлу",
            SourceIssue(
                bookId,
                "source.pdf",
                SourceIssueKind.Unavailable(SourceUnavailableReason.UNREADABLE),
            ) to "Не удалось прочитать файл",
            SourceIssue(
                bookId,
                "source.pdf",
                SourceIssueKind.Unavailable(SourceUnavailableReason.INTEGRITY_MISMATCH),
            ) to "Файл повреждён",
            SourceIssue(
                bookId,
                "source.pdf",
                SourceIssueKind.ContentChanged,
            ) to "Файл изменился",
        )
        var issue by mutableStateOf(cases.first().first)
        var relinks = 0
        var deletes = 0
        var cancels = 0
        compose.setContent {
            ReaderDesignTheme(AppThemeState.default()) {
                MissingSourceDialog(
                    issue = issue,
                    onRelink = { relinks += 1 },
                    onDelete = { deletes += 1 },
                    onCancel = { cancels += 1 },
                )
            }
        }
        compose.waitForIdle()

        for ((case, expectedTitle) in cases) {
            issue = case
            compose.waitForIdle()
            compose.onNodeWithText(expectedTitle).assertIsDisplayed()
            compose.onNodeWithText("source.pdf").assertIsDisplayed()
            compose.onNodeWithText("Указать файл заново").assertIsDisplayed()
            compose.onNodeWithText("Удалить из библиотеки").assertIsDisplayed()
            compose.onNodeWithText("Отмена").assertIsDisplayed()
            if (case.kind == SourceIssueKind.ContentChanged) {
                compose.onNodeWithText(
                    "Содержимое файла изменилось. Чтобы открыть его заново, укажите файл и подтвердите новую версию.",
                ).assertIsDisplayed()
            } else {
                compose.onNodeWithText(
                    "Источник файла недоступен, но запись сохранена. Укажите файл заново или удалите запись из библиотеки.",
                ).assertIsDisplayed()
            }
        }

        issue = cases.first().first
        compose.waitForIdle()
        compose.onNodeWithText("Указать файл заново").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Удалить из библиотеки").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Отмена").performClick()
        compose.waitForIdle()

        assertEquals(1, relinks)
        assertEquals(1, deletes)
        assertEquals(1, cancels)
    }

    private fun setLibrary(
        state: LibraryUiState,
        callbacks: LibraryScreenCallbacks = LibraryScreenCallbacks(),
    ) {
        compose.setContent {
            LibraryScreen(
                state = state,
                themeState = AppThemeState.default(),
                callbacks = callbacks,
            )
        }
    }

    private fun entry(
        bookId: String,
        title: String,
        documentId: String = "doc-$bookId",
        format: DocumentFormat = DocumentFormat.PDF,
        linked: Boolean = false,
        progress: Double? = 0.42,
    ): LibraryEntry {
        val displayName = "$title.${format.name.lowercase()}"
        val source: SourceBinding = if (linked) {
            SourceBinding.Linked(
                displayName = displayName,
                contentUri = ContentUri("content://reader.test/documents/$bookId"),
            )
        } else {
            SourceBinding.Managed(
                displayName = displayName,
                relativePath = "objects/$documentId.bin",
            )
        }
        return LibraryEntry(
            book = Book(
                id = BookId(bookId),
                title = title,
                createdAt = 100L,
                updatedAt = 200L,
            ),
            document = LibraryDocument(
                id = DocumentId(documentId),
                bookId = BookId(bookId),
                format = format,
                sha256 = "sha-$documentId",
                sizeBytes = 1024L,
                importedAt = 150L,
            ),
            source = source,
            progressFraction = progress,
        )
    }

    private fun relinkCandidate(
        expectedFormat: DocumentFormat,
        format: DocumentFormat,
    ): RelinkCandidate = RelinkCandidate(
        id = "candidate-${expectedFormat.name}-${format.name}",
        bookId = BookId("book-1"),
        expectedDocumentId = DocumentId("doc-book-1"),
        expectedFormat = expectedFormat,
        expectedSha256 = "old-sha",
        candidateSha256 = "new-sha",
        format = format,
        sizeBytes = 2048L,
        displayName = "new-version.${format.name.lowercase()}",
        mode = ImportMode.MANAGED,
        onClose = {},
    )
}
