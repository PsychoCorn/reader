package io.github.psychocorn.reader.platform.library.service

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.psychocorn.reader.core.library.model.ExternalPreviewResult
import io.github.psychocorn.reader.core.library.model.ImportFailure
import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.platform.library.files.UriFailure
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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Временный просмотр внешнего файла без записи в библиотеку: сессионная
 * копия в cacheDirectory/preview-<uuid>/document, очистка по lease, отмене и
 * ошибках; БД, настройки и внешний файл не меняются.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class ExternalPreviewTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun supportedFileProducesFreshPreviewSessionAndWritesNothingToLibrary() = runBlocking {
        val harness = LibraryServiceHarness(context)
        try {
            val uri = uriOf("preview.txt")
            val bytes = "Временный просмотр без библиотеки".toByteArray()
            harness.gateway.put(uri.value, "  preview.txt  ", bytes)
            val countsBefore = tableCounts(harness)
            val preferencesBefore = preferencesRows(harness)

            val ready = harness.service.prepareExternalPreview(uri) as ExternalPreviewResult.Ready
            val source = ready.source
            assertEquals("preview.txt", ready.displayName)
            assertEquals("preview.txt", source.descriptor.displayName)
            assertEquals(DocumentFormat.TXT, source.descriptor.format)
            assertEquals(bytes.size.toLong(), source.descriptor.sizeBytes)
            // DocumentId — новый UUID; каталог назван по нему.
            UUID.fromString(source.descriptor.id.value)
            assertArrayEquals(bytes, source.file.readBytes())
            assertEquals(
                File(harness.cacheDirectory, "preview-${source.descriptor.id.value}").canonicalPath +
                    File.separator + "document",
                source.file.canonicalPath,
            )
            assertTrue(source.file.isFile)
            assertEquals(Uri.fromFile(source.file), source.uri)
            assertTrue("tmp после переноса пуст", File(harness.root, "tmp").listFiles().orEmpty().isEmpty())

            // Второй вызов даёт новый временный DocumentId и отдельный каталог.
            val second = harness.service.prepareExternalPreview(uri) as ExternalPreviewResult.Ready
            assertNotEquals(source.descriptor.id, second.source.descriptor.id)
            assertNotEquals(source.file, second.source.file)
            assertTrue(second.source.file.isFile)
            assertEquals(bytes.size.toLong(), second.source.descriptor.sizeBytes)

            // lease идемпотентна: удаляет только свой каталог.
            ready.lease.close()
            ready.lease.close()
            harness.service.awaitIdle()
            assertFalse("После lease сессионная копия удалена", source.file.exists())
            assertFalse("Удалён каталог preview-<uuid>", source.file.parentFile!!.exists())
            assertTrue("Чужая/вторая lease не затронута", second.source.file.isFile)

            second.lease.close()
            harness.service.awaitIdle()
            assertFalse(second.source.file.exists())
            assertTrue(harness.cacheDirectory.listFiles().orEmpty().isEmpty())

            // Ни одной записи в БД не появилось/не изменилось.
            assertEquals(countsBefore, tableCounts(harness))
            assertEquals(preferencesBefore, preferencesRows(harness))
            assertTrue(harness.service.observeLibrary().first().isEmpty())
            assertNull(harness.readingRepository.load(source.descriptor.id))
            assertTrue(harness.bookmarkRepository.list(source.descriptor.id).isEmpty())
            assertNull(harness.readingRepository.load(second.source.descriptor.id))
            assertTrue(harness.bookmarkRepository.list(second.source.descriptor.id).isEmpty())
            assertArrayEquals("Внешний файл не тронут", bytes, harness.gateway.content(uri.value))
            assertTrue("Просмотр не запрашивает persistable-разрешение", uri.value !in harness.gateway.permissions)
        } finally {
            harness.close()
        }
    }

    @Test
    fun unsupportedCorruptedAndUnavailableInputsAreRejectedAndCleanTmp() = runBlocking {
        val harness = LibraryServiceHarness(context)
        try {
            val countsBefore = tableCounts(harness)
            val preferencesBefore = preferencesRows(harness)

            val unsupported = uriOf("data.bin")
            harness.gateway.put(unsupported.value, "data.bin", "неизвестный формат".toByteArray())
            assertEquals(
                ExternalPreviewResult.Rejected(ImportFailure.UNSUPPORTED_FORMAT),
                harness.service.prepareExternalPreview(unsupported),
            )
            assertTrue(File(harness.root, "tmp").listFiles().orEmpty().isEmpty())
            assertTrue(harness.cacheDirectory.listFiles().orEmpty().isEmpty())

            val corrupted = uriOf("broken.pdf")
            harness.gateway.put(corrupted.value, "broken.pdf", "не pdf".toByteArray())
            assertEquals(
                ExternalPreviewResult.Rejected(ImportFailure.CORRUPTED),
                harness.service.prepareExternalPreview(corrupted),
            )
            assertTrue(File(harness.root, "tmp").listFiles().orEmpty().isEmpty())
            assertTrue(harness.cacheDirectory.listFiles().orEmpty().isEmpty())

            val missing = uriOf("missing-preview.txt")
            assertEquals(
                ExternalPreviewResult.Rejected(ImportFailure.ACCESS_DENIED),
                harness.service.prepareExternalPreview(missing),
            )

            val denied = uriOf("denied-preview.txt")
            harness.gateway.put(denied.value, "denied-preview.txt", "Нет разрешения".toByteArray())
            harness.gateway.fail(denied.value, UriFailure.ACCESS_LOST)
            assertEquals(
                ExternalPreviewResult.Rejected(ImportFailure.ACCESS_DENIED),
                harness.service.prepareExternalPreview(denied),
            )

            val unreadable = uriOf("unreadable-preview.txt")
            harness.gateway.put(unreadable.value, "unreadable-preview.txt", "Ошибка чтения".toByteArray())
            harness.gateway.fail(unreadable.value, UriFailure.UNREADABLE)
            assertEquals(
                ExternalPreviewResult.Rejected(ImportFailure.CORRUPTED),
                harness.service.prepareExternalPreview(unreadable),
            )

            assertTrue(File(harness.root, "tmp").listFiles().orEmpty().isEmpty())
            assertTrue(harness.cacheDirectory.listFiles().orEmpty().isEmpty())
            assertEquals(countsBefore, tableCounts(harness))
            assertEquals(preferencesBefore, preferencesRows(harness))
            assertTrue(harness.service.observeLibrary().first().isEmpty())
            assertTrue(harness.gateway.permissions.isEmpty())
        } finally {
            harness.close()
        }
    }

    @Test
    fun storageFailureWhileCreatingSessionDirectoryDiscardsTmp() = runBlocking {
        val harness = LibraryServiceHarness(context)
        try {
            val uri = uriOf("preview-storage.txt")
            val bytes = "Текст для проверки записи".toByteArray()
            harness.gateway.put(uri.value, "preview-storage.txt", bytes)
            // cacheDirectory занят обычным файлом — каталог preview создать нельзя.
            harness.cacheDirectory.writeText("not a directory")

            assertEquals(
                ExternalPreviewResult.Rejected(ImportFailure.STORAGE_FAILURE),
                harness.service.prepareExternalPreview(uri),
            )
            assertTrue("tmp очищен", File(harness.root, "tmp").listFiles().orEmpty().isEmpty())
            assertTrue("cacheDirectory не подменён", harness.cacheDirectory.isFile)
            assertTrue(harness.service.observeLibrary().first().isEmpty())
            assertArrayEquals(bytes, harness.gateway.content(uri.value))
            assertTrue(harness.gateway.permissions.isEmpty())
        } finally {
            harness.close()
        }
    }

    @Test
    fun uriBuilderFailureRemovesCreatedSessionDirectory() = runBlocking {
        val harness = LibraryServiceHarness(
            context,
            uriBuilder = { throw IllegalStateException("FileProvider недоступен") },
        )
        try {
            val uri = uriOf("preview-no-uri.txt")
            val bytes = "Текст без URI".toByteArray()
            harness.gateway.put(uri.value, "preview-no-uri.txt", bytes)

            assertEquals(
                ExternalPreviewResult.Rejected(ImportFailure.STORAGE_FAILURE),
                harness.service.prepareExternalPreview(uri),
            )
            assertTrue("tmp очищен", File(harness.root, "tmp").listFiles().orEmpty().isEmpty())
            assertTrue(
                "Созданный сессионный каталог удалён",
                harness.cacheDirectory.listFiles().orEmpty().isEmpty(),
            )
            assertTrue(harness.service.observeLibrary().first().isEmpty())
            assertArrayEquals(bytes, harness.gateway.content(uri.value))
        } finally {
            harness.close()
        }
    }

    @Test
    fun cancelledPreviewPreparationCleansSessionDirectoryAndTmp() = runBlocking {
        val harness = LibraryServiceHarness(context)
        try {
            val uri = uriOf("cancel-preview.txt")
            val bytes = "Текст для отменённого просмотра".toByteArray()
            harness.gateway.put(uri.value, "cancel-preview.txt", bytes)
            val countsBefore = tableCounts(harness)
            val preferencesBefore = preferencesRows(harness)

            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            harness.gateway.beforeOpen = {
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
            val job = launch(start = CoroutineStart.UNDISPATCHED) {
                harness.service.prepareExternalPreview(uri)
            }
            assertTrue("Подготовка должна дойти до чтения URI", entered.await(5, TimeUnit.SECONDS))
            job.cancel()
            release.countDown()
            job.join()
            harness.service.awaitIdle()

            assertTrue(
                "Отменённый просмотр не должен оставлять каталог: " +
                    harness.cacheDirectory.listFiles().orEmpty().toList(),
                harness.cacheDirectory.listFiles().orEmpty().isEmpty(),
            )
            assertTrue(
                "tmp отменённого просмотра должен быть пуст: " +
                    File(harness.root, "tmp").listFiles().orEmpty().toList(),
                File(harness.root, "tmp").listFiles().orEmpty().isEmpty(),
            )
            assertEquals(countsBefore, tableCounts(harness))
            assertEquals(preferencesBefore, preferencesRows(harness))
            assertTrue(harness.service.observeLibrary().first().isEmpty())
            harness.gateway.beforeOpen = null

            // После снятия блокировки подготовка снова работает штатно.
            val ready = harness.service.prepareExternalPreview(uri) as ExternalPreviewResult.Ready
            assertArrayEquals(bytes, ready.source.file.readBytes())
            ready.lease.close()
            harness.service.awaitIdle()
            assertFalse(ready.source.file.exists())
            assertTrue(harness.cacheDirectory.listFiles().orEmpty().isEmpty())
            assertEquals(countsBefore, tableCounts(harness))
            assertEquals(preferencesBefore, preferencesRows(harness))
            assertArrayEquals("Внешний файл не тронут", bytes, harness.gateway.content(uri.value))
        } finally {
            harness.close()
        }
    }

    private fun tableCounts(harness: LibraryServiceHarness): Map<String, Long> =
        harness.database.read { connection ->
            listOf("books", "documents", "document_sources", "reading_states", "bookmarks")
                .associateWith { table ->
                    connection.query("SELECT COUNT(*) AS total FROM $table").first().long("total")
                }
        }

    private fun preferencesRows(harness: LibraryServiceHarness) =
        harness.database.read { connection ->
            connection.query(
                "SELECT id, text_scale, theme, font_family, line_height, margins, updated_at FROM reader_preferences",
            )
        }
}
