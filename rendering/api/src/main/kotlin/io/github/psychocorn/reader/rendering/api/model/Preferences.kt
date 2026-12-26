package io.github.psychocorn.reader.rendering.api.model

enum class ReaderTheme { SYSTEM, LIGHT, SEPIA, DARK }

/**
 * Пожелания оболочки к отображению. Движок применяет только поддерживаемое
 * подмножество; эффективные значения публикуются в
 * [io.github.psychocorn.reader.rendering.api.session.RenderState.preferences].
 */
data class RenderPreferences(
    val textScale: Float = 1f,
    val theme: ReaderTheme = ReaderTheme.SYSTEM,
    val fontFamily: String? = null,
    val lineHeight: Float? = null,
    val margins: Float? = null,
)
