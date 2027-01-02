package io.github.psychocorn.reader.platform.library.db

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.psychocorn.reader.core.library.model.Book
import io.github.psychocorn.reader.core.library.model.BookId
import io.github.psychocorn.reader.core.library.model.Bookmark
import io.github.psychocorn.reader.core.library.model.BookmarkId
import io.github.psychocorn.reader.core.library.model.ContentUri
import io.github.psychocorn.reader.core.library.model.LibraryDocument
import io.github.psychocorn.reader.core.library.model.LibraryEntry
import io.github.psychocorn.reader.core.library.model.ReadingSnapshot
import io.github.psychocorn.reader.core.library.model.SourceBinding
import io.github.psychocorn.reader.rendering.api.codec.LocatorCodec
import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.PositionAnchor
import io.github.psychocorn.reader.rendering.api.model.RenderPreferences
import io.github.psychocorn.reader.rendering.api.model.ReaderTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.UUID

/**
 * SQLite-репозитории на настоящей SQLite Robolectric (native-режим по
 * умолчанию в 4.18.1, SDK 35).
 *
 * Репозитории работают через [SqlDatabase]; тест подменяет драйвер
 * [RoboReaderDatabase], не меняя SQL. Для закладок передаётся
 * `Dispatchers.Unconfined` / `UnconfinedTestDispatcher`, чтобы Flow-проверки
 * были синхронными и детерминированными без Thread.sleep.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class SqliteRepositoriesTest {
    private lateinit var context: Context
    private lateinit var databaseName: String
    private lateinit var database: RoboReaderDatabase
    private lateinit var library: SqliteLibraryRepository
    private lateinit var reading: SqliteReadingRepository
    private lateinit var preferences: SqlitePreferencesRepository
    private lateinit var bookmarks: SqliteBookmarkRepository
    private var clock: Long = 1_000L

    private val shaA: String = "a".repeat(64)
    private val shaB: String = "b".repeat(64)

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        databaseName = "reader-repositories-${UUID.randomUUID()}.db"
        database = RoboReaderDatabase(context, databaseName)
        library = SqliteLibraryRepository(database) { clock }
        reading = SqliteReadingRepository(database)
        preferences = SqlitePreferencesRepository(database) { clock }
        bookmarks = SqliteBookmarkRepository(database, Dispatchers.Unconfined)
    }

    @After
    fun tearDown() {
        database.close()
        context.deleteDatabase(databaseName)
    }

    @Test
    fun insertObserveRefreshAndGetBookReturnFullEntry() = runBlocking {
        assertTrue(library.observeLibrary().first().isEmpty())

        val book = bookId(1)
        val document = documentId(2)
        val source = managedSource(
            document,
            path = "objects/${document.value}.bin",
            displayName = "report.pdf",
        )
        val expected = insertEntry(
            bookId = book,
            documentId = document,
            title = "Отчёт",
            createdAt = 100,
            updatedAt = 200,
            lastOpenedAt = null,
            format = DocumentFormat.PDF,
            sha256 = shaA,
            sizeBytes = 4096,
            importedAt = 300,
            source = source,
        )

        assertEquals(36, book.value.length)
        assertEquals(36, document.value.length)
        assertEquals(listOf(expected), library.observeLibrary().first())
        assertEquals(listOf(expected), library.refresh())
        assertEquals(expected, library.getBook(book))
        assertNull(library.getBook(bookId(999)))
        assertEquals(
            LibraryEntry(
                book = Book(BookId(uuid(1)), "Отчёт", 100, 200, null),
                document = LibraryDocument(
                    id = DocumentId(uuid(2)),
                    bookId = BookId(uuid(1)),
                    format = DocumentFormat.PDF,
                    sha256 = shaA,
                    sizeBytes = 4096,
                    importedAt = 300,
                ),
                source = SourceBinding.Managed(
                    displayName = "report.pdf",
                    relativePath = "objects/${uuid(2)}.bin",
                ),
                progressFraction = null,
            ),
            library.getBook(book),
        )
        assertTrue(library.linkedContentUris().isEmpty())
        assertEquals(0, library.countLinkedReferences("content://reader.test/missing"))
    }

    @Test
    fun libraryOrdersByLastOpenedNullsLastThenCreatedAt() = runBlocking {
        val neverOlder = insertEntry(
            bookId(11),
            documentId(12),
            title = "never-older",
            createdAt = 100,
            updatedAt = 100,
            lastOpenedAt = null,
        )
        val neverNewer = insertEntry(
            bookId(13),
            documentId(14),
            title = "never-newer",
            createdAt = 200,
            updatedAt = 200,
            lastOpenedAt = null,
        )
        val openedEarly = insertEntry(
            bookId(15),
            documentId(16),
            title = "opened-early",
            createdAt = 50,
            updatedAt = 50,
            lastOpenedAt = 1_000,
        )
        val openedLate = insertEntry(
            bookId(17),
            documentId(18),
            title = "opened-late",
            createdAt = 60,
            updatedAt = 60,
            lastOpenedAt = 2_000,
        )
        val tiedNewer = insertEntry(
            bookId(19),
            documentId(20),
            title = "tied-newer",
            createdAt = 300,
            updatedAt = 300,
            lastOpenedAt = 2_000,
        )

        val expectedOrder = listOf(
            tiedNewer.book.id,
            openedLate.book.id,
            openedEarly.book.id,
            neverNewer.book.id,
            neverOlder.book.id,
        )
        assertEquals(expectedOrder, library.refresh().map { entry -> entry.book.id })
        assertEquals(expectedOrder, library.observeLibrary().first().map { entry -> entry.book.id })
    }

    @Test
    fun markOpenedUpdatesLastOpenedAtAndMovesBookToFront() = runBlocking {
        val neverOpened = insertEntry(
            bookId(21),
            documentId(22),
            title = "never-opened",
            createdAt = 100,
            updatedAt = 100,
            lastOpenedAt = null,
        )
        val alreadyOpened = insertEntry(
            bookId(23),
            documentId(24),
            title = "already-opened",
            createdAt = 200,
            updatedAt = 200,
            lastOpenedAt = 500,
        )
        assertEquals(
            listOf(alreadyOpened.book.id, neverOpened.book.id),
            library.refresh().map { entry -> entry.book.id },
        )

        assertTrue(library.markOpened(neverOpened.book.id, 900))

        val entries = library.observeLibrary().first()
        assertEquals(
            listOf(neverOpened.book.id, alreadyOpened.book.id),
            entries.map { entry -> entry.book.id },
        )
        val opened = entries.first()
        assertEquals(900L, opened.book.lastOpenedAt)
        assertEquals(100L, opened.book.createdAt)
        assertEquals(neverOpened.book.updatedAt, opened.book.updatedAt)
        assertEquals(neverOpened.document, opened.document)
        assertEquals(neverOpened.source, opened.source)

        assertFalse(library.markOpened(bookId(999), 1_000))
        assertEquals(
            listOf(neverOpened.book.id, alreadyOpened.book.id),
            library.observeLibrary().first().map { entry -> entry.book.id },
        )
    }

    @Test
    fun updateSourceChangesOnlySourceAndBookUpdatedAt() = runBlocking {
        val book = bookId(31)
        val document = documentId(32)
        val original = insertEntry(
            bookId = book,
            documentId = document,
            title = "Книга",
            createdAt = 100,
            updatedAt = 200,
            lastOpenedAt = 300,
            format = DocumentFormat.EPUB,
            sha256 = shaA,
            sizeBytes = 2_048,
            importedAt = 150,
            source = managedSource(
                document,
                path = "objects/${document.value}.bin",
                displayName = "old.epub",
            ),
        )
        clock = 777
        val replacement = linkedSource("content://reader.test/relinked/32", "new.epub")

        assertTrue(library.updateSource(document, replacement))

        val updated = library.getBook(book) ?: error("Книга должна остаться в библиотеке")
        assertEquals(replacement, updated.source)
        assertEquals(original.book.copy(updatedAt = 777), updated.book)
        assertEquals(original.document, updated.document)
        assertEquals(listOf(updated), library.observeLibrary().first())

        val sourceRow = database.read { connection ->
            connection.query(
                "SELECT storage_kind, relative_path, content_uri, display_name FROM document_sources WHERE document_id = ?",
                listOf(document.value),
            ).single()
        }
        assertEquals("LINKED", sourceRow.string("storage_kind"))
        assertNull(sourceRow.stringOrNull("relative_path"))
        assertEquals("content://reader.test/relinked/32", sourceRow.string("content_uri"))
        assertEquals("new.epub", sourceRow.string("display_name"))
        assertEquals(1, count("documents"))
        assertEquals(1, count("document_sources"))

        assertFalse(library.updateSource(documentId(999), replacement))
        assertEquals(updated, library.getBook(book))
    }

    @Test
    fun replaceDocumentReplacesVersionAndCascadesStateAndBookmarks() = runBlocking {
        val book = bookId(41)
        val oldDocument = documentId(42)
        val oldBookmark = bookmarkId(43)
        insertEntry(
            bookId = book,
            documentId = oldDocument,
            title = "Книга",
            createdAt = 100,
            updatedAt = 200,
            lastOpenedAt = 150,
            format = DocumentFormat.TXT,
            source = managedSource(oldDocument),
        )
        val oldLocator = pageLocator(oldDocument, pageIndex = 3, offsetY = 4.5, progression = 0.5)
        reading.save(oldDocument, oldLocator, progressFraction = 0.5, at = 500)
        bookmarks.add(bookmark(oldBookmark, oldDocument, createdAt = 600, updatedAt = 600))
        assertEquals(0.5, library.getBook(book)!!.progressFraction!!, 0.0)

        val newDocument = documentId(44)
        val newSource = linkedSource("content://reader.test/new-version", "new.epub")
        val newDocumentValue = LibraryDocument(
            id = newDocument,
            bookId = book,
            format = DocumentFormat.EPUB,
            sha256 = shaB,
            sizeBytes = 9_999,
            importedAt = 1_000,
        )
        clock = 1_000

        assertTrue(library.replaceDocument(book, newDocumentValue, newSource))

        val replaced = library.getBook(book) ?: error("Книга должна сохраниться")
        assertEquals(book, replaced.book.id)
        assertEquals("Книга", replaced.book.title)
        assertEquals(100L, replaced.book.createdAt)
        assertEquals(150L, replaced.book.lastOpenedAt)
        assertEquals(1_000L, replaced.book.updatedAt)
        assertEquals(newDocumentValue, replaced.document)
        assertEquals(newSource, replaced.source)
        assertNull(replaced.progressFraction)

        assertNull(reading.load(oldDocument))
        assertNull(reading.load(newDocument))
        assertTrue(bookmarks.list(oldDocument).isEmpty())
        assertEquals(1, count("documents"))
        assertEquals(1, count("document_sources"))
        assertEquals(0, count("reading_states"))
        assertEquals(0, count("bookmarks"))
        assertEquals(
            newDocument.value,
            database.read { connection ->
                connection.query("SELECT id FROM documents").single().string("id")
            },
        )
        assertEquals(listOf(replaced), library.observeLibrary().first())
        assertTrue(database.read { connection -> connection.query("PRAGMA foreign_key_check").isEmpty() })
    }

    @Test
    fun replaceDocumentRejectsForeignDocumentAndUnknownBookWithoutChanges() = runBlocking {
        val book = bookId(45)
        val document = documentId(46)
        val original = insertEntry(book, document, title = "Книга")
        val otherBook = bookId(47)

        // document.bookId не совпадает с bookId.
        clock = 5_000
        assertFalse(
            library.replaceDocument(
                otherBook,
                LibraryDocument(
                    id = documentId(48),
                    bookId = book,
                    format = DocumentFormat.PDF,
                    sha256 = shaB,
                    sizeBytes = 10,
                    importedAt = 5_000,
                ),
                managedSource(documentId(48)),
            ),
        )
        // document.bookId совпадает с несуществующей книгой.
        val missingBook = bookId(49)
        assertFalse(
            library.replaceDocument(
                missingBook,
                LibraryDocument(
                    id = documentId(50),
                    bookId = missingBook,
                    format = DocumentFormat.PDF,
                    sha256 = shaB,
                    sizeBytes = 10,
                    importedAt = 5_000,
                ),
                managedSource(documentId(50)),
            ),
        )

        assertEquals(original, library.getBook(book))
        assertEquals(1, count("documents"))
        assertEquals(1, count("document_sources"))
        assertEquals(original, library.observeLibrary().first().single())
    }

    @Test
    fun replaceDocumentRollsBackWholeVersionWhenNewSourceIsRejected() = runBlocking {
        val keptBook = bookId(51)
        val keptDocument = documentId(52)
        val otherBook = bookId(53)
        val otherDocument = documentId(54)
        val sharedPath = "objects/shared-rollback.bin"

        insertEntry(
            keptBook,
            keptDocument,
            title = "Книга",
            source = managedSource(keptDocument),
        )
        insertEntry(
            otherBook,
            otherDocument,
            title = "Другая",
            source = managedSource(otherDocument, path = sharedPath),
        )

        val locator = flowLocator(keptDocument, scheme = "webflow-v1", value = "char:5", progression = 0.4)
        reading.save(keptDocument, locator, progressFraction = 0.4, at = 400)
        bookmarks.add(bookmark(bookmarkId(55), keptDocument, start = locator, createdAt = 410, updatedAt = 410))
        val before = library.getBook(keptBook) ?: error("Книга должна существовать")

        val replacementId = documentId(56)
        clock = 5_000
        val error = runCatching {
            library.replaceDocument(
                keptBook,
                LibraryDocument(
                    id = replacementId,
                    bookId = keptBook,
                    format = DocumentFormat.PDF,
                    sha256 = shaB,
                    sizeBytes = 20,
                    importedAt = 5_000,
                ),
                // relative_path уже занят источником другой книги.
                managedSource(replacementId, path = sharedPath),
            )
        }.exceptionOrNull()
        assertTrue(
            "Ожидалось нарушение UNIQUE(relative_path), было: $error",
            error is SQLiteConstraintException,
        )

        assertEquals(before, library.getBook(keptBook))
        assertEquals(ReadingSnapshot(locator, 0.4, 400), reading.load(keptDocument))
        assertEquals(1, bookmarks.list(keptDocument).size)
        assertEquals(2, count("documents"))
        assertEquals(2, count("document_sources"))
        assertEquals(1, count("reading_states"))
        assertEquals(1, count("bookmarks"))
        assertEquals(
            before,
            library.refresh().first { entry -> entry.book.id == keptBook },
        )
        assertTrue(database.read { connection -> connection.query("PRAGMA foreign_key_check").isEmpty() })
    }

    @Test
    fun deleteReturnsTrueOnceAndFalseAfterwardsAndClearsSnapshot() = runBlocking {
        val book = bookId(61)
        val document = documentId(62)
        insertEntry(book, document, title = "Удаляемая")
        reading.save(document, pageLocator(document, 0), progressFraction = 0.2, at = 100)
        bookmarks.add(bookmark(bookmarkId(63), document, createdAt = 100, updatedAt = 100))

        assertTrue(library.delete(book))
        assertFalse(library.delete(book))
        assertNull(library.getBook(book))
        assertTrue(library.observeLibrary().first().isEmpty())
        assertEquals(0, count("books"))
        assertEquals(0, count("documents"))
        assertEquals(0, count("document_sources"))
        assertEquals(0, count("reading_states"))
        assertEquals(0, count("bookmarks"))
        assertTrue(database.read { connection -> connection.query("PRAGMA foreign_key_check").isEmpty() })
    }

    @Test
    fun insertRollsBackBookAndDocumentWhenSourceIsRejected() = runBlocking {
        val book = bookId(71)
        val document = documentId(72)
        val error = runCatching {
            library.insert(
                Book(book, "Книга", 1, 1),
                LibraryDocument(document, book, DocumentFormat.TXT, shaA, 1, 1),
                SourceBinding.Linked(displayName = "bad", contentUri = ContentUri("")),
            )
        }.exceptionOrNull()
        assertTrue(
            "Ожидалось нарушение CHECK(document_sources), было: $error",
            error is SQLiteConstraintException,
        )
        assertEquals(0, count("books"))
        assertEquals(0, count("documents"))
        assertEquals(0, count("document_sources"))
        assertTrue(library.observeLibrary().first().isEmpty())
        assertNull(library.getBook(book))
    }

    @Test
    fun linkedContentUrisAndReferenceCountsTrackLinkedSources() = runBlocking {
        val sharedUri = "content://reader.test/shared"
        val otherUri = "content://reader.test/other"
        val first = insertEntry(bookId(81), documentId(82), source = linkedSource(sharedUri, "a.txt"))
        val second = insertEntry(bookId(83), documentId(84), source = linkedSource(sharedUri, "b.txt"))
        val managed = insertEntry(bookId(85), documentId(86), source = managedSource(documentId(86)))
        val third = insertEntry(bookId(87), documentId(88), source = linkedSource(otherUri, "c.txt"))

        assertEquals(setOf(sharedUri, otherUri), library.linkedContentUris())
        assertEquals(2, library.countLinkedReferences(sharedUri))
        assertEquals(1, library.countLinkedReferences(otherUri))
        assertEquals(0, library.countLinkedReferences("content://reader.test/missing"))

        assertTrue(library.delete(first.book.id))
        assertEquals(1, library.countLinkedReferences(sharedUri))
        assertEquals(setOf(sharedUri, otherUri), library.linkedContentUris())

        val converted = linkedSource(sharedUri, "converted.txt")
        assertTrue(library.updateSource(managed.document.id, converted))
        assertEquals(2, library.countLinkedReferences(sharedUri))
        assertEquals(converted, library.getBook(managed.book.id)?.source)

        assertTrue(library.delete(second.book.id))
        assertEquals(1, library.countLinkedReferences(sharedUri))
        assertTrue(library.delete(third.book.id))
        assertEquals(0, library.countLinkedReferences(otherUri))
        assertEquals(setOf(sharedUri), library.linkedContentUris())
        assertEquals(1, library.countLinkedReferences(sharedUri))
    }

    @Test
    fun readingRoundTripsPageAndFlowAndOverwritesTheSameRow() = runBlocking {
        val book = bookId(91)
        val document = documentId(92)
        insertEntry(book, document, title = "Чтение")

        val page = Locator(
            documentId = document,
            anchor = PositionAnchor.Page(pageIndex = 7, offsetY = 12.5),
            progression = 0.25,
        )
        reading.save(document, page, progressFraction = 0.25, at = 111)
        assertEquals(ReadingSnapshot(page, 0.25, 111), reading.load(document))

        val flow = Locator(
            documentId = document,
            anchor = PositionAnchor.Flow(
                scheme = "webflow-v1",
                sectionId = "chapter-2",
                value = "char:42",
            ),
            progression = 0.75,
        )
        reading.save(document, flow, progressFraction = 0.75, at = 222)
        assertEquals(ReadingSnapshot(flow, 0.75, 222), reading.load(document))
        assertEquals(1, count("reading_states"))

        val barePage = Locator(document, PositionAnchor.Page(pageIndex = 0))
        reading.save(document, barePage, progressFraction = 1.0, at = 333)
        assertEquals(ReadingSnapshot(barePage, 1.0, 333), reading.load(document))
        assertEquals(1, count("reading_states"))
    }

    @Test
    fun readingSaveClampsProgressAndRejectsLocatorOfAnotherDocument() = runBlocking {
        val book = bookId(93)
        val document = documentId(94)
        insertEntry(book, document)
        val locator = pageLocator(document, pageIndex = 1, progression = 0.3)

        reading.save(document, locator, progressFraction = 2.5, at = 10)
        assertEquals(1.0, reading.load(document)!!.progressFraction, 0.0)
        reading.save(document, locator, progressFraction = -0.4, at = 11)
        assertEquals(0.0, reading.load(document)!!.progressFraction, 0.0)
        reading.save(document, locator, progressFraction = Double.NaN, at = 12)
        assertEquals(ReadingSnapshot(locator, 0.0, 12), reading.load(document))

        val foreignLocator = pageLocator(documentId(999), pageIndex = 1)
        val error = runCatching {
            reading.save(document, foreignLocator, progressFraction = 0.1, at = 13)
        }.exceptionOrNull()
        assertTrue("Ожидалось IllegalArgumentException, было: $error", error is IllegalArgumentException)
        assertEquals(ReadingSnapshot(locator, 0.0, 12), reading.load(document))
    }

    @Test
    fun readingLoadReturnsNullForCorruptJsonOrForeignDocumentButKeepsTheRow() = runBlocking {
        val book = bookId(95)
        val document = documentId(96)
        insertEntry(book, document)
        val locator = pageLocator(document, pageIndex = 2)
        reading.save(document, locator, progressFraction = 0.4, at = 100)

        database.write { connection ->
            connection.execSQL(
                "UPDATE reading_states SET locator_json = ? WHERE document_id = ?",
                listOf("{не json", document.value),
            )
        }
        assertNull(reading.load(document))
        assertEquals("Повреждённая строка не удаляется", 1, count("reading_states"))

        val foreignJson = LocatorCodec.encode(
            Locator(documentId(999), PositionAnchor.Page(pageIndex = 3)),
        )
        database.write { connection ->
            connection.execSQL(
                "UPDATE reading_states SET locator_json = ? WHERE document_id = ?",
                listOf(foreignJson, document.value),
            )
        }
        assertNull(reading.load(document))
        assertEquals(1, count("reading_states"))

        reading.save(document, locator, progressFraction = 0.4, at = 101)
        assertEquals(ReadingSnapshot(locator, 0.4, 101), reading.load(document))
    }

    @Test
    fun readingSaveForUnknownDocumentFailsForeignKeyAndWritesNothing() = runBlocking {
        val unknown = documentId(97)
        val locator = pageLocator(unknown, pageIndex = 0)
        val error = runCatching {
            reading.save(unknown, locator, progressFraction = 0.1, at = 1)
        }.exceptionOrNull()
        assertTrue("Ожидалось нарушение FK, было: $error", error is SQLiteConstraintException)
        assertNull(reading.load(unknown))
        assertEquals(0, count("reading_states"))
    }

    @Test
    fun preferencesLoadDefaultsAndPersistAllChosenFields() = runBlocking {
        assertEquals(RenderPreferences(), preferences.load())

        val chosen = RenderPreferences(
            textScale = 1.35f,
            theme = ReaderTheme.SEPIA,
            fontFamily = "Literata",
            lineHeight = 0.37f,
            margins = 123.5f,
        )
        clock = 555
        preferences.save(chosen)
        assertEquals(chosen, preferences.load())

        val row = database.read { connection ->
            connection.query(
                "SELECT text_scale, theme, font_family, line_height, margins, updated_at FROM reader_preferences",
            ).single()
        }
        assertEquals(1.35f.toDouble(), row.double("text_scale"), 0.0)
        assertEquals("SEPIA", row.string("theme"))
        assertEquals("Literata", row.string("font_family"))
        // Выбранные значения сохраняются как есть, даже если движок мог бы их отфильтровать.
        assertEquals(0.37f.toDouble(), row.double("line_height"), 0.0)
        assertEquals(123.5f.toDouble(), row.double("margins"), 0.0)
        assertEquals(555L, row.long("updated_at"))
        assertEquals(1, count("reader_preferences"))
    }

    @Test
    fun preferencesPersistNullFieldsAndAllThemes() = runBlocking {
        preferences.save(RenderPreferences())
        assertEquals(RenderPreferences(), preferences.load())

        ReaderTheme.entries.forEach { theme ->
            val value = RenderPreferences(textScale = 1.0f, theme = theme)
            preferences.save(value)
            assertEquals(value, preferences.load())
        }

        preferences.save(
            RenderPreferences(
                textScale = 2.0f,
                theme = ReaderTheme.DARK,
                fontFamily = "Serif",
                lineHeight = 1.6f,
                margins = 16f,
            ),
        )
        // Явные null-поля перезаписывают ранее сохранённые значения.
        preferences.save(RenderPreferences(textScale = 2.0f, theme = ReaderTheme.DARK))
        val loaded = preferences.load()
        assertEquals(RenderPreferences(textScale = 2.0f, theme = ReaderTheme.DARK), loaded)
        assertNull(loaded.fontFamily)
        assertNull(loaded.lineHeight)
        assertNull(loaded.margins)
        assertEquals(1, count("reader_preferences"))
    }

    @Test
    fun preferencesRejectInvalidTextScaleWithoutChangingStoredValues() = runBlocking {
        val saved = RenderPreferences(
            textScale = 1.2f,
            theme = ReaderTheme.LIGHT,
            fontFamily = "Serif",
            lineHeight = 1.5f,
            margins = 8f,
        )
        preferences.save(saved)

        listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY).forEach { scale ->
            val error = runCatching {
                preferences.save(RenderPreferences(textScale = scale))
            }.exceptionOrNull()
            assertTrue("textScale=$scale должен отвергаться require: $error", error is IllegalArgumentException)
        }
        assertEquals(saved, preferences.load())
        assertEquals(1, count("reader_preferences"))
    }

    @Test
    fun preferencesFallBackToDefaultsWhenRowIsMissing() = runBlocking {
        preferences.save(RenderPreferences(textScale = 2f, theme = ReaderTheme.DARK))
        database.write { connection -> connection.execSQL("DELETE FROM reader_preferences") }
        assertEquals(RenderPreferences(), preferences.load())
    }

    @Test
    fun preferencesSurviveCloseAndReopen() = runBlocking {
        val chosen = RenderPreferences(
            textScale = 2.1f,
            theme = ReaderTheme.DARK,
            fontFamily = "Literata",
            lineHeight = 1.3f,
            margins = 20.5f,
        )
        preferences.save(chosen)
        database.close()

        database = RoboReaderDatabase(context, databaseName)
        preferences = SqlitePreferencesRepository(database) { clock }

        assertEquals(chosen, preferences.load())
        assertEquals(1, count("reader_preferences"))
        assertEquals(
            "wal",
            database.read { connection ->
                connection.query("PRAGMA journal_mode").single().string("journal_mode").lowercase()
            },
        )
    }

    @Test
    fun bookmarksAddListAndObserveOrderedByCreatedAtThenId() = runBlocking {
        val book = bookId(111)
        val document = documentId(112)
        insertEntry(book, document, title = "Книга")
        val otherBook = bookId(113)
        val otherDocument = documentId(114)
        insertEntry(otherBook, otherDocument, title = "Другая")

        val later = bookmark(bookmarkId(105), document, createdAt = 300, updatedAt = 300, comment = "later")
        val second = bookmark(bookmarkId(104), document, createdAt = 200, updatedAt = 200, comment = "second")
        val first = bookmark(bookmarkId(103), document, createdAt = 200, updatedAt = 200, comment = "first")
        val foreign = bookmark(bookmarkId(106), otherDocument, createdAt = 1, updatedAt = 1)

        bookmarks.add(later)
        bookmarks.add(second)
        bookmarks.add(first)
        bookmarks.add(foreign)

        val expected = listOf(first, second, later)
        assertEquals(expected, bookmarks.list(document))
        assertEquals(expected, bookmarks.observe(document).first())
        assertEquals(listOf(foreign), bookmarks.list(otherDocument))
    }

    @Test
    fun bookmarksStoreRangeWithQuoteAndNormalizeBlankPointQuote() = runBlocking {
        val document = documentId(122)
        insertEntry(bookId(121), document, title = "Книга")
        val start = flowLocator(
            document,
            scheme = "webflow-v1",
            sectionId = "s1",
            value = "10",
            progression = 0.1,
        )
        val end = flowLocator(
            document,
            scheme = "webflow-v1",
            sectionId = "s1",
            value = "25",
            progression = 0.2,
        )
        val range = Bookmark(
            id = bookmarkId(123),
            documentId = document,
            start = start,
            end = end,
            quote = "  выделенный текст  ",
            comment = "комментарий",
            createdAt = 10,
            updatedAt = 11,
        )
        bookmarks.add(range)
        assertEquals(listOf(range), bookmarks.list(document))

        val pointWithoutQuote = bookmark(
            bookmarkId(124),
            document,
            start = pageLocator(document, 2),
            quote = null,
            createdAt = 20,
            updatedAt = 20,
        )
        val pointWithBlankQuote = bookmark(
            bookmarkId(125),
            document,
            start = pageLocator(document, 3),
            quote = "   ",
            createdAt = 30,
            updatedAt = 30,
        )
        val pointWithQuote = bookmark(
            bookmarkId(126),
            document,
            start = pageLocator(document, 4),
            quote = "строка",
            createdAt = 40,
            updatedAt = 40,
        )
        listOf(pointWithoutQuote, pointWithBlankQuote, pointWithQuote).forEach { bookmark ->
            bookmarks.add(bookmark)
        }

        val loaded = bookmarks.list(document)
        assertEquals(4, loaded.size)
        assertEquals(range, loaded[0])
        assertEquals(pointWithoutQuote, loaded[1])
        assertEquals(
            "Пробельная цитата точки нормализуется в NULL",
            pointWithBlankQuote.copy(quote = null),
            loaded[2],
        )
        assertEquals(pointWithQuote, loaded[3])
    }

    @Test
    fun bookmarkValidationRejectsForeignDocumentsEndWithoutQuoteAndDifferentFlowSchemes() = runBlocking {
        val document = documentId(132)
        insertEntry(bookId(131), document, title = "Книга")
        val otherDocument = documentId(134)
        insertEntry(bookId(133), otherDocument, title = "Другая")

        suspend fun expectRejected(bookmark: Bookmark, message: String) {
            val error = runCatching { bookmarks.add(bookmark) }.exceptionOrNull()
            assertTrue(
                "$message: ожидалось IllegalArgumentException, было: $error",
                error is IllegalArgumentException,
            )
        }

        expectRejected(
            bookmark(
                bookmarkId(135),
                document,
                start = pageLocator(otherDocument, 0),
                createdAt = 1,
                updatedAt = 1,
            ),
            "старт относится к другому документу",
        )
        expectRejected(
            bookmark(
                bookmarkId(136),
                document,
                start = pageLocator(document, 0),
                end = pageLocator(otherDocument, 1),
                quote = "цитата",
                createdAt = 1,
                updatedAt = 1,
            ),
            "конец относится к другому документу",
        )
        listOf<String?>(null, "", "   ").forEachIndexed { index, quote ->
            expectRejected(
                bookmark(
                    bookmarkId(137 + index),
                    document,
                    start = pageLocator(document, 0),
                    end = pageLocator(document, 1),
                    quote = quote,
                    createdAt = 1,
                    updatedAt = 1,
                ),
                "end без непустой цитаты: quote=$quote",
            )
        }
        expectRejected(
            bookmark(
                bookmarkId(140),
                document,
                start = flowLocator(document, scheme = "webflow-v1", value = "1"),
                end = flowLocator(document, scheme = "webflow-v2", value = "2"),
                quote = "цитата",
                createdAt = 1,
                updatedAt = 1,
            ),
            "разные схемы Flow",
        )

        assertEquals(0, count("bookmarks"))
        assertTrue(bookmarks.list(document).isEmpty())
        assertTrue(bookmarks.observe(document).first().isEmpty())
    }

    @Test
    fun updateCommentChangesOnlyCommentAndUpdatedAtAndDeleteIsIdempotent() = runBlocking {
        val document = documentId(152)
        insertEntry(bookId(151), document, title = "Книга")
        val original = bookmark(
            bookmarkId(153),
            document,
            start = flowLocator(document, scheme = "webflow-v1", value = "10", progression = 0.1),
            quote = "цитата",
            comment = "старый",
            createdAt = 100,
            updatedAt = 110,
        )
        bookmarks.add(original)

        assertTrue(bookmarks.updateComment(original.id, "новый", 999))
        val updated = bookmarks.list(document).single()
        assertEquals(original.copy(comment = "новый", updatedAt = 999), updated)
        assertEquals(original.createdAt, updated.createdAt)
        assertEquals(original.quote, updated.quote)
        assertEquals(original.start, updated.start)

        assertFalse(bookmarks.updateComment(bookmarkId(154), "нет закладки", 1_000))
        assertEquals(listOf(updated), bookmarks.list(document))

        assertTrue(bookmarks.delete(original.id))
        assertTrue(bookmarks.list(document).isEmpty())
        assertFalse(bookmarks.delete(original.id))
        assertFalse(bookmarks.updateComment(original.id, "после удаления", 1_001))
        assertEquals(0, count("bookmarks"))
    }

    @Test
    fun bookmarksCascadeWhenDocumentIsReplacedOrBookIsDeleted() = runBlocking {
        val bookA = bookId(161)
        val documentA = documentId(162)
        insertEntry(bookA, documentA, title = "A")
        bookmarks.add(bookmark(bookmarkId(163), documentA, createdAt = 10, updatedAt = 10))

        val bookB = bookId(164)
        val documentB = documentId(165)
        insertEntry(bookB, documentB, title = "B")
        bookmarks.add(bookmark(bookmarkId(166), documentB, createdAt = 20, updatedAt = 20))
        assertEquals(2, count("bookmarks"))

        val newDocumentA = documentId(167)
        clock = 1_000
        assertTrue(
            library.replaceDocument(
                bookA,
                LibraryDocument(
                    id = newDocumentA,
                    bookId = bookA,
                    format = DocumentFormat.PDF,
                    sha256 = shaB,
                    sizeBytes = 2_048,
                    importedAt = 1_000,
                ),
                managedSource(newDocumentA),
            ),
        )
        assertTrue(bookmarks.list(documentA).isEmpty())
        assertEquals(1, bookmarks.list(documentB).size)
        assertEquals(1, count("bookmarks"))

        assertTrue(library.delete(bookB))
        assertTrue(bookmarks.list(documentB).isEmpty())
        assertEquals(0, count("bookmarks"))
        assertTrue(database.read { connection -> connection.query("PRAGMA foreign_key_check").isEmpty() })
    }

    @Test
    fun bookmarkListSkipsRowsWithCorruptedOrForeignLocators() = runBlocking {
        val document = documentId(172)
        insertEntry(bookId(171), document, title = "Книга")
        val valid = bookmark(bookmarkId(173), document, createdAt = 1, updatedAt = 1)
        val corruptStart = bookmark(bookmarkId(174), document, createdAt = 2, updatedAt = 2)
        val foreignStart = bookmark(bookmarkId(175), document, createdAt = 3, updatedAt = 3)
        val validRange = Bookmark(
            id = bookmarkId(176),
            documentId = document,
            start = pageLocator(document, 1),
            end = pageLocator(document, 2),
            quote = "цитата",
            comment = "",
            createdAt = 4,
            updatedAt = 4,
        )
        val corruptEnd = validRange.copy(id = bookmarkId(177), createdAt = 5, updatedAt = 5)
        listOf(valid, corruptStart, foreignStart, validRange, corruptEnd).forEach { bookmark ->
            bookmarks.add(bookmark)
        }

        database.write { connection ->
            connection.execSQL(
                "UPDATE bookmarks SET start_locator_json = ? WHERE id = ?",
                listOf("{broken", corruptStart.id.value),
            )
            connection.execSQL(
                "UPDATE bookmarks SET start_locator_json = ? WHERE id = ?",
                listOf(
                    LocatorCodec.encode(Locator(documentId(999), PositionAnchor.Page(pageIndex = 0))),
                    foreignStart.id.value,
                ),
            )
            connection.execSQL(
                "UPDATE bookmarks SET end_locator_json = ? WHERE id = ?",
                listOf("{broken-end", corruptEnd.id.value),
            )
        }

        assertEquals(listOf(valid, validRange), bookmarks.list(document))
        assertEquals(listOf(valid, validRange), bookmarks.observe(document).first())
        assertEquals(5, count("bookmarks"))
    }

    @Test
    fun observeEmitsInitialAndUpdatedSnapshotsAfterMutations() = runTest {
        val book = bookId(181)
        val document = documentId(182)
        insertEntry(book, document, title = "Наблюдение")
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repository = SqliteBookmarkRepository(database, dispatcher)
        val first = bookmark(bookmarkId(183), document, quote = "первая", createdAt = 10, updatedAt = 10)
        val second = bookmark(bookmarkId(184), document, createdAt = 20, updatedAt = 20)

        val emitted = mutableListOf<List<Bookmark>>()
        backgroundScope.launch(dispatcher) {
            repository.observe(document).take(5).toList(emitted)
        }
        runCurrent()
        assertEquals(listOf(emptyList<Bookmark>()), emitted)

        repository.add(first)
        runCurrent()
        assertEquals(listOf(emptyList<Bookmark>(), listOf(first)), emitted)

        repository.updateComment(first.id, "с комментарием", 15)
        runCurrent()
        val firstUpdated = first.copy(comment = "с комментарием", updatedAt = 15)
        assertEquals(
            listOf(emptyList<Bookmark>(), listOf(first), listOf(firstUpdated)),
            emitted,
        )

        repository.add(second)
        runCurrent()
        assertEquals(listOf(firstUpdated, second), emitted.last())
        assertEquals(4, emitted.size)

        repository.delete(first.id)
        runCurrent()
        assertEquals(listOf(second), emitted.last())
        assertEquals(5, emitted.size)

        // Повторное удаление не меняет версию и не публикует лишний снимок.
        assertFalse(repository.delete(first.id))
        runCurrent()
        assertEquals(5, emitted.size)
    }

    private fun uuid(seed: Int): String =
        "00000000-0000-0000-0000-${seed.toString().padStart(12, '0')}"

    private fun bookId(seed: Int): BookId = BookId(uuid(seed))

    private fun documentId(seed: Int): DocumentId = DocumentId(uuid(seed))

    private fun bookmarkId(seed: Int): BookmarkId = BookmarkId(uuid(seed))

    private fun managedSource(
        documentId: DocumentId,
        path: String = "objects/${documentId.value}.bin",
        displayName: String = "book.txt",
    ): SourceBinding.Managed =
        SourceBinding.Managed(displayName = displayName, relativePath = path)

    private fun linkedSource(
        uri: String = "content://reader.test/document",
        displayName: String = "linked.txt",
    ): SourceBinding.Linked =
        SourceBinding.Linked(displayName = displayName, contentUri = ContentUri(uri))

    private suspend fun insertEntry(
        bookId: BookId,
        documentId: DocumentId,
        title: String = "Книга ${bookId.value.takeLast(3)}",
        createdAt: Long = 1_000,
        updatedAt: Long = 1_000,
        lastOpenedAt: Long? = null,
        format: DocumentFormat = DocumentFormat.TXT,
        sha256: String = shaA,
        sizeBytes: Long = 1_024,
        importedAt: Long = 2_000,
        source: SourceBinding = managedSource(documentId),
    ): LibraryEntry {
        val book = Book(
            id = bookId,
            title = title,
            createdAt = createdAt,
            updatedAt = updatedAt,
            lastOpenedAt = lastOpenedAt,
        )
        val document = LibraryDocument(
            id = documentId,
            bookId = bookId,
            format = format,
            sha256 = sha256,
            sizeBytes = sizeBytes,
            importedAt = importedAt,
        )
        library.insert(book, document, source)
        return LibraryEntry(book = book, document = document, source = source)
    }

    private fun pageLocator(
        documentId: DocumentId,
        pageIndex: Int,
        offsetY: Double? = null,
        progression: Double? = null,
    ): Locator = Locator(
        documentId = documentId,
        anchor = PositionAnchor.Page(pageIndex = pageIndex, offsetY = offsetY),
        progression = progression,
    )

    private fun flowLocator(
        documentId: DocumentId,
        scheme: String,
        value: String,
        sectionId: String? = null,
        progression: Double? = null,
    ): Locator = Locator(
        documentId = documentId,
        anchor = PositionAnchor.Flow(scheme = scheme, sectionId = sectionId, value = value),
        progression = progression,
    )

    private fun bookmark(
        id: BookmarkId,
        documentId: DocumentId,
        start: Locator = pageLocator(documentId, 0),
        end: Locator? = null,
        quote: String? = null,
        comment: String = "",
        createdAt: Long = 1,
        updatedAt: Long = createdAt,
    ): Bookmark = Bookmark(
        id = id,
        documentId = documentId,
        start = start,
        end = end,
        quote = quote,
        comment = comment,
        createdAt = createdAt,
        updatedAt = updatedAt,
    )

    private fun count(table: String): Int = database.read { connection ->
        connection.query("SELECT COUNT(*) AS total FROM $table").single().int("total")
    }
}
