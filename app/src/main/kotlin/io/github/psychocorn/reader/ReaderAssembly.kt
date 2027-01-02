package io.github.psychocorn.reader

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import io.github.psychocorn.reader.core.library.port.BookmarkRepository
import io.github.psychocorn.reader.core.library.port.PreferencesRepository
import io.github.psychocorn.reader.core.library.port.ReadingRepository
import io.github.psychocorn.reader.core.library.service.LibraryService
import io.github.psychocorn.reader.platform.documents.DocumentFileProvider
import io.github.psychocorn.reader.platform.documents.DocumentOpener
import io.github.psychocorn.reader.platform.library.db.ReaderDatabase
import io.github.psychocorn.reader.platform.library.db.SqliteBookmarkRepository
import io.github.psychocorn.reader.platform.library.db.SqliteLibraryRepository
import io.github.psychocorn.reader.platform.library.db.SqlitePreferencesRepository
import io.github.psychocorn.reader.platform.library.db.SqliteReadingRepository
import io.github.psychocorn.reader.platform.library.files.AndroidManagedFileStore
import io.github.psychocorn.reader.platform.library.files.SafSourceGateway
import io.github.psychocorn.reader.platform.library.service.AndroidLibraryService
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import io.github.psychocorn.reader.rendering.api.registry.RendererRegistry
import io.github.psychocorn.reader.rendering.docx.DocxRenderingEngine
import io.github.psychocorn.reader.rendering.docx.DocxSurfaceBinder
import io.github.psychocorn.reader.rendering.epub.ReadiumEpubEngine
import io.github.psychocorn.reader.rendering.epub.ReadiumSurfaceBinder
import io.github.psychocorn.reader.rendering.fb2.Fb2RenderingEngine
import io.github.psychocorn.reader.rendering.fb2.Fb2SurfaceBinder
import io.github.psychocorn.reader.rendering.html.HtmlRenderingEngine
import io.github.psychocorn.reader.rendering.html.HtmlSurfaceBinder
import io.github.psychocorn.reader.rendering.markdown.MarkdownRenderingEngine
import io.github.psychocorn.reader.rendering.markdown.MarkdownSurfaceBinder
import io.github.psychocorn.reader.rendering.pdf.PdfRenderingEngine
import io.github.psychocorn.reader.rendering.pdf.PdfSurfaceBinder
import io.github.psychocorn.reader.rendering.txt.TxtRenderingEngine
import io.github.psychocorn.reader.rendering.txt.TxtSurfaceBinder

/**
 * Единственная точка сборки графа рендеринга.
 *
 * Здесь регистрируются все шесть реальных форматов: PDF (AndroidX PDF),
 * EPUB (Readium), DOCX (WebView + docx-preview + JSZip), FB2, HTML и TXT
 * (общий WebView-поток). Оболочка и `:rendering:api` о реализациях не знают.
 */
object ReaderAssembly {
    /**
     * Создаёт реестр движков и поверхностей для приложения. Контекст нужен
     * только Android-адаптерам (AndroidX PDF, Readium); хранить Activity
     * нельзя, поэтому используется application context.
     */
    fun registry(context: Context): RendererRegistry {
        val appContext = context.applicationContext
        val engines = listOf(
            PdfRenderingEngine(appContext),
            ReadiumEpubEngine(appContext),
            Fb2RenderingEngine(),
            DocxRenderingEngine(),
            HtmlRenderingEngine(),
            TxtRenderingEngine(),
            MarkdownRenderingEngine(),
        )
        val binders = listOf(
            PdfSurfaceBinder(),
            ReadiumSurfaceBinder(),
            Fb2SurfaceBinder(),
            DocxSurfaceBinder(),
            HtmlSurfaceBinder(),
            TxtSurfaceBinder(),
            MarkdownSurfaceBinder(),
        )
        return RendererRegistry(engines = engines, binders = binders)
    }

    /**
     * Собирает постоянную библиотеку и её репозитории. Один экземпляр живёт
     * на уровне Application (ReaderApplication), чтобы поворот Activity не
     * открывал второе соединение с БД и не терял очередь lease.
     */
    fun library(context: Context): LibraryGraph {
        val appContext = context.applicationContext
        val clock: () -> Long = { System.currentTimeMillis() }
        val database = ReaderDatabase(appContext)
        val libraryRepository = SqliteLibraryRepository(database, clock)
        val readingRepository: ReadingRepository = SqliteReadingRepository(database)
        val preferencesRepository: PreferencesRepository = SqlitePreferencesRepository(database, clock)
        val bookmarkRepository: BookmarkRepository = SqliteBookmarkRepository(database)
        val root = File(appContext.filesDir, "reader-library")
        val fileStore = AndroidManagedFileStore(root)
        val gateway = SafSourceGateway(appContext)
        val authority = DocumentFileProvider.authority(appContext)
        val uriBuilder: (File) -> Uri = { file ->
            FileProvider.getUriForFile(appContext, authority, file)
        }
        val cacheDirectory = File(appContext.cacheDir, DocumentOpener.STORAGE_DIRECTORY)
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
            logger = { message -> Log.w("ReaderLibrary", message) },
        )
        return LibraryGraph(
            service = service,
            readingRepository = readingRepository,
            preferencesRepository = preferencesRepository,
            bookmarkRepository = bookmarkRepository,
            writeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
            clock = clock,
            ioDispatcher = Dispatchers.IO,
        )
    }
}

data class LibraryGraph(
    val service: LibraryService,
    val readingRepository: ReadingRepository,
    val preferencesRepository: PreferencesRepository,
    val bookmarkRepository: BookmarkRepository,
    val writeScope: CoroutineScope,
    val clock: () -> Long,
    val ioDispatcher: CoroutineDispatcher,
)
