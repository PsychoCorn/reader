@file:OptIn(org.readium.r2.shared.ExperimentalReadiumApi::class)

package io.github.psychocorn.reader.rendering.epub

import android.os.Handler
import android.os.Looper
import android.view.View
import androidx.fragment.app.FragmentManager
import io.github.psychocorn.reader.rendering.api.model.EngineId
import io.github.psychocorn.reader.rendering.api.session.RenderSession
import io.github.psychocorn.reader.rendering.api.surface.BoundSurface
import io.github.psychocorn.reader.rendering.api.surface.ReaderSurfaceHost
import io.github.psychocorn.reader.rendering.api.surface.RenderSurfaceBinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.readium.r2.navigator.epub.EpubNavigatorFactory
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.navigator.epub.EpubPreferences
import org.readium.r2.shared.publication.Locator as ReadiumLocator
import org.readium.r2.shared.util.AbsoluteUrl

/**
 * Binder EPUB-движка. На главном потоке создаёт EpubNavigatorFragment через
 * EpubNavigatorFactory и добавляет его в контейнер хоста.
 *
 * Публичный конструктор без аргументов использует настоящий навигатор.
 * Внутренний конструктор с [ReadiumNavigatorAttacher] — тестовый шов для
 * прогона общего контракта без WebView.
 */
class ReadiumSurfaceBinder internal constructor(
    private val attacher: ReadiumNavigatorAttacher,
) : RenderSurfaceBinder {

    constructor() : this(RealReadiumNavigatorAttacher)

    override val engineId: EngineId = ReadiumEpubEngine.ENGINE_ID

    override fun bind(host: ReaderSurfaceHost, session: RenderSession): BoundSurface {
        require(session.engineId == engineId) {
            "Binder ${engineId.value} не может привязать сеанс ${session.engineId.value}"
        }
        require(session is ReadiumSession) {
            "Сеанс ${session.engineId.value} не принадлежит Readium EPUB"
        }
        return session.attachSurface(host, attacher)
    }
}

/**
 * Активная поверхность. Владеет только представлением и подпиской на
 * навигатор; закрытие снимает фрагмент и наблюдение, но не закрывает сеанс.
 */
internal class ReadiumBoundSurface(
    private val session: ReadiumSession,
    host: ReaderSurfaceHost,
    attacher: ReadiumNavigatorAttacher,
    initialLocator: ReadiumLocator?,
    initialPreferences: EpubPreferences,
) : BoundSurface {

    private val lock = Any()
    private var closed: Boolean = false
    private val attachment: ReadiumNavigatorAttachment =
        attacher.attach(host, session, initialLocator, initialPreferences)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observationJob: Job? = null

    internal val isAttached: Boolean
        get() = synchronized(lock) { !closed }

    /** Запускает наблюдение, когда сеанс уже зарегистрировал эту поверхность. */
    fun start() {
        synchronized(lock) {
            if (closed) return
        }
        observationJob = scope.launch {
            attachment.currentLocator.collect { locator ->
                session.onNavigatorLocator(this@ReadiumBoundSurface, locator)
            }
        }
    }

    fun go(locator: ReadiumLocator) {
        if (isAttached) {
            attachment.go(locator, false)
        }
    }

    fun applyPreferences(preferences: EpubPreferences) {
        if (isAttached) {
            attachment.submitPreferences(preferences)
        }
    }

    override fun close() {
        val shouldClose: Boolean
        synchronized(lock) {
            shouldClose = !closed
            closed = true
        }
        if (!shouldClose) return

        observationJob?.cancel()
        observationJob = null
        scope.cancel()

        if (Looper.myLooper() == Looper.getMainLooper()) {
            closeAttachment()
        } else {
            Handler(Looper.getMainLooper()).post { closeAttachment() }
        }
        session.detachSurface(this)
    }

    private fun closeAttachment() {
        try {
            attachment.close()
        } catch (_: Throwable) {
            // FragmentManager мог уже быть уничтожен вместе с Activity.
        }
    }
}

/**
 * Настоящая привязка к EpubNavigatorFragment.
 */
internal object RealReadiumNavigatorAttacher : ReadiumNavigatorAttacher {

    override fun attach(
        host: ReaderSurfaceHost,
        session: ReadiumSession,
        initialLocator: ReadiumLocator?,
        initialPreferences: EpubPreferences,
    ): ReadiumNavigatorAttachment {
        val fragmentManager = host.fragmentManager
        check(!fragmentManager.isDestroyed) { "FragmentManager уже уничтожен" }

        val listener = object : EpubNavigatorFragment.Listener {
            override fun onExternalLinkActivated(url: AbsoluteUrl) {
                // Внешние ссылки не открываются автоматически: только событие.
                session.emitExternalLink(url.toString())
            }
        }
        val factory = EpubNavigatorFactory(session.publication).createFragmentFactory(
            initialLocator = initialLocator,
            initialPreferences = initialPreferences,
            listener = listener,
        )
        val fragment = factory.instantiate(
            host.activity.classLoader,
            EpubNavigatorFragment::class.java.name,
        ) as EpubNavigatorFragment

        val container = host.container
        if (container.id == View.NO_ID) {
            container.id = View.generateViewId()
        }
        val tag = "readium-epub-${System.identityHashCode(fragment)}"
        fragmentManager.beginTransaction()
            .setReorderingAllowed(true)
            .add(container.id, fragment, tag)
            .commitNow()

        return FragmentAttachment(fragment = fragment, fragmentManager = fragmentManager)
    }
}

private class FragmentAttachment(
    private val fragment: EpubNavigatorFragment,
    private val fragmentManager: FragmentManager,
) : ReadiumNavigatorAttachment {

    private var closed: Boolean = false

    override val currentLocator: StateFlow<ReadiumLocator>
        get() = fragment.currentLocator

    override fun go(locator: ReadiumLocator, animated: Boolean): Boolean =
        fragment.go(locator, animated)

    override fun submitPreferences(preferences: EpubPreferences) {
        fragment.submitPreferences(preferences)
    }

    override fun close() {
        if (closed) return
        closed = true
        if (fragmentManager.isDestroyed) return
        try {
            if (fragment.isAdded) {
                fragmentManager.beginTransaction()
                    .remove(fragment)
                    .commitNowAllowingStateLoss()
            }
        } catch (_: IllegalStateException) {
            try {
                fragmentManager.beginTransaction()
                    .remove(fragment)
                    .commitAllowingStateLoss()
            } catch (_: Exception) {
                // Activity уже завершается — фрагмент уйдёт вместе с ней.
            }
        }
    }
}
