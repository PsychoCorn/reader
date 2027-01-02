package io.github.psychocorn.reader.feature.reader

import android.net.Uri
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import io.github.psychocorn.reader.core.library.model.Book
import io.github.psychocorn.reader.core.library.model.BookId
import io.github.psychocorn.reader.core.library.model.Bookmark
import io.github.psychocorn.reader.core.library.model.BookmarkId
import io.github.psychocorn.reader.core.library.model.ContentUri
import io.github.psychocorn.reader.core.library.model.ExternalOpenInspection
import io.github.psychocorn.reader.core.library.model.ExternalPreviewResult
import io.github.psychocorn.reader.core.library.model.ImportMode
import io.github.psychocorn.reader.core.library.model.ImportResult
import io.github.psychocorn.reader.core.library.model.LibraryDocument
import io.github.psychocorn.reader.core.library.model.LibraryEntry
import io.github.psychocorn.reader.core.library.model.OpenBookResult
import io.github.psychocorn.reader.core.library.model.SourceBinding
import io.github.psychocorn.reader.core.library.model.SourceIssue
import io.github.psychocorn.reader.core.library.model.SourceIssueKind
import io.github.psychocorn.reader.core.library.model.SourceUnavailableReason
import io.github.psychocorn.reader.rendering.api.model.AppearanceOption
import io.github.psychocorn.reader.rendering.api.model.DocumentDescriptor
import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import io.github.psychocorn.reader.rendering.api.model.EngineId
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.PositionAnchor
import io.github.psychocorn.reader.rendering.api.model.ReaderTheme
import io.github.psychocorn.reader.rendering.api.model.RenderPreferences
import io.github.psychocorn.reader.rendering.api.model.ZoomMode
import io.github.psychocorn.reader.rendering.api.registry.RendererRegistry
import io.github.psychocorn.reader.rendering.api.session.RenderEvent
import io.github.psychocorn.reader.rendering.api.session.RenderFailure
import io.github.psychocorn.reader.testing.rendering.FakeDocumentSpec
import io.github.psychocorn.reader.testing.rendering.FakeRenderingEngine
import io.github.psychocorn.reader.testing.rendering.FakeSurfaceBinder
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Интеграция читалки с портами библиотеки на фейковых движке и репозиториях:
 * открытие по BookId, lease, сохранение подтверждённой позиции, выбранные
 * настройки, закладки и события недоступного источника.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReaderLibraryIntegrationTest {
    private val engineId = EngineId("library-fake-engine")
    private val bookA = BookId("book-a")
    private val bookB = BookId("book-b")
    private val docA = DocumentId("doc-a")
    private val docB = DocumentId("doc-b")

    @Test
    fun openBookAppliesSavedLocatorAndPreferencesBeforeReadyAndMarksOpenedAfterReady() = readerTest { harness, dispatcher ->
        val savedLocator = locator(docA, 2, 0.5)
        val savedPreferences = RenderPreferences(
            textScale = 1.3f,
            theme = ReaderTheme.DARK,
            fontFamily = "serif",
            lineHeight = 1.8f,
            margins = 24f,
        )
        harness.library.plans[bookA] = FakeLibraryService.Plan(
            documentId = docA,
            displayName = "Книга A",
            initialLocator = savedLocator,
            preferences = savedPreferences,
        )
        val gate = CompletableDeferred<Unit>()
        harness.library.openGate = gate
        val viewModel = harness.viewModel(backgroundScope)

        viewModel.openBook(bookA)
        runCurrent()
        assertEquals(ReaderUiState.Loading("Открытие книги…"), viewModel.uiState.value)
        assertEquals(listOf(bookA), harness.library.openedBookIds)
        assertTrue("До READY нельзя отмечать книгу последней", harness.library.markedOpened.isEmpty())

        gate.complete(Unit)
        runCurrent()
        assertEquals(1, harness.library.leases.size)
        val ready = viewModel.uiState.value as ReaderUiState.Ready
        assertEquals(docA, ready.document.descriptor.id)
        assertEquals("Книга A", ready.document.descriptor.displayName)
        assertEquals("Фейковая текучая книга", ready.title)
        assertEquals(savedLocator, ready.locator)
        assertEquals("Фейковый движок получает сохранённый Locator", savedLocator.anchor, harness.engine.openedSessions.single().state.value.locator?.anchor)
        assertEquals(
            "В Ready видны эффективные значения движка (неподдержанные шрифт/интервал/поля отфильтрованы)",
            RenderPreferences(textScale = 1.3f, theme = ReaderTheme.DARK),
            ready.preferences,
        )
        assertEquals(listOf(bookA to harness.now), harness.library.markedOpened)
        assertTrue(ready.bookmarksAvailable)

        // Повторное READY-состояние не должно повторно отмечать книгу.
        harness.engine.openedSessions.single().goForward()
        runCurrent()
        assertEquals(1, harness.library.markedOpened.size)

        viewModel.close()
        runCurrent()
        assertEquals(ReaderUiState.Idle, viewModel.uiState.value)
        assertTrue("Закрытие читалки освобождает lease", harness.library.leases.single().isClosed)
        assertTrue(harness.engine.openedSessions.single().isClosed)
    }

    @Test
    fun confirmedPositionIsDebouncedFlushedOnBackgroundSwitchAndCloseViaIndependentWriter() = readerTest { harness, _ ->
        val viewModel = harness.viewModel(backgroundScope)
        viewModel.openBook(bookA)
        runCurrent()
        viewModel.requireReady()

        viewModel.goForward()
        runCurrent()
        viewModel.goForward()
        runCurrent()
        val atSecondStep = locator(docA, 2, 0.5)
        assertEquals(atSecondStep.anchor, viewModel.requireReady().locator?.anchor)
        assertTrue("До 750 мс запись ещё не выполнена", harness.reading.saved.isEmpty())

        advanceTimeBy(749)
        runCurrent()
        assertTrue("На 749 мс запись ещё не выполнена", harness.reading.saved.isEmpty())
        advanceTimeBy(1)
        runCurrent()
        assertEquals(1, harness.reading.saved.size)
        assertEquals(docA, harness.reading.saved.single().documentId)
        assertEquals(atSecondStep.anchor, harness.reading.saved.single().locator.anchor)
        assertEquals(0.5, harness.reading.saved.single().progressFraction, 0.0001)
        assertEquals(harness.now, harness.reading.saved.single().at)

        // Flush (onStop/фон) записывает сразу, не дожидаясь debounce.
        viewModel.goForward()
        runCurrent()
        harness.now = 25_000
        advanceTimeBy(100)
        viewModel.flushReading()
        runCurrent()
        assertEquals(2, harness.reading.saved.size)
        assertEquals(locator(docA, 3, 0.75).anchor, harness.reading.saved.last().locator.anchor)
        assertEquals(25_000L, harness.reading.saved.last().at)

        // Быстрая смена книги: старая позиция сбрасывается под старым DocumentId,
        // новая запись не может попасть под чужим идентификатором.
        viewModel.goForward()
        runCurrent()
        harness.now = 30_000
        viewModel.openBook(bookB)
        runCurrent()
        assertTrue(harness.reading.saved.any { it.documentId == docA && it.locator.anchor == locator(docA, 4, 1.0).anchor })
        assertTrue("До подтверждения позиции B ещё нет записи", harness.reading.saved.none { it.documentId == docB })
        advanceTimeBy(750)
        runCurrent()
        val bSaved = harness.reading.saved.filter { it.documentId == docB }
        assertEquals(1, bSaved.size)
        assertEquals(docB, bSaved.single().locator.documentId)
        assertEquals(locator(docB, 0, 0.0).anchor, bSaved.single().locator.anchor)
        assertEquals(30_000L, bSaved.single().at)
        assertTrue(harness.reading.saved.filter { it.documentId == docA }.all { it.locator.documentId == docA })
    }

    @Test
    fun onClearedFlushesLatestPositionIndependentOfViewModelScopeCancellation() = readerTest { harness, _ ->
        val store = ViewModelStore()
        val viewModel = ViewModelProvider(
            store,
            ReaderViewModel.Factory(
                registry = harness.registry,
                libraryService = harness.library,
                readingRepository = harness.reading,
                preferencesRepository = harness.preferences,
                bookmarkRepository = harness.bookmarks,
                writeScope = backgroundScope,
                clock = { harness.now },
            ),
        )[ReaderViewModel::class.java]
        viewModel.openBook(bookA)
        runCurrent()
        viewModel.goForward()
        runCurrent()
        viewModel.goForward()
        runCurrent()
        assertTrue(harness.reading.saved.isEmpty())
        val lease = harness.library.leases.single()

        store.clear()
        assertEquals(ReaderUiState.Idle, viewModel.uiState.value)
        assertTrue("onCleared закрывает lease", lease.isClosed)
        runCurrent()
        assertEquals(
            "Последний сброс выполняется в независимом scope после отмены viewModelScope",
            1,
            harness.reading.saved.size,
        )
        assertEquals(locator(docA, 2, 0.5).anchor, harness.reading.saved.single().locator.anchor)
        assertEquals(docA, harness.reading.saved.single().documentId)
    }

    @Test
    fun userSelectedPreferencesArePersistedWhileEffectiveValuesAreNot() = readerTest { harness, _ ->
        val viewModel = harness.viewModel(backgroundScope)
        viewModel.openBook(bookA)
        runCurrent()
        assertTrue("Исходные настройки при открытии не перезаписываются", harness.preferences.saved.isEmpty())

        viewModel.setTextScale(1.2f)
        runCurrent()
        assertEquals(RenderPreferences(textScale = 1.2f), harness.preferences.saved.last())
        assertEquals(1.2f, viewModel.requireReady().preferences.textScale)

        viewModel.setTheme(ReaderTheme.DARK)
        runCurrent()
        assertEquals(RenderPreferences(textScale = 1.2f, theme = ReaderTheme.DARK), harness.preferences.saved.last())
        assertEquals(ReaderTheme.DARK, viewModel.requireReady().preferences.theme)

        val requested = RenderPreferences(
            textScale = 1.4f,
            theme = ReaderTheme.SEPIA,
            fontFamily = "unsupported-font",
            lineHeight = 2.2f,
            margins = 42f,
        )
        viewModel.updatePreferences(requested)
        runCurrent()
        assertEquals(
            "В БД сохраняются выбранные пользователем значения, включая неподдержанные движком",
            requested,
            harness.preferences.saved.last(),
        )
        val effective = viewModel.requireReady().preferences
        assertEquals(
            "Эффективные значения движка не попадают обратно в выбранные",
            RenderPreferences(textScale = 1.4f, theme = ReaderTheme.SEPIA),
            effective,
        )

        // Последующая смена темы сохраняет остальные выбранные (а не эффективные) поля.
        viewModel.setTheme(ReaderTheme.LIGHT)
        runCurrent()
        assertEquals(requested.copy(theme = ReaderTheme.LIGHT), harness.preferences.saved.last())
        assertEquals(RenderPreferences(textScale = 1.4f, theme = ReaderTheme.LIGHT), viewModel.requireReady().preferences)
        assertTrue(harness.preferences.saved.none { it == effective })
    }

    @Test
    fun preferencesWriteSurvivesViewModelClearedRightAfterUserChange() = readerTest { harness, _ ->
        val store = ViewModelStore()
        val viewModel = ViewModelProvider(
            store,
            ReaderViewModel.Factory(
                registry = harness.registry,
                libraryService = harness.library,
                readingRepository = harness.reading,
                preferencesRepository = harness.preferences,
                bookmarkRepository = harness.bookmarks,
                writeScope = backgroundScope,
                clock = { harness.now },
            ),
        )[ReaderViewModel::class.java]
        viewModel.openBook(bookA)
        runCurrent()
        viewModel.setTheme(ReaderTheme.DARK)
        // Смена темы запускает запись в независимом writerScope; закрытие
        // ViewModel не должно отменять уже выбранное пользователем значение.
        store.clear()
        runCurrent()
        assertEquals(
            RenderPreferences(theme = ReaderTheme.DARK),
            harness.preferences.saved.single(),
        )
    }

    @Test
    fun unsupportedPreferencesAreNeitherAppliedNorPersisted() = readerTest { harness, _ ->
        val paged = FakeDocumentSpec.paged(pages = 4)
        val engine = FakeRenderingEngine(
            id = engineId,
            supportedFormats = setOf(DocumentFormat.TXT),
            documents = mapOf(docA to paged),
        )
        harness.library.plans[bookA] = FakeLibraryService.Plan(docA, "PDF-подобная")
        val viewModel = ReaderViewModel(
            registry = RendererRegistry(listOf(engine), listOf(FakeSurfaceBinder(engineId))),
            libraryService = harness.library,
            readingRepository = harness.reading,
            preferencesRepository = harness.preferences,
            bookmarkRepository = harness.bookmarks,
            writeScope = backgroundScope,
            clock = { harness.now },
        )
        viewModel.openBook(bookA)
        runCurrent()
        assertNull(viewModel.setTheme(ReaderTheme.DARK))
        assertNull(viewModel.setTextScale(1.3f))
        runCurrent()
        assertTrue(harness.preferences.saved.isEmpty())
        assertEquals(RenderPreferences(), viewModel.requireReady().preferences)
    }

    @Test
    fun bookmarksStoreConfirmedPositionSelectionRangeCommentAndRejectUnavailablePlace() = readerTest { harness, _ ->
        val viewModel = harness.viewModel(backgroundScope)
        viewModel.openBook(bookA)
        runCurrent()
        viewModel.goForward()
        runCurrent()
        val confirmed = viewModel.requireReady().locator!!
        assertEquals(locator(docA, 1, 0.25).anchor, confirmed.anchor)

        viewModel.addBookmark(" заметка ")
        runCurrent()
        val first = harness.bookmarks.flow.value.single()
        assertEquals(36, first.id.value.length)
        assertEquals(docA, first.documentId)
        assertEquals(confirmed, first.start)
        assertNull(first.end)
        assertNull(first.quote)
        assertEquals("заметка", first.comment)
        assertEquals(harness.now, first.createdAt)
        assertEquals(listOf(first), viewModel.bookmarks.value)

        val start = locator(docA, 0, 0.0)
        val end = locator(docA, 2, 0.5)
        harness.engine.openedSessions.single().emitEvent(
            RenderEvent.SelectionChanged(text = "выделено", start = start, end = end),
        )
        runCurrent()
        val selected = viewModel.requireReady()
        assertEquals("выделено", selected.selectedText)
        assertEquals(start, selected.selectionStart)
        assertEquals(end, selected.selectionEnd)
        viewModel.addBookmark("цитата")
        runCurrent()
        val second = harness.bookmarks.flow.value.last()
        assertEquals(start, second.start)
        assertEquals(end, second.end)
        assertEquals("выделено", second.quote)
        assertEquals("цитата", second.comment)

        harness.engine.openedSessions.single().emitEvent(RenderEvent.SelectionChanged("только текст"))
        runCurrent()
        val textOnly = viewModel.requireReady()
        assertEquals("только текст", textOnly.selectedText)
        assertNull(textOnly.selectionStart)
        assertNull(textOnly.selectionEnd)
        viewModel.addBookmark("")
        runCurrent()
        val third = harness.bookmarks.flow.value.last()
        assertEquals(confirmed, third.start)
        assertNull(third.end)
        assertEquals("только текст", third.quote)
        assertEquals("", third.comment)

        harness.now = 40_000
        viewModel.updateBookmarkComment(first.id, "новый комментарий")
        runCurrent()
        val updated = harness.bookmarks.flow.value.first { it.id == first.id }
        assertEquals("новый комментарий", updated.comment)
        assertEquals(40_000L, updated.updatedAt)
        assertEquals(first.start, updated.start)
        assertEquals(first.end, updated.end)
        assertEquals(first.quote, updated.quote)
        assertEquals(first.createdAt, updated.createdAt)

        viewModel.jumpToBookmark(second)
        runCurrent()
        assertEquals(start.anchor, viewModel.requireReady().locator?.anchor)

        val unavailable = Bookmark(
            id = BookmarkId(UUID.randomUUID().toString()),
            documentId = docA,
            start = Locator(docA, PositionAnchor.Flow("fake-flow-1", null, "нет-такого-места"), 0.1),
            comment = "битая",
            createdAt = 41_000,
            updatedAt = 41_000,
        )
        harness.bookmarks.add(unavailable)
        runCurrent()
        assertTrue(viewModel.bookmarks.value.any { it.id == unavailable.id })
        viewModel.jumpToBookmark(unavailable)
        runCurrent()
        assertEquals("Место закладки больше недоступно", viewModel.bookmarkMessage.value)
        assertTrue("Отказ перехода не удаляет закладку", viewModel.bookmarks.value.any { it.id == unavailable.id })
        viewModel.dismissBookmarkMessage()
        assertNull(viewModel.bookmarkMessage.value)

        viewModel.clearSelection()
        runCurrent()
        val cleared = viewModel.requireReady()
        assertNull(cleared.selectedText)
        assertNull(cleared.selectionStart)
        assertNull(cleared.selectionEnd)

        viewModel.deleteBookmark(first.id)
        runCurrent()
        assertTrue(harness.bookmarks.flow.value.none { it.id == first.id })
        assertTrue(viewModel.bookmarks.value.none { it.id == first.id })
    }

    @Test
    fun missingOrChangedSourceBecomesSourceIssueInsteadOfRenderFailure() = readerTest { harness, _ ->
        val viewModel = harness.viewModel(backgroundScope)
        harness.library.openInterceptor = {
            OpenBookResult.SourceUnavailable(bookA, "lost.txt", SourceUnavailableReason.NOT_FOUND)
        }
        viewModel.openBook(bookA)
        runCurrent()
        assertEquals(ReaderUiState.Idle, viewModel.uiState.value)
        assertEquals(
            SourceIssue(bookA, "lost.txt", SourceIssueKind.Unavailable(SourceUnavailableReason.NOT_FOUND)),
            viewModel.sourceIssue.value,
        )
        assertFalse("Недоступный источник не показывается как RenderFailure", viewModel.uiState.value is ReaderUiState.Failed)
        assertTrue(harness.library.leases.isEmpty())
        viewModel.dismissSourceIssue()
        assertNull(viewModel.sourceIssue.value)
        assertTrue("Запись библиотеки не удаляется отменой диалога", harness.library.plans.containsKey(bookA))

        harness.library.openInterceptor = {
            OpenBookResult.ContentChanged(bookA, "changed.txt")
        }
        viewModel.openBook(bookA)
        runCurrent()
        assertEquals(ReaderUiState.Idle, viewModel.uiState.value)
        assertEquals(
            SourceIssue(bookA, "changed.txt", SourceIssueKind.ContentChanged),
            viewModel.sourceIssue.value,
        )
        viewModel.openLibrary()
        runCurrent()
        assertTrue(viewModel.libraryVisible.value)
        assertNull(viewModel.sourceIssue.value)
    }

    @Test
    fun coldStartOpensLastOpenedBookOrShowsLibraryAndIsIdempotent() = readerTest { harness, _ ->
        val empty = harness.viewModel(backgroundScope)
        empty.start()
        runCurrent()
        assertTrue("Пустая библиотека показывает экран входа", empty.libraryVisible.value)
        assertTrue(harness.library.openedBookIds.isEmpty())
        empty.start()
        runCurrent()
        assertTrue(harness.library.openedBookIds.isEmpty())

        val h2 = harness.fresh()
        h2.library.entries.value = listOf(
            entry(h2, bookA, "A", lastOpenedAt = 2_000),
            entry(h2, bookB, "B", lastOpenedAt = 1_000),
        )
        val viewModel = h2.viewModel(backgroundScope)
        viewModel.start()
        runCurrent()
        assertEquals(listOf(bookA), h2.library.openedBookIds)
        assertEquals(docA, viewModel.requireReady().document.descriptor.id)
        assertFalse(viewModel.libraryVisible.value)
        viewModel.start()
        runCurrent()
        assertEquals("Повторный start после пересоздания View не открывает книгу заново", 1, h2.library.openedBookIds.size)
        assertEquals(1, h2.engine.openedSessions.size)
    }

    @Test
    fun openLibraryFlushesPositionAndClosesSessionAndLease() = readerTest { harness, _ ->
        val viewModel = harness.viewModel(backgroundScope)
        viewModel.openBook(bookA)
        runCurrent()
        viewModel.goForward()
        runCurrent()
        viewModel.goForward()
        runCurrent()
        assertTrue(harness.reading.saved.isEmpty())
        val lease = harness.library.leases.single()
        val session = harness.engine.openedSessions.single()

        viewModel.openLibrary()
        runCurrent()
        assertEquals(1, harness.reading.saved.size)
        assertEquals(locator(docA, 2, 0.5).anchor, harness.reading.saved.single().locator.anchor)
        assertTrue(viewModel.libraryVisible.value)
        assertEquals(ReaderUiState.Idle, viewModel.uiState.value)
        assertTrue(lease.isClosed)
        assertTrue(session.isClosed)
        assertTrue(viewModel.bookmarks.value.isEmpty())
    }

    @Test
    fun closingDuringPendingLibraryOpenReleasesLateLeaseWithoutPublishingSession() = readerTest { harness, _ ->
        val gate = CompletableDeferred<Unit>()
        harness.library.openGate = gate
        val viewModel = harness.viewModel(backgroundScope)
        viewModel.openBook(bookA)
        runCurrent()
        assertEquals(ReaderUiState.Loading("Открытие книги…"), viewModel.uiState.value)
        assertTrue(harness.library.leases.isEmpty())

        viewModel.close()
        assertEquals(ReaderUiState.Idle, viewModel.uiState.value)
        gate.complete(Unit)
        runCurrent()
        assertEquals(ReaderUiState.Idle, viewModel.uiState.value)
        assertTrue("Поздний OpenedBook освобождается, но не открывается", harness.library.leases.single().isClosed)
        assertTrue(harness.engine.openedSessions.isEmpty())
        assertTrue(harness.library.markedOpened.isEmpty())
    }

    @Test
    fun secondBookSupersedesPendingFirstOpenAndLateLeaseIsReleased() = readerTest { harness, _ ->
        val gate = CompletableDeferred<Unit>()
        harness.library.openGate = gate
        val viewModel = harness.viewModel(backgroundScope)
        viewModel.openBook(bookA)
        runCurrent()
        viewModel.openBook(bookB)
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        val ready = viewModel.requireReady()
        assertEquals(docB, ready.document.descriptor.id)
        assertEquals(listOf(bookA, bookB), harness.library.openedBookIds)
        assertEquals("Отменённое открытие A не отмечается последним", listOf(bookB to harness.now), harness.library.markedOpened)
        assertEquals("Поздняя lease A должна быть освобождена, активна только lease B", 2, harness.library.leases.size)
        assertEquals(1, harness.library.leases.count { !it.isClosed })
        assertTrue(harness.library.leases.first().isClosed)
        assertFalse(harness.library.leases.last().isClosed)
        assertEquals(1, harness.engine.openedSessions.size)
        assertEquals(docB, harness.engine.openedSessions.single().document.descriptor.id)
        viewModel.close()
        runCurrent()
        assertTrue(harness.library.leases.all { it.isClosed })
    }

    @Test
    fun externalFileAlreadyInLibraryOpensSavedStateAndUsesExternalUriAsLinkBase() =
        readerTest { harness, _ ->
            val externalUri = ContentUri("content://com.example.docs/document/reader%3Asample.md")
            val savedLocator = locator(docA, 3, 0.75)
            harness.library.addPlan(
                bookA,
                FakeLibraryService.Plan(
                    documentId = docA,
                    displayName = "sample.md",
                    initialLocator = savedLocator,
                    preferences = RenderPreferences(textScale = 1.3f, theme = ReaderTheme.DARK),
                ),
            )
            harness.library.inspection = ExternalOpenInspection.InLibrary(bookA)
            val viewModel = harness.viewModel(backgroundScope)

            viewModel.openExternalFile(externalUri, "text/markdown")
            runCurrent()
            advanceUntilIdle()

            assertNull("Для существующей книги предложение добавить не показывается", viewModel.externalOpenPrompt.value)
            assertEquals(listOf(externalUri), harness.library.inspectedUris)
            assertEquals(listOf(bookA), harness.library.openedBookIds)
            assertEquals(
                "Существующая книга открывается с учётом нового внешнего URI",
                listOf(bookA to externalUri),
                harness.library.externalOpenedRequests,
            )
            val ready = viewModel.requireReady()
            assertEquals(savedLocator, ready.locator)
            assertEquals(RenderPreferences(textScale = 1.3f, theme = ReaderTheme.DARK), ready.preferences)
            assertEquals(listOf(bookA to harness.now), harness.library.markedOpened)
            assertTrue("Сохранённые настройки применены до публикации Ready", ready.preferences.textScale == 1.3f)

            harness.engine.openedSessions.single().emitEvent(
                RenderEvent.ExternalLink("chapter.md#part"),
            )
            runCurrent()
            val linked = viewModel.requireReady()
            assertEquals("chapter.md#part", linked.pendingExternalLink)
            assertEquals(
                "Относительные ссылки разрешаются от URI, по которому файл открыт извне",
                externalUri.value,
                linked.pendingExternalLinkBase,
            )
            viewModel.dismissExternalLink()
            assertNull(viewModel.requireReady().pendingExternalLink)
            assertNull(viewModel.requireReady().pendingExternalLinkBase)
            viewModel.close()
            runCurrent()
            assertTrue(harness.library.leases.single().isClosed)
        }

    @Test
    fun linkedBookOpenedFromLibraryUsesStoredUriAsBaseForRelativeLinks() = readerTest { harness, _ ->
        val storedUri = ContentUri("content://com.example.docs/document/books%3Achapter.md")
        harness.library.addPlan(
            bookA,
            FakeLibraryService.Plan(
                documentId = docA,
                displayName = "chapter.md",
                originUri = storedUri,
            ),
        )
        val viewModel = harness.viewModel(backgroundScope)

        viewModel.openBook(bookA)
        runCurrent()
        advanceUntilIdle()

        harness.engine.openedSessions.single().emitEvent(RenderEvent.ExternalLink("notes.md#part"))
        runCurrent()
        val ready = viewModel.requireReady()
        assertEquals("notes.md#part", ready.pendingExternalLink)
        assertEquals(
            "Для LINKED-книги из библиотеки относительная ссылка разрешается от сохранённого URI",
            storedUri.value,
            ready.pendingExternalLinkBase,
        )
        viewModel.close()
        runCurrent()
    }

    @Test
    fun externalFileNotInLibraryPromptsAndDeclineOpensReadOnlyPreviewWithoutPersistence() =
        readerTest { harness, _ ->
            val externalUri = ContentUri("content://com.example.docs/document/reader%3Aexternal.txt")
            harness.library.inspection = ExternalOpenInspection.NotInLibrary("external.txt")
            val previewLease = TrackingLease()
            harness.library.previewResult = ExternalPreviewResult.Ready(
                source = externalSource(docA, "external.txt"),
                lease = previewLease,
                displayName = "external.txt",
            )
            val viewModel = harness.viewModel(backgroundScope)

            viewModel.openExternalFile(externalUri)
            runCurrent()
            assertEquals(ExternalOpenPrompt("external.txt"), viewModel.externalOpenPrompt.value)
            assertEquals(ReaderUiState.Loading("external.txt"), viewModel.uiState.value)
            assertTrue("До решения пользователя движок не открывает файл", harness.engine.openedSessions.isEmpty())
            assertTrue(harness.library.previewedUris.isEmpty())

            viewModel.declineExternalOpen()
            runCurrent()
            advanceUntilIdle()

            assertNull(viewModel.externalOpenPrompt.value)
            assertEquals(listOf(externalUri), harness.library.previewedUris)
            val ready = viewModel.requireReady()
            assertEquals("external.txt", ready.document.descriptor.displayName)
            assertFalse("В режиме просмотра закладки библиотеки недоступны", ready.bookmarksAvailable)
            assertTrue(harness.library.openedBookIds.isEmpty())
            assertTrue(harness.library.markedOpened.isEmpty())
            assertTrue("Просмотр не создаёт записи книги", harness.library.importedRequests.isEmpty())

            viewModel.goForward()
            runCurrent()
            advanceTimeBy(2_000)
            runCurrent()
            viewModel.setTextScale(1.4f)
            viewModel.setTheme(ReaderTheme.DARK)
            runCurrent()
            assertEquals(1.4f, viewModel.requireReady().preferences.textScale)
            assertEquals(ReaderTheme.DARK, viewModel.requireReady().preferences.theme)
            viewModel.flushReading()
            runCurrent()
            assertTrue("Позиция внешнего просмотра не сохраняется", harness.reading.saved.isEmpty())
            assertTrue("Настройки внешнего просмотра не сохраняются", harness.preferences.saved.isEmpty())
            assertTrue(viewModel.addBookmark("не сохранять") == null)
            assertTrue(harness.bookmarks.flow.value.isEmpty())
            assertFalse(previewLease.isClosed)

            viewModel.close()
            runCurrent()
            assertTrue("Закрытие просмотра освобождает временную копию", previewLease.isClosed)
            assertTrue(harness.reading.saved.isEmpty())
        }

    @Test
    fun externalFileNotInLibraryAcceptAddsManagedBookAndOpensItWithLibraryState() =
        readerTest { harness, _ ->
            val externalUri = ContentUri("content://com.example.docs/document/reader%3Anew.txt")
            harness.library.inspection = ExternalOpenInspection.NotInLibrary("new.txt")
            val savedLocator = locator(docB, 2, 0.5)
            harness.library.addPlan(
                bookB,
                FakeLibraryService.Plan(
                    documentId = docB,
                    displayName = "new.txt",
                    initialLocator = savedLocator,
                    preferences = RenderPreferences(theme = ReaderTheme.SEPIA),
                ),
            )
            harness.library.importResult = ImportResult.Imported(bookB)
            val viewModel = harness.viewModel(backgroundScope)

            viewModel.openExternalFile(externalUri)
            runCurrent()
            assertEquals("new.txt", viewModel.externalOpenPrompt.value?.displayName)

            viewModel.acceptExternalOpen()
            runCurrent()
            advanceUntilIdle()

            assertNull(viewModel.externalOpenPrompt.value)
            assertEquals(listOf(externalUri to ImportMode.MANAGED), harness.library.importedRequests)
            assertEquals(listOf(bookB), harness.library.openedBookIds)
            val ready = viewModel.requireReady()
            assertEquals(savedLocator, ready.locator)
            assertEquals(ReaderTheme.SEPIA, ready.preferences.theme)
            assertTrue(ready.bookmarksAvailable)
            assertEquals(listOf(bookB to harness.now), harness.library.markedOpened)
            assertTrue("Добавленный файл теперь использует библиотечный путь", harness.library.previewedUris.isEmpty())

            viewModel.close()
            runCurrent()
            assertTrue(harness.library.leases.single().isClosed)
        }

    @Test
    fun externalInspectionIsSupersededByAnotherOpenAndPromptCanBeCancelled() =
        readerTest { harness, _ ->
            val externalUri = ContentUri("content://com.example.docs/document/reader%3Aslow.txt")
            val gate = CompletableDeferred<Unit>()
            harness.library.inspection = ExternalOpenInspection.NotInLibrary("slow.txt")
            harness.library.inspectGate = gate
            val viewModel = harness.viewModel(backgroundScope)

            viewModel.openExternalFile(externalUri)
            runCurrent()
            assertEquals(ReaderUiState.Loading("Открытие файла…"), viewModel.uiState.value)

            viewModel.openBook(bookA)
            runCurrent()
            gate.complete(Unit)
            advanceUntilIdle()

            assertNull("Поздняя проверка внешнего файла не показывает диалог", viewModel.externalOpenPrompt.value)
            assertEquals(docA, viewModel.requireReady().document.descriptor.id)
            assertEquals("Сначала открывается явно выбранная книга", listOf(bookA), harness.library.openedBookIds)
            viewModel.close()
            runCurrent()

            // Отмена диалога (системная «Назад»/тап вне) — это отказ добавлять:
            // файл открывается в режиме просмотра.
            harness.library.inspectGate = null
            val promptUri = ContentUri("content://com.example.docs/document/reader%3Aprompt.txt")
            val previewLease = TrackingLease()
            harness.library.inspection = ExternalOpenInspection.NotInLibrary("prompt.txt")
            harness.library.previewResult = ExternalPreviewResult.Ready(
                source = externalSource(docA, "prompt.txt"),
                lease = previewLease,
                displayName = "prompt.txt",
            )
            viewModel.openExternalFile(promptUri)
            runCurrent()
            assertEquals("prompt.txt", viewModel.externalOpenPrompt.value?.displayName)
            viewModel.declineExternalOpen()
            runCurrent()
            advanceUntilIdle()
            assertEquals("prompt.txt", viewModel.requireReady().document.descriptor.displayName)
            viewModel.close()
            runCurrent()
            assertTrue(previewLease.isClosed)
        }

    @Test
    fun externalPreviewRejectionMapsToTypedFailureAndClosesPrompt() = readerTest { harness, _ ->
        harness.library.inspection = ExternalOpenInspection.NotInLibrary("broken.fb2")
        harness.library.previewResult = ExternalPreviewResult.Rejected(
            io.github.psychocorn.reader.core.library.model.ImportFailure.CORRUPTED,
        )
        val viewModel = harness.viewModel(backgroundScope)

        viewModel.openExternalFile(ContentUri("content://docs/broken.fb2"))
        runCurrent()
        viewModel.declineExternalOpen()
        runCurrent()

        assertNull(viewModel.externalOpenPrompt.value)
        assertEquals(ReaderUiState.Failed(RenderFailure.CorruptedOrUnreadable), viewModel.uiState.value)
        assertTrue(harness.library.leases.isEmpty())
    }

    private fun readerTest(
        block: suspend TestScope.(Harness, TestDispatcher) -> Unit,
    ) {
        val dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
        try {
            runTest(dispatcher) {
                block(Harness(), dispatcher)
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    private inner class Harness {
        val spec = FakeDocumentSpec.flow(
            steps = 5,
            capabilities = FakeDocumentSpec.flowCapabilities(
                appearance = setOf(AppearanceOption.THEME),
                zoom = setOf(ZoomMode.TEXT_SIZE),
            ),
        )
        val engine = FakeRenderingEngine(
            id = engineId,
            supportedFormats = setOf(DocumentFormat.TXT),
            documents = mapOf(docA to spec, docB to spec),
        )
        val library = FakeLibraryService().apply {
            addPlan(bookA, FakeLibraryService.Plan(docA, "Книга A"))
            addPlan(bookB, FakeLibraryService.Plan(docB, "Книга B"))
        }
        val reading = FakeReadingRepository()
        val preferences = FakePreferencesRepository()
        val bookmarks = FakeBookmarkRepository()
        var now = 10_000L
        val registry = RendererRegistry(listOf(engine), listOf(FakeSurfaceBinder(engineId)))

        fun viewModel(scope: CoroutineScope): ReaderViewModel = ReaderViewModel(
            registry = registry,
            libraryService = library,
            readingRepository = reading,
            preferencesRepository = preferences,
            bookmarkRepository = bookmarks,
            writeScope = scope,
            clock = { now },
        )

        fun fresh(): Harness {
            val next = Harness()
            next.now = now
            return next
        }
    }

    private fun entry(harness: Harness, bookId: BookId, title: String, lastOpenedAt: Long?): LibraryEntry {
        val docId = if (bookId == bookA) docA else docB
        return LibraryEntry(
            book = Book(
                id = bookId,
                title = title,
                createdAt = 500,
                updatedAt = 500,
                lastOpenedAt = lastOpenedAt,
            ),
            document = LibraryDocument(
                id = docId,
                bookId = bookId,
                format = DocumentFormat.TXT,
                sha256 = "a".repeat(64),
                sizeBytes = 10,
                importedAt = 500,
            ),
            source = SourceBinding.Managed("$title.txt", "objects/${docId.value}.bin"),
        )
    }

    private fun locator(documentId: DocumentId, index: Int, progression: Double): Locator = Locator(
        documentId = documentId,
        anchor = PositionAnchor.Flow("fake-flow-1", "section-$index", "position-$index"),
        progression = progression,
    )

    private fun externalSource(documentId: DocumentId, displayName: String): DocumentSource {
        val descriptor = DocumentDescriptor(
            id = documentId,
            displayName = displayName,
            format = DocumentFormat.TXT,
            sizeBytes = 12,
        )
        return object : DocumentSource {
            override val descriptor: DocumentDescriptor = descriptor
            override val file: File = File("unused-external-${documentId.value}.fake")
            override val uri: Uri
                get() = error("Фейковый движок не читает Uri")
        }
    }

    private fun ReaderViewModel.requireReady(): ReaderUiState.Ready =
        uiState.value as? ReaderUiState.Ready
            ?: throw AssertionError("Ожидалось Ready, получено ${uiState.value}")
}
