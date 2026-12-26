package io.github.psychocorn.reader.rendering.api.model

enum class LayoutKind { FIXED_PAGES, FLOW }

enum class NavigationMode { SCROLL, PAGINATED, INTERNAL_LINKS }

enum class ZoomMode { PINCH, TEXT_SIZE }

enum class AppearanceOption { THEME, FONT_FAMILY, LINE_HEIGHT, MARGINS }

/**
 * Проверенные возможности конкретного документа у конкретного движка.
 *
 * `true` и наличие значения в множестве — обещание, а не пожелание.
 * В частности, `toc == true` допустимо только вместе с непустым оглавлением
 * в [RenderedDocument], а `pageJump == true` — только при стабильной
 * нумерации страниц.
 */
data class RenderCapabilities(
    val layout: LayoutKind,
    val navigation: Set<NavigationMode>,
    val toc: Boolean,
    val selection: Boolean,
    val search: Boolean,
    val zoom: Set<ZoomMode>,
    val appearance: Set<AppearanceOption>,
    val pageJump: Boolean,
    val stepNavigation: Boolean,
)
