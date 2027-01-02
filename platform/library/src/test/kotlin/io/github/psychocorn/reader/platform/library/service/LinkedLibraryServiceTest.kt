package io.github.psychocorn.reader.platform.library.service

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.psychocorn.reader.core.library.model.Bookmark
import io.github.psychocorn.reader.core.library.model.BookmarkId
import io.github.psychocorn.reader.core.library.model.DeleteResult
import io.github.psychocorn.reader.core.library.model.ImportFailure
import io.github.psychocorn.reader.core.library.model.ImportMode
import io.github.psychocorn.reader.core.library.model.ImportResult
import io.github.psychocorn.reader.core.library.model.OpenBookResult
import io.github.psychocorn.reader.core.library.model.RelinkFailure
import io.github.psychocorn.reader.core.library.model.RelinkResult
import io.github.psychocorn.reader.core.library.model.SourceBinding
import io.github.psychocorn.reader.core.library.model.SourceUnavailableReason
import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.PositionAnchor
import io.github.psychocorn.reader.rendering.api.model.ReaderTheme
import io.github.psychocorn.reader.rendering.api.model.RenderPreferences
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class LinkedLibraryServiceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun linkedImportRequiresPersistablePermissionAndOpenCopiesToCache() = runBlocking {
        val harness = LibraryServiceHarness(context)
        try {
            val uri = uriOf("linked.txt")
            val bytes = "Связанный файл".toByteArray()
            harness.gateway.put(uri.value, "linked.txt", bytes)
            harness.gateway.persistableSupported = false
            assertEquals(
                ImportResult.Rejected(ImportFailure.ACCESS_DENIED),
                harness.service.importDocument(uri, ImportMode.LINKED),
            )
            assertTrue(harness.service.observeLibrary().first().isEmpty())
            assertTrue(harness.gateway.permissions.isEmpty())
            assertTrue(harness.fileStore.listObjectPaths().isEmpty())
            assertTrue(File(harness.root, "tmp").listFiles().orEmpty().isEmpty())

            harness.gateway.persistableSupported = true
            val bookId = (harness.service.importDocument(uri, ImportMode.LINKED) as ImportResult.Imported).bookId
            val entry = harness.service.observeLibrary().first().single()
            val source = entry.source as SourceBinding.Linked
            assertEquals(uri, source.contentUri)
            assertEquals("linked.txt", source.displayName)
            assertTrue(uri.value in harness.gateway.permissions)
            assertTrue(harness.fileStore.listObjectPaths().isEmpty())
            assertTrue(File(harness.root, "tmp").listFiles().orEmpty().isEmpty())

            val opened = harness.service.openBook(bookId) as OpenBookResult.Ready
            val sessionFile = opened.book.source.file
            assertArrayEquals(bytes, sessionFile.readBytes())
            assertTrue(sessionFile.canonicalPath.startsWith(harness.cacheDirectory.canonicalPath + File.separator))
            assertNotEquals("Внешний файл не используется как сеансовый", harness.gateway.content(uri.value)?.size, null)
            opened.book.lease.close()
            harness.service.awaitIdle()
            assertFalse("Сеансовая копия удалена после lease", sessionFile.exists())
            assertTrue("Разрешение записи не освобождается при закрытии сеанса", uri.value in harness.gateway.permissions)
            assertArrayEquals("Внешний файл не тронут", bytes, harness.gateway.content(uri.value))
        } finally {
            harness.close()
        }
    }

    @Test
    fun movedLinkedFileRelinksSameContentKeepingPositionBookmarksAndPreferences() = runBlocking {
        val harness = LibraryServiceHarness(context)
        try {
            val oldUri = uriOf("old-link.txt")
            val bytes = "Тот же самый текст".toByteArray()
            harness.gateway.put(oldUri.value, "old-link.txt", bytes)
            val bookId = (harness.service.importDocument(oldUri, ImportMode.LINKED) as ImportResult.Imported).bookId
            val entry = harness.service.observeLibrary().first().single()
            val docId = entry.document.id

            val preferences = RenderPreferences(
                textScale = 1.3f,
                theme = ReaderTheme.DARK,
                fontFamily = "serif",
                lineHeight = 1.8f,
                margins = 24f,
            )
            harness.preferencesRepository.save(preferences)
            val locator = Locator(docId, PositionAnchor.Flow("test-flow", "sec-3", "pos-42"), 0.5)
            harness.readingRepository.save(docId, locator, 0.5, 1_400)
            val bookmark = Bookmark(
                id = BookmarkId(UUID.randomUUID().toString()),
                documentId = docId,
                start = locator,
                comment = "вернуться",
                createdAt = 1_500,
                updatedAt = 1_500,
            )
            harness.bookmarkRepository.add(bookmark)

            // Пользователь переместил/переименовал файл: старый URI больше не читается.
            harness.gateway.remove(oldUri.value)
            val unavailable = harness.service.openBook(bookId) as OpenBookResult.SourceUnavailable
            assertEquals(SourceUnavailableReason.NOT_FOUND, unavailable.reason)
            assertEquals("old-link.txt", unavailable.displayName)
            assertEquals("Пока источник недоступен, запись, позиция и закладки целы", docId, harness.service.observeLibrary().first().single().document.id)
            assertEquals(locator, harness.readingRepository.load(docId)?.locator)
            assertEquals(listOf(bookmark), harness.bookmarkRepository.list(docId))

            val newUri = uriOf("moved-renamed.txt")
            harness.gateway.put(newUri.value, "moved-renamed.txt", bytes)
            val result = harness.service.prepareRelink(bookId, newUri)
            assertEquals(RelinkResult.RelinkedSameContent(bookId), result)
            val updated = harness.service.observeLibrary().first().single()
            assertEquals(docId, updated.document.id)
            assertEquals(DocumentFormat.TXT, updated.document.format)
            val source = updated.source as SourceBinding.Linked
            assertEquals(newUri, source.contentUri)
            assertEquals("moved-renamed.txt", source.displayName)
            assertFalse("Старый URI больше не referenced — разрешение освобождено", oldUri.value in harness.gateway.permissions)
            assertTrue(newUri.value in harness.gateway.permissions)
            assertEquals(locator, harness.readingRepository.load(docId)?.locator)
            assertEquals(listOf(bookmark), harness.bookmarkRepository.list(docId))
            assertArrayEquals(bytes, harness.gateway.content(newUri.value))

            val opened = harness.service.openBook(bookId) as OpenBookResult.Ready
            assertEquals(locator, opened.book.initialLocator)
            assertEquals(preferences, opened.book.preferences)
            assertArrayEquals(bytes, opened.book.source.file.readBytes())
            opened.book.lease.close()
            harness.service.awaitIdle()
        } finally {
            harness.close()
        }
    }

    @Test
    fun revokedPermissionGivesAccessLostAndSameUriRelinkDoesNotReleaseFreshGrant() = runBlocking {
        val harness = LibraryServiceHarness(context)
        try {
            val uri = uriOf("revoked.txt")
            val bytes = "Доступ восстановим".toByteArray()
            harness.gateway.put(uri.value, "revoked.txt", bytes)
            val bookId = (harness.service.importDocument(uri, ImportMode.LINKED) as ImportResult.Imported).bookId
            val docId = harness.service.observeLibrary().first().single().document.id

            harness.gateway.revoke(uri.value)
            val lost = harness.service.openBook(bookId) as OpenBookResult.SourceUnavailable
            assertEquals(SourceUnavailableReason.ACCESS_LOST, lost.reason)
            assertEquals(docId, harness.service.observeLibrary().first().single().document.id)

            // Тот же URI после потери разрешения: takePersistableUriPermission заново.
            val relink = harness.service.prepareRelink(bookId, uri)
            assertEquals(RelinkResult.RelinkedSameContent(bookId), relink)
            assertTrue("Свежее разрешение не должно освобождаться как старое", uri.value in harness.gateway.permissions)
            assertFalse(uri.value in harness.gateway.released)
            assertEquals(docId, harness.service.observeLibrary().first().single().document.id)

            val opened = harness.service.openBook(bookId) as OpenBookResult.Ready
            assertArrayEquals(bytes, opened.book.source.file.readBytes())
            opened.book.lease.close()
            harness.service.awaitIdle()
        } finally {
            harness.close()
        }
    }

    @Test
    fun changedLinkedContentIsDetectedRelinkRequiresConfirmationAndResetsOldVersion() = runBlocking {
        val harness = LibraryServiceHarness(context)
        try {
            val uri = uriOf("changing.txt")
            val oldBytes = "Старая связанная версия".toByteArray()
            harness.gateway.put(uri.value, "changing.txt", oldBytes)
            val bookId = (harness.service.importDocument(uri, ImportMode.LINKED) as ImportResult.Imported).bookId
            val oldEntry = harness.service.observeLibrary().first().single()
            val oldDocId = oldEntry.document.id
            val oldLocator = Locator(oldDocId, PositionAnchor.Flow("test-flow", "s1", "p1"), 0.33)
            harness.readingRepository.save(oldDocId, oldLocator, 0.33, 1_500)
            harness.bookmarkRepository.add(
                Bookmark(
                    id = BookmarkId(UUID.randomUUID().toString()),
                    documentId = oldDocId,
                    start = oldLocator,
                    comment = "исчезнет",
                    createdAt = 1_600,
                    updatedAt = 1_600,
                ),
            )

            val newBytes = "Новая связанная версия".toByteArray()
            harness.gateway.replaceBytes(uri.value, newBytes)
            val changed = harness.service.openBook(bookId)
            assertEquals(
                OpenBookResult.ContentChanged(bookId, "changing.txt"),
                changed,
            )
            assertTrue(
                "Несовпавшая временная копия не должна оставаться в кэше",
                harness.cacheDirectory.listFiles().orEmpty().isEmpty(),
            )
            assertEquals(oldDocId, harness.service.observeLibrary().first().single().document.id)
            assertEquals(oldLocator, harness.readingRepository.load(oldDocId)?.locator)
            assertEquals(1, harness.bookmarkRepository.list(oldDocId).size)

            val prepared = harness.service.prepareRelink(bookId, uri)
            val candidate = (prepared as RelinkResult.ConfirmationRequired).candidate
            assertEquals(oldDocId, candidate.expectedDocumentId)
            assertEquals(oldEntry.document.sha256, candidate.expectedSha256)
            assertEquals(sha256Of(newBytes), candidate.candidateSha256)
            assertEquals(DocumentFormat.TXT, candidate.format)
            // До подтверждения запись не меняется.
            assertEquals(oldDocId, harness.service.observeLibrary().first().single().document.id)
            assertEquals(1, harness.bookmarkRepository.list(oldDocId).size)

            val cancelled = harness.service.commitRelink(candidate, replaceContent = false)
            assertEquals(RelinkResult.Rejected(RelinkFailure.CANCELLED), cancelled)
            assertTrue(candidate.isClosed)
            assertEquals(oldDocId, harness.service.observeLibrary().first().single().document.id)
            assertEquals(oldLocator, harness.readingRepository.load(oldDocId)?.locator)
            assertEquals(1, harness.bookmarkRepository.list(oldDocId).size)

            val second = (harness.service.prepareRelink(bookId, uri) as RelinkResult.ConfirmationRequired).candidate
            val replaced = harness.service.commitRelink(second, replaceContent = true) as RelinkResult.ReplacedContent
            assertEquals(bookId, replaced.bookId)
            assertNotEquals(oldDocId, replaced.documentId)
            assertTrue(second.isClosed)
            val newEntry = harness.service.observeLibrary().first().single()
            assertEquals(replaced.documentId, newEntry.document.id)
            assertEquals(sha256Of(newBytes), newEntry.document.sha256)
            assertEquals(newBytes.size.toLong(), newEntry.document.sizeBytes)
            assertEquals(uri, (newEntry.source as SourceBinding.Linked).contentUri)
            assertNull(harness.readingRepository.load(oldDocId))
            assertTrue(harness.bookmarkRepository.list(oldDocId).isEmpty())
            assertNull(harness.readingRepository.load(replaced.documentId))
            assertTrue(harness.bookmarkRepository.list(replaced.documentId).isEmpty())
            assertTrue("Тот же URI остаётся связанным и его разрешение не отзывается", uri.value in harness.gateway.permissions)
            assertTrue(uri.value !in harness.gateway.released)
            assertArrayEquals(newBytes, harness.gateway.content(uri.value))
            harness.service.awaitIdle()

            val opened = harness.service.openBook(bookId) as OpenBookResult.Ready
            assertNull(opened.book.initialLocator)
            assertEquals(replaced.documentId, opened.book.source.descriptor.id)
            assertArrayEquals(newBytes, opened.book.source.file.readBytes())
            opened.book.lease.close()
            harness.service.awaitIdle()
        } finally {
            harness.close()
        }
    }

    @Test
    fun deleteReleasesLinkedPermissionOnlyForLastReferenceAndNeverDeletesExternalFile() = runBlocking {
        val harness = LibraryServiceHarness(context)
        try {
            val uri = uriOf("shared.txt")
            val bytes = "Общий внешний файл".toByteArray()
            harness.gateway.put(uri.value, "shared.txt", bytes)
            val firstBook = (harness.service.importDocument(uri, ImportMode.LINKED) as ImportResult.Imported).bookId
            val secondBook = (harness.service.importDocument(uri, ImportMode.LINKED) as ImportResult.Imported).bookId
            assertEquals(2, harness.service.observeLibrary().first().size)
            assertTrue(uri.value in harness.gateway.permissions)

            assertEquals(DeleteResult.Deleted(true), harness.service.deleteBook(firstBook))
            assertTrue("Пока вторая книга ссылается на URI, разрешение сохраняется", uri.value in harness.gateway.permissions)
            assertArrayEquals("Внешний файл не удаляется", bytes, harness.gateway.content(uri.value))

            assertEquals(DeleteResult.Deleted(true), harness.service.deleteBook(secondBook))
            assertFalse("После удаления последней ссылки разрешение освобождается", uri.value in harness.gateway.permissions)
            assertArrayEquals("Внешний файл не удаляется и после удаления последней книги", bytes, harness.gateway.content(uri.value))
            assertEquals(DeleteResult.Deleted(false), harness.service.deleteBook(secondBook))
            assertTrue(harness.service.observeLibrary().first().isEmpty())
        } finally {
            harness.close()
        }
    }

    @Test
    fun relinkDoesNotReleaseOldUriStillReferencedByAnotherBook() = runBlocking {
        val harness = LibraryServiceHarness(context)
        try {
            val shared = uriOf("shared-old.txt")
            val bytes = "Общие байты".toByteArray()
            harness.gateway.put(shared.value, "shared-old.txt", bytes)
            val bookA = (harness.service.importDocument(shared, ImportMode.LINKED) as ImportResult.Imported).bookId
            val bookB = (harness.service.importDocument(shared, ImportMode.LINKED) as ImportResult.Imported).bookId
            val newUri = uriOf("moved-b.txt")
            harness.gateway.put(newUri.value, "moved-b.txt", bytes)
            assertEquals(RelinkResult.RelinkedSameContent(bookB), harness.service.prepareRelink(bookB, newUri))
            assertTrue("Старый URI ещё использует книга A", shared.value in harness.gateway.permissions)
            assertTrue(newUri.value in harness.gateway.permissions)
            val entries = harness.service.observeLibrary().first().associateBy { it.book.id }
            assertEquals(shared, (entries.getValue(bookA).source as SourceBinding.Linked).contentUri)
            assertEquals(newUri, (entries.getValue(bookB).source as SourceBinding.Linked).contentUri)
            assertEquals(DeleteResult.Deleted(true), harness.service.deleteBook(bookA))
            assertFalse("Теперь старый URI не referenced", shared.value in harness.gateway.permissions)
            assertTrue(newUri.value in harness.gateway.permissions)
        } finally {
            harness.close()
        }
    }

    @Test
    fun linkedRelinkRejectsUnsupportedOrCorruptedCandidateWithoutChangingRecord() = runBlocking {
        val harness = LibraryServiceHarness(context)
        try {
            val uri = uriOf("valid.txt")
            harness.gateway.put(uri.value, "valid.txt", "Валидный".toByteArray())
            val bookId = (harness.service.importDocument(uri, ImportMode.LINKED) as ImportResult.Imported).bookId
            val before = harness.service.observeLibrary().first().single()

            val unsupported = uriOf("bad.bin")
            harness.gateway.put(unsupported.value, "bad.bin", "неизвестный формат".toByteArray())
            assertEquals(
                RelinkResult.Rejected(RelinkFailure.UNSUPPORTED_FORMAT),
                harness.service.prepareRelink(bookId, unsupported),
            )
            val broken = uriOf("broken.pdf")
            harness.gateway.put(broken.value, "broken.pdf", "не pdf".toByteArray())
            assertEquals(
                RelinkResult.Rejected(RelinkFailure.CORRUPTED),
                harness.service.prepareRelink(bookId, broken),
            )
            val missing = uriOf("missing.txt")
            assertEquals(
                RelinkResult.Rejected(RelinkFailure.ACCESS_DENIED),
                harness.service.prepareRelink(bookId, missing),
            )
            assertEquals(before, harness.service.observeLibrary().first().single())
            assertTrue(File(harness.root, "tmp").listFiles().orEmpty().isEmpty())
            assertTrue(unsupported.value !in harness.gateway.permissions)
            assertTrue(broken.value !in harness.gateway.permissions)

            // Для другой версии сохранение разрешения происходит только в commit.
            val newUri = uriOf("new-version.txt")
            harness.gateway.put(newUri.value, "new-version.txt", "Другая версия".toByteArray())
            val candidate = (harness.service.prepareRelink(bookId, newUri) as RelinkResult.ConfirmationRequired).candidate
            assertTrue("prepareRelink не запрашивает разрешение заранее", newUri.value !in harness.gateway.permissions)
            assertTrue(newUri.value in harness.gateway.released || newUri.value !in harness.gateway.permissions)
            harness.service.discardRelink(candidate)
            assertTrue(newUri.value !in harness.gateway.permissions)
            assertEquals(before, harness.service.observeLibrary().first().single())
        } finally {
            harness.close()
        }
    }
}
