package io.github.psychocorn.reader.rendering.txt

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.psychocorn.reader.rendering.api.model.AppearanceOption
import io.github.psychocorn.reader.rendering.api.model.DocumentDescriptor
import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import io.github.psychocorn.reader.rendering.api.model.EngineId
import io.github.psychocorn.reader.rendering.api.model.LayoutKind
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.NavigationMode
import io.github.psychocorn.reader.rendering.api.model.PositionAnchor
import io.github.psychocorn.reader.rendering.api.model.ReadingProgress
import io.github.psychocorn.reader.rendering.api.model.RenderPreferences
import io.github.psychocorn.reader.rendering.api.model.ZoomMode
import io.github.psychocorn.reader.rendering.api.session.OpenResult
import io.github.psychocorn.reader.rendering.api.session.RenderFailure
import io.github.psychocorn.reader.rendering.api.session.RenderSession
import io.github.psychocorn.reader.rendering.api.session.RenderState
import java.io.File
import java.nio.charset.Charset
import java.util.concurrent.Executors
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class TxtRenderingEngineTest {
    @get:Rule
    val tempFolder: TemporaryFolder = TemporaryFolder()

    @Test
    fun `engine id is txt-web and it supports only txt`() {
        val engine = TxtRenderingEngine()

        assertEquals(EngineId("txt-web"), engine.id)
        assertEquals("txt-web", TxtRenderingEngine.ENGINE_ID_VALUE)
        assertEquals("txt-flow-1", TxtRenderingEngine.ANCHOR_SCHEME)
        assertTrue(engine.supports(DocumentFormat.TXT))
        DocumentFormat.entries
            .filter { it != DocumentFormat.TXT }
            .forEach { format -> assertFalse("TXT-движок не должен поддерживать $format", engine.supports(format)) }
    }

    @Test
    fun `open valid txt exposes flow capabilities locator and fraction progress`() {
        val source = TxtAndroidTestSupport.source(write("book.txt", longText().toByteArray(Charsets.UTF_8)))
        val result = runBlocking { TxtRenderingEngine().open(source) }

        assertTrue("Ожидалось Opened, получено $result", result is OpenResult.Opened)
        val session = (result as OpenResult.Opened).session
        try {
            assertEquals(EngineId("txt-web"), session.engineId)
            assertEquals(source.descriptor, session.document.descriptor)
            assertNull(session.document.title)
            assertTrue(session.document.authors.isEmpty())
            assertTrue(session.document.toc.isEmpty())

            val capabilities = session.document.capabilities
            assertEquals(LayoutKind.FLOW, capabilities.layout)
            assertTrue(NavigationMode.SCROLL in capabilities.navigation)
            assertFalse(NavigationMode.INTERNAL_LINKS in capabilities.navigation)
            assertEquals(setOf(NavigationMode.SCROLL), capabilities.navigation)
            assertFalse(capabilities.toc)
            assertTrue(capabilities.selection)
            assertFalse(capabilities.search)
            assertEquals(setOf(ZoomMode.TEXT_SIZE), capabilities.zoom)
            assertEquals(
                setOf(
                    AppearanceOption.THEME,
                    AppearanceOption.FONT_FAMILY,
                    AppearanceOption.LINE_HEIGHT,
                    AppearanceOption.MARGINS,
                ),
                capabilities.appearance,
            )
            assertFalse(capabilities.pageJump)
            assertTrue(capabilities.stepNavigation)

            val state = session.state.value
            assertEquals(RenderState.Phase.READY, state.phase)
            assertNull(state.failure)
            assertEquals(RenderPreferences(), state.preferences)
            val locator = state.locator
            assertTrue("У готового сеанса должен быть Locator", locator != null)
            val issuedLocator = locator!!
            assertEquals(source.descriptor.id, issuedLocator.documentId)
            val anchor = issuedLocator.anchor
            assertTrue("Ожидался Flow-якорь, получен $anchor", anchor is PositionAnchor.Flow)
            val flowAnchor = anchor as PositionAnchor.Flow
            assertEquals("txt-flow-1", flowAnchor.scheme)
            assertEquals("txt-block-0", flowAnchor.sectionId)
            assertEquals("0:0", flowAnchor.value)

            val progress = state.progress
            assertTrue("Ожидался Fraction, получен $progress", progress is ReadingProgress.Fraction)
            assertEquals(0.0, (progress as ReadingProgress.Fraction).value, 0.0)
            assertTrue(state.canGoForward)
            assertFalse(state.canGoBackward)
        } finally {
            session.close()
        }
    }

    @Test
    fun `open reads file on injected io dispatcher not on caller thread`() {
        val file = write("thread.txt", longText().toByteArray(Charsets.UTF_8))
        val dispatcher = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "txt-io-test")
        }.asCoroutineDispatcher()
        try {
            var observedThread: String? = null
            val source = TxtAndroidTestSupport.source(file, id = "thread-test") {
                observedThread = Thread.currentThread().name
            }

            val result = runBlocking { TxtRenderingEngine(dispatcher).open(source) }

            assertTrue("Ожидалось Opened, получено $result", result is OpenResult.Opened)
            (result as OpenResult.Opened).session.close()
            assertTrue(
                "Чтение должно идти на внедрённом диспетчере, поток: $observedThread",
                observedThread?.startsWith("txt-io-test") == true,
            )
            assertTrue(
                "Чтение файла не должно выполняться в потоке вызывающего кода",
                observedThread != Thread.currentThread().name,
            )
        } finally {
            dispatcher.close()
        }
    }

    @Test
    fun `navigation walks to both boundaries and close is terminal`() = runBlocking {
        val source = TxtAndroidTestSupport.source(write("nav.txt", longText().toByteArray(Charsets.UTF_8)))
        val session = open(source)
        try {
            val start = session.state.value
            assertFalse(start.canGoBackward)
            assertTrue(start.canGoForward)
            assertFalse(session.goBackward())

            var forward = 0
            while (session.state.value.canGoForward) {
                assertTrue(session.goForward())
                forward += 1
                assertTrue("Слишком много шагов вперёд", forward < 10_000)
            }
            assertTrue("Ожидалось минимум два шага вперёд, было $forward", forward >= 2)
            val end = session.state.value
            assertFalse(end.canGoForward)
            assertTrue(end.canGoBackward)
            assertEquals(1.0, (end.progress as ReadingProgress.Fraction).value, 0.0)
            assertFalse(session.goForward())

            var backward = 0
            while (session.state.value.canGoBackward) {
                assertTrue(session.goBackward())
                backward += 1
                assertTrue("Слишком много шагов назад", backward < 10_000)
            }
            assertEquals(forward, backward)
            val returned = session.state.value
            assertFalse(returned.canGoBackward)
            assertTrue(returned.canGoForward)
            assertEquals(0.0, (returned.progress as ReadingProgress.Fraction).value, 0.0)
            val returnedAnchor = returned.locator?.anchor as PositionAnchor.Flow
            assertEquals("txt-flow-1", returnedAnchor.scheme)
            assertEquals("0:0", returnedAnchor.value)
            assertFalse(session.goBackward())

            val issued: Locator = returned.locator!!
            session.close()
            assertEquals(RenderState.Phase.CLOSED, session.state.value.phase)
            assertFalse(session.state.value.canGoForward)
            assertFalse(session.state.value.canGoBackward)
            session.close()
            assertEquals("Повторное закрытие безопасно", RenderState.Phase.CLOSED, session.state.value.phase)
            assertThrows(IllegalStateException::class.java) { runBlocking { session.goForward() } }
            assertThrows(IllegalStateException::class.java) { runBlocking { session.goBackward() } }
            assertThrows(IllegalStateException::class.java) { runBlocking { session.goTo(issued) } }
            assertThrows(IllegalStateException::class.java) { runBlocking { session.update(RenderPreferences()) } }
            assertEquals(RenderState.Phase.CLOSED, session.state.value.phase)
        } finally {
            session.close()
        }
    }

    @Test
    fun `initial locator restores position and invalid initial falls back to start`() {
        val source = TxtAndroidTestSupport.source(write("initial.txt", longText().toByteArray(Charsets.UTF_8)))
        val initial = Locator(
            documentId = source.descriptor.id,
            anchor = PositionAnchor.Flow(TxtRenderingEngine.ANCHOR_SCHEME, "txt-block-1", "1:5"),
        )
        val restored = open(source, initial)
        try {
            assertEquals(initial.anchor, restored.state.value.locator?.anchor)
            assertTrue(restored.state.value.canGoBackward)
            val progress = (restored.state.value.progress as ReadingProgress.Fraction).value
            assertTrue("Прогресс из середины должен быть в (0; 1), был $progress", progress > 0.0 && progress < 1.0)
        } finally {
            restored.close()
        }

        val invalid = Locator(
            documentId = source.descriptor.id,
            anchor = PositionAnchor.Flow(TxtRenderingEngine.ANCHOR_SCHEME, null, "9999:0"),
        )
        val fallback = open(source, invalid)
        try {
            val anchor = fallback.state.value.locator?.anchor as PositionAnchor.Flow
            assertEquals("txt-flow-1", anchor.scheme)
            assertEquals("0:0", anchor.value)
            assertFalse(fallback.state.value.canGoBackward)
        } finally {
            fallback.close()
        }
    }

    @Test
    fun `empty file opens as one empty position without steps`() = runBlocking {
        val source = TxtAndroidTestSupport.source(write("empty.txt", ByteArray(0)))
        val session = open(source)
        try {
            val state = session.state.value
            assertEquals(RenderState.Phase.READY, state.phase)
            assertNull(state.failure)
            assertFalse(state.canGoForward)
            assertFalse(state.canGoBackward)
            val progress = state.progress
            assertTrue(progress is ReadingProgress.Fraction)
            assertEquals(0.0, (progress as ReadingProgress.Fraction).value, 0.0)
            val anchor = state.locator?.anchor as PositionAnchor.Flow
            assertEquals("txt-flow-1", anchor.scheme)
            assertEquals("0:0", anchor.value)
            assertFalse(session.goForward())
            assertFalse(session.goBackward())
            assertEquals("0:0", (state.locator?.anchor as PositionAnchor.Flow).value)
        } finally {
            session.close()
        }
    }

    @Test
    fun `open decodes utf8 bom utf16 and windows1251 fallback to the same document`() = runBlocking {
        val text = "Проверка кодировки windows-1251. ".repeat(60).trim()
        val variants = linkedMapOf(
            "utf8-bom" to byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) +
                text.toByteArray(Charsets.UTF_8),
            "utf16le" to byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + text.toByteArray(Charsets.UTF_16LE),
            "utf16be" to byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + text.toByteArray(Charsets.UTF_16BE),
            "cp1251" to text.toByteArray(Charset.forName("windows-1251")),
        )
        val sessions = ArrayList<RenderSession>()
        try {
            val ends = variants.map { (name, bytes) ->
                val session = open(TxtAndroidTestSupport.source(write("$name.txt", bytes), id = name))
                sessions.add(session)
                readToEnd(session)
            }
            ends.forEach { endpoint ->
                assertEquals("Все кодировки должны дать одинаковый текст", ends.first(), endpoint)
            }
        } finally {
            sessions.forEach { it.close() }
        }
    }

    @Test
    fun `foreign format is rejected as unsupported format without touching file`() {
        val pdfFile = write("book.pdf", "%PDF-1.7\n".toByteArray(Charsets.US_ASCII))
        val pdfSource = TxtAndroidTestSupport.source(pdfFile, format = DocumentFormat.PDF)
        assertEquals(
            OpenResult.Failed(RenderFailure.UnsupportedFormat),
            runBlocking { TxtRenderingEngine().open(pdfSource) },
        )

        val brokenForeign = object : DocumentSource {
            override val descriptor: DocumentDescriptor =
                DocumentDescriptor(DocumentId("foreign"), "foreign.epub", DocumentFormat.EPUB, null)
            override val file: File
                get() = throw AssertionError("Файл чужого формата не должен читаться")
            override val uri: Uri = Uri.parse("content://test/foreign")
        }
        assertEquals(
            OpenResult.Failed(RenderFailure.UnsupportedFormat),
            runBlocking { TxtRenderingEngine().open(brokenForeign) },
        )
    }

    @Test
    fun `missing file and directory are corrupted or unreadable`() {
        val missing = File(tempFolder.root, "missing.txt")
        assertEquals(
            OpenResult.Failed(RenderFailure.CorruptedOrUnreadable),
            runBlocking { TxtRenderingEngine().open(TxtAndroidTestSupport.source(missing)) },
        )

        val directory = tempFolder.newFolder("folder.txt")
        assertEquals(
            OpenResult.Failed(RenderFailure.CorruptedOrUnreadable),
            runBlocking { TxtRenderingEngine().open(TxtAndroidTestSupport.source(directory)) },
        )
    }

    @Test
    fun `unexpected failure is mapped to internal and not thrown`() {
        val broken = object : DocumentSource {
            override val descriptor: DocumentDescriptor =
                DocumentDescriptor(DocumentId("broken"), "broken.txt", DocumentFormat.TXT, null)
            override val file: File
                get() = throw IllegalStateException("boom")
            override val uri: Uri = Uri.parse("content://test/broken")
        }

        assertEquals(
            OpenResult.Failed(RenderFailure.Internal),
            runBlocking { TxtRenderingEngine().open(broken) },
        )
    }

    @Test
    fun `file with invalid bytes declared by utf8 bom is corrupted or unreadable`() {
        val file = write(
            "broken-bom.txt",
            byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte(), 0xC3.toByte(), 0x28),
        )

        assertEquals(
            OpenResult.Failed(RenderFailure.CorruptedOrUnreadable),
            runBlocking { TxtRenderingEngine().open(TxtAndroidTestSupport.source(file)) },
        )
    }

    private fun write(name: String, bytes: ByteArray): File =
        tempFolder.newFile(name).apply { writeBytes(bytes) }

    private fun open(source: DocumentSource, initial: Locator? = null): RenderSession {
        val result = runBlocking { TxtRenderingEngine().open(source, initial) }
        assertTrue("Ожидалось Opened, получено $result", result is OpenResult.Opened)
        return (result as OpenResult.Opened).session
    }

    private suspend fun readToEnd(session: RenderSession): PositionAnchor.Flow {
        var guard = 0
        while (session.state.value.canGoForward) {
            assertTrue(session.goForward())
            guard += 1
            assertTrue("Слишком много шагов вперёд", guard < 10_000)
        }
        return session.state.value.locator?.anchor as PositionAnchor.Flow
    }

    private fun longText(): String = "Предложение для проверки навигации. ".repeat(250).trim()
}
