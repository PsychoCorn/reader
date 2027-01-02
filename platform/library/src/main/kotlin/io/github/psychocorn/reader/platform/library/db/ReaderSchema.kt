package io.github.psychocorn.reader.platform.library.db

/**
 * Нормативная схема миграции 1 из проекта этапа 2.
 *
 * Версия хранится в PRAGMA user_version (её ведёт SQLiteOpenHelper).
 * Будущие изменения добавляются отдельными миграциями, а не правкой этих
 * строк: миграция 1 остаётся неизменной.
 */
object ReaderSchema {
    const val VERSION: Int = 1

    val CREATE_V1: List<String> = listOf(
        """
        CREATE TABLE books (
            id             TEXT PRIMARY KEY NOT NULL,
            title          TEXT NOT NULL,
            created_at     INTEGER NOT NULL,
            updated_at     INTEGER NOT NULL,
            last_opened_at INTEGER,
            CHECK (length(id) = 36),
            CHECK (length(title) > 0)
        )
        """.trimIndent(),
        """
        CREATE INDEX idx_books_last_opened
            ON books(last_opened_at DESC)
        """.trimIndent(),
        """
        CREATE TABLE documents (
            id          TEXT PRIMARY KEY NOT NULL,
            book_id     TEXT NOT NULL UNIQUE
                        REFERENCES books(id) ON DELETE CASCADE,
            format      TEXT NOT NULL,
            sha256      TEXT NOT NULL,
            size_bytes  INTEGER NOT NULL,
            imported_at INTEGER NOT NULL,
            CHECK (length(id) = 36),
            CHECK (length(sha256) = 64),
            CHECK (size_bytes >= 0)
        )
        """.trimIndent(),
        """
        CREATE TABLE document_sources (
            document_id   TEXT PRIMARY KEY NOT NULL
                          REFERENCES documents(id) ON DELETE CASCADE,
            storage_kind  TEXT NOT NULL,
            relative_path TEXT UNIQUE,
            content_uri   TEXT,
            display_name  TEXT NOT NULL,
            CHECK (storage_kind IN ('MANAGED', 'LINKED')),
            CHECK (
                (storage_kind = 'MANAGED'
                    AND relative_path IS NOT NULL
                    AND length(relative_path) > 0
                    AND content_uri IS NULL)
                OR
                (storage_kind = 'LINKED'
                    AND content_uri IS NOT NULL
                    AND length(content_uri) > 0
                    AND relative_path IS NULL)
            ),
            CHECK (length(display_name) > 0)
        )
        """.trimIndent(),
        """
        CREATE TABLE reading_states (
            document_id       TEXT PRIMARY KEY NOT NULL
                              REFERENCES documents(id) ON DELETE CASCADE,
            locator_json      TEXT NOT NULL,
            progress_fraction REAL NOT NULL,
            updated_at        INTEGER NOT NULL,
            CHECK (length(locator_json) > 0),
            CHECK (progress_fraction >= 0.0 AND progress_fraction <= 1.0)
        )
        """.trimIndent(),
        """
        CREATE TABLE reader_preferences (
            id          INTEGER PRIMARY KEY NOT NULL CHECK (id = 1),
            text_scale  REAL NOT NULL,
            theme       TEXT NOT NULL,
            font_family TEXT,
            line_height REAL,
            margins     REAL,
            updated_at  INTEGER NOT NULL,
            CHECK (text_scale > 0.0),
            CHECK (theme IN ('SYSTEM', 'LIGHT', 'SEPIA', 'DARK'))
        )
        """.trimIndent(),
        """
        INSERT INTO reader_preferences (
            id, text_scale, theme, font_family, line_height, margins, updated_at
        ) VALUES (
            1, 1.0, 'SYSTEM', NULL, NULL, NULL, 0
        )
        """.trimIndent(),
        """
        CREATE TABLE bookmarks (
            id                 TEXT PRIMARY KEY NOT NULL,
            document_id        TEXT NOT NULL
                               REFERENCES documents(id) ON DELETE CASCADE,
            start_locator_json TEXT NOT NULL,
            end_locator_json   TEXT,
            quote              TEXT,
            comment            TEXT NOT NULL DEFAULT '',
            created_at         INTEGER NOT NULL,
            updated_at         INTEGER NOT NULL,
            CHECK (length(id) = 36),
            CHECK (length(start_locator_json) > 0),
            CHECK (end_locator_json IS NULL OR length(end_locator_json) > 0),
            CHECK (
                end_locator_json IS NULL
                OR (quote IS NOT NULL AND length(trim(quote)) > 0)
            )
        )
        """.trimIndent(),
        """
        CREATE INDEX idx_bookmarks_by_document
            ON bookmarks(document_id, created_at, id)
        """.trimIndent(),
    )

    fun createV1(connection: SqlConnection) {
        CREATE_V1.forEach(connection::execSQL)
    }

    /** Будущие миграции добавляются сюда; v1 никогда не переписывается. */
    fun migrate(connection: SqlConnection, fromVersion: Int, toVersion: Int) {
        if (fromVersion < 1 && toVersion >= 1) createV1(connection)
    }
}
