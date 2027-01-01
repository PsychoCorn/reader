@file:OptIn(org.readium.r2.shared.ExperimentalReadiumApi::class)

package io.github.psychocorn.reader.rendering.epub

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.psychocorn.reader.rendering.api.model.AppearanceOption
import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import io.github.psychocorn.reader.rendering.api.model.LayoutKind
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.NavigationMode
import io.github.psychocorn.reader.rendering.api.model.PositionAnchor
import io.github.psychocorn.reader.rendering.api.model.ReaderTheme
import io.github.psychocorn.reader.rendering.api.model.ReadingProgress
import io.github.psychocorn.reader.rendering.api.model.RenderCapabilities
import io.github.psychocorn.reader.rendering.api.model.RenderPreferences
import io.github.psychocorn.reader.rendering.api.model.TocEntry
import io.github.psychocorn.reader.rendering.api.model.ZoomMode
import io.github.psychocorn.reader.rendering.api.session.GoToResult
import io.github.psychocorn.reader.rendering.api.session.OpenResult
import io.github.psychocorn.reader.rendering.api.session.RenderFailure
import io.github.psychocorn.reader.rendering.api.session.RenderSession
import io.github.psychocorn.reader.rendering.api.session.RenderState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.shared.publication.Locator as ReadiumLocator
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.mediatype.MediaType
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Логика сеанса на настоящем Readium: парсинг EPUB, позиции, оглавление,
 * команды до привязки поверхности, настройки и закрытие. WebView не нужен.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReadiumEpubSessionTest {

    private lateinit var context: Context
    private lateinit var directory: File
    private lateinit var file: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        directory = File(context.cacheDir, "session-${UUID.randomUUID()}").apply { mkdirs() }
        file = TestEpub.write(directory)
    }

    @Test
    fun openPublishesMetadataCapabilitiesAndToc() = runBlocking {
        val session = open()
        try {
            assertEquals(ReadiumEpubEngine.ENGINE_ID, session.engineId)
            assertEquals("readium-epub", session.engineId.value)
            val document = session.document
            assertEquals(TestEpub.sourceFor(file).descriptor, document.descriptor)
            assertEquals("Тестовая книга", document.title)
            assertEquals(listOf("Автор Один", "Автор Два"), document.authors)

            val capabilities = document.capabilities
            assertEquals(LayoutKind.FLOW, capabilities.layout)
            assertEquals(
                setOf(NavigationMode.PAGINATED, NavigationMode.INTERNAL_LINKS),
                capabilities.navigation,
            )
            assertTrue(capabilities.toc)
            assertTrue(capabilities.selection)
            assertFalse(capabilities.search)
            assertEquals(setOf(ZoomMode.TEXT_SIZE), capabilities.zoom)
            assertEquals(setOf(AppearanceOption.THEME), capabilities.appearance)
            assertFalse(capabilities.pageJump)
            assertTrue(capabilities.stepNavigation)

            assertTrue(document.toc.isNotEmpty())
            assertEquals(4, document.toc.size)
            val first = document.toc.first()
            assertEquals("Глава 1", first.title)
            assertEquals("toc-0", first.id)
            assertEquals(1, first.children.size)
            assertEquals("Часть главы 1", first.children.first().title)
            assertEquals("toc-0-0", first.children.first().id)
            assertEquals("Глава 4", document.toc.last().title)

            val ids = mutableSetOf<String>()
            fun check(entries: List<TocEntry>) {
                entries.forEach { entry ->
                    assertTrue(entry.id.isNotBlank())
                    assertTrue("id оглавления должен быть уникальным", ids.add(entry.id))
                    assertTrue(entry.title.isNotBlank())
                    assertEquals(document.descriptor.id, entry.target.documentId)
                    val anchor = entry.target.anchor as PositionAnchor.Flow
                    assertEquals(ReadiumLocatorMapper.SCHEME, anchor.scheme)
                    assertNotNull(ReadiumLocatorMapper.decode(anchor.value))
                    check(entry.children)
                }
            }
            check(document.toc)

            val state = session.state.value
            assertEquals(RenderState.Phase.READY, state.phase)
            assertNull(state.failure)
            assertNotNull(state.locator)
            assertEquals(document.descriptor.id, state.locator!!.documentId)
            assertTrue(state.progress is ReadingProgress.Fraction)
            val fraction = state.progress as ReadingProgress.Fraction
            assertTrue(fraction.value in 0.0..1.0)
            assertEquals(RenderPreferences(), state.preferences)
            assertTrue(state.canGoForward)
            assertFalse(state.canGoBackward)

            assertEquals(GoToResult.Accepted, session.goTo(first.target))
            assertEquals(first.target.anchor, session.state.value.locator!!.anchor)
            assertEquals(GoToResult.Accepted, session.goTo(first.children.first().target))
            assertEquals(first.children.first().target.anchor, session.state.value.locator!!.anchor)
            assertEquals(RenderState.Phase.READY, session.state.value.phase)
        } finally {
            session.close()
        }
    }

    @Test
    fun metadataFallsBackToDisplayNameAndEmptyAuthors() = runBlocking {
        val fallbackFile = TestEpub.write(
            directory = directory,
            fileName = "fallback.epub",
            title = null,
            authors = emptyList(),
        )
        val session = open(
            source = TestEpub.sourceFor(fallbackFile, displayName = "Моя книга.epub"),
        )
        try {
            assertEquals("Моя книга.epub", session.document.title)
            assertTrue(session.document.authors.isEmpty())
            assertTrue(session.document.capabilities.toc)
            assertTrue(session.document.toc.isNotEmpty())
        } finally {
            session.close()
        }
    }

    @Test
    fun missingTableOfContentsDisablesCapability() = runBlocking {
        val noTocFile = TestEpub.write(
            directory = directory,
            fileName = "no-toc.epub",
            withToc = false,
        )
        val session = open(source = TestEpub.sourceFor(noTocFile))
        try {
            assertFalse(session.document.capabilities.toc)
            assertTrue(session.document.toc.isEmpty())
            assertEquals(RenderState.Phase.READY, session.state.value.phase)
        } finally {
            session.close()
        }
    }

    @Test
    fun initialPositionIsRestoredAndInvalidInitialFallsBackToStart() = runBlocking {
        val probe = open()
        val startAnchor = probe.state.value.locator!!.anchor
        val target: Locator
        try {
            assertTrue(probe.goForward())
            assertTrue(probe.goForward())
            target = probe.state.value.locator!!
        } finally {
            probe.close()
        }

        val resumed = open(initial = target)
        try {
            assertEquals(RenderState.Phase.READY, resumed.state.value.phase)
            assertEquals(target.anchor, resumed.state.value.locator!!.anchor)
            assertTrue(resumed.state.value.canGoBackward)
        } finally {
            resumed.close()
        }

        val invalid = listOf(
            target.copy(documentId = DocumentId("другой-документ")),
            target.copy(anchor = PositionAnchor.Page(pageIndex = 2)),
            target.copy(
                anchor = (target.anchor as PositionAnchor.Flow).copy(scheme = "другая-схема"),
            ),
            target.copy(
                anchor = (target.anchor as PositionAnchor.Flow).copy(value = "не-json"),
            ),
            target.copy(
                anchor = (target.anchor as PositionAnchor.Flow).copy(value = "null"),
            ),
            target.copy(
                anchor = PositionAnchor.Flow(
                    scheme = ReadiumLocatorMapper.SCHEME,
                    sectionId = "unknown",
                    value = ReadiumLocatorMapper.encode(
                        ReadiumLocator(
                            href = Url("OEBPS/missing.xhtml")!!,
                            mediaType = MediaType.XHTML,
                        ),
                    ),
                ),
            ),
        )
        invalid.forEach { initial ->
            val session = open(initial = initial)
            try {
                assertEquals(RenderState.Phase.READY, session.state.value.phase)
                assertEquals(
                    "Недопустимый initial должен начинать с начала",
                    startAnchor,
                    session.state.value.locator!!.anchor,
                )
                assertFalse(session.state.value.canGoBackward)
            } finally {
                session.close()
            }
        }
    }

    @Test
    fun goToRejectsWrongDocumentUnsupportedAnchorAndOutOfRange() = runBlocking {
        val session = open()
        try {
            val issued = session.state.value.locator!!
            assertEquals(
                GoToResult.Accepted,
                session.goTo(issued.copy(progression = 0.123)),
            )
            assertEquals(issued.anchor, session.state.value.locator!!.anchor)

            fun rejected(expected: GoToResult, locator: Locator) {
                assertEquals(expected, runBlocking { session.goTo(locator) })
                assertEquals(
                    "Отказ не должен менять позицию",
                    issued.anchor,
                    session.state.value.locator!!.anchor,
                )
                assertEquals(RenderState.Phase.READY, session.state.value.phase)
            }

            rejected(
                GoToResult.WrongDocument,
                issued.copy(documentId = DocumentId("чужой-документ")),
            )
            rejected(
                GoToResult.UnsupportedAnchor,
                issued.copy(anchor = PositionAnchor.Page(pageIndex = 0)),
            )
            val anchor = issued.anchor as PositionAnchor.Flow
            rejected(
                GoToResult.UnsupportedAnchor,
                issued.copy(anchor = anchor.copy(scheme = "не-наша-схема")),
            )
            rejected(
                GoToResult.UnsupportedAnchor,
                issued.copy(anchor = anchor.copy(value = "повреждённый json")),
            )
            rejected(
                GoToResult.UnsupportedAnchor,
                issued.copy(anchor = anchor.copy(value = "null")),
            )
            rejected(
                GoToResult.UnsupportedAnchor,
                issued.copy(anchor = anchor.copy(value = "{}")),
            )
            rejected(
                GoToResult.UnsupportedAnchor,
                issued.copy(
                    anchor = anchor.copy(
                        value = ReadiumLocatorMapper.encode(
                            ReadiumLocator(
                                href = Url("OEBPS/missing.xhtml")!!,
                                mediaType = MediaType.XHTML,
                            ),
                        ),
                    ),
                ),
            )
            val readium = ReadiumLocatorMapper.decode(anchor.value)!!
            rejected(
                GoToResult.OutOfRange,
                issued.copy(
                    anchor = anchor.copy(
                        value = ReadiumLocatorMapper.encode(
                            readium.copy(
                                locations = readium.locations.copy(position = 9999),
                            ),
                        ),
                    ),
                ),
            )
        } finally {
            session.close()
        }
    }

    @Test
    fun stepNavigationWalksPositionsAndHonoursBoundaries() = runBlocking {
        val session = open()
        try {
            val steps = session.positionModel.steps.size
            assertTrue("Ожидалось не меньше трёх позиций, получено $steps", steps >= 3)
            val startAnchor = session.state.value.locator!!.anchor
            assertFalse(session.state.value.canGoBackward)
            assertFalse("На первой позиции goBackward возвращает false", session.goBackward())
            assertEquals(startAnchor, session.state.value.locator!!.anchor)
            assertTrue(session.state.value.canGoForward)

            var forwardMoves = 0
            while (session.state.value.canGoForward) {
                val previous = session.state.value.locator!!.anchor
                assertTrue(session.goForward())
                assertTrue(
                    "Шаг вперёд должен менять якорь",
                    previous != session.state.value.locator!!.anchor,
                )
                assertEquals(RenderState.Phase.READY, session.state.value.phase)
                assertNotNull(session.state.value.progress)
                forwardMoves += 1
                assertTrue(forwardMoves < 100)
            }
            assertEquals(steps - 1, forwardMoves)
            assertFalse(session.state.value.canGoForward)
            val endAnchor = session.state.value.locator!!.anchor
            assertFalse("В конце документа goForward возвращает false", session.goForward())
            assertEquals(endAnchor, session.state.value.locator!!.anchor)

            var backwardMoves = 0
            while (session.state.value.canGoBackward) {
                val previous = session.state.value.locator!!.anchor
                assertTrue(session.goBackward())
                assertTrue(previous != session.state.value.locator!!.anchor)
                backwardMoves += 1
                assertTrue(backwardMoves < 100)
            }
            assertEquals(forwardMoves, backwardMoves)
            assertFalse(session.state.value.canGoBackward)
            assertFalse(session.goBackward())
            assertEquals(startAnchor, session.state.value.locator!!.anchor)
            assertTrue(session.state.value.progress is ReadingProgress.Fraction)
            val progress = (session.state.value.progress as ReadingProgress.Fraction).value
            assertTrue(progress in 0.0..1.0)
        } finally {
            session.close()
        }
    }

    @Test
    fun updateFiltersPreferencesAndKeepsAnchor() = runBlocking {
        val session = open()
        try {
            val anchorBefore = session.state.value.locator!!.anchor
            val progressBefore = session.state.value.progress
            session.update(
                RenderPreferences(
                    textScale = 1.25f,
                    theme = ReaderTheme.DARK,
                    fontFamily = "contract-serif",
                    lineHeight = 2.4f,
                    margins = 48f,
                ),
            )
            assertEquals(
                "Поддерживаются только тема и размер текста",
                RenderPreferences(textScale = 1.25f, theme = ReaderTheme.DARK),
                session.state.value.preferences,
            )
            assertEquals(anchorBefore, session.state.value.locator!!.anchor)
            assertEquals(progressBefore, session.state.value.progress)
            assertEquals(RenderState.Phase.READY, session.state.value.phase)

            session.update(
                RenderPreferences(
                    textScale = 0f,
                    theme = ReaderTheme.SEPIA,
                    fontFamily = "другой-шрифт",
                    lineHeight = 0.5f,
                    margins = 99f,
                ),
            )
            assertEquals(
                "Недопустимый textScale сохраняет прежнее значение",
                RenderPreferences(textScale = 1.25f, theme = ReaderTheme.SEPIA),
                session.state.value.preferences,
            )
            session.update(RenderPreferences(textScale = Float.NaN, theme = ReaderTheme.LIGHT))
            assertEquals(1.25f, session.state.value.preferences.textScale)
            assertEquals(ReaderTheme.LIGHT, session.state.value.preferences.theme)
            session.update(RenderPreferences(textScale = Float.POSITIVE_INFINITY))
            assertEquals(1.25f, session.state.value.preferences.textScale)
            assertEquals(anchorBefore, session.state.value.locator!!.anchor)
        } finally {
            session.close()
        }
    }

    @Test
    fun closeIsIdempotentAndForbidsCommands() = runBlocking {
        val session = open()
        val issued = session.state.value.locator!!
        val progressBefore = session.state.value.progress
        session.close()
        val closed = session.state.value
        assertEquals(RenderState.Phase.CLOSED, closed.phase)
        assertFalse(closed.canGoForward)
        assertFalse(closed.canGoBackward)
        assertNull(closed.failure)
        assertEquals(issued.anchor, closed.locator!!.anchor)
        assertEquals(progressBefore, closed.progress)

        session.close()
        assertEquals(closed, session.state.value)

        assertThrows(IllegalStateException::class.java) {
            runBlocking { session.goTo(issued) }
        }
        assertThrows(IllegalStateException::class.java) {
            runBlocking { session.goForward() }
        }
        assertThrows(IllegalStateException::class.java) {
            runBlocking { session.goBackward() }
        }
        assertThrows(IllegalStateException::class.java) {
            runBlocking { session.update(RenderPreferences(theme = ReaderTheme.DARK)) }
        }
        assertEquals("Запрещённые команды не меняют состояние", closed, session.state.value)
    }

    @Test
    fun externalLinkEventIsDeliveredBySession() = runBlocking {
        val session = open()
        try {
            val event = async(Dispatchers.Unconfined) {
                session.events.first()
            }
            yield()
            session.emitExternalLink("https://example.org/book")
            val delivered = withTimeout(5_000) { event.await() }
            assertEquals(
                io.github.psychocorn.reader.rendering.api.session.RenderEvent.ExternalLink(
                    "https://example.org/book",
                ),
                delivered,
            )
        } finally {
            session.close()
        }
    }

    @Test
    fun openFailuresDoNotThrow() = runBlocking {
        val engine = ReadiumEpubEngine(context)

        suspend fun failure(source: DocumentSource, initial: Locator? = null): RenderFailure {
            return when (val result = engine.open(source, initial)) {
                is OpenResult.Failed -> result.reason
                is OpenResult.Opened -> {
                    result.session.close()
                    throw AssertionError("Ожидалась ошибка открытия")
                }
            }
        }

        assertEquals(
            RenderFailure.UnsupportedFormat,
            failure(TestEpub.sourceFor(file, format = DocumentFormat.PDF)),
        )
        assertEquals(
            RenderFailure.UnsupportedFormat,
            failure(TestEpub.sourceFor(file, format = DocumentFormat.TXT)),
        )
        assertFalse(engine.supports(DocumentFormat.PDF))
        assertFalse(engine.supports(DocumentFormat.TXT))
        assertTrue(engine.supports(DocumentFormat.EPUB))

        val missing = File(directory, "missing.epub")
        assertEquals(
            RenderFailure.CorruptedOrUnreadable,
            failure(TestEpub.sourceFor(missing)),
        )

        val garbage = File(directory, "garbage.epub").apply {
            writeBytes(byteArrayOf(0x00, 0x01, 0x02, 0x03, 0x04, 0x05))
        }
        assertEquals(
            RenderFailure.CorruptedOrUnreadable,
            failure(TestEpub.sourceFor(garbage)),
        )

        val plainZip = File(directory, "plain.epub")
        ZipOutputStream(FileOutputStream(plainZip)).use { zip ->
            zip.putNextEntry(ZipEntry("readme.txt"))
            zip.write("это не EPUB".toByteArray())
            zip.closeEntry()
        }
        assertEquals(
            // ZIP с расширением .epub — узнаваемый контейнер, но не валидный EPUB:
            // это повреждённый/нечитаемый EPUB, а не чужой формат.
            RenderFailure.CorruptedOrUnreadable,
            failure(TestEpub.sourceFor(plainZip)),
        )

        val brokenEpub = File(directory, "broken.epub")
        ZipOutputStream(FileOutputStream(brokenEpub)).use { zip ->
            zip.putNextEntry(ZipEntry("mimetype"))
            zip.write("application/epub+zip".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("META-INF/container.xml"))
            zip.write(
                """
                <?xml version="1.0"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>
                """.trimIndent().toByteArray(),
            )
            zip.closeEntry()
        }
        assertEquals(
            RenderFailure.CorruptedOrUnreadable,
            failure(TestEpub.sourceFor(brokenEpub)),
        )
    }

    private suspend fun open(
        source: DocumentSource = TestEpub.sourceFor(file),
        initial: Locator? = null,
    ): ReadiumSession {
        val result = ReadiumEpubEngine(context).open(source, initial)
        if (result !is OpenResult.Opened) {
            throw AssertionError("Не удалось открыть тестовый EPUB: ${(result as OpenResult.Failed).reason}")
        }
        return result.session as ReadiumSession
    }
}
