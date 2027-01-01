package io.github.psychocorn.reader.rendering.markdown

import io.github.psychocorn.reader.rendering.webflow.FlowEnhancement
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownConverterTest {
    private fun normalized(element: org.jsoup.nodes.Element): String =
        element.wholeText().replace(Regex("""\s+"""), " ").trim()

    @Test
    fun `headings paragraphs lists tables code and toc are built`() {
        val markdown = """
            # Заголовок

            Вводный **абзац** с _курсивом_ и ~~зачёркнутым~~ и `код`.

            ## Раздел A

            - один
            - два
              - вложенный

            1. первый
            2. второй

            | A | B |
            |---|---|
            | 1 | 2 |

            ```kotlin
            val x = 1
            ```

            > Цитата

            ### Раздел A.1

            Финальный [абзац](https://example.org).
        """.trimIndent()
        val conversion = MarkdownConverter.convert(markdown)
        val model = conversion.model
        val doc = Jsoup.parseBodyFragment(model.htmlBody)
        val marked = doc.select("[data-flow-block]")

        assertEquals(model.blocks.size, marked.size)
        assertEquals((0 until model.blocks.size).toList(), marked.map { it.attr("data-flow-block").toInt() })
        marked.forEachIndexed { index, element ->
            assertEquals("Блок $index не совпадает с DOM", model.blocks[index].text, normalized(element))
        }
        assertTrue(doc.select("strong").isNotEmpty())
        assertTrue(doc.select("em").isNotEmpty())
        assertTrue(doc.select("del").isNotEmpty())
        assertTrue(doc.select("table").size == 1 && doc.select("table").first()!!.hasAttr("data-flow-block"))
        assertTrue(doc.select("pre code").isNotEmpty())
        assertEquals("Заголовок", conversion.title)
        assertEquals(model.blocks[0].text, "Заголовок")
        assertEquals(listOf("Заголовок"), model.toc.map { it.title })
        assertEquals(1, model.toc.size)
        assertEquals(1, model.toc[0].children.size)
        assertEquals("Раздел A", model.toc[0].children[0].title)
        assertEquals(1, model.toc[0].children[0].children.size)
        assertEquals("Раздел A.1", model.toc[0].children[0].children[0].title)
        val link = doc.selectFirst("a[href]")!!
        assertEquals("https://example.org", link.attr("href"))
        assertEquals("noopener noreferrer", link.attr("rel"))
        assertEquals(emptySet<FlowEnhancement>(), model.enhancements)
    }

    @Test
    fun `toc target block indexes point to heading blocks`() {
        val conversion = MarkdownConverter.convert("# A\n\nТекст\n\n## B\n\nЕщё\n\n# C")
        val model = conversion.model
        val flat = mutableListOf<io.github.psychocorn.reader.rendering.webflow.FlowTocEntry>()
        fun visit(entries: List<io.github.psychocorn.reader.rendering.webflow.FlowTocEntry>) {
            entries.forEach { flat.add(it); visit(it.children) }
        }
        visit(model.toc)
        assertEquals(listOf("A", "B", "C"), flat.map { it.title })
        flat.forEach { entry ->
            assertEquals(entry.title, model.blocks[entry.blockIndex].text)
            assertTrue(entry.id.isNotBlank())
        }
        assertEquals(2, model.toc.size)
        assertEquals(1, model.toc[0].children.size)
    }

    @Test
    fun `math delimiters become katex placeholders and code keeps dollars`() {
        val markdown = """
            Инлайн `${'$'}x${'$'}` и формула ${'$'}E=mc^2${'$'}, а также \(a^2+b^2=c^2\).

            ${'$'}${'$'}
            \int_0^1 x\,dx
            ${'$'}${'$'}

            ${'$'}${'$'}y = x^2${'$'}${'$'}

            ```tex
            ${'$'}не формула${'$'}
            ```

            Цена ${'$'}5 и ${'$'}10 не формула.
        """.trimIndent()
        val conversion = MarkdownConverter.convert(markdown)
        val model = conversion.model
        val doc = Jsoup.parseBodyFragment(model.htmlBody)
        val inline = doc.select(".md-math-inline")
        val block = doc.select(".md-math-block")
        assertTrue(FlowEnhancement.MATH in model.enhancements)
        assertEquals(2, inline.size)
        assertEquals(listOf("E=mc^2", "a^2+b^2=c^2"), inline.map { it.attr("data-tex") })
        assertEquals(2, block.size)
        assertEquals("\\int_0^1 x\\,dx", block[0].attr("data-tex"))
        assertEquals("y = x^2", block[1].attr("data-tex"))
        assertTrue(doc.select("pre code").text().contains("\$не формула\$"))
        val text = doc.text()
        assertTrue(text.contains("Цена \$5 и \$10 не формула."))
        assertTrue(doc.select("code").any { it.text() == "\$x\$" })
        assertTrue(model.blocks.all { it.text.isNotEmpty() })
    }

    @Test
    fun `mermaid fenced block becomes marked div and enhancement is requested`() {
        val markdown = """
            # Диаграмма

            ```mermaid
            graph TD
              A[Начало] --> B[Конец]
            ```

            После диаграммы.
        """.trimIndent()
        val conversion = MarkdownConverter.convert(markdown)
        val model = conversion.model
        val doc = Jsoup.parseBodyFragment(model.htmlBody)
        val mermaid = doc.selectFirst("div.md-mermaid")!!
        assertTrue(mermaid.hasAttr("data-flow-block"))
        assertEquals("graph TD\n  A[Начало] --> B[Конец]", mermaid.wholeText().trim())
        assertTrue(doc.select("pre").isEmpty())
        assertTrue(FlowEnhancement.MERMAID in model.enhancements)
        assertTrue(model.blocks.any { it.text.contains("A[Начало]") && it.text.contains("B[Конец]") })
    }

    @Test
    fun `unsafe raw html links and images are neutralized`() {
        val png = "data:image/png;base64,iVBORw0KGgo="
        val markdown = """
            <script>alert('xss')</script>
            <img src=x onerror=alert(1)>

            [плохая](javascript:alert(1)) [файл](file:///etc/passwd)
            [хорошая](https://example.org/a) [якорь](#anchor)
            ![внешняя](https://example.org/tracker.png)
            ![данные]($png)
            ![svg](data:image/svg+xml;base64,PHN2Zz4=)

            - [x] сделано
            - [ ] не сделано
        """.trimIndent()
        val conversion = MarkdownConverter.convert(markdown)
        val model = conversion.model
        val doc = Jsoup.parseBodyFragment(model.htmlBody)
        assertTrue(doc.select("script").isEmpty())
        assertTrue(doc.select("img[onerror]").isEmpty())
        val hrefs = doc.select("a[href]").map { it.attr("href") }
        assertTrue(hrefs.contains("https://example.org/a"))
        assertTrue(hrefs.contains("#anchor"))
        assertFalse(hrefs.any { it.startsWith("javascript:", true) || it.startsWith("file:", true) })
        val images = doc.select("img")
        assertEquals(1, images.size)
        assertEquals(png, images.single().attr("src"))
        assertTrue(doc.text().contains("<script>") || doc.text().contains("alert('xss')"))
        assertTrue(doc.text().contains("внешняя"))
        assertTrue(doc.text().contains("svg"))
        assertTrue(doc.select("input").isEmpty())
        assertTrue(doc.text().contains("☑"))
        assertTrue(doc.text().contains("☐"))
        assertTrue(doc.select("[onclick], [onerror], [style]").isEmpty())
    }

    @Test
    fun `empty markdown gives one empty block without toc`() {
        val conversion = MarkdownConverter.convert("")
        val model = conversion.model
        assertEquals(1, model.blocks.size)
        assertEquals("", model.blocks.single().text)
        assertTrue(model.toc.isEmpty())
        assertNull(conversion.title)
        val doc = Jsoup.parseBodyFragment(model.htmlBody)
        assertEquals(1, doc.select("[data-flow-block]").size)
        assertEquals("0", doc.select("[data-flow-block]").single().attr("data-flow-block"))
        assertEquals(emptySet<FlowEnhancement>(), model.enhancements)
    }

    @Test
    fun `duplicate heading text still gets unique ids`() {
        val conversion = MarkdownConverter.convert("# A\n\n# A\n\n## A")
        val model = conversion.model
        val ids = docIds(conversion)
        assertEquals(ids.size, ids.toSet().size)
        val flat = mutableListOf<io.github.psychocorn.reader.rendering.webflow.FlowTocEntry>()
        fun visit(entries: List<io.github.psychocorn.reader.rendering.webflow.FlowTocEntry>) {
            entries.forEach { flat.add(it); visit(it.children) }
        }
        visit(model.toc)
        assertEquals(listOf("A", "A", "A"), flat.map { it.title })
        assertEquals(flat.size, ids.size)
        assertTrue(ids.all { it.startsWith("md-heading-") })
    }

    private fun docIds(conversion: MarkdownConversion): List<String> =
        Jsoup.parseBodyFragment(conversion.model.htmlBody)
            .select("h1, h2, h3, h4, h5, h6")
            .map { it.id() }

    @Test
    fun `mixed list content keeps all text in blocks`() {
        val markdown = "- Первый пункт\n  - Вложенный пункт\n\n- Второй пункт"
        val conversion = MarkdownConverter.convert(markdown)
        val model = conversion.model
        val doc = Jsoup.parseBodyFragment(model.htmlBody)
        val marked = doc.select("[data-flow-block]")
        assertEquals(model.blocks.size, marked.size)
        marked.forEachIndexed { index, element ->
            assertEquals(model.blocks[index].text, normalized(element))
        }
        val all = model.blocks.joinToString(" ") { it.text }
        assertTrue(all.contains("Первый пункт"))
        assertTrue(all.contains("Вложенный пункт"))
        assertTrue(all.contains("Второй пункт"))
        assertNotNull(doc.selectFirst("[data-flow-block]"))
    }
}
