package io.github.psychocorn.reader.platform.library.db

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.UUID

/**
 * Схема миграции 1 на настоящей SQLite Robolectric (native-режим по умолчанию
 * в 4.18.1, SDK 35): таблицы/индексы/PRAGMA, CHECK-ограничения, внешние ключи,
 * каскады, откат транзакции и переоткрытие файловой базы.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class ReaderDatabaseTest {
    private lateinit var context: Context
    private lateinit var databaseName: String
    private lateinit var database: RoboReaderDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        databaseName = "reader-schema-${UUID.randomUUID()}.db"
        database = RoboReaderDatabase(context, databaseName)
    }

    @After
    fun tearDown() {
        database.close()
        context.deleteDatabase(databaseName)
    }

    @Test
    fun createsSchemaVersionOneWithTablesIndexesAndRequiredPragmas() {
        assertEquals(ReaderSchema.VERSION, userVersion())
        assertEquals(1, userVersion())

        val tables = objectNames("table")
        assertEquals(
            setOf(
                "books",
                "documents",
                "document_sources",
                "reading_states",
                "reader_preferences",
                "bookmarks",
            ),
            tables,
        )

        assertEquals(
            setOf("idx_books_last_opened", "idx_bookmarks_by_document"),
            objectNames("index"),
        )
        assertEquals(
            listOf("last_opened_at"),
            database.read { connection ->
                connection.query("PRAGMA index_info('idx_books_last_opened')")
                    .map { row -> row.string("name") }
            },
        )
        assertEquals(
            listOf("document_id", "created_at", "id"),
            database.read { connection ->
                connection.query("PRAGMA index_info('idx_bookmarks_by_document')")
                    .map { row -> row.string("name") }
            },
        )

        assertEquals("Файловая база должна работать в WAL", "wal", journalMode().lowercase())
        assertEquals("Внешние ключи должны быть включены", 1, foreignKeys())
        assertEquals("busy_timeout должен быть 5000 мс", 5000, busyTimeout())
        assertEquals("synchronous должен быть NORMAL (1)", 1, synchronous())
        assertTrue("foreign_key_check должен быть пустым", foreignKeyViolations().isEmpty())
    }

    @Test
    fun seedsExactlyOneDefaultReaderPreferencesRow() {
        val rows = database.read { connection ->
            connection.query(
                "SELECT id, text_scale, theme, font_family, line_height, margins, updated_at FROM reader_preferences",
            )
        }
        assertEquals("В свежей базе должна быть ровно одна строка настроек", 1, rows.size)
        val row = rows.single()
        assertEquals(1, row.int("id"))
        assertEquals(1.0, row.double("text_scale"), 0.0)
        assertEquals("SYSTEM", row.string("theme"))
        assertNull(row.stringOrNull("font_family"))
        assertNull(row.doubleOrNull("line_height"))
        assertNull(row.doubleOrNull("margins"))
        assertEquals(0L, row.long("updated_at"))
        assertEquals(1, count("reader_preferences"))
        assertTrue(foreignKeyViolations().isEmpty())
    }

    @Test
    fun readerPreferencesRejectUnknownThemeNonPositiveScaleAndForeignId() {
        assertConstraintViolation {
            database.write { connection ->
                connection.execSQL("UPDATE reader_preferences SET theme = 'NEON' WHERE id = 1")
            }
        }
        assertConstraintViolation {
            database.write { connection ->
                connection.execSQL("UPDATE reader_preferences SET text_scale = 0.0 WHERE id = 1")
            }
        }
        assertConstraintViolation {
            database.write { connection ->
                connection.execSQL("UPDATE reader_preferences SET text_scale = -0.5 WHERE id = 1")
            }
        }
        assertConstraintViolation {
            database.write { connection ->
                connection.execSQL(
                    "INSERT INTO reader_preferences(id, text_scale, theme, updated_at) VALUES(2, 1.0, 'SYSTEM', 0)",
                )
            }
        }

        val row = database.read { connection ->
            connection.query(
                "SELECT id, text_scale, theme, font_family, line_height, margins, updated_at FROM reader_preferences",
            ).single()
        }
        assertEquals(1, row.int("id"))
        assertEquals(1.0, row.double("text_scale"), 0.0)
        assertEquals("SYSTEM", row.string("theme"))
        assertEquals(1, count("reader_preferences"))
    }

    @Test
    fun booksRejectWrongIdLengthAndEmptyTitle() {
        val validId = insertBook(title = "Книга")
        assertEquals(36, validId.length)

        assertConstraintViolation { insertBook(id = "short", title = "x") }
        assertConstraintViolation { insertBook(id = "x".repeat(35), title = "x") }
        assertConstraintViolation { insertBook(id = "x".repeat(37), title = "x") }
        assertConstraintViolation { insertBook(title = "") }

        assertEquals(1, count("books"))
        assertEquals(
            validId,
            database.read { connection -> connection.query("SELECT id FROM books").single().string("id") },
        )
    }

    @Test
    fun documentsRejectWrongIdShaSizeAndSecondDocumentForBook() {
        val bookId = insertBook()
        val documentId = insertDocument(bookId, format = "PDF", sha256 = "b".repeat(64), sizeBytes = 0)
        assertEquals(36, documentId.length)

        assertConstraintViolation { insertDocument(insertBook(), id = "short") }
        assertConstraintViolation { insertDocument(insertBook(), id = "x".repeat(37)) }
        assertConstraintViolation { insertDocument(insertBook(), sha256 = "a".repeat(63)) }
        assertConstraintViolation { insertDocument(insertBook(), sha256 = "a".repeat(65)) }
        assertConstraintViolation { insertDocument(insertBook(), sizeBytes = -1) }
        // documents.book_id UNIQUE: второй документ на ту же книгу запрещён.
        assertConstraintViolation { insertDocument(bookId, id = newId()) }

        assertEquals(1, count("documents"))
        assertTrue(foreignKeyViolations().isEmpty())
    }

    @Test
    fun documentSourcesEnforceStorageKindConsistencyAndUniqueRelativePath() {
        val managedDocument = insertDocument(insertBook())
        insertManagedSource(managedDocument, relativePath = "objects/shared.bin")

        val badKindDocument = insertDocument(insertBook())
        assertConstraintViolation {
            insertSource(
                badKindDocument,
                storageKind = "EXTERNAL",
                relativePath = "objects/some.bin",
                contentUri = null,
            )
        }

        val missingPathDocument = insertDocument(insertBook())
        assertConstraintViolation {
            insertSource(missingPathDocument, storageKind = "MANAGED", relativePath = null, contentUri = null)
        }
        val emptyPathDocument = insertDocument(insertBook())
        assertConstraintViolation {
            insertSource(emptyPathDocument, storageKind = "MANAGED", relativePath = "", contentUri = null)
        }
        val managedWithUriDocument = insertDocument(insertBook())
        assertConstraintViolation {
            insertSource(
                managedWithUriDocument,
                storageKind = "MANAGED",
                relativePath = "objects/managed.bin",
                contentUri = "content://reader.test/managed",
            )
        }

        val linkedWithoutUriDocument = insertDocument(insertBook())
        assertConstraintViolation {
            insertSource(linkedWithoutUriDocument, storageKind = "LINKED", relativePath = null, contentUri = null)
        }
        val linkedWithEmptyUriDocument = insertDocument(insertBook())
        assertConstraintViolation {
            insertSource(linkedWithEmptyUriDocument, storageKind = "LINKED", relativePath = null, contentUri = "")
        }
        val linkedWithPathDocument = insertDocument(insertBook())
        assertConstraintViolation {
            insertSource(
                linkedWithPathDocument,
                storageKind = "LINKED",
                relativePath = "objects/linked.bin",
                contentUri = "content://reader.test/linked",
            )
        }
        val noDisplayNameDocument = insertDocument(insertBook())
        assertConstraintViolation {
            insertSource(
                noDisplayNameDocument,
                storageKind = "MANAGED",
                relativePath = "objects/no-name.bin",
                contentUri = null,
                displayName = "",
            )
        }

        val linkedDocument = insertDocument(insertBook())
        insertSource(
            linkedDocument,
            storageKind = "LINKED",
            relativePath = null,
            contentUri = "content://reader.test/valid-linked",
        )
        assertEquals(
            "LINKED",
            database.read { connection ->
                connection.query(
                    "SELECT storage_kind FROM document_sources WHERE document_id = ?",
                    listOf(linkedDocument),
                ).single().string("storage_kind")
            },
        )

        // relative_path UNIQUE: тот же управляемый путь у другого документа запрещён.
        val duplicatePathDocument = insertDocument(insertBook())
        assertConstraintViolation {
            insertManagedSource(duplicatePathDocument, relativePath = "objects/shared.bin")
        }

        assertEquals(2, count("document_sources"))
        assertTrue(foreignKeyViolations().isEmpty())
    }

    @Test
    fun readingStatesEnforceProgressRangeAndNonEmptyLocator() {
        val zeroDocument = insertDocument(insertBook())
        insertReadingState(zeroDocument, progress = 0.0)
        val oneDocument = insertDocument(insertBook())
        insertReadingState(oneDocument, progress = 1.0)

        val documentId = insertDocument(insertBook())
        assertConstraintViolation { insertReadingState(documentId, progress = -0.01) }
        assertConstraintViolation { insertReadingState(documentId, progress = 1.01) }
        assertConstraintViolation { insertReadingState(documentId, locatorJson = "") }

        assertEquals(2, count("reading_states"))
    }

    @Test
    fun bookmarksEnforceIdStartLocatorAndQuoteForRange() {
        val documentId = insertDocument(insertBook())
        val pointId = insertBookmark(documentId, quote = null)
        assertEquals(36, pointId.length)
        // Закладка на позицию (end = NULL) допускает пустую/пробельную цитату.
        insertBookmark(documentId, quote = "   ")
        // Диапазон с непустой цитатой допустим.
        insertBookmark(documentId, endLocatorJson = "{\"end\":true}", quote = "цитата")
        assertEquals(3, count("bookmarks"))

        assertConstraintViolation { insertBookmark(documentId, id = "short") }
        assertConstraintViolation { insertBookmark(documentId, id = "x".repeat(37)) }
        assertConstraintViolation { insertBookmark(documentId, startLocatorJson = "") }
        assertConstraintViolation {
            insertBookmark(documentId, endLocatorJson = "", quote = "цитата")
        }
        assertConstraintViolation {
            insertBookmark(documentId, endLocatorJson = "{\"end\":true}", quote = null)
        }
        assertConstraintViolation {
            insertBookmark(documentId, endLocatorJson = "{\"end\":true}", quote = "")
        }
        assertConstraintViolation {
            insertBookmark(documentId, endLocatorJson = "{\"end\":true}", quote = "   ")
        }

        assertEquals(3, count("bookmarks"))
    }

    @Test
    fun foreignKeysRejectRowsWithoutParents() {
        val missingBookId = newId()
        assertConstraintViolation { insertDocument(bookId = missingBookId) }

        val missingDocumentId = newId()
        assertConstraintViolation {
            insertSource(
                missingDocumentId,
                storageKind = "MANAGED",
                relativePath = "objects/orphan.bin",
                contentUri = null,
            )
        }
        assertConstraintViolation { insertReadingState(missingDocumentId) }
        assertConstraintViolation { insertBookmark(missingDocumentId) }

        assertEquals(0, count("books"))
        assertEquals(0, count("documents"))
        assertEquals(0, count("document_sources"))
        assertEquals(0, count("reading_states"))
        assertEquals(0, count("bookmarks"))
        assertTrue(foreignKeyViolations().isEmpty())
    }

    @Test
    fun deletingBookCascadesToDocumentSourceStateAndBookmarks() {
        val bookId = insertBook()
        val documentId = insertDocument(bookId)
        insertManagedSource(documentId)
        insertReadingState(documentId)
        insertBookmark(documentId)

        val otherBookId = insertBook()
        val otherDocumentId = insertDocument(otherBookId)
        insertManagedSource(otherDocumentId)
        insertBookmark(otherDocumentId)

        database.write { connection ->
            connection.execSQL("DELETE FROM books WHERE id = ?", listOf(bookId))
        }

        assertEquals(1, count("books"))
        assertEquals(1, count("documents"))
        assertEquals(1, count("document_sources"))
        assertEquals(0, count("reading_states"))
        assertEquals(1, count("bookmarks"))
        assertEquals(
            otherDocumentId,
            database.read { connection ->
                connection.query("SELECT id FROM documents").single().string("id")
            },
        )
        assertTrue(foreignKeyViolations().isEmpty())
    }

    @Test
    fun deletingDocumentCascadesToSourceStateAndBookmarksButKeepsBook() {
        val bookId = insertBook()
        val documentId = insertDocument(bookId)
        insertManagedSource(documentId)
        insertReadingState(documentId)
        insertBookmark(documentId)

        database.write { connection ->
            connection.execSQL("DELETE FROM documents WHERE id = ?", listOf(documentId))
        }

        assertEquals(1, count("books"))
        assertEquals(0, count("documents"))
        assertEquals(0, count("document_sources"))
        assertEquals(0, count("reading_states"))
        assertEquals(0, count("bookmarks"))
        assertTrue(foreignKeyViolations().isEmpty())
    }

    @Test
    fun writeTransactionRollsBackAllChangesWhenBlockThrows() {
        val keptBookId = insertBook(title = "Остаётся")
        val removedBookId = insertBook(title = "Удаляется")
        val removedDocumentId = insertDocument(removedBookId)
        insertManagedSource(removedDocumentId)
        insertBookmark(removedDocumentId)

        val failure = assertThrows(IllegalStateException::class.java) {
            database.write { connection ->
                connection.execSQL(
                    "INSERT INTO books(id, title, created_at, updated_at) VALUES(?, ?, ?, ?)",
                    listOf(newId(), "Новая", 1L, 1L),
                )
                connection.execSQL("DELETE FROM books WHERE id = ?", listOf(removedBookId))
                error("Сбой внутри транзакции")
            }
        }
        assertEquals("Сбой внутри транзакции", failure.message)

        assertEquals(2, count("books"))
        assertEquals(1, count("documents"))
        assertEquals(1, count("document_sources"))
        assertEquals(1, count("bookmarks"))
        val bookIds = database.read { connection ->
            connection.query("SELECT id FROM books").map { row -> row.string("id") }.toSet()
        }
        assertEquals(setOf(keptBookId, removedBookId), bookIds)
        assertTrue(foreignKeyViolations().isEmpty())

        // После отката база снова принимает транзакции.
        insertBook(title = "После отката")
        assertEquals(3, count("books"))
    }

    @Test
    fun cursorAdapterMapsNullIntegerRealTextAndBlobColumns() {
        database.write { connection ->
            connection.execSQL(
                """
                CREATE TABLE adapter_probe(
                    id INTEGER PRIMARY KEY,
                    int_value INTEGER,
                    real_value REAL,
                    text_value TEXT,
                    blob_value BLOB,
                    null_value TEXT
                )
                """.trimIndent(),
            )
            connection.execSQL(
                """
                INSERT INTO adapter_probe(id, int_value, real_value, text_value, blob_value, null_value)
                VALUES(?, ?, ?, ?, ?, ?)
                """.trimIndent(),
                listOf(1L, -42L, 2.5, "текст", byteArrayOf(1, 2, 3), null),
            )
        }

        val row = database.read { connection ->
            connection.query(
                """
                SELECT int_value, real_value, text_value, blob_value, null_value
                FROM adapter_probe WHERE id = ?
                """.trimIndent(),
                listOf(1),
            ).single()
        }
        assertEquals(-42L, row.long("int_value"))
        assertEquals(-42, row.int("int_value"))
        assertEquals(2.5, row.double("real_value"), 0.0)
        assertEquals("текст", row.string("text_value"))
        assertNull(row.stringOrNull("null_value"))
        assertNull(row.longOrNull("null_value"))
        assertNull(row.doubleOrNull("null_value"))
        assertNull("BLOB не должен читаться как строка", row.stringOrNull("blob_value"))
        // Публичного blob-геттера у SqlRow нет; проверяем, что адаптер
        // действительно прочитал BLOB через getBlob, а не подменил типом.
        assertArrayEquals(byteArrayOf(1, 2, 3), row.rawValue("blob_value") as ByteArray)

        database.write { connection ->
            connection.execSQL(
                """
                INSERT INTO adapter_probe(id, int_value, real_value, text_value, blob_value, null_value)
                VALUES(?, ?, ?, ?, ?, ?)
                """.trimIndent(),
                listOf(2L, null, null, null, null, null),
            )
        }
        val nullRow = database.read { connection ->
            connection.query(
                "SELECT int_value, real_value, text_value, blob_value, null_value FROM adapter_probe WHERE id = ?",
                listOf(2),
            ).single()
        }
        assertNull(nullRow.longOrNull("int_value"))
        assertNull(nullRow.doubleOrNull("real_value"))
        assertNull(nullRow.stringOrNull("text_value"))
        assertNull(nullRow.rawValue("blob_value"))
        assertNull(nullRow.stringOrNull("null_value"))
        assertEquals(2, count("adapter_probe"))
    }

    @Test
    fun reopeningDatabaseKeepsBooksReadingStatesAndPreferences() {
        val bookId = insertBook(title = "Сохраняется", createdAt = 10, updatedAt = 20, lastOpenedAt = 30)
        val documentId = insertDocument(bookId)
        insertManagedSource(documentId)
        insertReadingState(documentId, progress = 0.75)
        insertBookmark(documentId)
        database.write { connection ->
            connection.execSQL(
                """
                UPDATE reader_preferences
                SET text_scale = ?, theme = ?, font_family = ?, line_height = ?, margins = ?, updated_at = ?
                WHERE id = 1
                """.trimIndent(),
                listOf(1.5, "DARK", "Literata", 1.4, 24.0, 77L),
            )
        }

        database.close()
        database = RoboReaderDatabase(context, databaseName)

        val book = database.read { connection ->
            connection.query("SELECT id, title, created_at, updated_at, last_opened_at FROM books").single()
        }
        assertEquals(bookId, book.string("id"))
        assertEquals("Сохраняется", book.string("title"))
        assertEquals(10L, book.long("created_at"))
        assertEquals(20L, book.long("updated_at"))
        assertEquals(30L, book.long("last_opened_at"))
        assertEquals(1, count("documents"))
        assertEquals(1, count("document_sources"))
        assertEquals(1, count("books"))
        assertEquals(
            0.75,
            database.read { connection ->
                connection.query("SELECT progress_fraction FROM reading_states").single()
                    .double("progress_fraction")
            },
            0.0,
        )
        assertEquals(1, count("bookmarks"))

        val preferences = database.read { connection ->
            connection.query(
                "SELECT text_scale, theme, font_family, line_height, margins, updated_at FROM reader_preferences",
            ).single()
        }
        assertEquals(1.5, preferences.double("text_scale"), 0.0)
        assertEquals("DARK", preferences.string("theme"))
        assertEquals("Literata", preferences.string("font_family"))
        assertEquals(1.4, preferences.double("line_height"), 0.0)
        assertEquals(24.0, preferences.double("margins"), 0.0)
        assertEquals(77L, preferences.long("updated_at"))

        assertEquals("wal", journalMode().lowercase())
        assertEquals(1, foreignKeys())
        assertEquals(5000, busyTimeout())
        assertTrue(foreignKeyViolations().isEmpty())
    }

    @Test
    fun onUpgradeFromEmptyDatabaseCreatesSchemaV1() {
        // Пустая база без SQLiteOpenHelper: onUpgrade получает oldVersion = 0
        // и обязан применить нормативную миграцию 1.
        val raw = context.openOrCreateDatabase(databaseName, Context.MODE_PRIVATE, null)
        try {
            raw.beginTransaction()
            try {
                database.onUpgrade(raw, 0, ReaderSchema.VERSION)
                raw.version = ReaderSchema.VERSION
                raw.setTransactionSuccessful()
            } finally {
                raw.endTransaction()
            }

            val connection = AndroidConnection(raw)
            assertEquals(
                1,
                connection.query("PRAGMA user_version").single().int("user_version"),
            )
            val tables = connection.query(
                "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%'",
            ).map { row -> row.string("name") }.filterNot { name -> name == "android_metadata" }.toSet()
            assertEquals(
                setOf(
                    "books",
                    "documents",
                    "document_sources",
                    "reading_states",
                    "reader_preferences",
                    "bookmarks",
                ),
                tables,
            )
            val preferences = connection.query(
                "SELECT text_scale, theme, font_family, line_height, margins, updated_at FROM reader_preferences",
            ).single()
            assertEquals(1.0, preferences.double("text_scale"), 0.0)
            assertEquals("SYSTEM", preferences.string("theme"))
            assertNull(preferences.stringOrNull("font_family"))
            assertNull(preferences.doubleOrNull("line_height"))
            assertNull(preferences.doubleOrNull("margins"))
            assertEquals(0L, preferences.long("updated_at"))
            assertEquals(
                1,
                connection.query("SELECT COUNT(*) AS total FROM reader_preferences").single().int("total"),
            )
            assertTrue(connection.query("PRAGMA foreign_key_check").isEmpty())

            // Повторная миграция на актуальную версию — no-op, строки не дублируются.
            raw.beginTransaction()
            try {
                ReaderSchema.migrate(connection, 1, ReaderSchema.VERSION)
                raw.setTransactionSuccessful()
            } finally {
                raw.endTransaction()
            }
            assertEquals(
                1,
                connection.query("SELECT COUNT(*) AS total FROM reader_preferences").single().int("total"),
            )
            assertEquals(1, connection.query("PRAGMA user_version").single().int("user_version"))
        } finally {
            raw.close()
        }
    }

    private fun userVersion(): Int = database.read { connection ->
        connection.query("PRAGMA user_version").single().int("user_version")
    }

    // busy_timeout/synchronous/foreign_keys — свойства соединения. В WAL
    // Robolectric чтение может уйти на другое соединение пула; проверяем
    // primary/writable-соединение, к которому продакшн применяет PRAGMA явно.
    private fun foreignKeys(): Int = database.write { connection ->
        connection.query("PRAGMA foreign_keys").single().int("foreign_keys")
    }

    private fun busyTimeout(): Int = database.write { connection ->
        connection.query("PRAGMA busy_timeout").single().int("timeout")
    }

    private fun synchronous(): Int = database.write { connection ->
        connection.query("PRAGMA synchronous").single().int("synchronous")
    }

    private fun journalMode(): String = database.read { connection ->
        connection.query("PRAGMA journal_mode").single().string("journal_mode")
    }

    private fun foreignKeyViolations(): List<SqlRow> = database.read { connection ->
        connection.query("PRAGMA foreign_key_check")
    }

    private fun objectNames(type: String): Set<String> = database.read { connection ->
        connection.query(
            "SELECT name FROM sqlite_master WHERE type = ? AND name NOT LIKE 'sqlite_%'",
            listOf(type),
        ).map { row -> row.string("name") }
            .filterNot { name -> name == "android_metadata" }
            .toSet()
    }

    private fun count(table: String): Int = database.read { connection ->
        connection.query("SELECT COUNT(*) AS total FROM $table").single().int("total")
    }

    private fun assertConstraintViolation(block: () -> Unit) {
        assertThrows(SQLiteConstraintException::class.java) { block() }
    }

    private fun newId(): String = UUID.randomUUID().toString()

    private fun insertBook(
        id: String = newId(),
        title: String = "Книга",
        createdAt: Long = 1_000,
        updatedAt: Long = 1_000,
        lastOpenedAt: Long? = null,
    ): String {
        database.write { connection ->
            connection.execSQL(
                "INSERT INTO books(id, title, created_at, updated_at, last_opened_at) VALUES(?, ?, ?, ?, ?)",
                listOf(id, title, createdAt, updatedAt, lastOpenedAt),
            )
        }
        return id
    }

    private fun insertDocument(
        bookId: String,
        id: String = newId(),
        format: String = "TXT",
        sha256: String = "a".repeat(64),
        sizeBytes: Long = 1_024,
        importedAt: Long = 2_000,
    ): String {
        database.write { connection ->
            connection.execSQL(
                "INSERT INTO documents(id, book_id, format, sha256, size_bytes, imported_at) VALUES(?, ?, ?, ?, ?, ?)",
                listOf(id, bookId, format, sha256, sizeBytes, importedAt),
            )
        }
        return id
    }

    private fun insertSource(
        documentId: String,
        storageKind: String,
        relativePath: String?,
        contentUri: String?,
        displayName: String = "book.txt",
    ) {
        database.write { connection ->
            connection.execSQL(
                """
                INSERT INTO document_sources(document_id, storage_kind, relative_path, content_uri, display_name)
                VALUES(?, ?, ?, ?, ?)
                """.trimIndent(),
                listOf(documentId, storageKind, relativePath, contentUri, displayName),
            )
        }
    }

    private fun insertManagedSource(
        documentId: String,
        relativePath: String = "objects/$documentId.bin",
        displayName: String = "book.txt",
    ) {
        insertSource(documentId, "MANAGED", relativePath, null, displayName)
    }

    private fun insertReadingState(
        documentId: String,
        locatorJson: String = "{\"version\":1}",
        progress: Double = 0.5,
        updatedAt: Long = 3_000,
    ) {
        database.write { connection ->
            connection.execSQL(
                "INSERT INTO reading_states(document_id, locator_json, progress_fraction, updated_at) VALUES(?, ?, ?, ?)",
                listOf(documentId, locatorJson, progress, updatedAt),
            )
        }
    }

    private fun insertBookmark(
        documentId: String,
        id: String = newId(),
        startLocatorJson: String = "{\"start\":true}",
        endLocatorJson: String? = null,
        quote: String? = null,
        comment: String = "",
        createdAt: Long = 4_000,
        updatedAt: Long = 4_000,
    ): String {
        database.write { connection ->
            connection.execSQL(
                """
                INSERT INTO bookmarks(
                    id, document_id, start_locator_json, end_locator_json,
                    quote, comment, created_at, updated_at
                ) VALUES(?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent(),
                listOf(
                    id,
                    documentId,
                    startLocatorJson,
                    endLocatorJson,
                    quote,
                    comment,
                    createdAt,
                    updatedAt,
                ),
            )
        }
        return id
    }

    /**
     * SqlRow не отдаёт BLOB публичным геттером, но адаптер обязан положить
     * в map именно ByteArray. Достаём значение для проверки типа BLOB.
     */
    private fun SqlRow.rawValue(column: String): Any? {
        val field = SqlRow::class.java.getDeclaredField("values")
        field.isAccessible = true
        val values = field.get(this) as Map<*, *>
        return values[column]
    }
}
