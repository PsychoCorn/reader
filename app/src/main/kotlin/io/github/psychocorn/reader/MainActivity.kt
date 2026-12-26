package io.github.psychocorn.reader

import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModelProvider
import io.github.psychocorn.reader.design.AppThemeController
import io.github.psychocorn.reader.design.AppThemeDefinition
import io.github.psychocorn.reader.feature.reader.ReaderDemoSourceProvider
import io.github.psychocorn.reader.feature.reader.ReaderDependencies
import io.github.psychocorn.reader.feature.reader.ReaderFragment
import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import io.github.psychocorn.reader.rendering.api.registry.RendererRegistry

/**
 * Точка сборки: Activity только предоставляет реестр и временный демо-хук,
 * затем показывает тонкий [ReaderFragment].
 */
class MainActivity : FragmentActivity(), ReaderDependencies, ReaderDemoSourceProvider {
    // Ленивая инициализация нужна и при восстановлении фрагмента внутри super.onCreate:
    // FragmentManager может запросить контроллер раньше, чем завершится onCreate Activity.
    private val themeViewModel: ReaderThemeViewModel by lazy(LazyThreadSafetyMode.NONE) {
        ViewModelProvider(this)[ReaderThemeViewModel::class.java]
    }

    override val readerRegistry: RendererRegistry
        get() = ReaderAssembly.registry

    override val readerThemeController: AppThemeController
        get() = themeViewModel.controller

    override fun onReaderThemeApplied(theme: AppThemeDefinition) {
        ReaderAssembly.updateDemoPlaceholderTheme(theme.isDark)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(android.R.id.content, ReaderFragment())
                .commit()
        }
    }

    override fun createDemoSource(): DocumentSource =
        ReaderAssembly.createDemoSource(this)
}
