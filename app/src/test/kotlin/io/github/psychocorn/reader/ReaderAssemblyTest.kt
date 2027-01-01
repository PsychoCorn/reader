package io.github.psychocorn.reader

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class ReaderAssemblyTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun allSixFormatsHaveEngineAndMatchingBinder() {
        val registry = ReaderAssembly.registry(context)
        val engineIds = mutableSetOf<String>()
        DocumentFormat.entries.forEach { format ->
            val engine = registry.engineFor(format)
            assertNotNull("Для $format должен быть зарегистрирован движок", engine)
            assertTrue("Движок ${engine!!.id.value} должен поддерживать $format", engine.supports(format))
            engineIds += engine.id.value
            val binder = registry.binderFor(engine.id)
            assertNotNull("У движка ${engine.id.value} должен быть binder", binder)
            assertEquals(engine.id, binder!!.engineId)
        }
        assertEquals(
            "Каждый формат должен обслуживаться своим движком",
            DocumentFormat.entries.size,
            engineIds.size,
        )
    }

    @Test
    fun registryIsBuiltFreshForEachCallWithoutSharingMutableState() {
        val first = ReaderAssembly.registry(context)
        val second = ReaderAssembly.registry(context)
        assertTrue(first !== second)
        DocumentFormat.entries.forEach { format ->
            assertEquals(
                first.engineFor(format)?.id,
                second.engineFor(format)?.id,
            )
        }
    }
}
