package io.github.psychocorn.reader

import android.content.Context
import android.net.Uri
import io.github.psychocorn.reader.rendering.api.model.AppearanceOption
import io.github.psychocorn.reader.rendering.api.model.DocumentDescriptor
import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import io.github.psychocorn.reader.rendering.api.model.EngineId
import io.github.psychocorn.reader.rendering.api.model.ZoomMode
import io.github.psychocorn.reader.rendering.api.registry.RendererRegistry
import io.github.psychocorn.reader.testing.rendering.FakeDocumentSpec
import io.github.psychocorn.reader.testing.rendering.FakeRenderingEngine
import io.github.psychocorn.reader.testing.rendering.FakeSurfaceBinder
import io.github.psychocorn.reader.testing.rendering.FakeTocNode
import java.io.File

/**
 * Единственная точка сборки графа рендеринга.
 *
 * На этапе 1 здесь регистрируется только фейковый движок и его binder: он
 * позволяет собрать и запустить APK, проверить оболочку и поверхность, но не
 * является адаптером ни одного из шести форматов и не читает файл.
 */
object ReaderAssembly {
    val demoDocumentId: DocumentId = DocumentId("stage1-fake-demo")
    val engineId: EngineId = EngineId("stage1-fake-engine")

    private val demoSpec = FakeDocumentSpec.flow(
        steps = 6,
        capabilities = FakeDocumentSpec.flowCapabilities(
            appearance = setOf(AppearanceOption.THEME),
            zoom = setOf(ZoomMode.TEXT_SIZE),
        ),
        title = "Демонстрационный документ",
        authors = listOf("Фейковый движок этапа 1"),
        tocNodes = listOf(
            FakeTocNode("Начало", 0, children = listOf(FakeTocNode("Первый раздел", 1))),
            FakeTocNode("Середина", 3),
            FakeTocNode("Финал", 5),
        ),
    )

    private val fakeEngine = FakeRenderingEngine(
        id = engineId,
        // Фейк обслуживает только синтетический демо-источник. Остальные
        // значения перечисления намеренно не имеют движка на этапе 1.
        supportedFormats = setOf(DocumentFormat.TXT),
        documents = mapOf(demoDocumentId to demoSpec),
    )

    private val fakeBinder = FakeSurfaceBinder(
        engineId = engineId,
        attachPlaceholder = true,
    )

    val registry: RendererRegistry = RendererRegistry(
        engines = listOf(fakeEngine),
        binders = listOf(fakeBinder),
    )

    /**
     * Передаёт фейковой поверхности признак тёмной темы оболочки. Вызывается
     * через [MainActivity.onReaderThemeApplied] при старте и каждой смене темы;
     * уже привязанная заглушка перекрашивается без recreate, а следующая
     * поверхность создаётся сразу в актуальном цвете.
     */
    fun updateDemoPlaceholderTheme(isDark: Boolean) {
        fakeBinder.setPlaceholderDark(isDark)
    }

    /**
     * Создаёт синтетический локальный источник для демонстрации на фейке.
     * Это не выбор файла и не копирование SAF: файл содержит только заглушку,
     * а движок к нему не обращается.
     */
    fun createDemoSource(context: Context): DocumentSource {
        val directory = File(context.cacheDir, "stage1-demo").apply { mkdirs() }
        val file = File(directory, "demo.fake")
        if (!file.exists()) {
            file.writeText("Источник этапа 1. Фейковый движок не читает этот файл.\n")
        }
        val descriptor = DocumentDescriptor(
            id = demoDocumentId,
            displayName = "Демонстрационный документ (фейк)",
            format = DocumentFormat.TXT,
            sizeBytes = file.length(),
        )
        return object : DocumentSource {
            override val descriptor: DocumentDescriptor = descriptor
            override val file: File = file
            override val uri: Uri = Uri.fromFile(file)
        }
    }

}
