package io.github.psychocorn.reader.testing.rendering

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
 * TextView в полупрозрачной плашке, адаптирующейся к светлой или тёмной теме
 * оболочки через [setPlaceholderDark]. Заглушка позволяет увидеть работу хоста
 * в debug APK.
 */
class FakeSurfaceBinder(
    override val engineId: EngineId,
    private val attachPlaceholder: Boolean = false,
) : RenderSurfaceBinder {
    @Volatile
    private var placeholderIsDark: Boolean = false

    @Volatile
    private var activePlaceholder: TextView? = null

    /**
     * Перекрашивает уже показанную заглушку без пересоздания поверхности и
     * запоминает тему для следующего [bind]. Вызывается на главном потоке.
     * При `attachPlaceholder = false` View-поля хоста не читаются.
     */
    fun setPlaceholderDark(isDark: Boolean) {
        placeholderIsDark = isDark
        activePlaceholder?.let { placeholder ->
            stylePlaceholder(placeholder, isDark)
        }
    }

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
            val placeholder = TextView(container.context).apply {
                text = "Фейковая поверхность\n${session.document.descriptor.displayName}"
                textSize = 16f
                gravity = Gravity.CENTER
                setPadding(
                    (24f * density).toInt(),
                    (16f * density).toInt(),
                    (24f * density).toInt(),
                    (16f * density).toInt(),
                )
            }
            stylePlaceholder(placeholder, placeholderIsDark)
            container.removeAllViews()
            activePlaceholder = placeholder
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
                if (activePlaceholder === placeholder) {
                    activePlaceholder = null
                }
            }
        }
        return bound
    }

    private fun stylePlaceholder(placeholder: TextView, isDark: Boolean) {
        val density = placeholder.resources.displayMetrics.density
        val backgroundColor = if (isDark) DARK_BACKGROUND else LIGHT_BACKGROUND
        val strokeColor = if (isDark) DARK_STROKE else LIGHT_STROKE
        val textColor = if (isDark) DARK_TEXT else LIGHT_TEXT
        placeholder.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 24f * density
            setColor(backgroundColor)
            setStroke(
                (1f * density).toInt().coerceAtLeast(1),
                strokeColor,
            )
        }
        placeholder.setTextColor(textColor)
    }

    private companion object {
        val LIGHT_BACKGROUND: Int = 0xF5FFFFFF.toInt()
        val LIGHT_STROKE: Int = 0x66808BA0.toInt()
        val LIGHT_TEXT: Int = 0xFF1C1E24.toInt()
        val DARK_BACKGROUND: Int = 0xE6262C3A.toInt()
        val DARK_STROKE: Int = 0x66AAB6CC.toInt()
        val DARK_TEXT: Int = 0xFFF5F7FB.toInt()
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
