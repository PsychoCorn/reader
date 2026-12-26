package io.github.psychocorn.reader.testing.rendering

import io.github.psychocorn.reader.rendering.api.model.AppearanceOption
import io.github.psychocorn.reader.rendering.api.model.LayoutKind
import io.github.psychocorn.reader.rendering.api.model.NavigationMode
import io.github.psychocorn.reader.rendering.api.model.PositionAnchor
import io.github.psychocorn.reader.rendering.api.model.RenderCapabilities
import io.github.psychocorn.reader.rendering.api.model.ZoomMode

enum class FakeProgressMode { FRACTION, PAGES }

/** Описание узла оглавления фейка: индекс допустимого якоря задаётся отдельно. */
data class FakeTocNode(
    val title: String,
    val anchorIndex: Int,
    val children: List<FakeTocNode> = emptyList(),
)

/**
 * Конфигурация фейкового документа.
 *
 * [anchors] перечисляет все позиции, которые фейковая сессия считает
 * допустимыми. Для [FakeProgressMode.PAGES] это последовательные [PositionAnchor.Page]
 * с индексами 0..n-1. Остальные якоря считаются неподдерживаемыми; страница вне
 * диапазона — [io.github.psychocorn.reader.rendering.api.session.GoToResult.OutOfRange].
 */
data class FakeDocumentSpec(
    val anchors: List<PositionAnchor>,
    val capabilities: RenderCapabilities,
    val title: String? = null,
    val authors: List<String> = emptyList(),
    val tocNodes: List<FakeTocNode> = emptyList(),
    val progressMode: FakeProgressMode =
        if (anchors.isNotEmpty() && anchors.all { it is PositionAnchor.Page }) {
            FakeProgressMode.PAGES
        } else {
            FakeProgressMode.FRACTION
        },
) {
    init {
        require(anchors.isNotEmpty()) { "Фейковый документ должен иметь хотя бы одну позицию" }
        require(anchors.distinct().size == anchors.size) { "Позиции фейкового документа должны быть уникальны" }
        require(capabilities.toc == tocNodes.isNotEmpty()) {
            "Возможность toc должна совпадать с наличием непустого оглавления"
        }
        require(!capabilities.pageJump || progressMode == FakeProgressMode.PAGES) {
            "pageJump допустим только для страничного прогресса"
        }
        require(progressMode != FakeProgressMode.PAGES || anchors.all { it is PositionAnchor.Page }) {
            "Страничный прогресс требует якорей Page"
        }
        if (progressMode == FakeProgressMode.PAGES) {
            anchors.forEachIndexed { index, anchor ->
                require((anchor as PositionAnchor.Page).pageIndex == index) {
                    "Страничные якоря фейка должны идти подряд с нуля"
                }
            }
        }
        validateToc(tocNodes)
    }

    private fun validateToc(nodes: List<FakeTocNode>) {
        nodes.forEach { node ->
            require(node.anchorIndex in anchors.indices) {
                "Оглавление ссылается на несуществующую позицию ${node.anchorIndex}"
            }
            require(node.title.isNotBlank()) { "Заголовок оглавления не должен быть пустым" }
            validateToc(node.children)
        }
    }

    companion object {
        fun flowCapabilities(
            toc: Boolean = true,
            appearance: Set<AppearanceOption> = setOf(
                AppearanceOption.THEME,
                AppearanceOption.FONT_FAMILY,
                AppearanceOption.LINE_HEIGHT,
                AppearanceOption.MARGINS,
            ),
            zoom: Set<ZoomMode> = setOf(ZoomMode.TEXT_SIZE),
            stepNavigation: Boolean = true,
        ): RenderCapabilities = RenderCapabilities(
            layout = LayoutKind.FLOW,
            navigation = setOf(NavigationMode.PAGINATED, NavigationMode.INTERNAL_LINKS),
            toc = toc,
            selection = true,
            search = true,
            zoom = zoom,
            appearance = appearance,
            pageJump = false,
            stepNavigation = stepNavigation,
        )

        fun pagedCapabilities(
            toc: Boolean = false,
            stepNavigation: Boolean = true,
        ): RenderCapabilities = RenderCapabilities(
            layout = LayoutKind.FIXED_PAGES,
            navigation = setOf(NavigationMode.SCROLL, NavigationMode.INTERNAL_LINKS),
            toc = toc,
            selection = true,
            search = true,
            zoom = setOf(ZoomMode.PINCH),
            appearance = emptySet(),
            pageJump = true,
            stepNavigation = stepNavigation,
        )

        fun flow(
            steps: Int = 5,
            capabilities: RenderCapabilities = flowCapabilities(),
            title: String? = "Фейковая текучая книга",
            authors: List<String> = listOf("Фейковый автор"),
            tocNodes: List<FakeTocNode>? = null,
        ): FakeDocumentSpec {
            require(steps > 0) { "steps должен быть положительным" }
            val generatedToc = if (!capabilities.toc) {
                emptyList()
            } else {
                tocNodes ?: defaultFlowToc(steps)
            }
            return FakeDocumentSpec(
                anchors = List(steps) { index ->
                    PositionAnchor.Flow(
                        scheme = FLOW_SCHEME,
                        sectionId = "section-$index",
                        value = "position-$index",
                    )
                },
                capabilities = capabilities,
                title = title,
                authors = authors,
                tocNodes = generatedToc,
                progressMode = FakeProgressMode.FRACTION,
            )
        }

        fun paged(
            pages: Int = 4,
            capabilities: RenderCapabilities = pagedCapabilities(),
            title: String? = "Фейковая постраничная книга",
            authors: List<String> = listOf("Фейковый автор"),
            tocNodes: List<FakeTocNode>? = null,
        ): FakeDocumentSpec {
            require(pages > 0) { "pages должен быть положительным" }
            val generatedToc = if (!capabilities.toc) {
                emptyList()
            } else {
                tocNodes ?: listOf(FakeTocNode("Страница 1", 0))
            }
            return FakeDocumentSpec(
                anchors = List(pages) { index -> PositionAnchor.Page(pageIndex = index) },
                capabilities = capabilities,
                title = title,
                authors = authors,
                tocNodes = generatedToc,
                progressMode = FakeProgressMode.PAGES,
            )
        }

        private fun defaultFlowToc(steps: Int): List<FakeTocNode> {
            if (steps == 1) return listOf(FakeTocNode("Начало", 0))
            val middle = steps / 2
            return buildList {
                add(
                    FakeTocNode(
                        title = "Глава 1",
                        anchorIndex = 0,
                        children = listOf(FakeTocNode("Раздел 1.1", anchorIndex = 1)),
                    ),
                )
                add(FakeTocNode("Глава 2", anchorIndex = middle))
                add(FakeTocNode("Глава 3", anchorIndex = steps - 1))
            }
        }

        const val FLOW_SCHEME: String = "fake-flow-1"
    }
}
