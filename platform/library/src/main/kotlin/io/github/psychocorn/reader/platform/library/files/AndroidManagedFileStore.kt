package io.github.psychocorn.reader.platform.library.files

import io.github.psychocorn.reader.rendering.api.model.DocumentId
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

/**
 * Управляемое файловое хранилище filesDir/reader-library:
 *
 *   objects/<documentId>.bin — неизменяемые копии;
 *   tmp/<uuid>.part          — незавершённые потоковые записи.
 *
 * Класс не удаляет пользовательские файлы и не выходит за пределы корня.
 */
class AndroidManagedFileStore(
    override val root: File,
) : ManagedFileStore {
    private val objectsDirectory: File = File(root, OBJECTS_DIRECTORY)
    private val tmpDirectory: File = File(root, TMP_DIRECTORY)

    fun ensureDirectories(): Boolean {
        val objectsReady = objectsDirectory.isDirectory || objectsDirectory.mkdirs()
        val tmpReady = tmpDirectory.isDirectory || tmpDirectory.mkdirs()
        return objectsReady && tmpReady
    }

    override fun stage(input: InputStream): StageResult {
        if (!ensureDirectories()) return StageResult.StorageFailure
        val token = UUID.randomUUID().toString().replace("-", "")
        val temporary = File(tmpDirectory, "$token.part")
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        var failure: StageResult? = null
        try {
            FileOutputStream(temporary).buffered(64 * 1024).use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = try {
                        input.read(buffer)
                    } catch (_: IOException) {
                        failure = StageResult.InputFailure
                        break
                    } catch (_: SecurityException) {
                        failure = StageResult.InputFailure
                        break
                    }
                    if (read < 0) break
                    if (read == 0) continue
                    try {
                        output.write(buffer, 0, read)
                    } catch (_: IOException) {
                        failure = StageResult.StorageFailure
                        break
                    }
                    digest.update(buffer, 0, read)
                    size += read
                }
            }
        } catch (_: IOException) {
            failure = StageResult.StorageFailure
        } catch (_: SecurityException) {
            failure = StageResult.StorageFailure
        }
        val result = failure
        if (result != null) {
            temporary.delete()
            return result
        }
        return try {
            StageResult.Staged(
                StagedFile(
                    token = token,
                    file = temporary,
                    sha256 = digest.digest().toHex(),
                    sizeBytes = size,
                ),
            )
        } catch (_: Exception) {
            temporary.delete()
            StageResult.StorageFailure
        }
    }

    override fun installAt(relativePath: String, staged: StagedFile) {
        val target = resolveSafe(relativePath)
            ?: throw IOException("Недопустимый путь управляемого файла")
        require(relativePath.startsWith("$OBJECTS_DIRECTORY/")) {
            "Управляемые файлы устанавливаются только в objects/"
        }
        val parent = target.parentFile ?: throw IOException("Нет каталога объектов")
        if (!parent.isDirectory && !parent.mkdirs()) throw IOException("Не удалось создать каталог объектов")
        val sourcePath = staged.file.toPath()
        if (!Files.isRegularFile(sourcePath)) throw IOException("Временный файл уже недоступен")
        try {
            Files.move(sourcePath, target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(sourcePath, target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    override fun discard(staged: StagedFile) {
        try {
            if (staged.file.exists()) staged.file.delete()
        } catch (_: Exception) {
            // Осиротевший .part уберёт LibraryRecovery при следующем старте.
        }
    }

    override fun verifyManaged(
        documentId: DocumentId,
        relativePath: String,
        expectedSha256: String,
        expectedSize: Long,
    ): ManagedVerification {
        if (relativePath != canonicalRelativePath(documentId)) {
            return ManagedVerification.MISMATCH
        }
        val file = resolveSafe(relativePath) ?: return ManagedVerification.MISMATCH
        if (!file.exists()) return ManagedVerification.NOT_FOUND
        if (!file.isFile || !file.canRead()) return ManagedVerification.UNREADABLE
        val (digest, size) = try {
            fileDigest(file)
        } catch (_: IOException) {
            return ManagedVerification.UNREADABLE
        } catch (_: SecurityException) {
            return ManagedVerification.UNREADABLE
        }
        return if (size == expectedSize && digest == expectedSha256) {
            ManagedVerification.OK
        } else {
            ManagedVerification.MISMATCH
        }
    }

    override fun resolveObject(relativePath: String): File? {
        if (relativePath != normalize(relativePath) || !relativePath.startsWith("$OBJECTS_DIRECTORY/")) {
            return null
        }
        return resolveSafe(relativePath)
    }

    override fun deleteObject(relativePath: String): Boolean {
        if (relativePath != normalize(relativePath) || !relativePath.startsWith("$OBJECTS_DIRECTORY/")) {
            return false
        }
        val file = resolveSafe(relativePath) ?: return false
        return try {
            if (file.isFile) file.delete() else false
        } catch (_: Exception) {
            false
        }
    }

    override fun listObjectPaths(): Set<String> {
        val files = objectsDirectory.listFiles() ?: return emptySet()
        return files.asSequence()
            .filter { it.isFile }
            .map { "$OBJECTS_DIRECTORY/${it.name}" }
            .toSet()
    }

    override fun cleanupTmp(): Int {
        val entries = tmpDirectory.listFiles() ?: return 0
        var removed = 0
        entries.forEach { entry ->
            try {
                if (entry.deleteRecursively()) removed += 1
            } catch (_: Exception) {
                // Ошибка очистки не должна мешать открытию библиотеки.
            }
        }
        return removed
    }

    /**
     * Разрешает путь, только если он относительный, не содержит .., пустых
     * сегментов и обратных слэшей, а канонический результат внутри корня.
     */
    private fun resolveSafe(relativePath: String): File? {
        val normalized = normalize(relativePath) ?: return null
        return try {
            val rootCanonical = root.canonicalFile
            val candidate = File(root, normalized).canonicalFile
            if (candidate.path == rootCanonical.path) return null
            if (!candidate.path.startsWith(rootCanonical.path + File.separator)) return null
            candidate
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    private fun normalize(relativePath: String): String? {
        if (relativePath.isBlank()) return null
        if (relativePath.startsWith("/") || relativePath.startsWith("\\")) return null
        if (relativePath.contains('\\') || relativePath.contains('\u0000')) return null
        if (relativePath.length >= 2 && relativePath[1] == ':') return null
        val parts = relativePath.split('/')
        if (parts.any { it.isEmpty() || it == "." || it == ".." }) return null
        return parts.joinToString("/")
    }

    private fun canonicalRelativePath(documentId: DocumentId): String =
        "$OBJECTS_DIRECTORY/${documentId.value}.bin"

    private fun fileDigest(file: File): Pair<String, Long> {
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        file.inputStream().buffered(64 * 1024).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read == 0) continue
                digest.update(buffer, 0, read)
                size += read
            }
        }
        return digest.digest().toHex() to size
    }

    companion object {
        const val OBJECTS_DIRECTORY: String = "objects"
        const val TMP_DIRECTORY: String = "tmp"
    }
}

private fun ByteArray.toHex(): String {
    val digits = "0123456789abcdef"
    val result = CharArray(size * 2)
    forEachIndexed { index, value ->
        val unsigned = value.toInt() and 0xFF
        result[index * 2] = digits[unsigned ushr 4]
        result[index * 2 + 1] = digits[unsigned and 0x0F]
    }
    return String(result)
}
