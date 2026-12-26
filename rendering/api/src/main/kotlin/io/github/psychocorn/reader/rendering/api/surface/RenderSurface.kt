package io.github.psychocorn.reader.rendering.api.surface

import android.widget.FrameLayout
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.LifecycleOwner
import io.github.psychocorn.reader.rendering.api.model.EngineId
import io.github.psychocorn.reader.rendering.api.session.RenderSession

/**
 * Создаёт представление документа внутри [ReaderSurfaceHost].
 *
 * Вызывается на главном потоке. [bind] не открывает документ заново: он
 * применяет к поверхности последнюю цель, настройки и, если применимо,
 * масштаб сеанса. У сеанса не должно быть другой активной поверхности;
 * нарушение этого условия или привязка к закрытому/неготовому сеансу дают
 * [IllegalStateException], а несовпадение [EngineId] —
 * [IllegalArgumentException].
 */
interface RenderSurfaceBinder {
    val engineId: EngineId

    fun bind(host: ReaderSurfaceHost, session: RenderSession): BoundSurface
}

/**
 * Привязанная поверхность. [close] отвязывает View/Fragment и снимает
 * слушателей, но не закрывает [RenderSession]. Повторный [close] безопасен.
 */
interface BoundSurface : AutoCloseable {
    override fun close()
}

/** Тонкая View-часть экрана, в которую движок встраивает свою поверхность. */
interface ReaderSurfaceHost {
    val activity: FragmentActivity
    val fragmentManager: FragmentManager
    val container: FrameLayout
    val viewLifecycleOwner: LifecycleOwner
}
