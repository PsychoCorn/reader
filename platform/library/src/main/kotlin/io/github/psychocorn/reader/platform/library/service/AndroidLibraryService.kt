package io.github.psychocorn.reader.platform.library.service

import android.net.Uri
import io.github.psychocorn.reader.core.library.model.Book
import io.github.psychocorn.reader.core.library.model.BookId
import io.github.psychocorn.reader.core.library.model.ContentUri
import io.github.psychocorn.reader.core.library.model.DeleteResult
import io.github.psychocorn.reader.core.library.model.ExternalOpenInspection
import io.github.psychocorn.reader.core.library.model.ExternalPreviewResult
import io.github.psychocorn.reader.core.library.model.ImportFailure
import io.github.psychocorn.reader.core.library.model.ImportMode
import io.github.psychocorn.reader.core.library.model.ImportResult
import io.github.psychocorn.reader.core.library.model.LibraryDocument
import io.github.psychocorn.reader.core.library.model.LibraryEntry
import io.github.psychocorn.reader.core.library.model.OpenBookResult
import io.github.psychocorn.reader.core.library.model.OpenedBook
import io.github.psychocorn.reader.core.library.model.RelinkCandidate
import io.github.psychocorn.reader.core.library.model.RelinkFailure
import io.github.psychocorn.reader.core.library.model.RelinkResult
import io.github.psychocorn.reader.core.library.model.SourceBinding
import io.github.psychocorn.reader.core.library.model.SourceUnavailableReason
import io.github.psychocorn.reader.core.library.port.LibraryRepository
import io.github.psychocorn.reader.core.library.port.PreferencesRepository
import io.github.psychocorn.reader.core.library.port.ReadingRepository
import io.github.psychocorn.reader.core.library.service.LibraryService
import io.github.psychocorn.reader.platform.documents.FormatDetection
import io.github.psychocorn.reader.platform.documents.FormatDetector
import io.github.psychocorn.reader.platform.library.db.SqlDatabase
import io.github.psychocorn.reader.platform.library.files.ExternalSourceGateway
import io.github.psychocorn.reader.platform.library.files.LibrarySessionSourceFactory
import io.github.psychocorn.reader.platform.library.files.ManagedFileStore
import io.github.psychocorn.reader.platform.library.files.StageResult
import io.github.psychocorn.reader.platform.library.files.StagedFile
import io.github.psychocorn.reader.platform.library.files.UriFailure
import io.github.psychocorn.reader.platform.library.files.UriOpenResult
import io.github.psychocorn.reader.platform.library.files.hex
import io.github.psychocorn.reader.rendering.api.model.DocumentDescriptor
import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.RenderPreferences
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Реализация фасада библиотеки.
 *
 * Одна очередь (Mutex на Dispatchers.IO) сериализует все операции с файлами,
 * lease, разрешениями и БД. LibraryRecovery выполняется первой под той же
 * очередью. lease.close() лишь ставит освобождение в очередь и не блокирует
 * главный поток; [awaitIdle] нужен тестам для детерминированного ожидания.
 */
class AndroidLibraryService(
    private val database: SqlDatabase,
    private val libraryRepository: LibraryRepository,
    private val readingRepository: ReadingRepository,
    private val preferencesRepository: PreferencesRepository,
    private val fileStore: ManagedFileStore,
    private val gateway: ExternalSourceGateway,
    private val uriBuilder: (File) -> Uri,
    private val cacheDirectory: File,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val logger: (String) -> Unit = {},
) : LibraryService {
    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val queuedJobs = mutableSetOf<Job>()
    private val queuedLock = Any()
    private var recovered = false
    private val pendingCandidates = mutableMapOf<String, PendingCandidate>()
    private val recovery = LibraryRecovery(database, fileStore, gateway, libraryRepository, logger)
    private val sourceFactory = LibrarySessionSourceFactory(
        fileStore = fileStore,
        gateway = gateway,
        uriBuilder = uriBuilder,
        cacheDirectory = cacheDirectory,
        scheduleRelease = { block -> schedule(block) },
    )

    override fun observeLibrary(): Flow<List<LibraryEntry>> = flow {
        serialized {
            try {
                libraryRepository.refresh()
            } catch (error: Exception) {
                logger("Не удалось прочитать библиотеку: ${error.javaClass.simpleName}")
            }
        }
        emitAll(libraryRepository.observeLibrary())
    }

    override suspend fun importDocument(uri: ContentUri, mode: ImportMode): ImportResult = serialized {
        val displayName = normalizedName(gateway.displayName(uri))
        val staged = when (val result = stageFromGateway(uri)) {
            is GatewayStage.Failed -> return@serialized ImportResult.Rejected(result.reason)
            is GatewayStage.Staged -> result.staged
        }
        val format = when (val detected = detectFormat(staged, displayName)) {
            is FormatDetection.Detected -> detected.format
            FormatDetection.Unsupported -> {
                fileStore.discard(staged)
                return@serialized ImportResult.Rejected(ImportFailure.UNSUPPORTED_FORMAT)
            }

            FormatDetection.Corrupted -> {
                fileStore.discard(staged)
                return@serialized ImportResult.Rejected(ImportFailure.CORRUPTED)
            }
        }
        val now = clock()
        val bookId = BookId(UUID.randomUUID().toString())
        val documentId = DocumentId(UUID.randomUUID().toString())
        val book = Book(
            id = bookId,
            title = displayName,
            createdAt = now,
            updatedAt = now,
            lastOpenedAt = null,
        )
        val document = LibraryDocument(
            id = documentId,
            bookId = bookId,
            format = format,
            sha256 = staged.sha256,
            sizeBytes = staged.sizeBytes,
            importedAt = now,
        )
        when (mode) {
            ImportMode.MANAGED -> {
                val relativePath = managedPath(documentId)
                try {
                    fileStore.installAt(relativePath, staged)
                } catch (_: Exception) {
                    fileStore.discard(staged)
                    return@serialized ImportResult.Rejected(ImportFailure.STORAGE_FAILURE)
                }
                try {
                    libraryRepository.insert(
                        book,
                        document,
                        SourceBinding.Managed(displayName = displayName, relativePath = relativePath),
                    )
                } catch (_: Exception) {
                    fileStore.deleteObject(relativePath)
                    return@serialized ImportResult.Rejected(ImportFailure.STORAGE_FAILURE)
                }
                ImportResult.Imported(bookId)
            }

            ImportMode.LINKED -> importLinked(uri, book, document, staged, displayName)
        }
    }

    private suspend fun importLinked(
        uri: ContentUri,
        book: Book,
        document: LibraryDocument,
        staged: StagedFile,
        displayName: String,
    ): ImportResult {
        val hadPermission = gateway.hasPersistedReadPermission(uri)
        val retained = gateway.retainReadPermission(uri) && gateway.hasPersistedReadPermission(uri)
        if (!retained) {
            fileStore.discard(staged)
            return ImportResult.Rejected(ImportFailure.ACCESS_DENIED)
        }
        return try {
            libraryRepository.insert(
                book,
                document,
                SourceBinding.Linked(displayName = displayName, contentUri = uri),
            )
            fileStore.discard(staged)
            ImportResult.Imported(book.id)
        } catch (_: Exception) {
            fileStore.discard(staged)
            if (!hadPermission && libraryRepository.countLinkedReferences(uri.value) == 0) {
                gateway.releaseReadPermission(uri)
            }
            ImportResult.Rejected(ImportFailure.STORAGE_FAILURE)
        }
    }

    override suspend fun openBook(bookId: BookId): OpenBookResult = serializedResource(
        block = {
            val entry = libraryRepository.getBook(bookId)
                ?: return@serializedResource OpenBookResult.SourceUnavailable(
                    bookId = bookId,
                    displayName = "Книга",
                    reason = SourceUnavailableReason.NOT_FOUND,
                )
            sourceFactory.open(entry, savedLocator(entry.document.id), savedPreferences())
        },
        onUndelivered = { result ->
            // Отмена вызывающего (Back/onCleared) не должна терять lease:
            // отмена withContext выбрасывает уже созданный Ready, поэтому
            // освобождаем его здесь, а не только в вызывающем ViewModel.
            if (result is OpenBookResult.Ready) closeQuietly(result.book.lease)
        },
    )

    override suspend fun openExternalBook(bookId: BookId, uri: ContentUri): OpenBookResult = serializedResource(
        block = {
            val entry = libraryRepository.getBook(bookId)
                ?: return@serializedResource OpenBookResult.SourceUnavailable(
                    bookId = bookId,
                    displayName = "Книга",
                    reason = SourceUnavailableReason.NOT_FOUND,
                )
            val locator = savedLocator(entry.document.id)
            val preferences = savedPreferences()
            val standard = sourceFactory.open(entry, locator, preferences)
            if (standard is OpenBookResult.Ready) {
                // Штатный источник записи рабочий: входящий URI не нужен.
                return@serializedResource standard
            }
            // Источник записи недоступен или изменился (например, LINKED-файл
            // переехал). Входящий файл с тем же содержимым открываем как
            // временную сессионную копию под существующим DocumentId: позиция,
            // настройки и закладки остаются привязаны к той же версии. БД не
            // меняется — старый URI остаётся до возможного relink.
            openExternalSession(entry, uri, locator, preferences) ?: standard
        },
        onUndelivered = { result ->
            // Отмена вызывающего после создания сессионной копии не должна
            // терять lease: withContext отбрасывает уже готовый Ready.
            if (result is OpenBookResult.Ready) closeQuietly(result.book.lease)
        },
    )

    override suspend fun prepareRelink(bookId: BookId, uri: ContentUri): RelinkResult = serializedResource(
        block = {
            val entry = libraryRepository.getBook(bookId)
                ?: return@serializedResource RelinkResult.Rejected(RelinkFailure.UNKNOWN_BOOK)
            val displayName = normalizedName(gateway.displayName(uri))
            val staged = when (val result = stageFromGateway(uri)) {
                is GatewayStage.Failed -> return@serializedResource RelinkResult.Rejected(result.reason.toRelinkFailure())
                is GatewayStage.Staged -> result.staged
            }
            val existing = entry.source
            if (staged.sha256 == entry.document.sha256) {
                return@serializedResource applySameContent(entry, existing, uri, displayName, staged)
            }
            val format = when (val detected = detectFormat(staged, displayName)) {
                is FormatDetection.Detected -> detected.format
                FormatDetection.Unsupported -> {
                    fileStore.discard(staged)
                    return@serializedResource RelinkResult.Rejected(RelinkFailure.UNSUPPORTED_FORMAT)
                }

                FormatDetection.Corrupted -> {
                    fileStore.discard(staged)
                    return@serializedResource RelinkResult.Rejected(RelinkFailure.CORRUPTED)
                }
            }
            val candidateId = UUID.randomUUID().toString()
            val mode = if (existing is SourceBinding.Managed) ImportMode.MANAGED else ImportMode.LINKED
            val candidate = RelinkCandidate(
                id = candidateId,
                bookId = bookId,
                expectedDocumentId = entry.document.id,
                expectedFormat = entry.document.format,
                expectedSha256 = entry.document.sha256,
                candidateSha256 = staged.sha256,
                format = format,
                sizeBytes = staged.sizeBytes,
                displayName = displayName,
                mode = mode,
                onClose = { schedule { discardCandidate(candidateId) } },
            )
            pendingCandidates[candidateId] = PendingCandidate(staged, uri)
            RelinkResult.ConfirmationRequired(candidate)
        },
        onUndelivered = { result ->
            // Кандидат уже лежит в pendingCandidates и владеет tmp-файлом;
            // если ConfirmationRequired не дошёл до UI из-за отмены, закрываем его.
            if (result is RelinkResult.ConfirmationRequired) result.candidate.close()
        },
    )

    /**
     * Та же версия содержимого: DocumentId, позиция и закладки сохраняются,
     * меняется только привязка источника. Для LINKED разрешение сохраняется
     * до транзакции; при откате освобождается только новое и неиспользуемое.
     */
    private suspend fun applySameContent(
        entry: LibraryEntry,
        existing: SourceBinding,
        uri: ContentUri,
        displayName: String,
        staged: StagedFile,
    ): RelinkResult {
        return when (existing) {
            is SourceBinding.Managed -> {
                val relativePath = managedPath(entry.document.id)
                try {
                    sourceFactory.installManaged(relativePath, staged)
                } catch (_: Exception) {
                    fileStore.discard(staged)
                    return RelinkResult.Rejected(RelinkFailure.STORAGE_FAILURE)
                }
                val updated = try {
                    libraryRepository.updateSource(
                        entry.document.id,
                        SourceBinding.Managed(displayName = displayName, relativePath = relativePath),
                    )
                } catch (_: Exception) {
                    false
                }
                // Содержимое и путь те же; при сбое обновления имени запись
                // остаётся валидной, поэтому отдельного отката файла не нужно.
                if (!updated) {
                    RelinkResult.Rejected(RelinkFailure.UNKNOWN_BOOK)
                } else {
                    RelinkResult.RelinkedSameContent(entry.book.id)
                }
            }

            is SourceBinding.Linked -> {
                val hadPermission = gateway.hasPersistedReadPermission(uri)
                val retained = gateway.retainReadPermission(uri) &&
                    gateway.hasPersistedReadPermission(uri)
                if (!retained) {
                    fileStore.discard(staged)
                    return RelinkResult.Rejected(RelinkFailure.ACCESS_DENIED)
                }
                val updated = try {
                    libraryRepository.updateSource(
                        entry.document.id,
                        SourceBinding.Linked(displayName = displayName, contentUri = uri),
                    )
                } catch (_: Exception) {
                    false
                }
                if (!updated) {
                    fileStore.discard(staged)
                    if (!hadPermission && libraryRepository.countLinkedReferences(uri.value) == 0) {
                        gateway.releaseReadPermission(uri)
                    }
                    return RelinkResult.Rejected(RelinkFailure.UNKNOWN_BOOK)
                }
                fileStore.discard(staged)
                val old = existing.contentUri
                if (old != uri && libraryRepository.countLinkedReferences(old.value) == 0) {
                    gateway.releaseReadPermission(old)
                }
                RelinkResult.RelinkedSameContent(entry.book.id)
            }
        }
    }

    override suspend fun commitRelink(
        candidate: RelinkCandidate,
        replaceContent: Boolean,
    ): RelinkResult {
        val result = try {
            serialized {
                val pending = pendingCandidates.remove(candidate.id)
                    ?: return@serialized RelinkResult.StaleCandidate
                if (!replaceContent) {
                    fileStore.discard(pending.staged)
                    return@serialized RelinkResult.Rejected(RelinkFailure.CANCELLED)
                }
                val entry = libraryRepository.getBook(candidate.bookId)
                if (entry == null ||
                    entry.document.id != candidate.expectedDocumentId ||
                    entry.document.sha256 != candidate.expectedSha256
                ) {
                    fileStore.discard(pending.staged)
                    return@serialized RelinkResult.StaleCandidate
                }
                val now = clock()
                val newDocumentId = DocumentId(UUID.randomUUID().toString())
                when (val existing = entry.source) {
                    is SourceBinding.Managed -> replaceManaged(
                        entry, existing, candidate, pending.staged, newDocumentId, now,
                    )

                    is SourceBinding.Linked -> replaceLinked(
                        entry, existing, candidate, pending, newDocumentId, now,
                    )
                }
            }
        } finally {
            candidate.close()
        }
        return result
    }

    private suspend fun replaceManaged(
        entry: LibraryEntry,
        existing: SourceBinding.Managed,
        candidate: RelinkCandidate,
        staged: StagedFile,
        newDocumentId: DocumentId,
        now: Long,
    ): RelinkResult {
        val newPath = managedPath(newDocumentId)
        try {
            fileStore.installAt(newPath, staged)
        } catch (_: Exception) {
            fileStore.discard(staged)
            return RelinkResult.Rejected(RelinkFailure.STORAGE_FAILURE)
        }
        val newDocument = LibraryDocument(
            id = newDocumentId,
            bookId = entry.book.id,
            format = candidate.format,
            sha256 = candidate.candidateSha256,
            sizeBytes = candidate.sizeBytes,
            importedAt = now,
        )
        val replaced = try {
            libraryRepository.replaceDocument(
                entry.book.id,
                newDocument,
                SourceBinding.Managed(candidate.displayName, newPath),
            )
        } catch (_: Exception) {
            false
        }
        if (!replaced) {
            fileStore.deleteObject(newPath)
            return RelinkResult.Rejected(RelinkFailure.UNKNOWN_BOOK)
        }
        sourceFactory.requestDeleteManaged(existing.relativePath)
        return RelinkResult.ReplacedContent(entry.book.id, newDocumentId)
    }

    private suspend fun replaceLinked(
        entry: LibraryEntry,
        existing: SourceBinding.Linked,
        candidate: RelinkCandidate,
        pending: PendingCandidate,
        newDocumentId: DocumentId,
        now: Long,
    ): RelinkResult {
        val newUri = pending.contentUri
        val hadPermission = gateway.hasPersistedReadPermission(newUri)
        val retained = gateway.retainReadPermission(newUri) &&
            gateway.hasPersistedReadPermission(newUri)
        if (!retained) {
            fileStore.discard(pending.staged)
            return RelinkResult.Rejected(RelinkFailure.ACCESS_DENIED)
        }
        val newDocument = LibraryDocument(
            id = newDocumentId,
            bookId = entry.book.id,
            format = candidate.format,
            sha256 = candidate.candidateSha256,
            sizeBytes = candidate.sizeBytes,
            importedAt = now,
        )
        val replaced = try {
            libraryRepository.replaceDocument(
                entry.book.id,
                newDocument,
                SourceBinding.Linked(candidate.displayName, newUri),
            )
        } catch (_: Exception) {
            false
        }
        if (!replaced) {
            fileStore.discard(pending.staged)
            if (!hadPermission && libraryRepository.countLinkedReferences(newUri.value) == 0) {
                gateway.releaseReadPermission(newUri)
            }
            return RelinkResult.Rejected(RelinkFailure.UNKNOWN_BOOK)
        }
        fileStore.discard(pending.staged)
        val oldUri = existing.contentUri
        if (oldUri != newUri && libraryRepository.countLinkedReferences(oldUri.value) == 0) {
            gateway.releaseReadPermission(oldUri)
        }
        return RelinkResult.ReplacedContent(entry.book.id, newDocumentId)
    }

    override suspend fun discardRelink(candidate: RelinkCandidate) {
        candidate.close()
        awaitIdle()
    }

    override suspend fun deleteBook(bookId: BookId): DeleteResult = serialized {
        val entry = libraryRepository.getBook(bookId)
        val existed = libraryRepository.delete(bookId)
        if (entry != null) {
            when (val source = entry.source) {
                is SourceBinding.Managed -> sourceFactory.requestDeleteManaged(source.relativePath)
                is SourceBinding.Linked -> {
                    if (libraryRepository.countLinkedReferences(source.contentUri.value) == 0) {
                        gateway.releaseReadPermission(source.contentUri)
                    }
                }
            }
        }
        DeleteResult.Deleted(existed)
    }

    override suspend fun markOpened(bookId: BookId, at: Long): Boolean = serialized {
        libraryRepository.markOpened(bookId, at)
    }

    override suspend fun inspectExternalDocument(uri: ContentUri): ExternalOpenInspection = serialized {
        val entries = libraryRepository.refresh()

        // Тот же связанный URI — та же книга, даже если файл изменился или
        // исчез: открытие по BookId штатно покажет SourceIssue/ContentChanged.
        // Здесь нельзя открывать поток и хешировать.
        val sameUri = entries.filter { entry ->
            val source = entry.source
            source is SourceBinding.Linked && source.contentUri == uri
        }
        if (sameUri.isNotEmpty()) {
            return@serialized ExternalOpenInspection.InLibrary(
                bestExternalMatch(sameUri, uri).book.id,
            )
        }
        val displayName = externalDisplayName(uri)

        if (entries.isEmpty()) {
            // Сверять не с чем: содержимое не читаем и не хешируем, но поток
            // всё равно проверяем, чтобы недоступный файл не притворялся
            // новым. Поток закрывается в любом исходе.
            return@serialized when (val input = openExternalInput(uri)) {
                is ExternalInput.Failed -> ExternalOpenInspection.Unavailable(displayName, input.reason)
                is ExternalInput.Opened -> {
                    closeStreamQuietly(input.stream)
                    ExternalOpenInspection.NotInLibrary(displayName)
                }
            }
        }

        when (val digest = digestExternalInput(uri)) {
            is ExternalDigest.Failed -> ExternalOpenInspection.Unavailable(displayName, digest.reason)
            is ExternalDigest.Digested -> {
                // MANAGED и LINKED (в том числе с изменившимся URI/именем)
                // считаются одной книгой, если совпали SHA-256 и размер.
                val matches = entries.filter { entry ->
                    entry.document.sha256 == digest.sha256 &&
                        entry.document.sizeBytes == digest.sizeBytes
                }
                val match = matches.maxWithOrNull(externalMatchOrder(uri))
                if (match != null) {
                    ExternalOpenInspection.InLibrary(match.book.id)
                } else {
                    ExternalOpenInspection.NotInLibrary(displayName)
                }
            }
        }
    }

    override suspend fun prepareExternalPreview(uri: ContentUri): ExternalPreviewResult = serializedResource(
        block = {
            val displayName = externalDisplayName(uri)
            val staged = when (val result = stageFromGateway(uri)) {
                is GatewayStage.Failed -> return@serializedResource ExternalPreviewResult.Rejected(result.reason)
                is GatewayStage.Staged -> result.staged
            }
            val format = when (val detected = detectFormat(staged, displayName)) {
                is FormatDetection.Detected -> detected.format
                FormatDetection.Unsupported -> {
                    fileStore.discard(staged)
                    return@serializedResource ExternalPreviewResult.Rejected(ImportFailure.UNSUPPORTED_FORMAT)
                }

                FormatDetection.Corrupted -> {
                    fileStore.discard(staged)
                    return@serializedResource ExternalPreviewResult.Rejected(ImportFailure.CORRUPTED)
                }
            }
            // Новый временный DocumentId не связан ни с одной записью БД:
            // просмотр не сохраняет позицию, настройки и закладки.
            val documentId = DocumentId(UUID.randomUUID().toString())
            val copy = sessionCopy(
                staged = staged,
                documentId = documentId,
                displayName = displayName,
                format = format,
                sizeBytes = staged.sizeBytes,
                directoryName = "preview-${documentId.value}",
            ) ?: return@serializedResource ExternalPreviewResult.Rejected(ImportFailure.STORAGE_FAILURE)
            ExternalPreviewResult.Ready(
                source = copy.source,
                lease = copy.lease,
                displayName = displayName,
            )
        },
        onUndelivered = { result ->
            // Отмена вызывающего после создания копии не должна терять lease:
            // withContext отбрасывает уже готовый Ready, освобождаем его здесь.
            if (result is ExternalPreviewResult.Ready) closeQuietly(result.lease)
        },
    )

    private fun externalDisplayName(uri: ContentUri): String = try {
        normalizedName(gateway.displayName(uri))
    } catch (_: Exception) {
        "Документ"
    }

    private suspend fun savedPreferences(): RenderPreferences = try {
        preferencesRepository.load()
    } catch (_: Exception) {
        RenderPreferences()
    }

    private suspend fun savedLocator(documentId: DocumentId): Locator? = try {
        readingRepository.load(documentId)?.locator
    } catch (_: Exception) {
        null
    }

    /**
     * Пробует открыть входящий [uri] как временную сессионную копию документа
     * записи [entry]. Возвращает null, если файл не читается, не совпал по
     * SHA-256/размеру с entry.document или копию не удалось подготовить; tmp и
     * каталог в этих случаях уже очищены. БД и разрешения не меняются.
     */
    private fun openExternalSession(
        entry: LibraryEntry,
        uri: ContentUri,
        locator: Locator?,
        preferences: RenderPreferences,
    ): OpenBookResult.Ready? {
        val staged = when (val result = stageFromGateway(uri)) {
            is GatewayStage.Failed -> return null
            is GatewayStage.Staged -> result.staged
        }
        if (staged.sha256 != entry.document.sha256 || staged.sizeBytes != entry.document.sizeBytes) {
            fileStore.discard(staged)
            return null
        }
        val copy = sessionCopy(
            staged = staged,
            documentId = entry.document.id,
            displayName = entry.source.displayName,
            format = entry.document.format,
            sizeBytes = entry.document.sizeBytes,
            directoryName = "external-" + UUID.randomUUID().toString().replace("-", ""),
        ) ?: return null
        return OpenBookResult.Ready(
            OpenedBook(
                bookId = entry.book.id,
                title = entry.book.title,
                source = copy.source,
                lease = copy.lease,
                initialLocator = locator?.takeIf { it.documentId == entry.document.id },
                preferences = preferences,
                originUri = uri,
            ),
        )
    }

    /**
     * Переносит staged-файл из tmp в уникальный сессионный каталог
     * cacheDirectory и строит DocumentSource для [documentId]. При ошибке
     * каталог и tmp очищаются, возвращается null.
     */
    private fun sessionCopy(
        staged: StagedFile,
        documentId: DocumentId,
        displayName: String,
        format: DocumentFormat,
        sizeBytes: Long,
        directoryName: String,
    ): SessionCopy? {
        val directory = File(cacheDirectory, directoryName)
        val file = File(directory, "document")
        val prepared = try {
            val cacheReady = cacheDirectory.isDirectory || cacheDirectory.mkdirs()
            cacheReady && directory.mkdirs() && moveStagedInto(staged, file)
        } catch (_: Exception) {
            false
        }
        if (!prepared) {
            deletePreviewDirectory(directory)
            fileStore.discard(staged)
            return null
        }
        // Файл перенесён из tmp в сессионный каталог: tmp не остаётся.
        fileStore.discard(staged)
        val contentUri = try {
            uriBuilder(file)
        } catch (_: Exception) {
            null
        }
        if (contentUri == null) {
            deletePreviewDirectory(directory)
            return null
        }
        return SessionCopy(
            source = previewSource(
                id = documentId,
                displayName = displayName,
                format = format,
                sizeBytes = sizeBytes,
                file = file,
                uri = contentUri,
            ),
            lease = SessionDirectoryLease(directory),
        )
    }

    /**
     * Порядок выбора записи, если файлу соответствует несколько: LINKED с тем
     * же URI (уже отобран раньше), затем более свежий lastOpenedAt (null в
     * конце), более новая createdAt и больший id — результат детерминирован.
     */
    private fun externalMatchOrder(uri: ContentUri): Comparator<LibraryEntry> =
        compareBy<LibraryEntry> { entry ->
            val source = entry.source
            if (source is SourceBinding.Linked && source.contentUri == uri) 1 else 0
        }.thenBy { it.book.lastOpenedAt ?: Long.MIN_VALUE }
            .thenBy { it.book.createdAt }
            .thenBy { it.book.id.value }

    private fun bestExternalMatch(candidates: List<LibraryEntry>, uri: ContentUri): LibraryEntry =
        candidates.maxWith(externalMatchOrder(uri))

    private fun digestExternalInput(uri: ContentUri): ExternalDigest {
        val stream = when (val input = openExternalInput(uri)) {
            is ExternalInput.Failed -> return ExternalDigest.Failed(input.reason)
            is ExternalInput.Opened -> input.stream
        }
        return try {
            stream.use { input ->
                val digest = MessageDigest.getInstance("SHA-256")
                var size = 0L
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (read == 0) continue
                    digest.update(buffer, 0, read)
                    size += read
                }
                ExternalDigest.Digested(sha256 = hex(digest.digest()), sizeBytes = size)
            }
        } catch (_: IOException) {
            ExternalDigest.Failed(SourceUnavailableReason.UNREADABLE)
        } catch (_: SecurityException) {
            ExternalDigest.Failed(SourceUnavailableReason.UNREADABLE)
        } catch (_: Exception) {
            ExternalDigest.Failed(SourceUnavailableReason.UNREADABLE)
        }
    }

    private fun openExternalInput(uri: ContentUri): ExternalInput {
        val opened = try {
            gateway.openInput(uri)
        } catch (_: Exception) {
            return ExternalInput.Failed(SourceUnavailableReason.UNREADABLE)
        }
        return when (opened) {
            is UriOpenResult.Failed -> ExternalInput.Failed(
                when (opened.failure) {
                    UriFailure.NOT_FOUND -> SourceUnavailableReason.NOT_FOUND
                    UriFailure.ACCESS_LOST -> SourceUnavailableReason.ACCESS_LOST
                    UriFailure.UNREADABLE -> SourceUnavailableReason.UNREADABLE
                },
            )

            is UriOpenResult.Opened -> ExternalInput.Opened(opened.stream)
        }
    }

    private fun closeStreamQuietly(stream: InputStream) {
        try {
            stream.close()
        } catch (_: Exception) {
        }
    }

    private fun moveStagedInto(staged: StagedFile, target: File): Boolean = try {
        if (!staged.file.isFile) {
            false
        } else {
            val source = staged.file.toPath()
            val destination = target.toPath()
            try {
                Files.move(source, destination, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(source, destination)
            }
            true
        }
    } catch (_: Exception) {
        false
    }

    private fun deletePreviewDirectory(directory: File) {
        try {
            directory.deleteRecursively()
        } catch (_: Exception) {
        }
    }

    private fun previewSource(
        id: DocumentId,
        displayName: String,
        format: DocumentFormat,
        sizeBytes: Long,
        file: File,
        uri: Uri,
    ): DocumentSource {
        val descriptor = DocumentDescriptor(
            id = id,
            displayName = displayName,
            format = format,
            sizeBytes = sizeBytes,
        )
        return object : DocumentSource {
            override val descriptor: DocumentDescriptor = descriptor
            override val file: File = file
            override val uri: Uri = uri
        }
    }

    /** Детерминированное ожидание очереди lease/кандидатов (для тестов). */
    suspend fun awaitIdle() {
        while (true) {
            val snapshot = synchronized(queuedLock) { queuedJobs.toList() }
            if (snapshot.isEmpty()) return
            snapshot.forEach { job ->
                try {
                    job.join()
                } catch (_: Exception) {
                }
            }
        }
    }

    fun close() {
        scope.coroutineContext[Job]?.cancel()
        try {
            database.close()
        } catch (_: Exception) {
        }
    }

    private fun discardCandidate(candidateId: String) {
        pendingCandidates.remove(candidateId)?.let { pending ->
            fileStore.discard(pending.staged)
        }
    }

    private fun schedule(block: suspend () -> Unit) {
        val job = scope.launch(start = CoroutineStart.LAZY) {
            serialized { block() }
        }
        synchronized(queuedLock) { queuedJobs += job }
        job.invokeOnCompletion {
            synchronized(queuedLock) { queuedJobs -= job }
        }
        job.start()
    }

    private suspend fun <T> serialized(block: suspend () -> T): T = withContext(ioDispatcher) {
        mutex.withLock {
            if (!recovered) {
                recovered = true
                try {
                    recovery.run()
                } catch (error: Exception) {
                    logger("Восстановление библиотеки не выполнено: ${error.javaClass.simpleName}")
                }
            }
            block()
        }
    }

    /**
     * Как [serialized], но отслеживает созданный ресурс: если смена
     * диспетчера/отмена выбрасывает уже готовый результат, [onUndelivered]
     * освобождает его (lease или RelinkCandidate), иначе владение потерялось бы.
     */
    private suspend fun <R> serializedResource(
        block: suspend () -> R,
        onUndelivered: (R) -> Unit,
    ): R {
        var created: R? = null
        var delivered = false
        try {
            val result = serialized {
                val value = block()
                created = value
                value
            }
            delivered = true
            return result
        } finally {
            if (!delivered) {
                val resource = created
                if (resource != null) {
                    try {
                        onUndelivered(resource)
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    private fun closeQuietly(lease: AutoCloseable) {
        try {
            lease.close()
        } catch (_: Exception) {
        }
    }

    private fun stageFromGateway(uri: ContentUri): GatewayStage {
        val opened = when (val result = gateway.openInput(uri)) {
            is UriOpenResult.Failed -> return GatewayStage.Failed(
                when (result.failure) {
                    UriFailure.NOT_FOUND, UriFailure.ACCESS_LOST -> ImportFailure.ACCESS_DENIED
                    UriFailure.UNREADABLE -> ImportFailure.CORRUPTED
                },
            )

            is UriOpenResult.Opened -> result
        }
        val staged = try {
            opened.stream.use { stream ->
                when (val result = fileStore.stage(stream)) {
                    is StageResult.Staged -> result.staged
                    StageResult.InputFailure -> return GatewayStage.Failed(ImportFailure.CORRUPTED)
                    StageResult.StorageFailure -> return GatewayStage.Failed(ImportFailure.STORAGE_FAILURE)
                }
            }
        } catch (_: Exception) {
            return GatewayStage.Failed(ImportFailure.CORRUPTED)
        }
        return GatewayStage.Staged(staged)
    }

    private fun detectFormat(staged: StagedFile, displayName: String): FormatDetection = try {
        FormatDetector.detect(staged.file, displayName)
    } catch (_: Exception) {
        FormatDetection.Corrupted
    }

    private fun normalizedName(value: String): String =
        value.trim().takeIf { it.isNotEmpty() } ?: "Документ"

    private fun managedPath(documentId: DocumentId): String = "objects/${documentId.value}.bin"

    private sealed interface GatewayStage {
        data class Staged(val staged: StagedFile) : GatewayStage
        data class Failed(val reason: ImportFailure) : GatewayStage
    }

    private sealed interface ExternalDigest {
        data class Digested(val sha256: String, val sizeBytes: Long) : ExternalDigest

        data class Failed(val reason: SourceUnavailableReason) : ExternalDigest
    }

    private sealed interface ExternalInput {
        data class Opened(val stream: InputStream) : ExternalInput

        data class Failed(val reason: SourceUnavailableReason) : ExternalInput
    }

    private data class SessionCopy(
        val source: DocumentSource,
        val lease: AutoCloseable,
    )

    /**
     * Владеет временным сессионным каталогом (preview-<uuid> или external-<…>).
     * [close] идемпотентно ставит удаление в общую очередь сервиса и не
     * блокирует вызывающий поток.
     */
    private inner class SessionDirectoryLease(private val directory: File) : AutoCloseable {
        private val closed = AtomicBoolean(false)

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            schedule { deletePreviewDirectory(directory) }
        }
    }

    private data class PendingCandidate(
        val staged: StagedFile,
        val contentUri: ContentUri,
    )

    private fun ImportFailure.toRelinkFailure(): RelinkFailure = when (this) {
        ImportFailure.UNSUPPORTED_FORMAT -> RelinkFailure.UNSUPPORTED_FORMAT
        ImportFailure.CORRUPTED -> RelinkFailure.CORRUPTED
        ImportFailure.ACCESS_DENIED -> RelinkFailure.ACCESS_DENIED
        ImportFailure.STORAGE_FAILURE -> RelinkFailure.STORAGE_FAILURE
    }
}
