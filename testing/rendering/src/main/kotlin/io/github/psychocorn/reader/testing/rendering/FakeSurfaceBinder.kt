package io.github.psychocorn.reader.testing.rendering

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import io.github.psychocorn.reader.rendering.api.model.EngineId
import io.github.psychocorn.reader.rendering.api.model.Locator
import io.github.psychocorn.reader.rendering.api.model.PositionAnchor
import io.github.psychocorn.reader.rendering.api.session.RenderSession
import io.github.psychocorn.reader.rendering.api.surface.BoundSurface
import io.github.psychocorn.reader.rendering.api.surface.ReaderSurfaceHost
import io.github.psychocorn.reader.rendering.api.surface.RenderSurfaceBinder

/**
 * Фейковая поверхность, не зависящая от реального движка.
 *
 * По умолчанию binder не обращается к View-полям хоста, поэтому подходит для
 * быстрых JVM-тестов. С [attachPlaceholder] он добавляет в контейнер
 * TextView в тёмной полупрозрачной плашке — заглушка читается и на светлом,
 * и на тёмном фоне и позволяет увидеть работу хоста в debug APK.
 */
class FakeSurfaceBinder(
    override val engineId: EngineId,
    private val attachPlaceholder: Boolean = false,
) : RenderSurfaceBinder {
    override fun bind(host: ReaderSurfaceHost, session: RenderSession): BoundSurface {
        require(session.engineId == engineId) {
            "Binder ${engineId.value} не может обслуживать движок ${session.engineId.value}"
        }
        require(session is FakeRenderSession) {
            "FakeSurfaceBinder работает только с FakeRenderSession"
        }
        val bound = session.attachSurface(host)
        if (attachPlaceholder) {
            val container = host.container
            val density = container.resources.displayMetrics.density
            val placeholderBackground = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 24f * density
                setColor(0xCC1A1C22.toInt())
                setStroke(
                    (1f * density).toInt().coerceAtLeast(1),
                    0x33FFFFFF,
                )
            }
            val placeholder = TextView(container.context).apply {
                text = "Фейковая поверхность\n${session.document.descriptor.displayName}"
                textSize = 16f
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                setPadding(
                    (24f * density).toInt(),
                    (16f * density).toInt(),
                    (24f * density).toInt(),
                    (16f * density).toInt(),
                )
                background = placeholderBackground
                elevation = 2f * density
            }
            container.removeAllViews()
            container.addView(
                placeholder,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER,
                ),
            )
            bound.addCloseListener {
                if (placeholder.parent === container) {
                    container.removeView(placeholder)
                }
            }
        }
        return bound
    }
}

/**
 * Привязанная фейковая поверхность.
 *
 * [locatorAtBind] фиксирует последнюю цель, применённую в момент bind.
 * [report] имитирует наблюдение пользовательской прокрутки/перехода.
 */
class FakeBoundSurface internal constructor(
    private val session: FakeRenderSession,
    val host: ReaderSurfaceHost,
    val locatorAtBind: Locator?,
) : BoundSurface {
    @Volatile
    var isClosed: Boolean = false
        private set

    private val closeListeners = mutableListOf<(FakeBoundSurface) -> Unit>()

    /**
     * Имитирует сообщение поверхности о новой позиции. Позднее наблюдение
     * закрытой поверхности или неизвестный якорь игнорируются.
     */
    fun report(anchor: PositionAnchor): Boolean = synchronized(this) {
        if (isClosed) return false
        session.applyObservation(anchor)
    }

    internal fun addCloseListener(listener: (FakeBoundSurface) -> Unit) {
        val callNow = synchronized(this) {
            if (isClosed) {
                true
            } else {
                closeListeners += listener
                false
            }
        }
        if (callNow) listener(this)
    }

    override fun close() {
        val listeners = synchronized(this) {
            if (isClosed) return
            isClosed = true
            val queued = closeListeners.toList()
            closeListeners.clear()
            queued
        }
        session.detachSurface(this)
        listeners.forEach { it(this) }
    }
}
