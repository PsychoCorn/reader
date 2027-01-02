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
import io.github.psychocorn.reader.core.library.model.RelinkResult
import io.github.psychocorn.reader.core.library.model.SourceBinding
import io.github.psychocorn.reader.core.library.model.SourceUnavailableReason
import io.github.psychocorn.reader.core.library.service.LibraryService
import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.rendering.api.model.DocumentId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Навигационное намерение после импорта/удаления хранится в StateFlow
 * ViewModel до явного потребления, поэтому не теряется при повороте или
 * отсутствии активного коллектора SharedFlow.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LibraryNavigationPersistenceTest {
    @Test
    fun importAndDeleteIntentsPersistWithoutCollectorUntilConsumed() = viewModelTest {
        val service = FakeNavigationService()
        val viewModel = LibraryViewModel(service)
        viewModel.importBook(ContentUri("content://test/book.txt"), ImportMode.MANAGED)
        advanceUntilIdle()

        assertEquals(FakeNavigationService.BOOK_ID, viewModel.pendingOpenBook.value)
        assertEquals(FakeNavigationService.BOOK_ID, viewModel.consumePendingOpenBook())
        assertNull(viewModel.consumePendingOpenBook())
        assertNull("Повторное потребление не должно возвращать старое намерение", viewModel.pendingOpenBook.value)

        val entry = LibraryEntry(
            book = Book(FakeNavigationService.BOOK_ID, "book.txt", 1, 1),
            document = LibraryDocument(
                id = DocumentId("11111111-1111-1111-1111-111111111111"),
                bookId = FakeNavigationService.BOOK_ID,
                format = DocumentFormat.TXT,
                sha256 = "a".repeat(64),
                sizeBytes = 1,
                importedAt = 1,
            ),
            source = SourceBinding.Managed("book.txt", "objects/x.bin"),
        )
        viewModel.requestDelete(entry)
        viewModel.confirmDelete()
        advanceUntilIdle()
        assertEquals(FakeNavigationService.BOOK_ID, viewModel.pendingDeletedBook.value)
        assertEquals(FakeNavigationService.BOOK_ID, viewModel.consumePendingDeletedBook())
        assertNull(viewModel.consumePendingDeletedBook())
    }

    private fun viewModelTest(block: suspend TestScope.() -> Unit) {
        val dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
        try {
            runTest(dispatcher) { block() }
        } finally {
            Dispatchers.resetMain()
        }
    }

    private class FakeNavigationService : LibraryService {
        override fun observeLibrary(): Flow<List<LibraryEntry>> = MutableStateFlow(emptyList())

        override suspend fun importDocument(uri: ContentUri, mode: ImportMode): ImportResult =
            ImportResult.Imported(BOOK_ID)

        override suspend fun openBook(bookId: BookId): OpenBookResult = error("не используется")

        override suspend fun openExternalBook(bookId: BookId, uri: ContentUri): OpenBookResult =
            error("не используется")

        override suspend fun prepareRelink(bookId: BookId, uri: ContentUri): RelinkResult =
            RelinkResult.Rejected(io.github.psychocorn.reader.core.library.model.RelinkFailure.UNKNOWN_BOOK)

        override suspend fun commitRelink(candidate: RelinkCandidate, replaceContent: Boolean): RelinkResult =
            RelinkResult.StaleCandidate

        override suspend fun discardRelink(candidate: RelinkCandidate) = candidate.close()

        override suspend fun deleteBook(bookId: BookId): DeleteResult = DeleteResult.Deleted(true)

        override suspend fun markOpened(bookId: BookId, at: Long): Boolean = false

        override suspend fun inspectExternalDocument(uri: ContentUri): ExternalOpenInspection =
            ExternalOpenInspection.NotInLibrary("Документ")

        override suspend fun prepareExternalPreview(uri: ContentUri): ExternalPreviewResult =
            ExternalPreviewResult.Rejected(ImportFailure.UNSUPPORTED_FORMAT)

        companion object {
            val BOOK_ID = BookId("22222222-2222-2222-2222-222222222222")
        }
    }
}
