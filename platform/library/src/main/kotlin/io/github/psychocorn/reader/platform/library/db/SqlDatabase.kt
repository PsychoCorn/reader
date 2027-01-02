package io.github.psychocorn.reader.platform.library.db

/**
 * Небольшая прослойка над SQLite. Продакшн-реализация — [ReaderDatabase]
 * поверх io.requery:sqlite-android; тестовая — поверх SQLite Robolectric.
 * Репозитории и миграции используют только этот интерфейс, поэтому один и
 * тот же SQL проверяется настоящей SQLite без Android-устройства.
 */
interface SqlConnection {
    fun execSQL(sql: String, args: List<Any?> = emptyList())

    fun query(sql: String, args: List<Any?> = emptyList()): List<SqlRow>
}

data class SqlRow(private val values: Map<String, Any?>) {
    fun string(column: String): String =
        values[column] as? String ?: error("Ожидалась строка в колонке $column")

    fun stringOrNull(column: String): String? = values[column] as? String

    fun long(column: String): Long =
        (values[column] as? Number)?.toLong() ?: error("Ожидалось целое в колонке $column")

    fun longOrNull(column: String): Long? = (values[column] as? Number)?.toLong()

    fun int(column: String): Int = (values[column] as? Number)?.toInt()
        ?: error("Ожидалось целое в колонке $column")

    fun double(column: String): Double =
        (values[column] as? Number)?.toDouble() ?: error("Ожидалось число в колонке $column")

    fun doubleOrNull(column: String): Double? = (values[column] as? Number)?.toDouble()
}

interface SqlDatabase : AutoCloseable {
    fun <T> read(block: (SqlConnection) -> T): T

    /**
     * Выполняет [block] в транзакции BEGIN IMMEDIATE ... COMMIT.
     * Исключение откатывает транзакцию и пробрасывается вызывающему.
     */
    fun <T> write(block: (SqlConnection) -> T): T

    override fun close()
}
