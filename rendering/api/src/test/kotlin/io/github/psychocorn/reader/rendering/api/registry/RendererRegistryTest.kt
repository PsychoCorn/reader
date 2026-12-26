package io.github.psychocorn.reader.rendering.api.registry

import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import io.github.psychocorn.reader.rendering.api.model.EngineId
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.session.OpenResult
import io.github.psychocorn.reader.rendering.api.session.RenderFailure
import io.github.psychocorn.reader.rendering.api.session.RenderSession
import io.github.psychocorn.reader.rendering.api.session.RenderingEngine
import io.github.psychocorn.reader.rendering.api.surface.BoundSurface
import io.github.psychocorn.reader.rendering.api.surface.ReaderSurfaceHost
import io.github.psychocorn.reader.rendering.api.surface.RenderSurfaceBinder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class RendererRegistryTest {
    private val firstEngine = StubEngine(EngineId("engine-first"), setOf(DocumentFormat.PDF, DocumentFormat.EPUB))
    private val secondEngine = StubEngine(EngineId("engine-second"), setOf(DocumentFormat.PDF, DocumentFormat.DOCX))
    private val firstBinder = StubBinder(EngineId("engine-first"))
    private val secondBinder = StubBinder(EngineId("engine-second"))

    @Test
    fun engineIsSelectedByFormatAndFirstRegistrationWins() {
        val registry = RendererRegistry(listOf(firstEngine, secondEngine), emptyList())

        assertSame(firstEngine, registry.engineFor(DocumentFormat.PDF))
        assertSame(firstEngine, registry.engineFor(DocumentFormat.EPUB))
        assertSame(secondEngine, registry.engineFor(DocumentFormat.DOCX))
        assertNull("Формат без зарегистрированного движка не выбирает случайный движок", registry.engineFor(DocumentFormat.TXT))
    }

    @Test
    fun binderIsSelectedByEngineIdNotByFormat() {
        val registry = RendererRegistry(
            engines = listOf(firstEngine, secondEngine),
            binders = listOf(firstBinder, secondBinder),
        )

        assertSame(firstBinder, registry.binderFor(EngineId("engine-first")))
        assertSame(secondBinder, registry.binderFor(EngineId("engine-second")))
        assertNull(registry.binderFor(EngineId("engine-missing")))
    }

    @Test
    fun missingEngineAndMissingBinderReturnNull() {
        val registry = RendererRegistry(emptyList(), listOf(secondBinder))

        DocumentFormat.entries.forEach { format ->
            assertNull(registry.engineFor(format))
        }
        assertNull(registry.binderFor(firstEngine.id))
    }

    private class StubEngine(
        override val id: EngineId,
        private val formats: Set<DocumentFormat>,
    ) : RenderingEngine {
        override fun supports(format: DocumentFormat): Boolean = format in formats

        override suspend fun open(source: DocumentSource, initial: Locator?): OpenResult =
            OpenResult.Failed(RenderFailure.Internal)
    }

    private class StubBinder(override val engineId: EngineId) : RenderSurfaceBinder {
        override fun bind(host: ReaderSurfaceHost, session: RenderSession): BoundSurface =
            object : BoundSurface {
                override fun close() = Unit
            }
    }
}
