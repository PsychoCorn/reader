package io.github.psychocorn.reader

import android.net.Uri
import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModelProvider
import io.github.psychocorn.reader.design.AppThemeController
import io.github.psychocorn.reader.design.AppThemeDefinition
import io.github.psychocorn.reader.feature.reader.ReaderDependencies
import io.github.psychocorn.reader.feature.reader.ReaderFragment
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
 * Тестовый Android-хост с фейковым реестром: позволяет проверять реальный
 * ReaderFragment / ComposeView / lifecycle без зависимости от WebView и
 * платформенных движков. Продакшн-сборка использует MainActivity с реальным
 * ReaderAssembly.
 */
class TestReaderHostActivity : FragmentActivity(), ReaderDependencies {
    val fakeBinder = FakeSurfaceBinder(ENGINE_ID, attachPlaceholder = true)

    private val fakeEngine = FakeRenderingEngine(
        id = ENGINE_ID,
        supportedFormats = setOf(DocumentFormat.TXT),
        documents = mapOf(DOCUMENT_ID to demoSpec),
    )

    override val readerRegistry: RendererRegistry by lazy(LazyThreadSafetyMode.NONE) {
        RendererRegistry(engines = listOf(fakeEngine), binders = listOf(fakeBinder))
    }

    private val themeViewModel: ReaderThemeViewModel by lazy(LazyThreadSafetyMode.NONE) {
        ViewModelProvider(this)[ReaderThemeViewModel::class.java]
    }

    override val readerThemeController: AppThemeController
        get() = themeViewModel.controller

    override fun onReaderThemeApplied(theme: AppThemeDefinition) {
        fakeBinder.setPlaceholderDark(theme.isDark)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(android.R.id.content, ReaderFragment())
                .commit()
        }
    }

    fun createDemoSource(): DocumentSource {
        val directory = File(cacheDir, "stage1-demo").apply { mkdirs() }
        val file = File(directory, "demo.fake")
        if (!file.exists()) {
            file.writeText("Источник фейковой поверхности.\n")
        }
        val descriptor = DocumentDescriptor(
            id = DOCUMENT_ID,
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

    companion object {
        val DOCUMENT_ID = DocumentId("stage1-fake-demo")
        val ENGINE_ID = EngineId("stage1-fake-engine")

        private val demoSpec = FakeDocumentSpec.flow(
            steps = 6,
            capabilities = FakeDocumentSpec.flowCapabilities(
                appearance = setOf(AppearanceOption.THEME),
                zoom = setOf(ZoomMode.TEXT_SIZE),
            ),
            title = "Демонстрационный документ",
            authors = listOf("Фейковый движок"),
            tocNodes = listOf(
                FakeTocNode("Начало", 0, children = listOf(FakeTocNode("Первый раздел", 1))),
                FakeTocNode("Середина", 3),
                FakeTocNode("Финал", 5),
            ),
        )
    }
}
