package io.github.psychocorn.reader.platform.library.service

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.psychocorn.reader.core.library.model.ImportMode
import io.github.psychocorn.reader.core.library.model.ImportResult
import io.github.psychocorn.reader.core.library.model.SourceBinding
import java.io.File
import java.util.UUID
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class LibraryRecoveryTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun recoveryRunsBeforeNewOperationsAndSweepsOnlyOrphans() = runBlocking {
        val first = LibraryServiceHarness(context)
        val managedUri = uriOf("kept.txt")
        val linkedUri = uriOf("linked-kept.txt")
        first.gateway.put(managedUri.value, "kept.txt", "Управляемая книга".toByteArray())
        first.gateway.put(linkedUri.value, "linked-kept.txt", "Связанная книга".toByteArray())
        val managedBook = (first.service.importDocument(managedUri, ImportMode.MANAGED) as ImportResult.Imported).bookId
        val linkedBook = (first.service.importDocument(linkedUri, ImportMode.LINKED) as ImportResult.Imported).bookId
        val managedEntry = first.service.observeLibrary().first().first { it.book.id == managedBook }
        val keptPath = (managedEntry.source as SourceBinding.Managed).relativePath
        val keptFile = File(first.root, keptPath)
        assertTrue(keptFile.isFile)

        val orphanObject = File(first.root, "objects/${UUID.randomUUID()}.bin").apply { writeText("сирота") }
        val orphanTmp = File(first.root, "tmp/${UUID.randomUUID()}.part").apply { writeText("недописанное") }
        val orphanPermission = "content://test.provider/orphan-${UUID.randomUUID()}"
        first.gateway.permissions += orphanPermission
        first.now = 5_000
        first.service.awaitIdle()
        first.service.close()

        val second = LibraryServiceHarness(
            context,
            databaseName = first.databaseName,
            root = first.root,
            cacheDirectory = first.cacheDirectory,
            gateway = first.gateway,
        )
        try {
            val newUri = uriOf("new-during-recovery.txt")
            second.gateway.put(newUri.value, "new-during-recovery.txt", "Импорт во время восстановления".toByteArray())
            val (entries, imported) = coroutineScope {
                val observe = async { second.service.observeLibrary().first() }
                val import = async { second.service.importDocument(newUri, ImportMode.MANAGED) }
                observe.await() to import.await()
            }
            assertEquals(2, entries.size)
            val newBookId = (imported as ImportResult.Imported).bookId
            val after = second.service.observeLibrary().first()
            assertEquals(3, after.size)
            assertTrue(after.any { it.book.id == managedBook })
            assertTrue(after.any { it.book.id == linkedBook })
            val newEntry = after.first { it.book.id == newBookId }
            assertTrue(
                "Новый импорт не должен быть удалён восстановлением",
                File(second.root, (newEntry.source as SourceBinding.Managed).relativePath).isFile,
            )
            assertFalse("Осиротевший объект удалён", orphanObject.exists())
            assertFalse("Незавершённый tmp удалён", orphanTmp.exists())
            assertTrue("Файл записи не удаляется", keptFile.isFile)
            assertTrue("Разрешение используемой LINKED-книги сохраняется", linkedUri.value in second.gateway.permissions)
            assertFalse("Разрешение без ссылки освобождается", orphanPermission in second.gateway.permissions)
        } finally {
            second.service.close()
            first.root.deleteRecursively()
            first.cacheDirectory.deleteRecursively()
            context.deleteDatabase(first.databaseName)
        }
    }

    @Test
    fun recoveryIsLoggedButDoesNotBlockWhenDatabaseIsFine() = runBlocking {
        val logs = mutableListOf<String>()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "recovery-log-${UUID.randomUUID()}.db"
        val root = File(context.filesDir, "recovery-log-${UUID.randomUUID()}")
        val db = TestSqlDatabase(context, name)
        val gateway = FakeSourceGateway()
        val fileStore = io.github.psychocorn.reader.platform.library.files.AndroidManagedFileStore(root)
        val libraryRepository = io.github.psychocorn.reader.platform.library.db.SqliteLibraryRepository(db)
        val service = AndroidLibraryService(
            database = db,
            libraryRepository = libraryRepository,
            readingRepository = io.github.psychocorn.reader.platform.library.db.SqliteReadingRepository(db),
            preferencesRepository = io.github.psychocorn.reader.platform.library.db.SqlitePreferencesRepository(db),
            fileStore = fileStore,
            gateway = gateway,
            uriBuilder = { File -> android.net.Uri.fromFile(File) },
            cacheDirectory = File(context.cacheDir, "recovery-cache-${UUID.randomUUID()}"),
            logger = { message -> logs += message },
        )
        try {
            val uri = uriOf("first.txt")
            gateway.put(uri.value, "first.txt", "Текст".toByteArray())
            assertTrue(service.importDocument(uri, ImportMode.MANAGED) is ImportResult.Imported)
            assertEquals(1, service.observeLibrary().first().size)
            assertTrue("Чистая БД не должна давать предупреждений: $logs", logs.isEmpty())
        } finally {
            service.close()
            root.deleteRecursively()
            context.deleteDatabase(name)
        }
    }
}
