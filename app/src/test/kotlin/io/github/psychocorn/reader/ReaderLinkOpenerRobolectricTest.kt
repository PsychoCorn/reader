package io.github.psychocorn.reader

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.psychocorn.reader.feature.reader.ReaderLinkOpenResult
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Лаунчер ссылок формирует неявные ACTION_VIEW: без явного пакета, поэтому
 * Android сам выбирает приложение по умолчанию либо показывает штатный выбор.
 * Локальные файлы отдаются другому приложению только через FileProvider и с
 * временным grant на чтение.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class ReaderLinkOpenerRobolectricTest {
    private lateinit var app: Application
    private lateinit var opener: ReaderLinkOpener
    private lateinit var testRoot: File

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        testRoot = File(
            System.getProperty("java.io.tmpdir"),
            "reader-link-test-${UUID.randomUUID()}",
        ).apply { mkdirs() }
        val shadow = shadowOf(app)
        while (shadow.nextStartedActivity != null) {
            // Drain activities left by another test in the same sandbox.
        }
        opener = ReaderLinkOpener(app)
    }

    @After
    fun tearDown() {
        testRoot.deleteRecursively()
    }

    @Test
    fun websiteUsesImplicitViewIntentSoSystemChoosesBrowserOrDefault() {
        val result = openLink("https://example.org/docs?q=1#intro", baseUri = null)

        assertEquals(ReaderLinkOpenResult.OPENED, result)
        val started = shadowOf(app).nextStartedActivity
        assertNotNull(started)
        assertEquals(Intent.ACTION_VIEW, started.action)
        assertEquals("https", started.data?.scheme)
        assertEquals("example.org", started.data?.host)
        assertEquals("/docs", started.data?.path)
        assertEquals("q=1", started.data?.query)
        assertEquals("intro", started.data?.fragment)
        assertNull("Неявный intent: конкретный браузер не задан", started.`package`)
        assertNull(started.component)
        assertNull("Для сайта не выставляется MIME-тип файла", started.type)
        assertTrue(started.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION == 0)
    }

    @Test
    fun mailtoUsesImplicitViewIntent() {
        assertEquals(
            ReaderLinkOpenResult.OPENED,
            openLink("mailto:reader@example.org", null),
        )
        val started = shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, started.action)
        assertEquals("mailto", started.data?.scheme)
        assertEquals("reader@example.org", started.data?.schemeSpecificPart)
        assertNull(started.`package`)
    }

    @Test
    fun localFileLinksAreCopiedSharedWithGrantAndMime() {
        // FileProvider кеширует корни путей статически. Robolectric даёт
        // каждому методу свой cacheDir, поэтому file/content-сценарии,
        // использующие провайдер, проверяются в одном методе (как в
        // DocumentOpenerTest).
        val baseDir = File(testRoot, "origin").apply { mkdirs() }
        val base = File(baseDir, "sample.md").apply { writeText("# source") }
        val sibling = File(baseDir, "other file.pdf").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val baseUri = Uri.fromFile(base).toString()

        val result = openLink("other%20file.pdf#page=2", baseUri)

        assertEquals(ReaderLinkOpenResult.OPENED, result)
        val started = shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, started.action)
        assertNull("Выбор приложения отдан системе", started.`package`)
        assertNull(started.component)
        val shared = started.data
        assertNotNull(shared)
        assertEquals("content", shared!!.scheme)
        assertTrue(shared.authority.orEmpty().endsWith(".reader.documents"))
        assertTrue("Файл не отдаётся по исходному file:// URI", shared != Uri.fromFile(sibling))
        assertEquals("application/pdf", started.type)
        assertTrue(started.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertNotNull("ClipData нужен для передачи grant выбранному приложению", started.clipData)
        val copied = app.contentResolver.openInputStream(shared)?.use { it.readBytes() }
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), copied)
        assertTrue("Исходный файл пользователя не изменён", sibling.isFile)

        while (shadowOf(app).nextStartedActivity != null) {
            // Drain the relative-link launch before checking the absolute case.
        }
        val target = File(testRoot, "notes.md").apply { writeText("# Notes") }
        val absoluteResult = openLink(Uri.fromFile(target).toString(), null)
        assertEquals(ReaderLinkOpenResult.OPENED, absoluteResult)
        val absoluteStarted = shadowOf(app).nextStartedActivity
        assertEquals("text/markdown", absoluteStarted.type)
        assertEquals("content", absoluteStarted.data?.scheme)
        assertTrue(absoluteStarted.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
    }

    @Test
    fun missingRelativeFileAndUnknownSchemeReturnUnavailableWithoutStartingActivity() {
        val baseDir = File(testRoot, "origin-missing").apply { mkdirs() }
        val base = File(baseDir, "sample.md").apply { writeText("# source") }
        val baseUri = Uri.fromFile(base).toString()

        assertEquals(
            ReaderLinkOpenResult.UNAVAILABLE,
            openLink("missing.pdf", baseUri),
        )
        assertNull(shadowOf(app).nextStartedActivity)
        assertEquals(
            ReaderLinkOpenResult.UNAVAILABLE,
            openLink("javascript:alert(1)", null),
        )
        assertNull(shadowOf(app).nextStartedActivity)
        assertEquals(
            ReaderLinkOpenResult.UNAVAILABLE,
            openLink("data:text/html,evil", null),
        )
        assertNull(shadowOf(app).nextStartedActivity)
        assertEquals(
            ReaderLinkOpenResult.UNAVAILABLE,
            openLink("relative.pdf", baseUri = null),
        )
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test
    fun privateAppFilesAndOwnProviderAreNeverCopiedOrExposed() {
        val database = File(app.dataDir, "databases/reader.db").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(0x53, 0x51, 0x4C, 0x69, 0x74, 0x65))
        }
        val libraryObject = File(app.filesDir, "reader-library/objects/secret.bin").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3))
        }
        val baseDir = File(testRoot, "origin").apply { mkdirs() }
        val base = File(baseDir, "sample.md").apply { writeText("# source") }
        val linkCacheRoot = File(app.cacheDir, "reader-documents")
        fun cacheSnapshot(): Set<String> = if (linkCacheRoot.isDirectory) {
            linkCacheRoot.walkTopDown().filter { it.isFile }
                .map { it.relativeTo(linkCacheRoot).invariantSeparatorsPath }
                .toSet()
        } else {
            emptySet()
        }
        val cacheBefore = cacheSnapshot()

        assertEquals(
            ReaderLinkOpenResult.UNAVAILABLE,
            openLink(Uri.fromFile(database).toString(), null),
        )
        assertEquals(
            ReaderLinkOpenResult.UNAVAILABLE,
            openLink(Uri.fromFile(libraryObject).toString(), null),
        )
        val traversal = database.relativeTo(baseDir).invariantSeparatorsPath
        assertEquals(
            ReaderLinkOpenResult.UNAVAILABLE,
            openLink(traversal, Uri.fromFile(base).toString()),
        )
        // Любой content-URI собственного FileProvider тоже запрещён.
        val ownProviderUri = "content://io.github.psychocorn.reader.reader.documents/" +
            "reader_documents/reader-documents/anything"
        assertEquals(
            ReaderLinkOpenResult.UNAVAILABLE,
            openLink(ownProviderUri, null),
        )
        assertNull("Ни один приватный файл не должен быть скопирован в cache", shadowOf(app).nextStartedActivity)
        assertEquals(
            "Копирование запрещённых файлов не создаёт новых файлов в cache",
            cacheBefore,
            cacheSnapshot(),
        )
        assertTrue(database.isFile && libraryObject.isFile)
    }

    @Test
    fun uppercaseSchemesAreNormalizedBeforeLaunch() {
        assertEquals(ReaderLinkOpenResult.OPENED, openLink("HTTPS://example.org/Path", null))
        val web = shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, web.action)
        assertEquals("https", web.data?.scheme)
        assertEquals("example.org", web.data?.host)

        assertEquals(ReaderLinkOpenResult.OPENED, openLink("Mailto:Reader@Example.org", null))
        val mail = shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, mail.action)
        assertEquals("mailto", mail.data?.scheme)
    }

    @Test
    fun oversizedLocalFileIsRejectedWithoutExposingOrLeavingCacheCopy() {
        val target = File(testRoot, "huge.pdf")
        RandomAccessFile(target, "rw").use { file ->
            file.setLength(100L * 1024 * 1024 + 1)
        }
        val cacheRoot = File(app.cacheDir, "reader-documents")
        val before = if (cacheRoot.isDirectory) {
            cacheRoot.walkTopDown().filter { it.isFile }.map { it.path }.toSet()
        } else {
            emptySet()
        }

        val result = openLink(Uri.fromFile(target).toString(), null)

        assertEquals(ReaderLinkOpenResult.TOO_LARGE, result)
        assertNull("Слишком большой файл не запускает внешнее приложение", shadowOf(app).nextStartedActivity)
        val after = if (cacheRoot.isDirectory) {
            cacheRoot.walkTopDown().filter { it.isFile }.map { it.path }.toSet()
        } else {
            emptySet()
        }
        assertEquals("Незавершённая копия не остаётся в cache", before, after)
    }

    private fun openLink(url: String, baseUri: String?): ReaderLinkOpenResult =
        runBlocking { opener.open(url, baseUri) }
}
