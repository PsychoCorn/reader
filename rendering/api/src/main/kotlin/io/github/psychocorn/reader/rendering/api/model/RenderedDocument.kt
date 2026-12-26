package io.github.psychocorn.reader.rendering.api.model

data class TocEntry(
    val id: String,
    val title: String,
    val target: Locator,
    val children: List<TocEntry> = emptyList(),
)

data class RenderedDocument(
    val descriptor: DocumentDescriptor,
    val title: String?,
    val authors: List<String>,
    val capabilities: RenderCapabilities,
    val toc: List<TocEntry>,
)
