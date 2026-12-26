package io.github.psychocorn.reader.rendering.api.session

sealed interface RenderFailure {
    data object UnsupportedFormat : RenderFailure

    data object CorruptedOrUnreadable : RenderFailure

    data object PasswordRequired : RenderFailure

    data object TooLarge : RenderFailure

    data object EngineUnavailable : RenderFailure

    data object Internal : RenderFailure
}
