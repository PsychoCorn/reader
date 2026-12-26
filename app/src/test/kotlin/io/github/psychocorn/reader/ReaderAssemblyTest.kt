package io.github.psychocorn.reader

import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ReaderAssemblyTest {
    @Test
    fun fakeEngineAndBinderAreRegisteredOnlyInAssembly() {
        val engine = ReaderAssembly.registry.engineFor(DocumentFormat.TXT)
        assertNotNull("Для демо-источника в TXT-обёртке нужен зарегистрированный движок", engine)
        assertEquals(ReaderAssembly.engineId, engine!!.id)
        val binder = ReaderAssembly.registry.binderFor(engine.id)
        assertNotNull("У зарегистрированного движка должен быть binder", binder)
        assertEquals(engine.id, binder!!.engineId)
    }

    @Test
    fun assemblyRegistersFakeOnlyForSyntheticDemoSource() {
        // Единственный движок — фейк для синтетического демо-источника с
        // меткой TXT. Для остальных форматов движка на этапе 1 нет.
        assertEquals(ReaderAssembly.engineId, ReaderAssembly.registry.engineFor(DocumentFormat.TXT)?.id)
        listOf(
            DocumentFormat.PDF,
            DocumentFormat.EPUB,
            DocumentFormat.FB2,
            DocumentFormat.DOCX,
            DocumentFormat.HTML,
        ).forEach { format ->
            assertNull("На этапе 1 не должно быть движка для $format", ReaderAssembly.registry.engineFor(format))
        }
    }
}
