package io.github.psychocorn.reader.rendering.epub

import android.content.Context
import java.io.File
import io.github.psychocorn.reader.rendering.api.model.AppearanceOption
import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import io.github.psychocorn.reader.rendering.api.model.EngineId
import io.github.psychocorn.reader.rendering.api.model.LayoutKind
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.NavigationMode
import io.github.psychocorn.reader.rendering.api.model.RenderCapabilities
import io.github.psychocorn.reader.rendering.api.model.RenderedDocument
import io.github.psychocorn.reader.rendering.api.model.ZoomMode
import io.github.psychocorn.reader.rendering.api.session.OpenResult
import io.github.psychocorn.reader.rendering.api.session.RenderFailure
import io.github.psychocorn.reader.rendering.api.session.RenderingEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.readium.r2.shared.publication.Locator as ReadiumLocator
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.services.ContentProtectionService
import org.readium.r2.shared.publication.services.positions
import org.readium.r2.shared.util.Try
import org.readium.r2.shared.util.asset.AssetRetriever
import org.readium.r2.shared.util.format.Specification
import org.readium.r2.shared.util.http.DefaultHttpClient
import org.readium.r2.streamer.PublicationOpener
import org.readium.r2.streamer.parser.DefaultPublicationParser

/**
 * EPUB-движок на Readium Kotlin Toolkit 3.4.0.
 *
 * Открывает только локальный файл источника через Readium Streamer. Сетевые
 * ресурсы не запрашиваются, DRM не обходится: LCP/Adept и иные защищённые
 * издания отклоняются до рендеринга.
 */
class ReadiumEpubEngine(context: Context) : RenderingEngine {
    private val appContext: Context = context.applicationContext ?: context

    override val id: EngineId = ENGINE_ID

    override fun supports(format: DocumentFormat): Boolean = format == DocumentFormat.EPUB

    override suspend fun open(source: DocumentSource, initial: Locator?): OpenResult =
        withContext(Dispatchers.IO) {
            if (!supports(source.descriptor.format)) {
                return@withContext OpenResult.Failed(RenderFailure.UnsupportedFormat)
            }
            try {
                openLocal(source, initial)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                OpenResult.Failed(RenderFailure.Internal)
            }
        }

    private suspend fun openLocal(source: DocumentSource, initial: Locator?): OpenResult {
        val file = source.file
        if (!file.isFile || !file.canRead()) {
            return OpenResult.Failed(RenderFailure.CorruptedOrUnreadable)
        }

        val httpClient = DefaultHttpClient()
        val assetRetriever = AssetRetriever(appContext.contentResolver, httpClient)
        val asset = when (val retrieved = assetRetriever.retrieve(file)) {
            is Try.Success -> retrieved.value
            is Try.Failure -> return OpenResult.Failed(
                when (retrieved.value) {
                    is AssetRetriever.RetrieveError.FormatNotSupported -> {
                        // Узнаваемый контейнер (ZIP и т.п.), не являющийся EPUB, —
                        // неподдерживаемый формат; нераспознанные байты — повреждение.
                        if (looksLikeZipContainer(file)) {
                            RenderFailure.UnsupportedFormat
                        } else {
                            RenderFailure.CorruptedOrUnreadable
                        }
                    }

                    is AssetRetriever.RetrieveError.Reading -> {
                        RenderFailure.CorruptedOrUnreadable
                    }
                },
            )
        }

        var ownedPublication: Publication? = null
        var opened = false
        try {
            val format = asset.format
            if (format.conformsTo(Specification.Lcp) || format.conformsTo(Specification.Adept)) {
                return OpenResult.Failed(RenderFailure.PasswordRequired)
            }
            if (!format.conformsTo(Specification.Epub)) {
                return OpenResult.Failed(RenderFailure.UnsupportedFormat)
            }

            val parser = DefaultPublicationParser(
                context = appContext,
                httpClient = httpClient,
                assetRetriever = assetRetriever,
                pdfFactory = null,
            )
            val opener = PublicationOpener(parser)
            val publication = when (
                val openResult = opener.open(
                    asset = asset,
                    allowUserInteraction = false,
                )
            ) {
                is Try.Success -> openResult.value
                is Try.Failure -> return OpenResult.Failed(
                    when (openResult.value) {
                        is PublicationOpener.OpenError.Reading -> RenderFailure.CorruptedOrUnreadable
                        is PublicationOpener.OpenError.FormatNotSupported -> RenderFailure.UnsupportedFormat
                    },
                )
            }
            ownedPublication = publication

            val protection = publication.findService(ContentProtectionService::class)
            if (protection?.isRestricted == true) {
                return OpenResult.Failed(RenderFailure.PasswordRequired)
            }

            val readingOrder = publication.readingOrder
            if (readingOrder.isEmpty()) {
                return OpenResult.Failed(RenderFailure.CorruptedOrUnreadable)
            }

            val positions: List<ReadiumLocator> = try {
                publication.positions()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                // Позиции — уточнение; без них единицами шага становятся ресурсы.
                emptyList()
            }

            val documentId = source.descriptor.id
            val toc = ReadiumTocMapper.map(publication, documentId)
            val capabilities = RenderCapabilities(
                layout = LayoutKind.FLOW,
                navigation = setOf(NavigationMode.PAGINATED, NavigationMode.INTERNAL_LINKS),
                toc = toc.isNotEmpty(),
                selection = true,
                search = false,
                zoom = setOf(ZoomMode.TEXT_SIZE),
                appearance = setOf(AppearanceOption.THEME),
                pageJump = false,
                stepNavigation = true,
            )
            val session = ReadiumSession(
                engineId = id,
                publication = publication,
                readingOrder = readingOrder,
                positions = positions,
                document = RenderedDocument(
                    descriptor = source.descriptor,
                    title = publication.metadata.title?.takeIf { it.isNotBlank() }
                        ?: source.descriptor.displayName,
                    authors = publication.metadata.authors
                        .map { it.name }
                        .filter { it.isNotBlank() },
                    capabilities = capabilities,
                    toc = toc,
                ),
                initial = initial,
            )
            ownedPublication = null
            opened = true
            return OpenResult.Opened(session)
        } finally {
            if (!opened && ownedPublication != null) {
                try {
                    ownedPublication.close()
                } catch (_: Throwable) {
                    // Освобождение не должно менять результат открытия.
                }
            }
            if (!opened) {
                try {
                    // Контейнер передан Publication только после успешного open;
                    // до этого его нужно закрыть сами, иначе останется открытый ZIP.
                    asset.close()
                } catch (_: Throwable) {
                    // Повторное закрытие контейнера безопасно.
                }
            }
        }
    }

    private fun looksLikeZipContainer(file: File): Boolean {
        return try {
            val head = ByteArray(4)
            val read = file.inputStream().use { it.read(head) }
            read >= 4 && head[0] == 0x50.toByte() && head[1] == 0x4B.toByte() &&
                ((head[2] == 0x03.toByte() && head[3] == 0x04.toByte()) ||
                    (head[2] == 0x05.toByte() && head[3] == 0x06.toByte()) ||
                    (head[2] == 0x07.toByte() && head[3] == 0x08.toByte()))
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        /** Единственный идентификатор движка EPUB для реестра и binder. */
        val ENGINE_ID: EngineId = EngineId("readium-epub")
    }
}
