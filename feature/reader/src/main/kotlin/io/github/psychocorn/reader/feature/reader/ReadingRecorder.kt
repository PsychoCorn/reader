package io.github.psychocorn.reader.feature.reader

import io.github.psychocorn.reader.core.library.port.ReadingRepository
import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.Locator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Объединяет подтверждённые позиции чтения и записывает последнюю.
 *
 * Живёт рядом с ReaderViewModel, но пишет через независимый [writerScope]:
 * отмена viewModelScope (onCleared) не должна отменять последний COMMIT.
 * Смена книги отменяет отложенную запись старого DocumentId; onConfirmed
 * принимает только позицию активного документа.
 */
class ReadingRecorder(
    private val repository: ReadingRepository,
    private val writerScope: CoroutineScope,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val debounceMillis: Long = DEFAULT_DEBOUNCE_MILLIS,
) {
    private val lock = Any()
    private val saveMutex = Mutex()
    private var activeDocumentId: DocumentId? = null
    private var pending: PendingPosition? = null
    private var scheduled: Job? = null
    private var nextSequence: Long = 0
    private var lastSavedSequence: Long = 0

    /** Начинает отслеживать новый документ; незаписанное старое сбрасывается. */
    fun switchTo(documentId: DocumentId) {
        val previous = synchronized(lock) {
            val rest = takePendingLocked()
            activeDocumentId = documentId
            rest
        }
        if (previous != null) persist(previous)
    }

    /** Принимает подтверждённый RenderState.locator и планирует запись. */
    fun onConfirmed(locator: Locator, progressFraction: Double) {
        val docId = locator.documentId
        synchronized(lock) {
            if (activeDocumentId != docId) return
            if (pending?.documentId != docId) scheduled?.cancel()
            pending = PendingPosition(
                documentId = docId,
                locator = locator,
                progressFraction = progressFraction.coerceIn(0.0, 1.0),
                sequence = ++nextSequence,
            )
            scheduled?.cancel()
            val scheduledJob = writerScope.launch {
                delay(debounceMillis)
                val ready = synchronized(lock) {
                    val current = pending
                    if (current?.documentId == docId) {
                        pending = null
                        scheduled = null
                        current
                    } else {
                        null
                    }
                }
                if (ready != null) save(ready)
            }
            scheduled = scheduledJob
        }
    }

    /**
     * Немедленно отправляет последнюю подтверждённую позицию в независимый
     * writerScope. Вызывается при уходе в фон, смене/закрытии книги и onCleared.
     */
    fun flush() {
        val ready = synchronized(lock) { takePendingLocked() } ?: return
        persist(ready)
    }

    private fun takePendingLocked(): PendingPosition? {
        scheduled?.cancel()
        scheduled = null
        val current = pending
        pending = null
        return current
    }

    private fun persist(position: PendingPosition) {
        writerScope.launch {
            save(position)
        }
    }

    private suspend fun save(position: PendingPosition) {
        // Записи могут выполняться параллельно в writerScope: более старый
        // снимок не должен перезаписать более новый, даже если он получил
        // primary-соединение SQLite позже. Сериализуем и отбрасываем устаревшие.
        saveMutex.withLock {
            if (position.sequence < lastSavedSequence) return@withLock
            try {
                repository.save(
                    documentId = position.documentId,
                    locator = position.locator,
                    progressFraction = position.progressFraction,
                    at = clock(),
                )
                lastSavedSequence = maxOf(lastSavedSequence, position.sequence)
            } catch (_: Exception) {
                // Сбой записи позиции не должен ронять чтение; следующее
                // подтверждённое состояние снова попытается сохраниться.
            }
        }
    }

    private data class PendingPosition(
        val documentId: DocumentId,
        val locator: Locator,
        val progressFraction: Double,
        val sequence: Long,
    )

    companion object {
        const val DEFAULT_DEBOUNCE_MILLIS: Long = 750L
    }
}
