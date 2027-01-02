package io.github.psychocorn.reader.platform.library.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * Тестовая [SqlDatabase] поверх настоящей native SQLite Robolectric.
 *
 * Повторяет правила соединения [ReaderDatabase]: внешние ключи через
 * setForeignKeyConstraintsEnabled(true), WAL для файловой базы, busy_timeout
 * и synchronous=NORMAL на primary-соединении, запись через BEGIN IMMEDIATE
 * ([SQLiteDatabase.beginTransactionNonExclusive]). Нужна, чтобы
 * схема, ограничения, миграция и SQL репозиториев проверялись настоящей
 * SQLite без нативных библиотек io.requery на JVM.
 *
 * Для файловой базы Robolectric SQLite реально включает WAL
 * (`PRAGMA journal_mode` == `wal`); для in-memory SQLite остаётся `memory`,
 * поэтому тесты переоткрытия используют файл с уникальным именем.
 */
class RoboReaderDatabase(
    context: Context,
    name: String? = DEFAULT_NAME,
) : SQLiteOpenHelper(context.applicationContext, name, null, ReaderSchema.VERSION), SqlDatabase {
    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        ReaderSchema.createV1(AndroidConnection(db))
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        ReaderSchema.migrate(AndroidConnection(db), oldVersion, newVersion)
    }

    override fun onOpen(db: SQLiteDatabase) {
        // busy_timeout возвращает строку результата: execSQL на Android
        // SQLiteDatabase отвергает такой оператор, поэтому читаем строку
        // через rawQuery (так же исправлен продакшн ReaderDatabase).
        db.rawQuery("PRAGMA busy_timeout = 5000", emptyArray()).use { it.moveToFirst() }
        db.execSQL("PRAGMA synchronous = NORMAL")
    }

    override fun <T> read(block: (SqlConnection) -> T): T =
        block(AndroidConnection(readableDatabase))

    override fun <T> write(block: (SqlConnection) -> T): T {
        val db = writableDatabase
        // beginTransactionNonExclusive соответствует BEGIN IMMEDIATE.
        db.beginTransactionNonExclusive()
        try {
            val result = block(AndroidConnection(db))
            db.setTransactionSuccessful()
            return result
        } finally {
            db.endTransaction()
        }
    }

    override fun close() {
        super.close()
    }

    companion object {
        const val DEFAULT_NAME: String = "reader-test.db"
    }
}

/**
 * Адаптер android.database.sqlite к общему интерфейсу репозиториев.
 *
 * Для запросов аргументы передаются строками, как в [RequeryConnection];
 * преобразование Cursor в [SqlRow] использует общий [toRows], чтобы тесты
 * проверяли именно тот разбор типов, который работает в продакшне.
 */
class AndroidConnection(private val db: SQLiteDatabase) : SqlConnection {
    override fun execSQL(sql: String, args: List<Any?>) {
        if (args.isEmpty()) {
            db.execSQL(sql)
        } else {
            db.execSQL(sql, args.toTypedArray())
        }
    }

    override fun query(sql: String, args: List<Any?>): List<SqlRow> =
        db.rawQuery(sql, args.map { it?.toString() }.toTypedArray()).use { it.toRows() }
}
