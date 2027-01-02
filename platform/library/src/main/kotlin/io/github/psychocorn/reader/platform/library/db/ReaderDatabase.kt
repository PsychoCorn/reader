package io.github.psychocorn.reader.platform.library.db

import android.content.Context
import android.database.Cursor
import io.requery.android.database.sqlite.SQLiteDatabase
import io.requery.android.database.sqlite.SQLiteOpenHelper

/**
 * Продакшн-база библиотеки на выбранном драйвере io.requery:sqlite-android.
 *
 * Внешние ключи включаются пулом через setForeignKeyConstraintsEnabled(true)
 * (SQLiteDatabaseConfiguration переносит флаг на все соединения пула).
 * База работает в WAL; драйвер для каждого WAL-соединения выставляет
 * synchronous=NORMAL (SQLiteGlobal.getWALSyncMode() == "normal").
 * PRAGMA busy_timeout=5000 явно применяется к primary/writable-соединению
 * в onOpen; read-only соединения пула WAL не наследуют его через публичный
 * API requery — это известное ограничение, см. docs/библиотека-и-состояние-чтения.md.
 * Запись идёт через BEGIN IMMEDIATE (beginTransactionNonExclusive).
 * Бизнес-логики здесь нет.
 */
class ReaderDatabase(
    context: Context,
    name: String = DATABASE_NAME,
) : SQLiteOpenHelper(context.applicationContext, name, null, ReaderSchema.VERSION), SqlDatabase {
    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        ReaderSchema.createV1(RequeryConnection(db))
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        ReaderSchema.migrate(RequeryConnection(db), oldVersion, newVersion)
    }

    override fun onOpen(db: SQLiteDatabase) {
        // busy_timeout возвращает строку результата, поэтому execSQL отвергает
        // его как запрос; строку нужно прочитать через rawQuery. Применяется к
        // primary-соединению; WAL-соединения пула получают synchronous=NORMAL
        // от драйвера (см. KDoc класса).
        db.rawQuery("PRAGMA busy_timeout = 5000", emptyArray<Any?>()).use { it.moveToFirst() }
        db.execSQL("PRAGMA synchronous = NORMAL")
    }

    override fun <T> read(block: (SqlConnection) -> T): T =
        block(RequeryConnection(readableDatabase))

    override fun <T> write(block: (SqlConnection) -> T): T {
        val db = writableDatabase
        db.beginTransactionNonExclusive()
        try {
            val result = block(RequeryConnection(db))
            db.setTransactionSuccessful()
            return result
        } finally {
            db.endTransaction()
        }
    }

    companion object {
        const val DATABASE_NAME: String = "reader.db"
    }
}

/** Адаптер SQLiteDatabase requery к общему интерфейсу репозиториев. */
class RequeryConnection(private val db: SQLiteDatabase) : SqlConnection {
    override fun execSQL(sql: String, args: List<Any?>) {
        if (args.isEmpty()) {
            db.execSQL(sql)
        } else {
            val rawArgs: Array<Any?> = args.toTypedArray()
            db.execSQL(sql, rawArgs)
        }
    }

    override fun query(sql: String, args: List<Any?>): List<SqlRow> {
        val rawArgs: Array<Any?> = args.toTypedArray()
        return db.rawQuery(sql, rawArgs).use { it.toRows() }
    }
}

internal fun Cursor.toRows(): List<SqlRow> {
    val names = columnNames
    val rows = ArrayList<SqlRow>(count.coerceAtLeast(0))
    while (moveToNext()) {
        val values = HashMap<String, Any?>(names.size)
        names.forEachIndexed { index, name ->
            values[name] = when (getType(index)) {
                Cursor.FIELD_TYPE_NULL -> null
                Cursor.FIELD_TYPE_INTEGER -> getLong(index)
                Cursor.FIELD_TYPE_FLOAT -> getDouble(index)
                Cursor.FIELD_TYPE_BLOB -> getBlob(index)
                else -> getString(index)
            }
        }
        rows += SqlRow(values)
    }
    return rows
}
