package io.github.psychocorn.reader

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import io.github.psychocorn.reader.feature.reader.ReaderExternalLinkOpener
import io.github.psychocorn.reader.feature.reader.ReaderLinkOpenResult
import io.github.psychocorn.reader.platform.documents.DocumentFileProvider
import io.github.psychocorn.reader.platform.documents.DocumentOpener
import java.io.File
import java.io.InputStream
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Открывает подтверждённые пользователем ссылки через неявный `ACTION_VIEW`.
 *
 * Для http(s)/mailto система сама выбирает браузер (или приложение почты) по
 * умолчанию, а при отсутствии выбора показывает стандартный диалог выбора.
 * Локальные файлы (file/content и относительные ссылки) сначала копируются в
 * приватный cache-каталог и отдаются другому приложению через FileProvider с
 * временным разрешением на чтение. Никакой пакет не задаётся явно.
 */
class ReaderLinkOpener(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
) : ReaderExternalLinkOpener {
    private val hostContext: Context = context
    private val appContext: Context = context.applicationContext
    private val resolver = appContext.contentResolver
    private val authority: String = DocumentFileProvider.authority(appContext)
    private val cacheRoot: File = File(appContext.cacheDir, DocumentOpener.STORAGE_DIRECTORY)
    private val privateDataDirectory: File = try {
        appContext.dataDir.canonicalFile
    } catch (_: Exception) {
        appContext.dataDir.absoluteFile
    }

    override suspend fun open(url: String, baseUri: String?): ReaderLinkOpenResult {
        val action = withContext(ioDispatcher) { prepareAction(url, baseUri) }
        return when (action) {
            is LinkAction.Launch -> withContext(mainDispatcher) { launch(action.intent) }
            is LinkAction.Failed -> action.result
        }
    }

    /**
     * Читает/копирует локальные файлы только на IO-диспетчере. Возвращает
     * готовый Intent для запуска на главном потоке либо причину отказа.
     */
    private fun prepareAction(url: String, baseUri: String?): LinkAction {
        val raw = url.trim()
        if (raw.isEmpty() || raw.startsWith("#") || raw.any { it.isISOControl() }) {
            return LinkAction.Failed(ReaderLinkOpenResult.UNAVAILABLE)
        }
        val parsed = try {
            Uri.parse(raw)
        } catch (_: Exception) {
            return LinkAction.Failed(ReaderLinkOpenResult.UNAVAILABLE)
        }
        // Android сопоставляет scheme в IntentFilter с учётом регистра, а
        // документы могут содержать HTTPS:// или Mailto:. Нормализуем схему
        // до нижнего регистра для Intent, ContentResolver и DocumentsContract.
        val normalized = parsed.normalizeScheme()
        return when (normalized.scheme?.lowercase(Locale.ROOT)) {
            null -> {
                if (raw.startsWith("//")) return LinkAction.Failed(ReaderLinkOpenResult.UNAVAILABLE)
                when (val target = resolveRelative(raw, baseUri)) {
                    is ResolvedTarget.LocalFile -> openLocalFile(target.file, target.displayName)
                    is ResolvedTarget.Content -> openContent(target.uri)
                    null -> LinkAction.Failed(ReaderLinkOpenResult.UNAVAILABLE)
                }
            }

            "http", "https", "mailto" -> LinkAction.Launch(Intent(Intent.ACTION_VIEW, normalized))
            "file" -> {
                val path = normalized.path?.takeIf { it.isNotBlank() }
                    ?: return LinkAction.Failed(ReaderLinkOpenResult.UNAVAILABLE)
                openLocalFile(File(path), File(path).name)
            }

            "content" -> openContent(normalized)
            else -> LinkAction.Failed(ReaderLinkOpenResult.UNAVAILABLE)
        }
    }

    private fun resolveRelative(raw: String, baseUri: String?): ResolvedTarget? {
        if (baseUri.isNullOrBlank()) return null
        val reference = raw.substringBefore('#').substringBefore('?')
        if (reference.isBlank() || reference.startsWith("//")) return null
        val decoded = try {
            Uri.decode(reference).replace('\\', '/')
        } catch (_: Exception) {
            return null
        }
        if (decoded.any { it.isISOControl() }) return null
        val base = try {
            Uri.parse(baseUri)
        } catch (_: Exception) {
            return null
        }
        val normalizedBase = base.normalizeScheme()
        return when (normalizedBase.scheme?.lowercase(Locale.ROOT)) {
            "file" -> {
                val basePath = normalizedBase.path ?: return null
                val parent = File(basePath).parentFile ?: return null
                val target = if (decoded.startsWith("/")) File(decoded) else File(parent, decoded)
                val canonical = try {
                    target.canonicalFile
                } catch (_: Exception) {
                    return null
                }
                ResolvedTarget.LocalFile(canonical, canonical.name.ifBlank { DEFAULT_FILE_NAME })
            }

            "content" -> resolveContentRelative(normalizedBase, decoded)?.let(ResolvedTarget::Content)
            else -> null
        }
    }

    /**
     * Для document-URI провайдеров вроде Downloads/ExternalStorage пытается
     * построить URI соседнего документа в том же каталоге. Успех зависит от
     * выданного системой разрешения: если соседний файл недоступен, openContent
     * вернёт UNAVAILABLE и приложение не запустится.
     */
    private fun resolveContentRelative(base: Uri, decodedReference: String): Uri? {
        val authority = base.authority ?: return null
        if (!DocumentsContract.isDocumentUri(appContext, base)) return null
        val documentId = try {
            DocumentsContract.getDocumentId(base)
        } catch (_: Exception) {
            return null
        }
        if (documentId.isBlank()) return null
        val colon = documentId.indexOf(':')
        val volumePrefix: String
        val path: String
        if (colon >= 0) {
            volumePrefix = documentId.substring(0, colon + 1)
            path = documentId.substring(colon + 1)
        } else {
            volumePrefix = ""
            path = documentId
        }
        val separator = path.lastIndexOf('/')
        val baseDirectory = if (separator >= 0) path.substring(0, separator) else ""
        val segments = ArrayList<String>()
        if (!decodedReference.startsWith("/")) {
            baseDirectory.split('/').filterTo(segments) { it.isNotEmpty() && it != "." }
        }
        var addedName = false
        for (part in decodedReference.split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> {
                    if (segments.isEmpty()) return null
                    segments.removeAt(segments.lastIndex)
                    addedName = false
                }

                else -> {
                    segments += part
                    addedName = true
                }
            }
        }
        if (!addedName || segments.isEmpty()) return null
        val targetId = volumePrefix + segments.joinToString("/")
        return try {
            DocumentsContract.buildDocumentUri(authority, targetId)
        } catch (_: Exception) {
            null
        }
    }

    private fun openContent(uri: Uri): LinkAction {
        // Ссылка из документа не должна уметь читать произвольные приватные
        // content-URI самого reader через его FileProvider.
        if (isOwnProvider(uri)) return LinkAction.Failed(ReaderLinkOpenResult.UNAVAILABLE)
        val input = try {
            resolver.openInputStream(uri)
        } catch (_: SecurityException) {
            null
        } catch (_: Exception) {
            null
        } ?: return LinkAction.Failed(ReaderLinkOpenResult.UNAVAILABLE)
        val displayName = queryDisplayName(uri) ?: uri.lastPathSegment?.substringAfterLast('/')
        val mimeHint = try {
            resolver.getType(uri)
        } catch (_: Exception) {
            null
        }
        return when (val outcome = materialize(input, displayName, mimeHint)) {
            is MaterializeOutcome.Ready -> launchLocal(outcome.local)
            MaterializeOutcome.TooLarge -> LinkAction.Failed(ReaderLinkOpenResult.TOO_LARGE)
            MaterializeOutcome.Failed -> LinkAction.Failed(ReaderLinkOpenResult.UNAVAILABLE)
        }
    }

    private fun openLocalFile(file: File, displayName: String): LinkAction {
        val canonical = try {
            file.canonicalFile
        } catch (_: Exception) {
            return LinkAction.Failed(ReaderLinkOpenResult.UNAVAILABLE)
        }
        if (isPrivateAppFile(canonical)) return LinkAction.Failed(ReaderLinkOpenResult.UNAVAILABLE)
        if (!canonical.isFile || !canonical.canRead()) {
            return LinkAction.Failed(ReaderLinkOpenResult.UNAVAILABLE)
        }
        val input = try {
            canonical.inputStream()
        } catch (_: Exception) {
            return LinkAction.Failed(ReaderLinkOpenResult.UNAVAILABLE)
        }
        return when (val outcome = materialize(input, displayName.ifBlank { canonical.name }, null)) {
            is MaterializeOutcome.Ready -> launchLocal(outcome.local)
            MaterializeOutcome.TooLarge -> LinkAction.Failed(ReaderLinkOpenResult.TOO_LARGE)
            MaterializeOutcome.Failed -> LinkAction.Failed(ReaderLinkOpenResult.UNAVAILABLE)
        }
    }

    private fun queryDisplayName(uri: Uri): String? = try {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) cursor.getString(index)?.trim()?.takeIf { it.isNotEmpty() } else null
            } else {
                null
            }
        }
    } catch (_: Exception) {
        null
    }

    private fun materialize(
        input: InputStream,
        displayName: String?,
        mimeHint: String?,
    ): MaterializeOutcome {
        val directory = File(cacheRoot, "link-" + UUID.randomUUID().toString().replace("-", ""))
        if (!directory.exists() && !directory.mkdirs()) {
            closeQuietly(input)
            return MaterializeOutcome.Failed
        }
        val safeName = sanitizeFileName(displayName)
        val target = File(directory, safeName)
        var copied = true
        var tooLarge = false
        try {
            input.use { source ->
                target.outputStream().buffered().use { sink ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val read = source.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        total += read.toLong()
                        if (total > MAX_LOCAL_LINK_BYTES) {
                            tooLarge = true
                            break
                        }
                        sink.write(buffer, 0, read)
                    }
                }
            }
        } catch (_: Exception) {
            copied = false
        }
        if (tooLarge) {
            directory.deleteRecursively()
            return MaterializeOutcome.TooLarge
        }
        if (!copied) {
            directory.deleteRecursively()
            return MaterializeOutcome.Failed
        }
        val uri = try {
            FileProvider.getUriForFile(appContext, authority, target)
        } catch (_: Exception) {
            directory.deleteRecursively()
            return MaterializeOutcome.Failed
        }
        pruneLinkCache(keep = directory)
        return MaterializeOutcome.Ready(PreparedLocal(uri = uri, mimeType = resolveMime(safeName, mimeHint)))
    }

    private fun launchLocal(prepared: PreparedLocal): LinkAction {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(prepared.uri, prepared.mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = ClipData.newRawUri("", prepared.uri)
        }
        return LinkAction.Launch(intent)
    }

    private fun launch(intent: Intent): ReaderLinkOpenResult {
        if (hostContext !is Activity) {
            // Тестовый/application-контекст не имеет своей задачи; Activity-хост
            // запускает внешнее приложение в той же задаче без NEW_TASK.
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            hostContext.startActivity(intent)
            ReaderLinkOpenResult.OPENED
        } catch (_: ActivityNotFoundException) {
            ReaderLinkOpenResult.NO_HANDLER
        } catch (_: SecurityException) {
            ReaderLinkOpenResult.UNAVAILABLE
        } catch (_: IllegalArgumentException) {
            ReaderLinkOpenResult.UNAVAILABLE
        }
    }

    private fun sanitizeFileName(raw: String?): String {
        val name = raw.orEmpty()
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("""[\u0000-\u001F\u007F<>:"|?*]"""), "_")
            .trim()
            .take(160)
        if (name.isEmpty() || name == "." || name == "..") return DEFAULT_FILE_NAME
        return name
    }

    private fun resolveMime(fileName: String, hint: String?): String {
        val extension = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        EXTENSION_MIME[extension]?.let { return it }
        val normalizedHint = hint?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
        if (!normalizedHint.isNullOrEmpty() &&
            normalizedHint != "application/octet-stream" &&
            normalizedHint != "*/*" &&
            normalizedHint != "application/zip"
        ) {
            return normalizedHint
        }
        if (extension.isNotEmpty()) {
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)?.let { return it }
        }
        return "*/*"
    }

    private fun closeQuietly(input: InputStream) {
        try {
            input.close()
        } catch (_: Exception) {
        }
    }

    /**
     * Ограничивает накопление сессионных копий в cache. Текущая копия не
     * удаляется; старые `link-*` каталоги старше [LINK_CACHE_MAX_AGE_MS],
     * сверх количества [MAX_LINK_CACHE_ENTRIES] или бюджета
     * [MAX_LINK_CACHE_BYTES] вытесняются. Полная очистка также выполняется
     * штатным `DocumentOpener.cleanupStaleSessions()` при холодном старте.
     */
    private fun pruneLinkCache(keep: File) {
        val directories = try {
            cacheRoot.listFiles()
                ?.filter { it.isDirectory && it.name.startsWith("link-") }
                ?.sortedByDescending { it.lastModified() }
                ?: return
        } catch (_: Exception) {
            return
        }
        val now = System.currentTimeMillis()
        var totalBytes = keep.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        var keptCount = 1
        for (directory in directories) {
            if (directory == keep) continue
            val size = directory.walkTopDown().filter { it.isFile }.sumOf { it.length() }
            val expired = now - directory.lastModified() > LINK_CACHE_MAX_AGE_MS
            val overCount = keptCount >= MAX_LINK_CACHE_ENTRIES
            val overBudget = totalBytes + size > MAX_LINK_CACHE_BYTES
            if (expired || overCount || overBudget) {
                try {
                    directory.deleteRecursively()
                } catch (_: Exception) {
                }
            } else {
                totalBytes += size
                keptCount += 1
            }
        }
    }

    /**
     * Приватные каталоги приложения (БД, книги библиотеки, настройки, cache)
     * недоступны для открытия по ссылке из документа: иначе недоверенный
     * Markdown/HTML мог бы скопировать их в FileProvider и передать другому
     * приложению. Проверяется канонический путь, поэтому symlink-обход и `..`
     * внутри dataDir тоже отвергаются.
     */
    private fun isPrivateAppFile(canonical: File): Boolean {
        val privatePath = privateDataDirectory.path.trimEnd(File.separatorChar)
        val candidate = canonical.path
        return candidate == privatePath ||
            candidate.startsWith(privatePath + File.separator)
    }

    private fun isOwnProvider(uri: Uri): Boolean {
        val uriAuthority = uri.authority ?: return false
        return uriAuthority == authority || uriAuthority.startsWith(appContext.packageName + ".")
    }

    private sealed interface ResolvedTarget {
        data class LocalFile(val file: File, val displayName: String) : ResolvedTarget

        data class Content(val uri: Uri) : ResolvedTarget
    }

    private data class PreparedLocal(val uri: Uri, val mimeType: String)

    private sealed interface MaterializeOutcome {
        data class Ready(val local: PreparedLocal) : MaterializeOutcome

        data object TooLarge : MaterializeOutcome

        data object Failed : MaterializeOutcome
    }

    private sealed interface LinkAction {
        data class Launch(val intent: Intent) : LinkAction

        data class Failed(val result: ReaderLinkOpenResult) : LinkAction
    }

    private companion object {
        const val DEFAULT_FILE_NAME: String = "document"
        const val MAX_LOCAL_LINK_BYTES: Long = 100L * 1024 * 1024
        const val MAX_LINK_CACHE_BYTES: Long = 256L * 1024 * 1024
        const val MAX_LINK_CACHE_ENTRIES: Int = 5
        const val LINK_CACHE_MAX_AGE_MS: Long = 6L * 60 * 60 * 1000

        val EXTENSION_MIME: Map<String, String> = mapOf(
            "pdf" to "application/pdf",
            "epub" to "application/epub+zip",
            "fb2" to "application/x-fictionbook+xml",
            "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "html" to "text/html",
            "htm" to "text/html",
            "xhtml" to "application/xhtml+xml",
            "txt" to "text/plain",
            "md" to "text/markdown",
            "markdown" to "text/markdown",
            "mdown" to "text/markdown",
            "mkd" to "text/markdown",
        )
    }
}
