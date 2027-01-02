package io.github.psychocorn.reader.platform.library.service

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.psychocorn.reader.core.library.model.DeleteResult
import io.github.psychocorn.reader.core.library.model.ImportMode
import io.github.psychocorn.reader.core.library.model.ImportResult
import io.github.psychocorn.reader.core.library.model.OpenBookResult
import io.github.psychocorn.reader.core.library.model.RelinkResult
import io.github.psychocorn.reader.core.library.model.SourceBinding
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Отмена вызывающего корутину во время реальной сервисной операции не должна
 * терять lease/сеансовую копию/кандидата: withContext(ioDispatcher) отбрасывает
 * уже готовый результат по правилу prompt cancellation.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class LibraryCancellationSafetyTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun cancelledOpenBookReleasesLeaseAndLinkedSessionCopy() = runBlocking {
        val harness = LibraryServiceHarness(context)
        try {
            val uri = uriOf("cancel-open.txt")
            harness.gateway.put(uri.value, "cancel-open.txt", "Текст для отмены открытия".toByteArray())
            val bookId = (harness.service.importDocument(uri, ImportMode.LINKED) as ImportResult.Imported).bookId

            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            harness.gateway.beforeOpen = {
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
            val job = launch(start = CoroutineStart.UNDISPATCHED) {
                harness.service.openBook(bookId)
            }
            assertTrue("Открытие должно дойти до чтения URI", entered.await(5, TimeUnit.SECONDS))
            job.cancel()
            release.countDown()
            job.join()
            harness.service.awaitIdle()

            assertTrue(
                "Отменённое открытие LINKED не должно оставлять сеансовый каталог: " +
                    harness.cacheDirectory.listFiles().orEmpty().toList(),
                harness.cacheDirectory.listFiles().orEmpty().isEmpty(),
            )
            harness.gateway.beforeOpen = null

            // Книга остаётся работоспособной, а не залипает в удержании/кэше.
            val opened = harness.service.openBook(bookId) as OpenBookResult.Ready
            opened.book.lease.close()
            harness.service.awaitIdle()
            assertTrue(harness.cacheDirectory.listFiles().orEmpty().isEmpty())
            assertEquals(DeleteResult.Deleted(true), harness.service.deleteBook(bookId))
            assertTrue(harness.service.observeLibrary().first().isEmpty())
            assertTrue("Внешний файл не тронут", harness.gateway.content(uri.value) != null)
            assertFalse(uri.value in harness.gateway.permissions)
        } finally {
            harness.close()
        }
    }

    @Test
    fun cancelledPrepareRelinkDiscardsCandidateAndLeavesRecordUnchanged() = runBlocking {
        val harness = LibraryServiceHarness(context)
        try {
            val uri = uriOf("cancel-relink.txt")
            harness.gateway.put(uri.value, "cancel-relink.txt", "Исходная версия".toByteArray())
            val bookId = (harness.service.importDocument(uri, ImportMode.LINKED) as ImportResult.Imported).bookId
            val before = harness.service.observeLibrary().first().single()
            val newUri = uriOf("cancel-relink-new.txt")
            harness.gateway.put(newUri.value, "cancel-relink-new.txt", "Новая версия текста".toByteArray())

            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            harness.gateway.beforeOpen = {
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
            val job = launch(start = CoroutineStart.UNDISPATCHED) {
                harness.service.prepareRelink(bookId, newUri)
            }
            assertTrue("prepareRelink должен дойти до чтения URI", entered.await(5, TimeUnit.SECONDS))
            job.cancel()
            release.countDown()
            job.join()
            harness.service.awaitIdle()

            assertTrue(
                "Временный файл отменённого кандидата должен быть удалён: " +
                    File(harness.root, "tmp").listFiles().orEmpty().toList(),
                File(harness.root, "tmp").listFiles().orEmpty().isEmpty(),
            )
            assertEquals(before, harness.service.observeLibrary().first().single())
            assertTrue(newUri.value !in harness.gateway.permissions)

            // Повторная подготовка после снятия блокировки работает штатно.
            harness.gateway.beforeOpen = null
            val candidate = (harness.service.prepareRelink(bookId, newUri) as RelinkResult.ConfirmationRequired).candidate
            harness.service.discardRelink(candidate)
            assertTrue(File(harness.root, "tmp").listFiles().orEmpty().isEmpty())
            assertEquals(before, harness.service.observeLibrary().first().single())
            assertTrue((before.source as SourceBinding.Linked).contentUri.value.isNotBlank())
        } finally {
            harness.close()
        }
    }
}
