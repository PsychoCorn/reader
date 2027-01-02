package io.github.psychocorn.reader.platform.library.service

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.psychocorn.reader.core.library.model.ExternalOpenInspection
import io.github.psychocorn.reader.core.library.model.ImportMode
import io.github.psychocorn.reader.core.library.model.ImportResult
import io.github.psychocorn.reader.core.library.model.OpenBookResult
import io.github.psychocorn.reader.core.library.model.SourceUnavailableReason
import io.github.psychocorn.reader.platform.library.files.UriFailure
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Опознание файла, открытого из другого приложения: точный LINKED-URI без
 * чтения, совпадение содержимого для MANAGED/LINKED, причины недоступности и
 * детерминированный выбор записи. Проверка не должна менять БД/разрешения.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class ExternalOpenInspectionTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun linkedExactUriWinsWithoutReadingEvenWhenFileChangedOrMissing() = runBlocking {
        val harness = LibraryServiceHarness(context)
        try {
            val uri = uriOf("linked-exact.txt")
            harness.gateway.put(uri.value, "linked-exact.txt", "Исходный текст".toByteArray())
            val bookId = (harness.service.importDocument(uri, ImportMode.LINKED) as ImportResult.Imported).bookId
            val before = harness.service.observeLibrary().first().single()

            val opened = mutableListOf<String>()
            harness.gateway.beforeOpen = { opened += it.value }

            harness.gateway.replaceBytes(uri.value, "Изменённое содержимое".toByteArray())
            assertEquals(ExternalOpenInspection.InLibrary(bookId), harness.service.inspectExternalDocument(uri))
            assertTrue("Изменённый связанный файл не читается при опознании", opened.isEmpty())

            harness.gateway.remove(uri.value)
            assertEquals(ExternalOpenInspection.InLibrary(bookId), harness.service.inspectExternalDocument(uri))
            assertTrue("Исчезнувший связанный файл не читается при опознании", opened.isEmpty())

            assertEquals(
                "Опознание не меняет запись библиотеки",
                before,
                harness.service.observeLibrary().first().single(),
            )
            harness.gateway.beforeOpen = null
            // Изменившийся/исчезнувший связанный файл открывается как та же
            // книга и штатно даёт SourceIssue, а не новую запись.
            val unavailable = harness.service.openBook(bookId) as OpenBookResult.SourceUnavailable
            assertEquals(SourceUnavailableReason.NOT_FOUND, unavailable.reason)
            assertEquals(bookId, unavailable.bookId)
            harness.service.awaitIdle()
        } finally {
            harness.close()
        }
    }

    @Test
    fun managedEntryIsRecognizedByContentAtDifferentUriAndName() = runBlocking {
        val harness = LibraryServiceHarness(context)
        try {
            val originalUri = uriOf("original.txt")
            val bytes = "Содержимое управляемой книги".toByteArray()
            harness.gateway.put(originalUri.value, "original.txt", bytes)
            val bookId = (harness.service.importDocument(originalUri, ImportMode.MANAGED) as ImportResult.Imported).bookId
            val before = harness.service.observeLibrary().first()
            val permissionsBefore = harness.gateway.permissions.toSet()

            val copyUri = uriOf("renamed-copy.txt")
            harness.gateway.put(copyUri.value, "renamed-copy.txt", bytes)
            assertEquals(ExternalOpenInspection.InLibrary(bookId), harness.service.inspectExternalDocument(copyUri))
            assertEquals("Опознание не меняет БД", before, harness.service.observeLibrary().first())
            assertEquals(permissionsBefore, harness.gateway.permissions.toSet())
            assertTrue("Опознание не запрашивает разрешение на файл", copyUri.value !in harness.gateway.permissions)
            assertTrue("Опознание не создаёт сессионных копий", harness.cacheDirectory.listFiles().orEmpty().isEmpty())
        } finally {
            harness.close()
        }
    }

    @Test
    fun movedLinkedFileWithSameContentIsRecognizedAsExistingBook() = runBlocking {
        val harness = LibraryServiceHarness(context)
        try {
            val oldUri = uriOf("linked-old.txt")
            val bytes = "Связанная книга переехала".toByteArray()
            harness.gateway.put(oldUri.value, "linked-old.txt", bytes)
            val bookId = (harness.service.importDocument(oldUri, ImportMode.LINKED) as ImportResult.Imported).bookId
            val before = harness.service.observeLibrary().first()
            val permissionsBefore = harness.gateway.permissions.toSet()

            harness.gateway.remove(oldUri.value)
            val movedUri = uriOf("linked-moved.txt")
            harness.gateway.put(movedUri.value, "linked-moved.txt", bytes)
            assertEquals(ExternalOpenInspection.InLibrary(bookId), harness.service.inspectExternalDocument(movedUri))
            assertEquals("Опознание не меняет БД", before, harness.service.observeLibrary().first())
            assertEquals("Разрешения не меняются", permissionsBefore, harness.gateway.permissions.toSet())
            assertTrue("Новый URI не получает разрешение автоматически", movedUri.value !in harness.gateway.permissions)
            assertTrue("Опознание не создаёт сессионных копий", harness.cacheDirectory.listFiles().orEmpty().isEmpty())
        } finally {
            harness.close()
        }
    }

    @Test
    fun emptyLibraryAndDifferentContentGiveNotInLibrary() = runBlocking {
        val harness = LibraryServiceHarness(context)
        try {
            val emptyUri = uriOf("empty.txt")
            harness.gateway.put(emptyUri.value, "empty.txt", "Текст для пустой библиотеки".toByteArray())
            assertEquals(
                ExternalOpenInspection.NotInLibrary("empty.txt"),
                harness.service.inspectExternalDocument(emptyUri),
            )
            assertTrue(harness.service.observeLibrary().first().isEmpty())
            assertTrue(harness.gateway.permissions.isEmpty())

            val managedUri = uriOf("managed.txt")
            harness.gateway.put(managedUri.value, "managed.txt", "Книга в библиотеке".toByteArray())
            harness.service.importDocument(managedUri, ImportMode.MANAGED)

            val otherUri = uriOf("other.txt")
            harness.gateway.put(otherUri.value, "other.txt", "Другие байты".toByteArray())
            assertEquals(
                ExternalOpenInspection.NotInLibrary("other.txt"),
                harness.service.inspectExternalDocument(otherUri),
            )
            assertEquals(1, harness.service.observeLibrary().first().size)
            assertTrue(harness.gateway.permissions.isEmpty())
        } finally {
            harness.close()
        }
    }

    @Test
    fun unavailableReasonsMapFromGatewayFailures() = runBlocking {
        val harness = LibraryServiceHarness(context)
        try {
            val seed = uriOf("seed.txt")
            harness.gateway.put(seed.value, "seed.txt", "Книга для непустой библиотеки".toByteArray())
            harness.service.importDocument(seed, ImportMode.MANAGED)
            val before = harness.service.observeLibrary().first()

            val missing = uriOf("gone.txt")
            harness.gateway.put(missing.value, "gone.txt", "Исчезнет".toByteArray())
            harness.gateway.remove(missing.value)
            assertEquals(
                ExternalOpenInspection.Unavailable("Документ", SourceUnavailableReason.NOT_FOUND),
                harness.service.inspectExternalDocument(missing),
            )

            val notFound = uriOf("not-found.txt")
            harness.gateway.put(notFound.value, "not-found.txt", "Провайдер не нашёл".toByteArray())
            harness.gateway.fail(notFound.value, UriFailure.NOT_FOUND)
            assertEquals(
                ExternalOpenInspection.Unavailable("not-found.txt", SourceUnavailableReason.NOT_FOUND),
                harness.service.inspectExternalDocument(notFound),
            )

            val denied = uriOf("denied.txt")
            harness.gateway.put(denied.value, "denied.txt", "Нет разрешения".toByteArray())
            harness.gateway.fail(denied.value, UriFailure.ACCESS_LOST)
            assertEquals(
                ExternalOpenInspection.Unavailable("denied.txt", SourceUnavailableReason.ACCESS_LOST),
                harness.service.inspectExternalDocument(denied),
            )

            val unreadable = uriOf("unreadable.txt")
            harness.gateway.put(unreadable.value, "unreadable.txt", "Ошибка чтения".toByteArray())
            harness.gateway.fail(unreadable.value, UriFailure.UNREADABLE)
            assertEquals(
                ExternalOpenInspection.Unavailable("unreadable.txt", SourceUnavailableReason.UNREADABLE),
                harness.service.inspectExternalDocument(unreadable),
            )

            assertEquals("Недоступность не меняет библиотеку", before, harness.service.observeLibrary().first())
            assertTrue(harness.gateway.permissions.isEmpty())
        } finally {
            harness.close()
        }
    }

    @Test
    fun emptyLibraryStillReportsUnavailableInsteadOfNotInLibrary() = runBlocking {
        val harness = LibraryServiceHarness(context)
        try {
            val missing = uriOf("empty-missing.txt")
            harness.gateway.put(missing.value, "empty-missing.txt", "Файла нет".toByteArray())
            harness.gateway.remove(missing.value)
            assertEquals(
                ExternalOpenInspection.Unavailable("Документ", SourceUnavailableReason.NOT_FOUND),
                harness.service.inspectExternalDocument(missing),
            )
            assertTrue(harness.service.observeLibrary().first().isEmpty())
        } finally {
            harness.close()
        }
    }

    @Test
    fun multipleMatchesPreferLastOpenedThenNewerCreatedAt() = runBlocking {
        val harness = LibraryServiceHarness(context)
        try {
            val bytes = "Одинаковое содержимое".toByteArray()

            harness.now = 1_000
            val firstUri = uriOf("rank-first.txt")
            harness.gateway.put(firstUri.value, "rank-first.txt", bytes)
            val first = (harness.service.importDocument(firstUri, ImportMode.MANAGED) as ImportResult.Imported).bookId

            harness.now = 2_000
            val secondUri = uriOf("rank-second.txt")
            harness.gateway.put(secondUri.value, "rank-second.txt", bytes)
            val second = (harness.service.importDocument(secondUri, ImportMode.MANAGED) as ImportResult.Imported).bookId

            harness.now = 3_000
            val thirdUri = uriOf("rank-third.txt")
            harness.gateway.put(thirdUri.value, "rank-third.txt", bytes)
            val third = (harness.service.importDocument(thirdUri, ImportMode.MANAGED) as ImportResult.Imported).bookId

            val probe = uriOf("rank-probe.txt")
            harness.gateway.put(probe.value, "rank-probe.txt", bytes)

            assertEquals(
                "Без открытий побеждает более новый createdAt",
                ExternalOpenInspection.InLibrary(third),
                harness.service.inspectExternalDocument(probe),
            )
            assertTrue(harness.service.markOpened(first, 5_000))
            assertEquals(
                "Максимальный lastOpenedAt важнее createdAt",
                ExternalOpenInspection.InLibrary(first),
                harness.service.inspectExternalDocument(probe),
            )
            assertTrue(harness.service.markOpened(second, 5_000))
            assertEquals(
                "При равном lastOpenedAt побеждает более новый createdAt",
                ExternalOpenInspection.InLibrary(second),
                harness.service.inspectExternalDocument(probe),
            )
            assertEquals(3, harness.service.observeLibrary().first().size)
        } finally {
            harness.close()
        }
    }

    @Test
    fun equalMetadataResolvesByBookIdDeterministically() = runBlocking {
        val harness = LibraryServiceHarness(context)
        try {
            val bytes = "Одинаковые метаданные".toByteArray()
            harness.now = 1_000
            val a = uriOf("tie-a.txt")
            harness.gateway.put(a.value, "tie-a.txt", bytes)
            harness.service.importDocument(a, ImportMode.MANAGED)
            val b = uriOf("tie-b.txt")
            harness.gateway.put(b.value, "tie-b.txt", bytes)
            harness.service.importDocument(b, ImportMode.MANAGED)

            val entries = harness.service.observeLibrary().first()
            assertEquals("Обе записи имеют одинаковые метаданные", 2, entries.size)
            val expected = entries.maxByOrNull { it.book.id.value }!!.book.id

            val probe = uriOf("tie-probe.txt")
            harness.gateway.put(probe.value, "tie-probe.txt", bytes)
            assertEquals(
                ExternalOpenInspection.InLibrary(expected),
                harness.service.inspectExternalDocument(probe),
            )
            assertEquals(
                "Повторный вызов даёт тот же результат",
                ExternalOpenInspection.InLibrary(expected),
                harness.service.inspectExternalDocument(probe),
            )
        } finally {
            harness.close()
        }
    }
}
