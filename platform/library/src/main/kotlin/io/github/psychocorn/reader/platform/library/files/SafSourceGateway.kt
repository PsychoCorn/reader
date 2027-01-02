package io.github.psychocorn.reader.platform.library.files

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import io.github.psychocorn.reader.core.library.model.ContentUri
import java.io.FileNotFoundException
import java.io.IOException

/**
 * Реальная реализация шлюза поверх ContentResolver.
 *
 * Провайдер, не выдающий persistable grant, не принимается в LINKED:
 * retainReadPermission() вернёт false. Разрешения освобождаются только по
 * полному набору оставшихся ссылок, который проверяет сервис библиотеки.
 */
class SafSourceGateway(context: Context) : ExternalSourceGateway {
    private val contentResolver = context.applicationContext.contentResolver

    override fun displayName(uri: ContentUri): String {
        val parsed = Uri.parse(uri.value)
        val queried = try {
            contentResolver.query(
                parsed,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) cursor.getString(index) else null
                } else {
                    null
                }
            }
        } catch (_: Exception) {
            null
        }
        return queried?.trim()?.takeIf { it.isNotEmpty() }
            ?: parsed.lastPathSegment?.substringAfterLast('/')?.trim()?.takeIf { it.isNotEmpty() }
            ?: DEFAULT_DISPLAY_NAME
    }

    override fun openInput(uri: ContentUri): UriOpenResult {
        val parsed = Uri.parse(uri.value)
        return try {
            val stream = contentResolver.openInputStream(parsed)
            if (stream == null) {
                UriOpenResult.Failed(UriFailure.NOT_FOUND)
            } else {
                UriOpenResult.Opened(stream)
            }
        } catch (_: FileNotFoundException) {
            UriOpenResult.Failed(UriFailure.NOT_FOUND)
        } catch (_: SecurityException) {
            UriOpenResult.Failed(UriFailure.ACCESS_LOST)
        } catch (_: IllegalArgumentException) {
            UriOpenResult.Failed(UriFailure.NOT_FOUND)
        } catch (_: IOException) {
            UriOpenResult.Failed(UriFailure.UNREADABLE)
        }
    }

    override fun hasPersistedReadPermission(uri: ContentUri): Boolean {
        val parsed = try {
            Uri.parse(uri.value)
        } catch (_: Exception) {
            return false
        }
        return try {
            contentResolver.persistedUriPermissions.any { permission ->
                permission.isReadPermission && permission.uri == parsed
            }
        } catch (_: Exception) {
            false
        }
    }

    override fun retainReadPermission(uri: ContentUri): Boolean {
        val parsed = try {
            Uri.parse(uri.value)
        } catch (_: Exception) {
            return false
        }
        return try {
            contentResolver.takePersistableUriPermission(
                parsed,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
            hasPersistedReadPermission(uri)
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    override fun releaseReadPermission(uri: ContentUri) {
        val parsed = try {
            Uri.parse(uri.value)
        } catch (_: Exception) {
            return
        }
        try {
            contentResolver.releasePersistableUriPermission(
                parsed,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        } catch (_: SecurityException) {
            // Разрешения уже нет — освобождать нечего.
        } catch (_: IllegalArgumentException) {
            // Некорректный/невыданный URI не должен ломать удаление записи.
        }
    }

    override fun persistedReadUris(): Set<String> = try {
        contentResolver.persistedUriPermissions
            .asSequence()
            .filter { it.isReadPermission }
            .map { it.uri.toString() }
            .toSet()
    } catch (_: Exception) {
        emptySet()
    }

    companion object {
        const val DEFAULT_DISPLAY_NAME: String = "Документ"
    }
}
