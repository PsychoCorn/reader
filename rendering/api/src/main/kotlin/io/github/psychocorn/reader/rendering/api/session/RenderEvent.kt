package io.github.psychocorn.reader.rendering.api.session

/** Краткоживущие уведомления поверхности. */
sealed interface RenderEvent {
    data class ExternalLink(val url: String) : RenderEvent

    data class SelectionChanged(val text: String?) : RenderEvent
}
