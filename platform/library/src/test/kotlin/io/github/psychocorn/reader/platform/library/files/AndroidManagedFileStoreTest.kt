package io.github.psychocorn.reader.platform.library.files

import io.github.psychocorn.reader.rendering.api.model.DocumentId
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidManagedFileStoreTest {
    private val root: File = Files.createTempDirectory("reader-store-test").toFile()
    private val store = AndroidManagedFileStore(root)
    private val documentId = DocumentId("11111111-1111-1111-1111-111111111111")

    @Test
    fun stageComputesDigestAndInstallMovesIntoObjects() {
        val bytes = "Привет, библиотека!".toByteArray()
        val staged = (store.stage(ByteArrayInputStream(bytes)) as StageResult.Staged).staged
        assertEquals(bytes.size.toLong(), staged.sizeBytes)
        assertEquals(sha256(bytes), staged.sha256)
        assertTrue(staged.file.isFile)
        assertEquals(AndroidManagedFileStore.TMP_DIRECTORY, staged.file.parentFile!!.name)

        val relative = "objects/${documentId.value}.bin"
        assertEquals(ManagedVerification.NOT_FOUND, store.verifyManaged(documentId, relative, staged.sha256, staged.sizeBytes))
        store.installAt(relative, staged)
        assertFalse("Временный файл должен быть перенесён", staged.file.exists())
        assertEquals(ManagedVerification.OK, store.verifyManaged(documentId, relative, staged.sha256, staged.sizeBytes))
        val installed = store.resolveObject(relative)
        assertNotNull(installed)
        assertEquals(String(bytes), installed!!.readText())
        assertEquals(setOf(relative), store.listObjectPaths())
    }

    @Test
    fun verifyRejectsWrongDigestSizePathAndMissingFile() {
        val staged = (store.stage(ByteArrayInputStream("abc".toByteArray())) as StageResult.Staged).staged
        val relative = "objects/${documentId.value}.bin"
        store.installAt(relative, staged)
        val digest = staged.sha256
        assertEquals(ManagedVerification.MISMATCH, store.verifyManaged(documentId, relative, "0".repeat(64), 3))
        assertEquals(ManagedVerification.MISMATCH, store.verifyManaged(documentId, relative, digest, 4))
        assertEquals(
            ManagedVerification.MISMATCH,
            store.verifyManaged(documentId, "../outside.bin", digest, 3),
        )
        assertEquals(
            ManagedVerification.MISMATCH,
            store.verifyManaged(DocumentId("22222222-2222-2222-2222-222222222222"), relative, digest, 3),
        )
        assertTrue(store.deleteObject(relative))
        assertEquals(ManagedVerification.NOT_FOUND, store.verifyManaged(documentId, relative, digest, 3))
        assertFalse(store.deleteObject(relative))
    }

    @Test
    fun pathTraversalAndForeignPathsAreRejected() {
        assertNull(store.resolveObject("../escape.bin"))
        assertNull(store.resolveObject("objects/../../escape.bin"))
        assertNull(store.resolveObject("objects\\escape.bin"))
        assertNull(store.resolveObject("/objects/x.bin"))
        assertNull(store.resolveObject("tmp/x.part"))
        assertNull(store.resolveObject("objects/"))
        assertNull(store.resolveObject("objects//x.bin"))
        assertFalse(store.deleteObject("../escape.bin"))

        val outside = File(root.parentFile, "outside-${System.nanoTime()}.bin").apply { writeText("outside") }
        try {
            val staged = (store.stage(ByteArrayInputStream("x".toByteArray())) as StageResult.Staged).staged
            try {
                store.installAt("../${outside.name}", staged)
                throw AssertionError("Путь с .. должен быть отвергнут")
            } catch (_: IOException) {
            } catch (_: IllegalArgumentException) {
            }
            assertTrue("Внешний файл не должен измениться", outside.readText() == "outside")
            store.discard(staged)
        } finally {
            outside.delete()
        }
    }

    @Test
    fun tamperedManagedCopyIsDetectedByDigestEvenWithSameSize() {
        val staged = (store.stage(ByteArrayInputStream("aaaa".toByteArray())) as StageResult.Staged).staged
        val relative = "objects/${documentId.value}.bin"
        store.installAt(relative, staged)
        val file = store.resolveObject(relative)!!
        file.writeText("bbbb")
        assertEquals(ManagedVerification.MISMATCH, store.verifyManaged(documentId, relative, staged.sha256, 4))
    }

    @Test
    fun discardAndCleanupRemoveOnlyTemporaryFiles() {
        val first = (store.stage(ByteArrayInputStream("one".toByteArray())) as StageResult.Staged).staged
        val second = (store.stage(ByteArrayInputStream("two".toByteArray())) as StageResult.Staged).staged
        store.installAt("objects/${documentId.value}.bin", first)
        val objectFile = store.resolveObject("objects/${documentId.value}.bin")!!
        store.discard(second)
        assertFalse(second.file.exists())

        val leftover = File(root, "tmp/stale.part").apply { writeText("stale") }
        val leftoverDir = File(root, "tmp/stale-dir").apply { mkdirs(); resolve("x").writeText("x") }
        assertTrue(store.cleanupTmp() >= 2)
        assertFalse(leftover.exists())
        assertFalse(leftoverDir.exists())
        assertTrue("objects/ очистка tmp не должна трогать", objectFile.isFile)
    }

    @Test
    fun stageReportsInputFailureAndRemovesPartialFile() {
        val failing = object : java.io.InputStream() {
            private var count = 0
            override fun read(): Int = error("не используется")

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (count++ == 0) {
                    b[off] = 1
                    return 1
                }
                throw IOException("обрыв")
            }
        }
        val result = store.stage(failing)
        assertEquals(StageResult.InputFailure, result)
        val tmpFiles = File(root, "tmp").listFiles()?.toList().orEmpty()
        assertTrue("Незавершённый .part должен быть удалён: $tmpFiles", tmpFiles.isEmpty())
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
