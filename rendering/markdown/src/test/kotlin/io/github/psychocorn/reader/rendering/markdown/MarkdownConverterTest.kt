package io.github.psychocorn.reader.rendering.markdown

import io.github.psychocorn.reader.rendering.webflow.FlowEnhancement
import java.net.URLDecoder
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

            [плохая](javascript:alert(1)) [данные](data:text/html,evil)
            [скрипт](vbscript:msgbox(1)) [блоб](blob:https://evil.example/id)
            [файл](file:///etc/passwd) [контент](content://io.github.psychocorn.reader.documents/files/book.pdf)
            [относительная](chapters/next.docx) [хорошая](https://example.org/a) [якорь](#anchor)
            [protocol-relative](//evil.example/x)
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
        assertEquals(
            listOf(
                "file:///etc/passwd",
                "content://io.github.psychocorn.reader.documents/files/book.pdf",
                "chapters/next.docx",
                "https://example.org/a",
                "#anchor",
            ),
            hrefs,
        )
        assertFalse(
            hrefs.any {
                it.startsWith("javascript:", true) ||
                    it.startsWith("data:", true) ||
                    it.startsWith("vbscript:", true) ||
                    it.startsWith("blob:", true) ||
                    it.startsWith("//")
            },
        )
        assertFalse(model.htmlBody.contains("evil.example", ignoreCase = true))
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
    fun `local relative file and content links survive while active schemes do not`() {
        val markdown = """
            [вложенный](chapters/next.docx?download=1#page=2)
            [родитель](../notes/file.pdf)
            [текущий](./book.fb2)
            [имя](имя.docx)
            [кодированный](path/with%20space/file%20name.pdf?x=1#frag)
            [файл](file:///sdcard/Download/reader-samples/notes.txt)
            [контент](content://io.github.psychocorn.reader.documents/files/book.pdf)
            [js](javascript:alert(1))
            [data](data:text/html,evil)
            [vb](vbscript:msgbox(1))
            [blob](blob:https://evil.example/id)
            [intent](intent:#Intent;scheme=evil;end)
            [protocol-relative](//evil.example/x)
        """.trimIndent()
        val conversion = MarkdownConverter.convert(markdown)
        val doc = Jsoup.parseBodyFragment(conversion.model.htmlBody)
        val hrefs = doc.select("a[href]").map { it.attr("href") }

        assertEquals(
            listOf(
                "chapters/next.docx?download=1#page=2",
                "../notes/file.pdf",
                "./book.fb2",
                "имя.docx",
                "path/with space/file name.pdf?x=1#frag",
                "file:///sdcard/Download/reader-samples/notes.txt",
                "content://io.github.psychocorn.reader.documents/files/book.pdf",
            ),
            hrefs.map { URLDecoder.decode(it, "UTF-8") },
        )
        assertEquals(
            "path/with%20space/file%20name.pdf?x=1#frag",
            hrefs[4],
        )
        assertFalse(doc.text().contains("javascript:", ignoreCase = true))
        assertFalse(conversion.model.htmlBody.contains("evil.example", ignoreCase = true))
    }

    @Test
    fun `headings get github style slugs and internal href targets heading`() {
        val markdown = """
            # Тестовый Markdown-документ

            [к началу](#тестовый-markdown-документ)

            ## Привет, мир! (2026)

            ### snake_case и дефис
        """.trimIndent()
        val conversion = MarkdownConverter.convert(markdown)
        val model = conversion.model
        val doc = Jsoup.parseBodyFragment(model.htmlBody)

        assertEquals(
            listOf(
                "тестовый-markdown-документ",
                "привет-мир-2026",
                "snake_case-и-дефис",
            ),
            docIds(conversion),
        )
        val flat = mutableListOf<io.github.psychocorn.reader.rendering.webflow.FlowTocEntry>()
        fun visit(entries: List<io.github.psychocorn.reader.rendering.webflow.FlowTocEntry>) {
            entries.forEach { flat.add(it); visit(it.children) }
        }
        visit(model.toc)
        assertEquals(docIds(conversion), flat.map { it.id })

        val href = doc.selectFirst("a[href^=#]")!!.attr("href")
        val fragment = URLDecoder.decode(href.removePrefix("#"), "UTF-8")
        assertEquals("тестовый-markdown-документ", fragment)
        assertEquals(fragment, doc.selectFirst("h1")!!.id())
    }

    @Test
    fun `empty slug only gets md-heading fallback while duplicates get suffix ids`() {
        val fallback = MarkdownConverter.convert("# !!!\n\n# ???\n\n# A")
        assertEquals(listOf("md-heading-1", "md-heading-2", "a"), docIds(fallback))

        val collisions = MarkdownConverter.convert("# A\n\n# A\n\n# A-1\n\n# A")
        assertEquals(listOf("a", "a-1", "a-1-1", "a-2"), docIds(collisions))

        val blockCollision = MarkdownConverter.convert("# md-block-1\n\nТекст")
        val ids = Jsoup.parseBodyFragment(blockCollision.model.htmlBody)
            .select("[id]")
            .map { it.id() }
        assertEquals(ids.size, ids.toSet().size)
        assertTrue("md-block-1" in ids)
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
        assertEquals(listOf("a", "a-1", "a-2"), ids)
        val flat = mutableListOf<io.github.psychocorn.reader.rendering.webflow.FlowTocEntry>()
        fun visit(entries: List<io.github.psychocorn.reader.rendering.webflow.FlowTocEntry>) {
            entries.forEach { flat.add(it); visit(it.children) }
        }
        visit(model.toc)
        assertEquals(listOf("A", "A", "A"), flat.map { it.title })
        assertEquals(flat.size, ids.size)
        assertEquals(ids, flat.map { it.id })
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
