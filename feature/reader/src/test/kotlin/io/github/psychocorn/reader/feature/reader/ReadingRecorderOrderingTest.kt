package io.github.psychocorn.reader.feature.reader

import io.github.psychocorn.reader.core.library.port.ReadingRepository
import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.PositionAnchor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

class ReadingRecorderOrderingTest {
    private val docId = DocumentId("order-doc")

    @Test
    fun olderSlowSaveCannotOverwriteNewerFlushedPosition() = runBlocking {
        val repository = BlockingFirstSaveRepository()
        val scope = CoroutineScope(Dispatchers.Default)
        val recorder = ReadingRecorder(
            repository = repository,
            writerScope = scope,
            clock = { 42L },
            debounceMillis = 10L,
        )
        val first = Locator(docId, PositionAnchor.Flow("test-flow", "s1", "position-1"), 0.1)
        val second = Locator(docId, PositionAnchor.Flow("test-flow", "s1", "position-2"), 0.2)
        val third = Locator(docId, PositionAnchor.Flow("test-flow", "s1", "position-3"), 0.3)

        recorder.switchTo(docId)
        recorder.onConfirmed(first, 0.1)
        withTimeout(2_000) { repository.firstStarted.await() }

        // Первая запись уже выполняется и заблокирована. Пока она «висит»,
        // приходит более новая позиция и обязательный flush (например, onStop).
        recorder.onConfirmed(second, 0.2)
        recorder.flush()
        recorder.onConfirmed(third, 0.3)
        recorder.flush()
        delay(100)
        repository.releaseFirst.complete(Unit)

        withTimeout(2_000) {
            while (repository.finished.size < 2) delay(5)
        }
        assertEquals(
            "Последней должна остаться самая свежая подтверждённая позиция",
            third.anchor,
            repository.finished.last().anchor,
        )
    }

    private class BlockingFirstSaveRepository : ReadingRepository {
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val finished = mutableListOf<Locator>()
        private var saves = 0

        override suspend fun load(documentId: DocumentId): io.github.psychocorn.reader.core.library.model.ReadingSnapshot? = null

        override suspend fun save(
            documentId: DocumentId,
            locator: Locator,
            progressFraction: Double,
            at: Long,
        ) {
            val number = synchronized(this) { ++saves }
            if (number == 1) {
                firstStarted.complete(Unit)
                releaseFirst.await()
            }
            synchronized(finished) { finished += locator }
        }
    }
}
