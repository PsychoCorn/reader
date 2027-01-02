package io.github.psychocorn.reader.platform.library.service

import io.github.psychocorn.reader.core.library.model.ContentUri
import io.github.psychocorn.reader.core.library.model.SourceBinding
import io.github.psychocorn.reader.core.library.port.LibraryRepository
import io.github.psychocorn.reader.platform.library.db.ReaderSchema
import io.github.psychocorn.reader.platform.library.db.SqlDatabase
import io.github.psychocorn.reader.platform.library.files.ExternalSourceGateway
import io.github.psychocorn.reader.platform.library.files.ManagedFileStore

/**
 * Первая операция очереди при холодном старте.
 *
 * Убирает содержимое tmp, управляемые файлы без строки в БД и persistable-разрешения,
 * на которые не ссылается ни одна LINKED-запись; проверяет foreign_key_check
 * и наличие таблиц схемы. Ошибка любого шага только журналируется и не
 * мешает открыть библиотеку. Пользовательские внешние файлы не трогаются.
 */
class LibraryRecovery(
    private val database: SqlDatabase,
    private val fileStore: ManagedFileStore,
    private val gateway: ExternalSourceGateway,
    private val libraryRepository: LibraryRepository,
    private val logger: (String) -> Unit = {},
) {
    fun run() {
        checkDatabase()
        cleanupTemporary()
        sweepOrphanObjects()
        releaseOrphanPermissions()
    }

    private fun checkDatabase() {
        try {
            val version = database.read { connection ->
                connection.query("PRAGMA user_version").firstOrNull()?.long("user_version")
            }
            val tables = database.read { connection ->
                connection.query("SELECT name FROM sqlite_master WHERE type = 'table'")
                    .map { it.string("name") }
                    .toSet()
            }
            val required = setOf(
                "books", "documents", "document_sources",
                "reading_states", "reader_preferences", "bookmarks",
            )
            if (version != ReaderSchema.VERSION.toLong() || !tables.containsAll(required)) {
                logger("Схема библиотеки не совпадает с ожидаемой версией ${ReaderSchema.VERSION}")
            }
            val violations = database.read { connection ->
                connection.query("PRAGMA foreign_key_check").size
            }
            if (violations > 0) {
                logger("PRAGMA foreign_key_check: нарушений $violations")
            }
        } catch (error: Exception) {
            logger("Проверка целостности схемы не выполнена: ${error.javaClass.simpleName}")
        }
    }

    private fun cleanupTemporary() {
        try {
            fileStore.cleanupTmp()
        } catch (error: Exception) {
            logger("Очистка tmp не выполнена: ${error.javaClass.simpleName}")
        }
    }

    private fun sweepOrphanObjects() {
        try {
            val entries = kotlinx.coroutines.runBlocking { libraryRepository.refresh() }
            val live = entries.mapNotNull { (it.source as? SourceBinding.Managed)?.relativePath }.toSet()
            val orphans = fileStore.listObjectPaths() - live
            orphans.forEach { path ->
                try {
                    fileStore.deleteObject(path)
                } catch (error: Exception) {
                    logger("Не удалось удалить осиротевший объект: ${error.javaClass.simpleName}")
                }
            }
        } catch (error: Exception) {
            logger("Очистка осиротевших объектов не выполнена: ${error.javaClass.simpleName}")
        }
    }

    private fun releaseOrphanPermissions() {
        try {
            val live = kotlinx.coroutines.runBlocking { libraryRepository.linkedContentUris() }
            val orphaned = gateway.persistedReadUris() - live
            orphaned.forEach { uri ->
                try {
                    gateway.releaseReadPermission(ContentUri(uri))
                } catch (error: Exception) {
                    logger("Не удалось освободить разрешение: ${error.javaClass.simpleName}")
                }
            }
        } catch (error: Exception) {
            logger("Очистка разрешений не выполнена: ${error.javaClass.simpleName}")
        }
    }
}
