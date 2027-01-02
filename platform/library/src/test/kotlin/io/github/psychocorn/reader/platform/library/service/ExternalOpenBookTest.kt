package io.github.psychocorn.reader.platform.library.service

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.psychocorn.reader.core.library.model.BookId
import io.github.psychocorn.reader.core.library.model.ExternalOpenInspection
import io.github.psychocorn.reader.core.library.model.ImportMode
import io.github.psychocorn.reader.core.library.model.ImportResult
import io.github.psychocorn.reader.core.library.model.OpenBookResult
import io.github.psychocorn.reader.core.library.model.SourceBinding
import io.github.psychocorn.reader.core.library.model.SourceUnavailableReason
import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.PositionAnchor
import io.github.psychocorn.reader.rendering.api.model.ReaderTheme
import io.github.psychocorn.reader.rendering.api.model.RenderPreferences
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Открытие записи по внешнему URI (ревью #4): переехавший LINKED-файл,
 * найденный по SHA-256, открывается под существующим DocumentId с сохранёнными
 * позицией/настройками; БД и старый URI не меняются, сессионная копия
 * удаляется по lease/отмене. Изменившийся входящий файл не открывается.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class ExternalOpenBookTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun movedLinkedFileOpensUnderExistingDocumentIdWithSavedState() = runBlocking {
        val harness = LibraryServiceHarness(context)
        try {
            val oldUri = uriOf("moved-old.txt")
            val bytes = "Та же самая связанная книга".toByteArray()
            harness.gateway.put(oldUri.value, "moved-old.txt", bytes)
            val bookId = (harness.service.importDocument(oldUri, ImportMode.LINKED) as ImportResult.Imported).bookId
            val docId = harness.service.observeLibrary().first().single().document.id
            val (locator, preferences) = savedState(harness, docId)
            val entry = harness.service.observeLibrary().first().single()
            val permissionsBefore = harness.gateway.permissions.toSet()

            harness.gateway.remove(oldUri.value)
            val newUri = uriOf("moved-new.txt")
            harness.gateway.put(newUri.value, "moved-new.txt", bytes)

            // Сценарий открытия из другого приложения: запись узнаётся по SHA-256.
            assertEquals(ExternalOpenInspection.InLibrary(bookId), harness.service.inspectExternalDocument(newUri))

            val opened = harness.service.openExternalBook(bookId, newUri) as OpenBookResult.Ready
            val book = opened.book
            assertEquals(bookId, book.bookId)
            assertEquals(entry.book.title, book.title)
            assertEquals(docId, book.source.descriptor.id)
            assertEquals(entry.source.displayName, book.source.descriptor.displayName)
            assertEquals(DocumentFormat.TXT, book.source.descriptor.format)
            assertEquals(entry.document.sizeBytes, book.source.descriptor.sizeBytes)
            assertEquals(newUri, book.originUri)
            assertEquals(locator, book.initialLocator)
            assertEquals(preferences, book.preferences)
            assertArrayEquals(bytes, book.source.file.readBytes())
            assertTrue(
                book.source.file.canonicalPath.startsWith(
                    harness.cacheDirectory.canonicalPath + File.separator,
                ),
            )
            assertEquals(Uri.fromFile(book.source.file), book.source.uri)
            assertTrue("Сессионная копия создана", book.source.file.isFile)
            assertTrue("tmp пуст", File(harness.root, "tmp").listFiles().orEmpty().isEmpty())

            // БД и сохранённое состояние не меняются; старый URI остаётся в записи.
            val after = harness.service.observeLibrary().first().single()
            assertEquals(entry, after)
            assertEquals(oldUri, (after.source as SourceBinding.Linked).contentUri)
            assertEquals(locator, harness.readingRepository.load(docId)?.locator)
            assertEquals(preferences, harness.preferencesRepository.load())
            assertEquals(permissionsBefore, harness.gateway.permissions.toSet())
            assertTrue(
                "Входящий URI не получает persistable-разрешение",
                newUri.value !in harness.gateway.permissions,
            )

            // lease удаляет только сессионную копию.
            book.lease.close()
            book.lease.close()
            harness.service.awaitIdle()
            assertFalse(book.source.file.exists())
            assertFalse(book.source.file.parentFile!!.exists())
            assertTrue(harness.cacheDirectory.listFiles().orEmpty().isEmpty())

            // Старый URI остался в БД: штатное открытие всё ещё показывает проблему.
            val standard = harness.service.openBook(bookId) as OpenBookResult.SourceUnavailable
            assertEquals(SourceUnavailableReason.NOT_FOUND, standard.reason)
            assertEquals("moved-old.txt", standard.displayName)
            harness.service.awaitIdle()
        } finally {
            harness.close()
        }
    }

    @Test
    fun validOldSourceOpensNormallyAndIncomingUriIsNotRead() = runBlocking {
        val harness = LibraryServiceHarness(context)
        try {
            val oldUri = uriOf("valid-old.txt")
            val oldBytes = "Актуальная связанная версия".toByteArray()
            harness.gateway.put(oldUri.value, "valid-old.txt", oldBytes)
            val bookId = (harness.service.importDocument(oldUri, ImportMode.LINKED) as ImportResult.Imported).bookId
            val docId = harness.service.observeLibrary().first().single().document.id
            val (locator, preferences) = savedState(harness, docId)
            val entry = harness.service.observeLibrary().first().single()

            val incomingUri = uriOf("incoming-other.txt")
            harness.gateway.put(incomingUri.value, "incoming-other.txt", "Чужой контент".toByteArray())
            val openedUris = mutableListOf<String>()
            harness.gateway.beforeOpen = { openedUris += it.value }

            val opened = harness.service.openExternalBook(bookId, incomingUri) as OpenBookResult.Ready
            val book = opened.book
            assertEquals(docId, book.source.descriptor.id)
            assertEquals(oldUri, book.originUri)
            assertArrayEquals(oldBytes, book.source.file.readBytes())
            assertEquals(locator, book.initialLocator)
            assertEquals(preferences, book.preferences)
            assertEquals(
                "Входящий URI не читается, если запись открылась штатно",
                listOf(oldUri.value),
                openedUris,
            )
            assertEquals(entry, harness.service.observeLibrary().first().single())
            assertTrue(incomingUri.value !in harness.gateway.permissions)

            book.lease.close()
            harness.service.awaitIdle()
            assertFalse(book.source.file.exists())
            assertTrue(harness.cacheDirectory.listFiles().orEmpty().isEmpty())
        } finally {
            harness.close()
        }
    }

    @Test
    fun changedOldSourceWithDifferentIncomingReturnsContentChangedWithoutLeavingFiles() = runBlocking {
        val harness = LibraryServiceHarness(context)
        try {
            val oldUri = uriOf("changed-old.txt")
            val original = "Исходная версия".toByteArray()
            harness.gateway.put(oldUri.value, "changed-old.txt", original)
            val bookId = (harness.service.importDocument(oldUri, ImportMode.LINKED) as ImportResult.Imported).bookId
            val docId = harness.service.observeLibrary().first().single().document.id
            savedState(harness, docId)
            val entry = harness.service.observeLibrary().first().single()
            val permissionsBefore = harness.gateway.permissions.toSet()

            val changedBytes = "Старый файл изменён".toByteArray()
            harness.gateway.replaceBytes(oldUri.value, changedBytes)
            val incomingUri = uriOf("incoming-different.txt")
            harness.gateway.put(incomingUri.value, "incoming-different.txt", "Другой входящий файл".toByteArray())

            val result = harness.service.openExternalBook(bookId, incomingUri)
            assertEquals(OpenBookResult.ContentChanged(bookId, "changed-old.txt"), result)
            assertTrue("Сессионные каталоги очищены", harness.cacheDirectory.listFiles().orEmpty().isEmpty())
            assertTrue("tmp очищен", File(harness.root, "tmp").listFiles().orEmpty().isEmpty())
            assertEquals(entry, harness.service.observeLibrary().first().single())
            assertEquals(permissionsBefore, harness.gateway.permissions.toSet())
            assertTrue(incomingUri.value !in harness.gateway.permissions)
            assertArrayEquals("Файл по старому URI не тронут", changedBytes, harness.gateway.content(oldUri.value))

            // Нечитаемый/отсутствующий входящий файл тоже даёт исходный результат.
            harness.gateway.remove(incomingUri.value)
            assertEquals(
                OpenBookResult.ContentChanged(bookId, "changed-old.txt"),
                harness.service.openExternalBook(bookId, incomingUri),
            )
            assertTrue(harness.cacheDirectory.listFiles().orEmpty().isEmpty())
            assertTrue(File(harness.root, "tmp").listFiles().orEmpty().isEmpty())
            assertEquals(entry, harness.service.observeLibrary().first().single())
        } finally {
            harness.close()
        }
    }

    @Test
    fun contentChangedOldSourceOpensMatchingIncomingUnderExistingDocumentAndKeepsRecord() = runBlocking {
        val harness = LibraryServiceHarness(context)
        try {
            val oldUri = uriOf("changed-old-match.txt")
            val original = "Версия, сохранённая в библиотеке".toByteArray()
            harness.gateway.put(oldUri.value, "changed-old-match.txt", original)
            val bookId = (harness.service.importDocument(oldUri, ImportMode.LINKED) as ImportResult.Imported).bookId
            val docId = harness.service.observeLibrary().first().single().document.id
            val (locator, preferences) = savedState(harness, docId)
            val entry = harness.service.observeLibrary().first().single()

            harness.gateway.replaceBytes(oldUri.value, "Файл по старому URI испорчен".toByteArray())
            val newUri = uriOf("incoming-original.txt")
            harness.gateway.put(newUri.value, "incoming-original.txt", original)

            val opened = harness.service.openExternalBook(bookId, newUri) as OpenBookResult.Ready
            assertEquals(docId, opened.book.source.descriptor.id)
            assertEquals(newUri, opened.book.originUri)
            assertArrayEquals(original, opened.book.source.file.readBytes())
            assertEquals(locator, opened.book.initialLocator)
            assertEquals(preferences, opened.book.preferences)
            assertEquals("Запись не меняется до relink", entry, harness.service.observeLibrary().first().single())
            val stored = harness.service.observeLibrary().first().single().source as SourceBinding.Linked
            assertEquals(oldUri, stored.contentUri)
            assertTrue(newUri.value !in harness.gateway.permissions)

            opened.book.lease.close()
            harness.service.awaitIdle()
            assertTrue(harness.cacheDirectory.listFiles().orEmpty().isEmpty())
            // Старый URI остался привязан — штатное открытие всё ещё видит изменение.
            assertEquals(
                OpenBookResult.ContentChanged(bookId, "changed-old-match.txt"),
                harness.service.openBook(bookId),
            )
            harness.service.awaitIdle()
            assertTrue(harness.cacheDirectory.listFiles().orEmpty().isEmpty())
        } finally {
            harness.close()
        }
    }

    @Test
    fun cancelledExternalOpenCleansSessionDirectoryAndTmp() = runBlocking {
        val harness = LibraryServiceHarness(context)
        try {
            val oldUri = uriOf("cancel-ext-old.txt")
            val bytes = "Текст для отмены внешнего открытия".toByteArray()
            harness.gateway.put(oldUri.value, "cancel-ext-old.txt", bytes)
            val bookId = (harness.service.importDocument(oldUri, ImportMode.LINKED) as ImportResult.Imported).bookId
            val docId = harness.service.observeLibrary().first().single().document.id
            val (locator, _) = savedState(harness, docId)
            val entry = harness.service.observeLibrary().first().single()
            val permissionsBefore = harness.gateway.permissions.toSet()

            harness.gateway.remove(oldUri.value)
            val newUri = uriOf("cancel-ext-new.txt")
            harness.gateway.put(newUri.value, "cancel-ext-new.txt", bytes)

            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            harness.gateway.beforeOpen = { opened ->
                if (opened.value == newUri.value) {
                    entered.countDown()
                    release.await(5, TimeUnit.SECONDS)
                }
            }
            val job = launch(start = CoroutineStart.UNDISPATCHED) {
                harness.service.openExternalBook(bookId, newUri)
            }
            assertTrue("Открытие должно дойти до чтения входящего URI", entered.await(5, TimeUnit.SECONDS))
            job.cancel()
            release.countDown()
            job.join()
            harness.service.awaitIdle()

            assertTrue(
                "Отменённое открытие не оставляет каталог: " +
                    harness.cacheDirectory.listFiles().orEmpty().toList(),
                harness.cacheDirectory.listFiles().orEmpty().isEmpty(),
            )
            assertTrue(
                "tmp очищен: " + File(harness.root, "tmp").listFiles().orEmpty().toList(),
                File(harness.root, "tmp").listFiles().orEmpty().isEmpty(),
            )
            assertEquals(entry, harness.service.observeLibrary().first().single())
            assertEquals(permissionsBefore, harness.gateway.permissions.toSet())

            // После снятия блокировки открытие снова работает штатно.
            harness.gateway.beforeOpen = null
            val opened = harness.service.openExternalBook(bookId, newUri) as OpenBookResult.Ready
            assertEquals(docId, opened.book.source.descriptor.id)
            assertEquals(locator, opened.book.initialLocator)
            assertEquals(newUri, opened.book.originUri)
            assertArrayEquals(bytes, opened.book.source.file.readBytes())
            opened.book.lease.close()
            harness.service.awaitIdle()
            assertTrue(harness.cacheDirectory.listFiles().orEmpty().isEmpty())
        } finally {
            harness.close()
        }
    }

    @Test
    fun unknownBookReturnsNotFoundWithoutReadingIncomingUri() = runBlocking {
        val harness = LibraryServiceHarness(context)
        try {
            val unknown = BookId(UUID.randomUUID().toString())
            val uri = uriOf("unknown-book.txt")
            harness.gateway.put(uri.value, "unknown-book.txt", "Текст".toByteArray())
            val openedUris = mutableListOf<String>()
            harness.gateway.beforeOpen = { openedUris += it.value }

            val result = harness.service.openExternalBook(unknown, uri)
            assertEquals(
                OpenBookResult.SourceUnavailable(unknown, "Книга", SourceUnavailableReason.NOT_FOUND),
                result,
            )
            assertTrue(openedUris.isEmpty())
            assertTrue(harness.cacheDirectory.listFiles().orEmpty().isEmpty())
        } finally {
            harness.close()
        }
    }

    private suspend fun savedState(
        harness: LibraryServiceHarness,
        documentId: DocumentId,
    ): Pair<Locator, RenderPreferences> {
        val locator = Locator(documentId, PositionAnchor.Flow("test-flow", "sec-3", "pos-42"), 0.5)
        harness.readingRepository.save(documentId, locator, 0.5, 1_400)
        val preferences = RenderPreferences(
            textScale = 1.3f,
            theme = ReaderTheme.DARK,
            fontFamily = "serif",
            lineHeight = 1.8f,
            margins = 24f,
        )
        harness.preferencesRepository.save(preferences)
        return locator to preferences
    }
}
