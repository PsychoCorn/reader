package io.github.psychocorn.reader.platform.library.service

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import io.github.psychocorn.reader.core.library.model.ContentUri
import io.github.psychocorn.reader.platform.library.db.ReaderSchema
import io.github.psychocorn.reader.platform.library.db.SqlConnection
import io.github.psychocorn.reader.platform.library.db.SqlDatabase
import io.github.psychocorn.reader.platform.library.db.SqlRow
import io.github.psychocorn.reader.platform.library.db.SqliteBookmarkRepository
import io.github.psychocorn.reader.platform.library.db.SqliteLibraryRepository
import io.github.psychocorn.reader.platform.library.db.SqlitePreferencesRepository
import io.github.psychocorn.reader.platform.library.db.SqliteReadingRepository
import io.github.psychocorn.reader.platform.library.files.AndroidManagedFileStore
import io.github.psychocorn.reader.platform.library.files.ExternalSourceGateway
import io.github.psychocorn.reader.platform.library.files.UriFailure
import io.github.psychocorn.reader.platform.library.files.UriOpenResult
import java.io.ByteArrayInputStream
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers

/**
 * Тестовая SQLite поверх android.database Robolectric: тот же ReaderSchema и
 * те же строки SQL, что использует продакшн-драйвер requery.
 */
class TestSqlDatabase(
    context: Context,
    name: String,
) : SqlDatabase, AutoCloseable {
    private val helper = object : SQLiteOpenHelper(context.applicationContext, name, null, ReaderSchema.VERSION) {
        override fun onConfigure(db: SQLiteDatabase) {
            db.setForeignKeyConstraintsEnabled(true)
        }

        override fun onCreate(db: SQLiteDatabase) {
            ReaderSchema.createV1(AndroidSqlConnection(db))
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            ReaderSchema.migrate(AndroidSqlConnection(db), oldVersion, newVersion)
        }
    }

    override fun <T> read(block: (SqlConnection) -> T): T = block(AndroidSqlConnection(helper.readableDatabase))

    override fun <T> write(block: (SqlConnection) -> T): T {
        val db = helper.writableDatabase
        db.beginTransactionNonExclusive()
        try {
            val result = block(AndroidSqlConnection(db))
            db.setTransactionSuccessful()
            return result
        } finally {
            db.endTransaction()
        }
    }

    override fun close() {
        helper.close()
    }
}

class AndroidSqlConnection(private val db: SQLiteDatabase) : SqlConnection {
    override fun execSQL(sql: String, args: List<Any?>) {
        val array = args.map { it?.toString() }.toTypedArray()
        if (array.isEmpty()) db.execSQL(sql) else db.execSQL(sql, array)
    }

    override fun query(sql: String, args: List<Any?>): List<SqlRow> {
        val selection = args.map { it?.toString() }.toTypedArray()
        return db.rawQuery(sql, selection).use { cursor -> cursor.toRows() }
    }

    private fun Cursor.toRows(): List<SqlRow> {
        val names = columnNames
        val result = ArrayList<SqlRow>(count.coerceAtLeast(0))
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
            result += SqlRow(values)
        }
        return result
    }
}

/**
 * Провайдер в памяти для сервисных тестов: байты, отображаемые имена и
 * persistable-разрешения управляются независимо.
 */
class FakeSourceGateway : ExternalSourceGateway {
    private val contents = mutableMapOf<String, ByteArray>()
    private val names = mutableMapOf<String, String>()
    private val failures = mutableMapOf<String, UriFailure>()
    val permissions = mutableSetOf<String>()
    val released = mutableListOf<String>()
    var persistableSupported = true
    /** Хук для детерминированной проверки отмены во время чтения URI. */
    var beforeOpen: ((ContentUri) -> Unit)? = null

    fun put(uri: String, displayName: String, bytes: ByteArray, persisted: Boolean = false) {
        contents[uri] = bytes.copyOf()
        names[uri] = displayName
        if (persisted) permissions += uri
    }

    fun remove(uri: String) {
        contents.remove(uri)
        names.remove(uri)
    }

    fun replaceBytes(uri: String, bytes: ByteArray, displayName: String? = null) {
        contents[uri] = bytes.copyOf()
        if (displayName != null) names[uri] = displayName
    }

    fun revoke(uri: String) {
        permissions.remove(uri)
    }

    /** Заставляет openInput вернуть выбранную ошибку чтения для URI. */
    fun fail(uri: String, failure: UriFailure) {
        failures[uri] = failure
    }

    fun content(uri: String): ByteArray? = contents[uri]?.copyOf()

    override fun displayName(uri: ContentUri): String =
        names[uri.value]?.trim()?.takeIf { it.isNotEmpty() } ?: "Документ"

    override fun openInput(uri: ContentUri): UriOpenResult {
        beforeOpen?.invoke(uri)
        failures[uri.value]?.let { return UriOpenResult.Failed(it) }
        val bytes = contents[uri.value] ?: return UriOpenResult.Failed(UriFailure.NOT_FOUND)
        return UriOpenResult.Opened(ByteArrayInputStream(bytes))
    }

    override fun hasPersistedReadPermission(uri: ContentUri): Boolean = uri.value in permissions

    override fun retainReadPermission(uri: ContentUri): Boolean {
        if (!persistableSupported) return false
        permissions += uri.value
        return true
    }

    override fun releaseReadPermission(uri: ContentUri) {
        permissions -= uri.value
        released += uri.value
    }

    override fun persistedReadUris(): Set<String> = permissions.toSet()
}

class LibraryServiceHarness(
    private val context: Context,
    val databaseName: String = "library-test-${UUID.randomUUID()}.db",
    val root: File = File(context.filesDir, "library-test-${UUID.randomUUID()}"),
    val cacheDirectory: File = File(context.cacheDir, "cache-test-${UUID.randomUUID()}"),
    val gateway: FakeSourceGateway = FakeSourceGateway(),
    uriBuilder: (File) -> Uri = { file -> Uri.fromFile(file) },
) {
    var now: Long = 1_000L
    val clock: () -> Long = { now }
    val database = TestSqlDatabase(context, databaseName)
    val fileStore = AndroidManagedFileStore(root)
    val libraryRepository = SqliteLibraryRepository(database, clock)
    val readingRepository = SqliteReadingRepository(database)
    val preferencesRepository = SqlitePreferencesRepository(database, clock)
    val bookmarkRepository = SqliteBookmarkRepository(database)
    val service = AndroidLibraryService(
        database = database,
        libraryRepository = libraryRepository,
        readingRepository = readingRepository,
        preferencesRepository = preferencesRepository,
        fileStore = fileStore,
        gateway = gateway,
        uriBuilder = uriBuilder,
        cacheDirectory = cacheDirectory,
        clock = clock,
        ioDispatcher = Dispatchers.IO,
        logger = { },
    )

    fun close() {
        service.close()
        root.deleteRecursively()
        cacheDirectory.deleteRecursively()
        context.deleteDatabase(databaseName)
    }
}

fun uriOf(name: String): ContentUri = ContentUri("content://test.provider/documents/$name")

fun sha256Of(bytes: ByteArray): String =
    java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }
