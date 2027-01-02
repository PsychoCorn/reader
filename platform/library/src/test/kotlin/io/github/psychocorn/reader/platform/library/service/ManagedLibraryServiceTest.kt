package io.github.psychocorn.reader.platform.library.service

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.psychocorn.reader.core.library.model.Bookmark
import io.github.psychocorn.reader.core.library.model.BookmarkId
import io.github.psychocorn.reader.core.library.model.DeleteResult
import io.github.psychocorn.reader.core.library.model.ImportMode
import io.github.psychocorn.reader.core.library.model.ImportResult
import io.github.psychocorn.reader.core.library.model.OpenBookResult
import io.github.psychocorn.reader.core.library.model.RelinkResult
import io.github.psychocorn.reader.core.library.model.SourceBinding
import io.github.psychocorn.reader.core.library.model.SourceUnavailableReason
import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.PositionAnchor
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class ManagedLibraryServiceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun managedImportOpensWithoutOriginalDeletionAndDeletesAllDataWithLease() = runBlocking {
        val harness = LibraryServiceHarness(context)
        try {
            val uri = uriOf("sample.txt")
            val bytes = "Привет, библиотека!\nВторой абзац.".toByteArray()
            harness.gateway.put(uri.value, "sample.txt", bytes)
            val imported = harness.service.importDocument(uri, ImportMode.MANAGED)
            val bookId = (imported as ImportResult.Imported).bookId

            val entry = harness.service.observeLibrary().first().single()
            assertEquals(bookId, entry.book.id)
            assertEquals("sample.txt", entry.book.title)
            assertEquals(DocumentFormat.TXT, entry.document.format)
            assertEquals(sha256Of(bytes), entry.document.sha256)
            assertEquals(bytes.size.toLong(), entry.document.sizeBytes)
            val source = entry.source as SourceBinding.Managed
            assertEquals("objects/${entry.document.id.value}.bin", source.relativePath)
            assertNull(entry.book.lastOpenedAt)
            assertTrue(harness.service.observeLibrary().first().isNotEmpty())

            // Оригинал изменился и исчез — управляемая копия не зависит от него.
            harness.gateway.replaceBytes(uri.value, "испорчено".toByteArray())
            harness.gateway.remove(uri.value)

            val opened = harness.service.openBook(bookId) as OpenBookResult.Ready
            val openedBook = opened.book
            assertEquals(bookId, openedBook.bookId)
            assertEquals(entry.document.id, openedBook.source.descriptor.id)
            assertEquals(DocumentFormat.TXT, openedBook.source.descriptor.format)
            assertEquals("sample.txt", openedBook.source.descriptor.displayName)
            assertArrayEquals(bytes, openedBook.source.file.readBytes())
            assertTrue(openedBook.source.file.canonicalPath.startsWith(harness.root.canonicalPath + File.separator))
            assertNull(openedBook.initialLocator)
            assertEquals(io.github.psychocorn.reader.rendering.api.model.RenderPreferences(), openedBook.preferences)

            val locator = Locator(
                documentId = entry.document.id,
                anchor = PositionAnchor.Flow("test-flow", "s1", "position-1"),
                progression = 0.4,
            )
            harness.readingRepository.save(entry.document.id, locator, 0.4, 1_500)
            val bookmark = Bookmark(
                id = BookmarkId(UUID.randomUUID().toString()),
                documentId = entry.document.id,
                start = locator,
                comment = "важно",
                createdAt = 2_000,
                updatedAt = 2_000,
            )
            harness.bookmarkRepository.add(bookmark)

            harness.now = 2_500
            assertTrue(harness.service.markOpened(bookId, 2_500))
            assertEquals(2_500L, harness.service.observeLibrary().first().single().book.lastOpenedAt)

            // lease удерживает управляемый файл: удаление записи откладывает файл.
            val deleted = harness.service.deleteBook(bookId) as DeleteResult.Deleted
            assertTrue(deleted.existed)
            assertTrue(harness.service.observeLibrary().first().isEmpty())
            assertNull(harness.readingRepository.load(entry.document.id))
            assertTrue(harness.bookmarkRepository.list(entry.document.id).isEmpty())
            assertTrue("Файл удерживается активной lease", openedBook.source.file.isFile)

            openedBook.lease.close()
            openedBook.lease.close()
            harness.service.awaitIdle()
            assertFalse("После закрытия последней lease файл удаляется", openedBook.source.file.exists())
            val second = harness.service.deleteBook(bookId) as DeleteResult.Deleted
            assertFalse(second.existed)
        } finally {
            harness.close()
        }
    }

    @Test
    fun unsupportedCorruptedAndMissingFilesAreRejectedWithoutPartialRecords() = runBlocking {
        val harness = LibraryServiceHarness(context)
        try {
            val unsupported = uriOf("data.bin")
            harness.gateway.put(unsupported.value, "data.bin", "просто текст".toByteArray())
            assertEquals(
                ImportResult.Rejected(io.github.psychocorn.reader.core.library.model.ImportFailure.UNSUPPORTED_FORMAT),
                harness.service.importDocument(unsupported, ImportMode.MANAGED),
            )

            val broken = uriOf("broken.pdf")
            harness.gateway.put(broken.value, "broken.pdf", "это не pdf".toByteArray())
            assertEquals(
                ImportResult.Rejected(io.github.psychocorn.reader.core.library.model.ImportFailure.CORRUPTED),
                harness.service.importDocument(broken, ImportMode.MANAGED),
            )

            val missing = uriOf("missing.txt")
            assertEquals(
                ImportResult.Rejected(io.github.psychocorn.reader.core.library.model.ImportFailure.ACCESS_DENIED),
                harness.service.importDocument(missing, ImportMode.MANAGED),
            )

            assertTrue(harness.service.observeLibrary().first().isEmpty())
            assertTrue(harness.fileStore.listObjectPaths().isEmpty())
            assertTrue(File(harness.root, "tmp").listFiles().orEmpty().isEmpty())
            assertNotNull(harness.gateway.content(unsupported.value))
            assertNotNull(harness.gateway.content(broken.value))
        } finally {
            harness.close()
        }
    }

    @Test
    fun corruptedManagedCopyIsRejectedAndDifferentSupportedContentBecomesNewVersion() = runBlocking {
        val harness = LibraryServiceHarness(context)
        try {
            val originalUri = uriOf("first.txt")
            val oldBytes = "Первый текст".toByteArray()
            harness.gateway.put(originalUri.value, "first.txt", oldBytes)
            val bookId = (harness.service.importDocument(originalUri, ImportMode.MANAGED) as ImportResult.Imported).bookId
            val oldEntry = harness.service.observeLibrary().first().single()
            val oldDocId = oldEntry.document.id
            val oldPath = (oldEntry.source as SourceBinding.Managed).relativePath
            val oldLocator = Locator(oldDocId, PositionAnchor.Flow("test-flow", "s1", "p1"), 0.25)
            harness.readingRepository.save(oldDocId, oldLocator, 0.25, 1_100)
            harness.bookmarkRepository.add(
                Bookmark(
                    id = BookmarkId(UUID.randomUUID().toString()),
                    documentId = oldDocId,
                    start = oldLocator,
                    comment = "старая",
                    createdAt = 1_200,
                    updatedAt = 1_200,
                ),
            )

            // Подмена байтов того же размера не должна открыть старую версию.
            val managedFile = File(harness.root, oldPath)
            managedFile.writeBytes("Второй текст".toByteArray())
            val unavailable = harness.service.openBook(bookId) as OpenBookResult.SourceUnavailable
            assertEquals(SourceUnavailableReason.INTEGRITY_MISMATCH, unavailable.reason)
            assertEquals("first.txt", unavailable.displayName)
            assertEquals(oldDocId, harness.service.observeLibrary().first().single().document.id)

            val newUri = uriOf("second.html")
            val html = "<!DOCTYPE html><html><body><h1>Новая версия</h1></body></html>".toByteArray()
            harness.gateway.put(newUri.value, "second.html", html)
            harness.now = 3_000
            val prepared = harness.service.prepareRelink(bookId, newUri)
            val candidate = (prepared as RelinkResult.ConfirmationRequired).candidate
            assertEquals(oldDocId, candidate.expectedDocumentId)
            assertEquals(DocumentFormat.TXT, candidate.expectedFormat)
            assertEquals(DocumentFormat.HTML, candidate.format)
            assertEquals(sha256Of(html), candidate.candidateSha256)
            assertEquals(oldEntry.book.id, harness.service.observeLibrary().first().single().book.id)
            assertEquals(oldDocId, harness.service.observeLibrary().first().single().document.id)

            val replaced = harness.service.commitRelink(candidate, replaceContent = true) as RelinkResult.ReplacedContent
            assertEquals(bookId, replaced.bookId)
            assertNotEquals(oldDocId, replaced.documentId)
            assertTrue(candidate.isClosed)
            val newEntry = harness.service.observeLibrary().first().single()
            assertEquals(bookId, newEntry.book.id)
            assertEquals("first.txt", newEntry.book.title)
            assertEquals(replaced.documentId, newEntry.document.id)
            assertEquals(DocumentFormat.HTML, newEntry.document.format)
            assertEquals(sha256Of(html), newEntry.document.sha256)
            assertEquals(html.size.toLong(), newEntry.document.sizeBytes)
            assertNotEquals(oldPath, (newEntry.source as SourceBinding.Managed).relativePath)
            assertFalse("Старый управляемый файл удаляется после commit", managedFile.exists())
            assertTrue(File(harness.root, (newEntry.source as SourceBinding.Managed).relativePath).isFile)
            assertNull(harness.readingRepository.load(oldDocId))
            assertTrue(harness.bookmarkRepository.list(oldDocId).isEmpty())
            assertNull(harness.readingRepository.load(replaced.documentId))
            assertTrue(harness.bookmarkRepository.list(replaced.documentId).isEmpty())
            harness.service.awaitIdle()

            val opened = harness.service.openBook(bookId) as OpenBookResult.Ready
            assertEquals(replaced.documentId, opened.book.source.descriptor.id)
            assertEquals(DocumentFormat.HTML, opened.book.source.descriptor.format)
            assertNull("Новая версия не наследует старый Locator", opened.book.initialLocator)
            assertArrayEquals(html, opened.book.source.file.readBytes())
            opened.book.lease.close()
            harness.service.awaitIdle()
        } finally {
            harness.close()
        }
    }

    @Test
    fun sameContentManagedRelinkRestoresCopyAndKeepsDocumentPositionAndBookmarks() = runBlocking {
        val harness = LibraryServiceHarness(context)
        try {
            val firstUri = uriOf("book.txt")
            val bytes = "Один и тот же текст".toByteArray()
            harness.gateway.put(firstUri.value, "book.txt", bytes)
            val bookId = (harness.service.importDocument(firstUri, ImportMode.MANAGED) as ImportResult.Imported).bookId
            val entry = harness.service.observeLibrary().first().single()
            val docId = entry.document.id
            val locator = Locator(docId, PositionAnchor.Flow("test-flow", "s2", "position-7"), 0.7)
            harness.readingRepository.save(docId, locator, 0.7, 1_500)
            val bookmark = Bookmark(
                id = BookmarkId(UUID.randomUUID().toString()),
                documentId = docId,
                start = locator,
                comment = "сохранить",
                createdAt = 1_600,
                updatedAt = 1_600,
            )
            harness.bookmarkRepository.add(bookmark)

            val relativePath = (entry.source as SourceBinding.Managed).relativePath
            assertTrue(harness.fileStore.deleteObject(relativePath))
            assertEquals(
                SourceUnavailableReason.NOT_FOUND,
                (harness.service.openBook(bookId) as OpenBookResult.SourceUnavailable).reason,
            )

            val renamedUri = uriOf("renamed.md")
            harness.gateway.put(renamedUri.value, "renamed.md", bytes)
            val result = harness.service.prepareRelink(bookId, renamedUri)
            assertEquals(RelinkResult.RelinkedSameContent(bookId), result)

            val restored = harness.service.observeLibrary().first().single()
            assertEquals(docId, restored.document.id)
            assertEquals(DocumentFormat.TXT, restored.document.format)
            assertEquals("renamed.md", restored.source.displayName)
            assertEquals(relativePath, (restored.source as SourceBinding.Managed).relativePath)
            assertTrue(File(harness.root, relativePath).isFile)
            assertEquals(locator, harness.readingRepository.load(docId)?.locator)
            assertEquals(listOf(bookmark), harness.bookmarkRepository.list(docId))
            assertNull(harness.gateway.content(renamedUri.value)?.let { harness.gateway.released.firstOrNull() })

            val opened = harness.service.openBook(bookId) as OpenBookResult.Ready
            assertEquals(locator, opened.book.initialLocator)
            assertArrayEquals(bytes, opened.book.source.file.readBytes())
            opened.book.lease.close()
            harness.service.awaitIdle()
        } finally {
            harness.close()
        }
    }

    @Test
    fun activeLeaseDefersBothDeletionAndReplacementOfManagedObjects() = runBlocking {
        val harness = LibraryServiceHarness(context)
        try {
            val firstUri = uriOf("lease-delete.txt")
            harness.gateway.put(firstUri.value, "lease-delete.txt", "Удалить".toByteArray())
            val firstBook = (harness.service.importDocument(firstUri, ImportMode.MANAGED) as ImportResult.Imported).bookId
            val firstOpened = (harness.service.openBook(firstBook) as OpenBookResult.Ready).book
            val firstFile = firstOpened.source.file
            assertEquals(DeleteResult.Deleted(true), harness.service.deleteBook(firstBook))
            assertTrue("Файл с активной lease ещё не удалён", firstFile.isFile)
            assertTrue(harness.service.observeLibrary().first().isEmpty())
            firstOpened.lease.close()
            harness.service.awaitIdle()
            assertFalse(firstFile.exists())

            val secondUri = uriOf("lease-replace.txt")
            val oldBytes = "Старое содержимое".toByteArray()
            harness.gateway.put(secondUri.value, "lease-replace.txt", oldBytes)
            val secondBook = (harness.service.importDocument(secondUri, ImportMode.MANAGED) as ImportResult.Imported).bookId
            val oldOpened = (harness.service.openBook(secondBook) as OpenBookResult.Ready).book
            val oldFile = oldOpened.source.file
            val newUri = uriOf("new-version.txt")
            val newBytes = "Новое содержимое".toByteArray()
            harness.gateway.put(newUri.value, "new-version.txt", newBytes)
            val candidate = (harness.service.prepareRelink(secondBook, newUri) as RelinkResult.ConfirmationRequired).candidate
            val replaced = harness.service.commitRelink(candidate, true) as RelinkResult.ReplacedContent
            assertTrue("Старый объект ещё удерживается", oldFile.isFile)
            val newEntry = harness.service.observeLibrary().first().single()
            val newFile = File(harness.root, (newEntry.source as SourceBinding.Managed).relativePath)
            assertTrue(newFile.isFile)
            assertNotEquals(oldFile.canonicalPath, newFile.canonicalPath)

            val newOpened = (harness.service.openBook(secondBook) as OpenBookResult.Ready).book
            assertEquals(replaced.documentId, newOpened.source.descriptor.id)
            assertNull(newOpened.initialLocator)
            assertArrayEquals(newBytes, newOpened.source.file.readBytes())

            oldOpened.lease.close()
            harness.service.awaitIdle()
            assertFalse("Старый файл удаляется после освобождения старой lease", oldFile.exists())
            assertTrue("Новый файл не должен пострадать", newFile.isFile)
            newOpened.lease.close()
            harness.service.awaitIdle()
            assertTrue(newFile.isFile)
        } finally {
            harness.close()
        }
    }

    @Test
    fun staleCandidateCannotOverwriteNewerVersionOrDeletedBook() = runBlocking {
        val harness = LibraryServiceHarness(context)
        try {
            val uriA = uriOf("a.txt")
            harness.gateway.put(uriA.value, "a.txt", "Версия A".toByteArray())
            val bookId = (harness.service.importDocument(uriA, ImportMode.MANAGED) as ImportResult.Imported).bookId
            val uriB = uriOf("b.txt")
            harness.gateway.put(uriB.value, "b.txt", "Версия B".toByteArray())
            val uriC = uriOf("c.txt")
            harness.gateway.put(uriC.value, "c.txt", "Версия C".toByteArray())

            val oldCandidate = (harness.service.prepareRelink(bookId, uriB) as RelinkResult.ConfirmationRequired).candidate
            val newCandidate = (harness.service.prepareRelink(bookId, uriC) as RelinkResult.ConfirmationRequired).candidate
            val replaced = harness.service.commitRelink(newCandidate, true) as RelinkResult.ReplacedContent
            val stale = harness.service.commitRelink(oldCandidate, true)
            assertEquals(RelinkResult.StaleCandidate, stale)
            assertTrue(oldCandidate.isClosed)
            val entry = harness.service.observeLibrary().first().single()
            assertEquals(replaced.documentId, entry.document.id)
            assertEquals(sha256Of("Версия C".toByteArray()), entry.document.sha256)

            val uriD = uriOf("d.txt")
            harness.gateway.put(uriD.value, "d.txt", "Версия D".toByteArray())
            val secondBook = (harness.service.importDocument(uriD, ImportMode.MANAGED) as ImportResult.Imported).bookId
            val uriE = uriOf("e.txt")
            harness.gateway.put(uriE.value, "e.txt", "Версия E".toByteArray())
            val deletedCandidate = (harness.service.prepareRelink(secondBook, uriE) as RelinkResult.ConfirmationRequired).candidate
            assertEquals(DeleteResult.Deleted(true), harness.service.deleteBook(secondBook))
            assertEquals(RelinkResult.StaleCandidate, harness.service.commitRelink(deletedCandidate, true))
            assertTrue(deletedCandidate.isClosed)
            assertEquals(1, harness.service.observeLibrary().first().size)
            harness.service.awaitIdle()
            assertTrue(File(harness.root, "tmp").listFiles().orEmpty().isEmpty())
        } finally {
            harness.close()
        }
    }

    @Test
    fun cancelAndDiscardCandidateDoNotChangeRecord() = runBlocking {
        val harness = LibraryServiceHarness(context)
        try {
            val original = uriOf("cancel.txt")
            harness.gateway.put(original.value, "cancel.txt", "Исходный".toByteArray())
            val bookId = (harness.service.importDocument(original, ImportMode.MANAGED) as ImportResult.Imported).bookId
            val before = harness.service.observeLibrary().first().single()
            val newUri = uriOf("other.txt")
            harness.gateway.put(newUri.value, "other.txt", "Другой".toByteArray())
            val first = (harness.service.prepareRelink(bookId, newUri) as RelinkResult.ConfirmationRequired).candidate
            val cancelResult = harness.service.commitRelink(first, replaceContent = false)
            assertEquals(RelinkResult.Rejected(io.github.psychocorn.reader.core.library.model.RelinkFailure.CANCELLED), cancelResult)
            assertTrue(first.isClosed)
            assertEquals(before, harness.service.observeLibrary().first().single())

            val second = (harness.service.prepareRelink(bookId, newUri) as RelinkResult.ConfirmationRequired).candidate
            harness.service.discardRelink(second)
            assertTrue(second.isClosed)
            assertEquals(before, harness.service.observeLibrary().first().single())
            assertTrue(File(harness.root, "tmp").listFiles().orEmpty().isEmpty())
            assertEquals(
                RelinkResult.Rejected(io.github.psychocorn.reader.core.library.model.RelinkFailure.UNKNOWN_BOOK),
                harness.service.prepareRelink(io.github.psychocorn.reader.core.library.model.BookId(UUID.randomUUID().toString()), newUri),
            )
        } finally {
            harness.close()
        }
    }
}
