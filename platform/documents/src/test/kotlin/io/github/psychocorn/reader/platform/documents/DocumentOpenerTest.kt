package io.github.psychocorn.reader.platform.documents

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.rendering.api.session.RenderFailure
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Сценарии объединены в один тест намеренно: FileProvider кеширует корни
 * путей статически, а Robolectric даёт каждому методу отдельный cacheDir,
 * поэтому несколько методов с разными sandbox-каталогами конфликтовали бы
 * друг с другом, не имея отношения к продакшн-поведению.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class DocumentOpenerTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun sourceFile(name: String, text: String): File =
        File(File(context.cacheDir, "test-sources").apply { mkdirs() }, name).apply {
            writeText(text)
        }

    @Test
    fun documentOpenerCopiesDetectsFailsAndCleansUp() = runBlocking {
        val opener = DocumentOpener(context)
        val source = sourceFile("sample.txt", "Привет, читатель!\n\nВторой абзац.")
        val result = opener.prepare(Uri.fromFile(source))
        val ready = result as? PreparedDocument.Ready
            ?: throw AssertionError("Ожидалось Ready, получено $result")
        try {
            assertEquals(DocumentFormat.TXT, ready.source.descriptor.format)
            assertEquals("sample.txt", ready.source.descriptor.displayName)
            assertEquals(source.length(), ready.source.descriptor.sizeBytes)
            assertTrue(ready.source.file.isFile)
            assertTrue(ready.source.uri.toString().startsWith("content://"))
            assertFalse(ready.source.file.canonicalPath == source.canonicalPath)
            assertEquals("Привет, читатель!\n\nВторой абзац.", ready.source.file.readText())
            assertEquals(
                DocumentFormat.TXT,
                FormatDetector.detect(ready.source.file, ready.source.descriptor.displayName)
                    .let { (it as FormatDetection.Detected).format },
            )
        } finally {
            val directory = ready.source.file.parentFile!!
            ready.lease.close()
            assertFalse(directory.exists())
            ready.lease.close()
        }

        val unknown = sourceFile("data.bin", "just some unknown text")
        assertEquals(
            PreparedDocument.Failed(RenderFailure.UnsupportedFormat),
            opener.prepare(Uri.fromFile(unknown)),
        )

        val fakePdf = sourceFile("broken.pdf", "this is not a pdf")
        assertEquals(
            PreparedDocument.Failed(RenderFailure.CorruptedOrUnreadable),
            opener.prepare(Uri.fromFile(fakePdf)),
        )

        val missing = File(context.cacheDir, "missing-file.txt")
        assertEquals(
            PreparedDocument.Failed(RenderFailure.CorruptedOrUnreadable),
            opener.prepare(Uri.fromFile(missing)),
        )

        val stale = opener.prepare(Uri.fromFile(sourceFile("sample2.txt", "Текст"))) as PreparedDocument.Ready
        val staleDirectory = stale.source.file.parentFile!!
        assertTrue(staleDirectory.exists())
        // lease не закрыт намеренно: имитируем каталог прошлого процесса
        opener.cleanupStaleSessions()
        assertFalse(staleDirectory.exists())
        stale.lease.close()
    }
}
