package io.github.psychocorn.reader.feature.reader

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.github.psychocorn.reader.rendering.api.surface.BoundSurface
import io.github.psychocorn.reader.rendering.api.surface.ReaderSurfaceHost
import kotlinx.coroutines.launch

/**
 * Тонкий Android-хост: Compose-оболочка сверху, контейнер поверхности снизу.
 *
 * [BoundSurface] принадлежит view lifecycle и закрывается в [onDestroyView].
 * [ReaderViewModel] и его сеанс переживают пересоздание View при повороте;
 * новая поверхность получает последнюю позицию и настройки из сеанса.
 */
class ReaderFragment : Fragment() {
    private lateinit var viewModel: ReaderViewModel
    private var surfaceContainer: FrameLayout? = null
    private var boundSurface: BoundSurface? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val hostActivity = requireActivity()
        val dependencies = hostActivity as? ReaderDependencies
            ?: error("Activity оболочки должна реализовать ReaderDependencies")
        viewModel = ViewModelProvider(
            hostActivity,
            ReaderViewModel.Factory(dependencies.readerRegistry),
        )[ReaderViewModel::class.java]
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val context = requireContext()
        val composeView = ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        }
        val frame = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f,
            )
        }
        surfaceContainer = frame
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(
                composeView,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
            addView(frame)
        }

        composeView.setContent {
            MaterialTheme {
                val state by viewModel.uiState.collectAsStateWithLifecycle()
                val demoProvider = activity as? ReaderDemoSourceProvider
                val callbacks = ReaderChromeCallbacks(
                    onGoBackward = { viewModel.goBackward() },
                    onGoForward = { viewModel.goForward() },
                    onGoTo = { target -> viewModel.goTo(target) },
                    onJumpToPage = { page -> viewModel.jumpToPage(page) },
                    onThemeSelected = { theme -> viewModel.setTheme(theme) },
                    onTextScaleChange = { scale -> viewModel.setTextScale(scale) },
                    onClearSelection = { viewModel.clearSelection() },
                    onDismissExternalLink = { viewModel.dismissExternalLink() },
                    onOpenDemo = demoProvider?.let { provider ->
                        {
                            provider.createDemoSource()?.let { source ->
                                viewModel.open(source)
                            }
                        }
                    },
                )
                ReaderChrome(state = state, callbacks = callbacks)
            }
        }
        return root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collect { state -> syncSurface(state) }
            }
        }
    }

    override fun onDestroyView() {
        closeBoundSurface()
        surfaceContainer = null
        super.onDestroyView()
    }

    private fun syncSurface(state: ReaderUiState) {
        if (state !is ReaderUiState.Ready) {
            closeBoundSurface()
            return
        }
        if (boundSurface != null) return
        val frame = surfaceContainer ?: return
        boundSurface = viewModel.bindSurface(FragmentSurfaceHost(frame))
    }

    private fun closeBoundSurface() {
        boundSurface?.close()
        boundSurface = null
    }

    private inner class FragmentSurfaceHost(
        private val frame: FrameLayout,
    ) : ReaderSurfaceHost {
        override val activity: FragmentActivity
            get() = requireActivity()

        override val fragmentManager: FragmentManager
            get() = childFragmentManager

        override val container: FrameLayout
            get() = frame

        override val viewLifecycleOwner: LifecycleOwner
            get() = this@ReaderFragment.viewLifecycleOwner
    }
}
