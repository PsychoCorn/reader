package io.github.psychocorn.reader.rendering.epub

import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.TocEntry
import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.Locator as ReadiumLocator
import org.readium.r2.shared.util.mediatype.MediaType

/**
 * Строит оглавление из `publication.tableOfContents`.
 *
 * Идентификаторы детерминированы и уникальны (позиция в дереве), заголовок
 * никогда не пуст. Цель — наш Locator с Readium-якорем; для ссылки, которую
 * Readium не смог разрешить в ресурс reading order, якорь строится из её URL
 * и при переходе будет отвергнут как неподдерживаемый, а не подменён другой
 * позицией.
 */
internal object ReadiumTocMapper {
    private const val UNTITLED: String = "Без названия"

    fun map(publication: Publication, documentId: DocumentId): List<TocEntry> {
        if (publication.tableOfContents.isEmpty()) return emptyList()
        return mapLinks(publication, documentId, publication.tableOfContents, parentId = "toc")
    }

    private fun mapLinks(
        publication: Publication,
        documentId: DocumentId,
        links: List<Link>,
        parentId: String,
    ): List<TocEntry> = links.mapIndexed { index, link ->
        val id = "$parentId-$index"
        val locator = publication.locatorFromLink(link) ?: fallbackLocator(link)
        TocEntry(
            id = id,
            title = link.title?.takeIf { it.isNotBlank() }
                ?: link.href.toString().takeIf { it.isNotBlank() }
                ?: UNTITLED,
            target = ReadiumLocatorMapper.fromReadium(documentId, locator),
            children = mapLinks(publication, documentId, link.children, parentId = id),
        )
    }

    private fun fallbackLocator(link: Link): ReadiumLocator {
        val url = link.url()
        val fragment = url.fragment
        val href = url.removeFragment()
        return ReadiumLocator(
            href = href,
            mediaType = link.mediaType ?: MediaType.XHTML,
            title = link.title,
            locations = ReadiumLocator.Locations(
                fragments = listOfNotNull(fragment),
                progression = if (fragment == null) 0.0 else null,
            ),
        )
    }
}
