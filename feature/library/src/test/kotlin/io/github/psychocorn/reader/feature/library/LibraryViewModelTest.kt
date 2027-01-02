package io.github.psychocorn.reader.feature.library

import io.github.psychocorn.reader.core.library.model.Book
import io.github.psychocorn.reader.core.library.model.BookId
import io.github.psychocorn.reader.core.library.model.ContentUri
import io.github.psychocorn.reader.core.library.model.DeleteResult
import io.github.psychocorn.reader.core.library.model.ExternalOpenInspection
import io.github.psychocorn.reader.core.library.model.ExternalPreviewResult
import io.github.psychocorn.reader.core.library.model.ImportFailure
import io.github.psychocorn.reader.core.library.model.ImportMode
import io.github.psychocorn.reader.core.library.model.ImportResult
import io.github.psychocorn.reader.core.library.model.LibraryDocument
import io.github.psychocorn.reader.core.library.model.LibraryEntry
import io.github.psychocorn.reader.core.library.model.OpenBookResult
import io.github.psychocorn.reader.core.library.model.RelinkCandidate
import io.github.psychocorn.reader.core.library.model.RelinkFailure
import io.github.psychocorn.reader.core.library.model.RelinkResult
import io.github.psychocorn.reader.core.library.model.SourceBinding
import io.github.psychocorn.reader.core.library.service.LibraryService
import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.rendering.api.model.DocumentId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryViewModelTest {
    private val contentUri = ContentUri("content://reader.test/document/selected")

    @Test
    fun observeLibraryPublishesEntriesAndClearsLoading() = viewModelTest {
        val first = entry("book-1", "Первая книга", documentId = "doc-1")
        val second = entry(
            bookId = "book-2",
            title = "Вторая книга",
            documentId = "doc-2",
            format = DocumentFormat.EPUB,
            source = linkedSource("Вторая книга.epub"),
            progress = null,
        )
        val harness = newHarness()

        assertTrue(harness.viewModel.state.value.loading)
        assertTrue(harness.viewModel.state.value.entries.isEmpty())
        assertSame(harness.viewModel.state, harness.viewModel.uiState)

        harness.service.entries.value = listOf(first)
        advanceUntilIdle()

        assertFalse(harness.viewModel.state.value.loading)
        assertFalse(harness.viewModel.state.value.busy)
        assertEquals(listOf(first), harness.viewModel.state.value.entries)
        assertNull(harness.viewModel.state.value.message)

        harness.service.entries.value = listOf(first, second)
        advanceUntilIdle()

        assertEquals(listOf(first, second), harness.viewModel.state.value.entries)
    }

    @Test
    fun observeLibraryFailureShowsMessageAndStopsLoading() = viewModelTest {
        val harness = newHarness(observeFailure = IllegalStateException("db unavailable"))

        advanceUntilIdle()

        val state = harness.viewModel.state.value
        assertFalse(state.loading)
        assertFalse(state.busy)
        assertTrue(state.entries.isEmpty())
        val message = state.message
        assertNotNull("Ошибка наблюдения должна быть показана", message)
        assertTrue(message!!.contains("загрузить", ignoreCase = true))
    }

    @Test
    fun importSuccessEmitsOpenBookAndResetsBusy() = viewModelTest {
        val bookId = BookId("imported")
        val gate = CompletableDeferred<Unit>()
        val harness = newHarness()
        harness.service.importHandler = { _, _ ->
            gate.await()
            ImportResult.Imported(bookId)
        }

        harness.viewModel.importBook(contentUri, ImportMode.LINKED)

        assertTrue(harness.viewModel.state.value.busy)
        runCurrent()
        assertTrue(harness.viewModel.state.value.busy)
        assertTrue(harness.events.isEmpty())

        gate.complete(Unit)
        advanceUntilIdle()

        val state = harness.viewModel.state.value
        assertFalse(state.busy)
        assertNull(state.message)
        assertEquals(listOf(contentUri to ImportMode.LINKED), harness.service.importCalls())
        assertEquals(
            listOf<LibraryEvent>(LibraryEvent.OpenBook(bookId)),
            harness.events,
        )
    }

    @Test
    fun importRejectedShowsRussianMessageAndLeavesEntriesUnchanged() = viewModelTest {
        val existing = entry("book-1", "Уже в библиотеке")
        val harness = newHarness(initialEntries = listOf(existing))
        advanceUntilIdle()

        val expectedKeywords = listOf(
            ImportFailure.UNSUPPORTED_FORMAT to "формат",
            ImportFailure.CORRUPTED to "поврежд",
            ImportFailure.ACCESS_DENIED to "доступ",
            ImportFailure.STORAGE_FAILURE to "сохранить",
        )
        for ((reason, keyword) in expectedKeywords) {
            harness.service.importHandler = { _, _ -> ImportResult.Rejected(reason) }
            harness.viewModel.importBook(contentUri, ImportMode.MANAGED)
            advanceUntilIdle()

            val state = harness.viewModel.state.value
            assertFalse("busy после ${reason.name}", state.busy)
            val message = state.message
            assertNotNull("Сообщение для ${reason.name}", message)
            assertTrue(
                "Сообщение для ${reason.name}: $message",
                message!!.contains(keyword, ignoreCase = true),
            )
            assertEquals(listOf(existing), state.entries)
            assertNull(state.pendingDelete)
            assertNull(state.pendingRelink)
        }
        assertTrue("Отказ импорта не открывает книгу", harness.events.isEmpty())

        harness.viewModel.dismissMessage()
        assertNull(harness.viewModel.state.value.message)
        assertEquals(listOf(existing), harness.viewModel.state.value.entries)
    }

    @Test
    fun importExceptionShowsMessageAndResetsBusy() = viewModelTest {
        val harness = newHarness()
        advanceUntilIdle()
        harness.service.importHandler = { _, _ -> throw IllegalStateException("storage") }

        harness.viewModel.importBook(contentUri, ImportMode.MANAGED)
        advanceUntilIdle()

        val state = harness.viewModel.state.value
        assertFalse(state.busy)
        assertNotNull(state.message)
        assertTrue(state.message!!.contains("добавить", ignoreCase = true))
        assertTrue(harness.events.isEmpty())
        assertTrue(state.entries.isEmpty())
    }

    @Test
    fun relinkConfirmationStoresCandidateAndPreviousFormatFromEntries() = viewModelTest {
        val bookId = BookId("book-1")
        val existing = entry("book-1", "Книга", format = DocumentFormat.PDF)
        val candidate = candidate(
            bookId = bookId,
            expectedFormat = DocumentFormat.PDF,
            format = DocumentFormat.EPUB,
        )
        val harness = newHarness(initialEntries = listOf(existing))
        advanceUntilIdle()
        harness.service.prepareHandler = { _, _ -> RelinkResult.ConfirmationRequired(candidate) }

        harness.viewModel.relinkBook(bookId, contentUri)
        advanceUntilIdle()

        val state = harness.viewModel.state.value
        assertFalse(state.busy)
        assertEquals(PendingRelink(candidate, DocumentFormat.PDF), state.pendingRelink)
        assertNull(state.message)
        assertTrue(harness.events.isEmpty())
        assertEquals(listOf(bookId to contentUri), harness.service.prepareCalls())
    }

    @Test
    fun relinkConfirmationFallsBackToCandidateExpectedFormatWhenEntryIsMissing() = viewModelTest {
        val bookId = BookId("missing")
        val candidate = candidate(
            bookId = bookId,
            expectedFormat = DocumentFormat.DOCX,
            format = DocumentFormat.DOCX,
        )
        val harness = newHarness()
        advanceUntilIdle()
        harness.service.prepareHandler = { _, _ -> RelinkResult.ConfirmationRequired(candidate) }

        harness.viewModel.relinkBook(bookId, contentUri)
        advanceUntilIdle()

        assertEquals(
            PendingRelink(candidate, DocumentFormat.DOCX),
            harness.viewModel.state.value.pendingRelink,
        )
    }

    @Test
    fun confirmRelinkCommitsWithReplaceContentAndEmitsOpenBook() = viewModelTest {
        val bookId = BookId("book-1")
        val existing = entry("book-1", "Книга")
        val candidate = candidate(bookId = bookId, format = DocumentFormat.TXT)
        val gate = CompletableDeferred<Unit>()
        val replaceFlags = mutableListOf<Boolean>()
        val harness = newHarness(initialEntries = listOf(existing))
        advanceUntilIdle()
        harness.service.prepareHandler = { _, _ -> RelinkResult.ConfirmationRequired(candidate) }
        harness.viewModel.relinkBook(bookId, contentUri)
        advanceUntilIdle()
        assertNotNull(harness.viewModel.state.value.pendingRelink)

        harness.service.commitHandler = { _, replaceContent ->
            replaceFlags += replaceContent
            gate.await()
            RelinkResult.ReplacedContent(bookId, DocumentId("doc-new"))
        }
        harness.viewModel.confirmRelink()

        val whileBusy = harness.viewModel.state.value
        assertTrue(whileBusy.busy)
        assertNull("Диалог закрывается сразу после подтверждения", whileBusy.pendingRelink)
        runCurrent()
        assertEquals(listOf(true), replaceFlags)
        assertTrue(harness.viewModel.state.value.busy)
        assertTrue(harness.events.isEmpty())

        gate.complete(Unit)
        advanceUntilIdle()

        val state = harness.viewModel.state.value
        assertFalse(state.busy)
        assertNull(state.pendingRelink)
        assertEquals(listOf(candidate to true), harness.service.commitCalls())
        assertEquals(
            listOf<LibraryEvent>(LibraryEvent.OpenBook(bookId)),
            harness.events,
        )
    }

    @Test
    fun confirmRelinkSameContentAlsoOpensBook() = viewModelTest {
        val bookId = BookId("book-1")
        val candidate = candidate(bookId = bookId)
        val harness = newHarness()
        advanceUntilIdle()
        harness.service.prepareHandler = { _, _ -> RelinkResult.ConfirmationRequired(candidate) }
        harness.viewModel.relinkBook(bookId, contentUri)
        advanceUntilIdle()
        harness.service.commitHandler = { _, _ -> RelinkResult.RelinkedSameContent(bookId) }

        harness.viewModel.confirmRelink()
        advanceUntilIdle()

        assertFalse(harness.viewModel.state.value.busy)
        assertNull(harness.viewModel.state.value.pendingRelink)
        assertEquals(
            listOf<LibraryEvent>(LibraryEvent.OpenBook(bookId)),
            harness.events,
        )
        assertEquals(listOf(candidate to true), harness.service.commitCalls())
    }

    @Test
    fun cancelRelinkClearsPendingDiscardsCandidateAndDoesNotCommit() = viewModelTest {
        val bookId = BookId("book-1")
        val candidate = candidate(bookId = bookId)
        val harness = newHarness()
        advanceUntilIdle()
        harness.service.prepareHandler = { _, _ -> RelinkResult.ConfirmationRequired(candidate) }
        harness.viewModel.relinkBook(bookId, contentUri)
        advanceUntilIdle()
        assertNotNull(harness.viewModel.state.value.pendingRelink)

        harness.viewModel.cancelRelink()

        assertNull(harness.viewModel.state.value.pendingRelink)
        advanceUntilIdle()
        assertTrue("Кандидат должен быть закрыт", candidate.isClosed)
        assertEquals(listOf(candidate), harness.service.discardCalls())
        assertTrue(harness.service.commitCalls().isEmpty())
        assertTrue(harness.events.isEmpty())
    }

    @Test
    fun staleCandidateDuringPrepareShowsMessageAndKeepsEntries() = viewModelTest {
        val bookId = BookId("book-1")
        val existing = entry("book-1", "Книга")
        val harness = newHarness(initialEntries = listOf(existing))
        advanceUntilIdle()
        harness.service.prepareHandler = { _, _ -> RelinkResult.StaleCandidate }

        harness.viewModel.relinkBook(bookId, contentUri)
        advanceUntilIdle()

        val state = harness.viewModel.state.value
        assertFalse(state.busy)
        assertEquals("Запись уже изменилась — выберите файл заново", state.message)
        assertEquals(listOf(existing), state.entries)
        assertNull(state.pendingRelink)
        assertTrue(harness.events.isEmpty())
    }

    @Test
    fun staleCandidateDuringConfirmClearsPendingShowsMessageAndKeepsEntries() = viewModelTest {
        val bookId = BookId("book-1")
        val existing = entry("book-1", "Книга")
        val candidate = candidate(bookId = bookId)
        val harness = newHarness(initialEntries = listOf(existing))
        advanceUntilIdle()
        harness.service.prepareHandler = { _, _ -> RelinkResult.ConfirmationRequired(candidate) }
        harness.viewModel.relinkBook(bookId, contentUri)
        advanceUntilIdle()
        assertNotNull(harness.viewModel.state.value.pendingRelink)
        harness.service.commitHandler = { _, _ -> RelinkResult.StaleCandidate }

        harness.viewModel.confirmRelink()
        advanceUntilIdle()

        val state = harness.viewModel.state.value
        assertFalse(state.busy)
        assertNull(state.pendingRelink)
        assertEquals("Запись уже изменилась — выберите файл заново", state.message)
        assertEquals(listOf(existing), state.entries)
        assertTrue(harness.events.isEmpty())
        assertEquals(listOf(candidate to true), harness.service.commitCalls())
    }

    @Test
    fun confirmRelinkRejectedShowsMessageClearsPendingAndDoesNotOpenBook() = viewModelTest {
        val bookId = BookId("book-1")
        val existing = entry("book-1", "Книга")
        val expectedKeywords = listOf(
            RelinkFailure.UNSUPPORTED_FORMAT to "формат",
            RelinkFailure.CORRUPTED to "поврежд",
            RelinkFailure.ACCESS_DENIED to "доступ",
            RelinkFailure.STORAGE_FAILURE to "сохранить",
            RelinkFailure.UNKNOWN_BOOK to "найдена",
            RelinkFailure.CANCELLED to "отмен",
        )
        for ((reason, keyword) in expectedKeywords) {
            val candidate = candidate(bookId = bookId)
            val harness = newHarness(initialEntries = listOf(existing))
            advanceUntilIdle()
            harness.service.prepareHandler = { _, _ -> RelinkResult.ConfirmationRequired(candidate) }
            harness.viewModel.relinkBook(bookId, contentUri)
            advanceUntilIdle()
            harness.service.commitHandler = { _, _ -> RelinkResult.Rejected(reason) }

            harness.viewModel.confirmRelink()
            advanceUntilIdle()

            val state = harness.viewModel.state.value
            assertFalse("busy после ${reason.name}", state.busy)
            assertNull(state.pendingRelink)
            val message = state.message
            assertNotNull("Сообщение для ${reason.name}", message)
            assertTrue(
                "Сообщение для ${reason.name}: $message",
                message!!.contains(keyword, ignoreCase = true),
            )
            assertEquals(listOf(existing), state.entries)
            assertTrue(harness.events.isEmpty())
            assertEquals(listOf(candidate to true), harness.service.commitCalls())
        }
    }

    @Test
    fun confirmDeleteEmitsBookDeletedAndResetsBusy() = viewModelTest {
        val existing = entry("book-1", "Книга")
        val gate = CompletableDeferred<Unit>()
        val harness = newHarness(initialEntries = listOf(existing))
        advanceUntilIdle()
        harness.service.deleteHandler = { _ ->
            gate.await()
            DeleteResult.Deleted(true)
        }

        harness.viewModel.requestDelete(existing)
        assertEquals(existing, harness.viewModel.state.value.pendingDelete)
        harness.viewModel.confirmDelete()

        val whileBusy = harness.viewModel.state.value
        assertTrue(whileBusy.busy)
        assertNull(whileBusy.pendingDelete)
        runCurrent()
        assertTrue(harness.viewModel.state.value.busy)
        assertTrue(harness.events.isEmpty())

        gate.complete(Unit)
        advanceUntilIdle()

        val state = harness.viewModel.state.value
        assertFalse(state.busy)
        assertNull(state.pendingDelete)
        assertEquals(listOf(existing.book.id), harness.service.deleteCalls())
        assertEquals(
            listOf<LibraryEvent>(LibraryEvent.BookDeleted(existing.book.id)),
            harness.events,
        )
    }

    @Test
    fun confirmDeleteForAlreadyMissingEntryDoesNotEmitBookDeleted() = viewModelTest {
        val existing = entry("book-1", "Книга")
        val harness = newHarness(initialEntries = listOf(existing))
        advanceUntilIdle()
        harness.service.deleteHandler = { DeleteResult.Deleted(false) }

        harness.viewModel.requestDelete(existing)
        harness.viewModel.confirmDelete()
        advanceUntilIdle()

        val state = harness.viewModel.state.value
        assertFalse(state.busy)
        assertNull(state.pendingDelete)
        assertTrue(harness.events.isEmpty())
        assertEquals(listOf(existing.book.id), harness.service.deleteCalls())
    }

    @Test
    fun cancelDeleteClearsDialogWithoutDeleting() = viewModelTest {
        val existing = entry("book-1", "Книга")
        val harness = newHarness(initialEntries = listOf(existing))
        advanceUntilIdle()

        harness.viewModel.requestDelete(existing)
        assertEquals(existing, harness.viewModel.state.value.pendingDelete)
        harness.viewModel.cancelDelete()
        advanceUntilIdle()

        assertNull(harness.viewModel.state.value.pendingDelete)
        assertFalse(harness.viewModel.state.value.busy)
        assertTrue(harness.service.deleteCalls().isEmpty())
        assertTrue(harness.events.isEmpty())
    }

    @Test
    fun deleteExceptionShowsMessageAndResetsBusy() = viewModelTest {
        val existing = entry("book-1", "Книга")
        val harness = newHarness(initialEntries = listOf(existing))
        advanceUntilIdle()
        harness.service.deleteHandler = { throw IllegalStateException("storage") }

        harness.viewModel.requestDelete(existing)
        harness.viewModel.confirmDelete()
        advanceUntilIdle()

        val state = harness.viewModel.state.value
        assertFalse(state.busy)
        assertNull(state.pendingDelete)
        assertNotNull(state.message)
        assertTrue(state.message!!.contains("удалить", ignoreCase = true))
        assertTrue(harness.events.isEmpty())
        assertEquals(listOf(existing.book.id), harness.service.deleteCalls())
    }

    @Test
    fun requestDeleteForBookFindsLoadedEntryAndWaitsForInitialLibrarySnapshot() = viewModelTest {
        val existing = entry("book-1", "Книга")

        val loaded = newHarness(initialEntries = listOf(existing))
        advanceUntilIdle()
        loaded.viewModel.requestDeleteForBook(existing.book.id)
        assertEquals(existing, loaded.viewModel.state.value.pendingDelete)

        val loading = newHarness()
        assertTrue(loading.viewModel.state.value.loading)
        loading.viewModel.requestDeleteForBook(existing.book.id)
        assertNull("До снимка запись ещё неизвестна", loading.viewModel.state.value.pendingDelete)
        loading.service.entries.value = listOf(existing)
        advanceUntilIdle()
        assertEquals(existing, loading.viewModel.state.value.pendingDelete)

        val absent = newHarness()
        advanceUntilIdle()
        absent.viewModel.requestDeleteForBook(BookId("missing"))
        assertNull(absent.viewModel.state.value.pendingDelete)
    }

    @Test
    fun factoryCreatesLibraryViewModel() = viewModelTest {
        val service = FakeLibraryService()

        val viewModel = LibraryViewModel.Factory(service)
            .create(LibraryViewModel::class.java)
        advanceUntilIdle()

        assertFalse(viewModel.state.value.loading)
        assertTrue(viewModel.state.value.entries.isEmpty())
    }

    private fun viewModelTest(block: suspend TestScope.() -> Unit) {
        val dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
        try {
            runTest(dispatcher) {
                block()
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    private fun TestScope.newHarness(
        initialEntries: List<LibraryEntry> = emptyList(),
        observeFailure: Throwable? = null,
    ): Harness {
        val service = FakeLibraryService()
        service.entries.value = initialEntries
        service.observeFailure = observeFailure
        val viewModel = LibraryViewModel(service)
        val events = mutableListOf<LibraryEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.events.collect { event -> events += event }
        }
        return Harness(service = service, viewModel = viewModel, events = events)
    }

    private fun entry(
        bookId: String,
        title: String,
        documentId: String = "doc-$bookId",
        format: DocumentFormat = DocumentFormat.PDF,
        source: SourceBinding = SourceBinding.Managed(
            displayName = "$title.${format.name.lowercase()}",
            relativePath = "objects/$documentId.bin",
        ),
        progress: Double? = 0.42,
    ): LibraryEntry = LibraryEntry(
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

    private fun linkedSource(displayName: String): SourceBinding.Linked =
        SourceBinding.Linked(
            displayName = displayName,
            contentUri = contentUri,
        )

    private fun candidate(
        bookId: BookId,
        expectedFormat: DocumentFormat = DocumentFormat.PDF,
        format: DocumentFormat = expectedFormat,
    ): RelinkCandidate = RelinkCandidate(
        id = "candidate-${bookId.value}-${format.name}",
        bookId = bookId,
        expectedDocumentId = DocumentId("doc-${bookId.value}"),
        expectedFormat = expectedFormat,
        expectedSha256 = "old-sha",
        candidateSha256 = "new-sha",
        format = format,
        sizeBytes = 2048L,
        displayName = "new-version.${format.name.lowercase()}",
        mode = ImportMode.MANAGED,
        onClose = {},
    )

    private data class Harness(
        val service: FakeLibraryService,
        val viewModel: LibraryViewModel,
        val events: MutableList<LibraryEvent>,
    )
}

/**
 * Небольшой потокобезопасный in-memory сервис для проверки реального
 * LibraryViewModel. Операции можно приостановить через handler, чтобы увидеть
 * состояние busy; журнал вызовов защищён общим lock.
 */
private class FakeLibraryService : LibraryService {
    private val lock = Any()
    val entries = MutableStateFlow<List<LibraryEntry>>(emptyList())
    var observeFailure: Throwable? = null

    var importHandler: suspend (ContentUri, ImportMode) -> ImportResult =
        { _, _ -> error("importDocument не настроен") }
    var prepareHandler: suspend (BookId, ContentUri) -> RelinkResult =
        { _, _ -> error("prepareRelink не настроен") }
    var commitHandler: suspend (RelinkCandidate, Boolean) -> RelinkResult =
        { _, _ -> error("commitRelink не настроен") }
    var discardHandler: suspend (RelinkCandidate) -> Unit = { candidate -> candidate.close() }
    var deleteHandler: suspend (BookId) -> DeleteResult = { DeleteResult.Deleted(true) }
    var markOpenedHandler: suspend (BookId, Long) -> Boolean = { _, _ -> true }

    private val imported = mutableListOf<Pair<ContentUri, ImportMode>>()
    private val prepared = mutableListOf<Pair<BookId, ContentUri>>()
    private val committed = mutableListOf<Pair<RelinkCandidate, Boolean>>()
    private val discarded = mutableListOf<RelinkCandidate>()
    private val deleted = mutableListOf<BookId>()

    override fun observeLibrary(): Flow<List<LibraryEntry>> = flow {
        observeFailure?.let { error -> throw error }
        emitAll(entries)
    }

    override suspend fun importDocument(uri: ContentUri, mode: ImportMode): ImportResult {
        synchronized(lock) { imported += uri to mode }
        return importHandler(uri, mode)
    }

    override suspend fun openBook(bookId: BookId): OpenBookResult =
        error("openBook не используется LibraryViewModel")

    override suspend fun openExternalBook(bookId: BookId, uri: ContentUri): OpenBookResult =
        error("openExternalBook не используется LibraryViewModel")

    override suspend fun prepareRelink(bookId: BookId, uri: ContentUri): RelinkResult {
        synchronized(lock) { prepared += bookId to uri }
        return prepareHandler(bookId, uri)
    }

    override suspend fun commitRelink(
        candidate: RelinkCandidate,
        replaceContent: Boolean,
    ): RelinkResult {
        synchronized(lock) { committed += candidate to replaceContent }
        return commitHandler(candidate, replaceContent)
    }

    override suspend fun discardRelink(candidate: RelinkCandidate) {
        synchronized(lock) { discarded += candidate }
        discardHandler(candidate)
    }

    override suspend fun deleteBook(bookId: BookId): DeleteResult {
        synchronized(lock) { deleted += bookId }
        return deleteHandler(bookId)
    }

    override suspend fun markOpened(bookId: BookId, at: Long): Boolean =
        markOpenedHandler(bookId, at)

    override suspend fun inspectExternalDocument(uri: ContentUri): ExternalOpenInspection =
        ExternalOpenInspection.NotInLibrary("Документ")

    override suspend fun prepareExternalPreview(uri: ContentUri): ExternalPreviewResult =
        ExternalPreviewResult.Rejected(ImportFailure.UNSUPPORTED_FORMAT)

    fun importCalls(): List<Pair<ContentUri, ImportMode>> =
        synchronized(lock) { imported.toList() }

    fun prepareCalls(): List<Pair<BookId, ContentUri>> =
        synchronized(lock) { prepared.toList() }

    fun commitCalls(): List<Pair<RelinkCandidate, Boolean>> =
        synchronized(lock) { committed.toList() }

    fun discardCalls(): List<RelinkCandidate> =
        synchronized(lock) { discarded.toList() }

    fun deleteCalls(): List<BookId> =
        synchronized(lock) { deleted.toList() }
}
