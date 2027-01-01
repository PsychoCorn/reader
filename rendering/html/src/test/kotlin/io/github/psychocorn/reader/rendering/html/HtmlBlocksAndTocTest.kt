package io.github.psychocorn.reader.rendering.html

import io.github.psychocorn.reader.rendering.webflow.FlowBlock
import io.github.psychocorn.reader.rendering.webflow.FlowTocEntry
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HtmlBlocksAndTocTest {
    @Test
    fun `blocks are marked in document order and match normalized texts`() {
        val html = """
            <h1>Заголовок</h1>
            <p>Первый абзац.</p>
            <ul><li>Пункт один</li><li>Пункт два</li></ul>
            <blockquote>Цитата</blockquote>
            <pre><code>код</code></pre>
            <table><tr><td>Ячейка 1</td><td>Ячейка 2</td></tr></table>
            <h2>Подзаголовок</h2>
            <p>Последний абзац.</p>
        """.trimIndent()
        val model = HtmlSanitizer.sanitize(html)
        assertEquals(
            listOf(
                "Заголовок",
                "Первый абзац.",
                "Пункт один",
                "Пункт два",
                "Цитата",
                "код",
                // Как textContent в DOM: между соседними td нет текстового узла, поэтому нет пробела.
                "Ячейка 1Ячейка 2",
                "Подзаголовок",
                "Последний абзац.",
            ),
            model.blocks.map { it.text },
        )

        val doc = Jsoup.parseBodyFragment(model.htmlBody)
        val marked = doc.select("[data-flow-block]")
        assertEquals(model.blocks.size, marked.size)
        assertEquals((0 until model.blocks.size).toList(), marked.map { it.attr("data-flow-block").toInt() })
        marked.forEachIndexed { index, element ->
            assertEquals(index.toString(), element.attr("data-flow-block"))
            assertEquals(
                "Текст блока $index должен совпадать с нормализованным textContent элемента",
                model.blocks[index].text,
                domText(element),
            )
        }

        // Только листовые блоки: родительские контейнеры и ячейки таблицы не помечены.
        assertFalse(doc.selectFirst("ul")!!.hasAttr("data-flow-block"))
        assertTrue(doc.select("table [data-flow-block]").isEmpty())
        assertTrue(doc.select("table").single().hasAttr("data-flow-block"))
        assertTrue(doc.select("ul [data-flow-block]").size == 2)
        assertTrue(doc.select("ul [data-flow-block]").all { it.normalName() == "li" })
        assertEquals(1, doc.select("blockquote[data-flow-block]").size)
        assertEquals(1, doc.select("pre[data-flow-block]").size)

        val firstHeading = doc.selectFirst("h1")!!
        assertTrue(firstHeading.id().isNotBlank())
        assertEquals(firstHeading.id(), model.blocks[0].id)
        assertEquals("block-1", model.blocks[1].id)
    }

    @Test
    fun `toc nests headings by levels and points to heading blocks`() {
        val html = """
            <h1>Часть первая</h1>
            <p>Текст.</p>
            <h2 id="chapter-1">Глава <em>первая</em></h2>
            <h3>Раздел</h3>
            <h2>Глава вторая</h2>
            <h1>Часть вторая</h1>
            <h3>Без родителя</h3>
            <h4></h4>
            <h2>   </h2>
        """.trimIndent()
        val model = HtmlSanitizer.sanitize(html)
        val toc = model.toc

        assertEquals(listOf("Часть первая", "Часть вторая"), toc.map { it.title })
        assertEquals(2, toc.size)
        assertEquals(listOf("Глава первая", "Глава вторая"), toc[0].children.map { it.title })
        assertEquals("Раздел", toc[0].children[0].children.single().title)
        assertTrue(toc[0].children[1].children.isEmpty())
        assertEquals("Без родителя", toc[1].children.single().title)
        assertTrue(toc[1].children.single().children.isEmpty())

        val allEntries = flatten(toc)
        assertEquals(6, allEntries.size)
        val allIds = allEntries.map { it.id }
        assertTrue(allIds.all { it.isNotBlank() })
        assertEquals("id записей оглавления должны быть уникальны", allIds.size, allIds.toSet().size)
        assertEquals("chapter-1", toc[0].children[0].id)
        assertTrue(allEntries.all { it.charOffset == 0 })
        assertTrue(allEntries.all { it.title.isNotBlank() })

        val doc = Jsoup.parseBodyFragment(model.htmlBody)
        val marked = doc.select("[data-flow-block]")
        for (entry in allEntries) {
            val element = marked.single { it.attr("data-flow-block") == entry.blockIndex.toString() }
            assertTrue("Цель оглавления должна быть заголовком", element.normalName() in HEADINGS)
            assertEquals(entry.title, model.blocks[entry.blockIndex].text)
            assertEquals(entry.id, element.id())
        }
        assertEquals(
            FlowBlock("chapter-1", "Глава первая"),
            model.blocks[toc[0].children[0].blockIndex],
        )

        val domIds = doc.allElements.mapNotNull { element -> element.id().takeIf { it.isNotEmpty() } }
        assertEquals("id в DOM должны быть уникальны", domIds.size, domIds.toSet().size)

        // Заголовок с пустым текстом не становится целью оглавления, но остаётся блоком.
        assertTrue(model.blocks.any { it.text.isEmpty() })
    }

    @Test
    fun `duplicate and unsafe ids are made unique and links keep existing targets`() {
        val html = """
            <div id="chapter"><h2 id="same">Первый</h2><p>Текст</p></div>
            <p id="same"><a href="#chapter">К главе</a></p>
            <h2 id="same">Второй</h2>
            <p id="bad id">Абзац</p>
            <h2 id="   ">Третий</h2>
        """.trimIndent()
        val model = HtmlSanitizer.sanitize(html)
        val doc = Jsoup.parseBodyFragment(model.htmlBody)

        val ids = doc.allElements.mapNotNull { element -> element.id().takeIf { it.isNotEmpty() } }
        assertEquals("Все id должны быть уникальны", ids.size, ids.toSet().size)
        assertTrue(ids.all { it.isNotBlank() && !it.contains(' ') })
        assertEquals("chapter", doc.selectFirst("div")!!.id())
        // Первый «same» остаётся у первого h2, следующий свободный суффикс
        // достаётся абзацу с тем же id, а второй h2 получает «same-3».
        assertEquals(listOf("same", "same-3", "section-1"), doc.select("h2").map { it.id() })
        assertEquals(listOf("same", "same-3", "section-1"), flatten(model.toc).map { it.id })

        val targetByLink = doc.selectFirst("a[href]")!!
        assertEquals("#chapter", targetByLink.attr("href"))
        assertNotNull(doc.getElementById("chapter"))
        assertEquals("bad-id", doc.select("p").last()!!.id())
        assertEquals("Третий", doc.select("h2").last()!!.text())
        assertTrue(model.toc.any { it.title == "Третий" && it.id.isNotBlank() })
    }

    @Test
    fun `mixed content in containers is wrapped and no text is lost`() {
        val html = """
            <div>Начало <strong>жирного</strong> текста<p>Отдельный абзац</p>Хвост <a href="#intro">ссылки</a></div>
            <ul><li>Текст пункта<ul><li>Вложенный пункт</li></ul></li></ul>
            <blockquote>Простая цитата</blockquote>
            <blockquote><p>Цитата абзацем</p></blockquote>
            <section><span>Текст в span</span></section>
            <div id="intro">Цель ссылки</div>
        """.trimIndent()
        val model = HtmlSanitizer.sanitize(html)
        assertEquals(
            listOf(
                "Начало жирного текста",
                "Отдельный абзац",
                "Хвост ссылки",
                "Текст пункта",
                "Вложенный пункт",
                "Простая цитата",
                "Цитата абзацем",
                "Текст в span",
                "Цель ссылки",
            ),
            model.blocks.map { it.text },
        )

        val doc = Jsoup.parseBodyFragment(model.htmlBody)
        val marked = doc.select("[data-flow-block]")
        assertEquals(model.blocks.size, marked.size)
        assertEquals(model.blocks.map { it.text }, marked.map { domText(it) })

        // Обёртки-контейнеры не помечены, текст из них вынесен в p.
        assertTrue(doc.select("div[data-flow-block]").isEmpty())
        assertTrue(doc.select("section[data-flow-block]").isEmpty())
        assertTrue(doc.select("ul[data-flow-block]").isEmpty())
        assertTrue(doc.select("blockquote[data-flow-block]").size == 1)
        assertTrue(doc.select("li[data-flow-block]").size == 1)
        assertEquals("Вложенный пункт", doc.select("li[data-flow-block]").single().text())

        val first = marked.first()!!
        assertEquals("p", first.normalName())
        assertTrue(first.html().contains("<strong>жирного</strong>"))
        val firstContainer = first.parent()!!
        assertEquals("div", firstContainer.normalName())
        assertEquals(3, firstContainer.children().count { it.normalName() == "p" && it.hasAttr("data-flow-block") })
        val nestedList = doc.selectFirst("ul ul")!!
        assertNotNull(nestedList)
        assertEquals("intro", doc.getElementById("intro")!!.id())
        assertEquals("#intro", doc.selectFirst("a[href]")!!.attr("href"))
    }

    @Test
    fun `script and style text never reaches blocks`() {
        val html = """
            <html><head><title>Т</title><style>.hidden-from-style{}</style></head>
            <body>
              <script>var hiddenFromScript = 1;</script>
              <p>Видимый текст</p>
              <style>.hidden-from-body-style{}</style>
              <script>hiddenFromScriptTwo()</script>
              <h2>Заголовок</h2>
            </body></html>
        """.trimIndent()
        val model = HtmlSanitizer.sanitize(html)
        assertEquals(listOf("Видимый текст", "Заголовок"), model.blocks.map { it.text })
        assertFalse(model.htmlBody.contains("hiddenFrom", ignoreCase = true))
        assertFalse(model.htmlBody.contains("<script", ignoreCase = true))
        assertFalse(model.htmlBody.contains("<style", ignoreCase = true))
        assertEquals(listOf("Заголовок"), model.toc.map { it.title })
    }

    @Test
    fun `br does not add a space to block text so it matches DOM textContent`() {
        val model = HtmlSanitizer.sanitize("<p>Первая<br>вторая</p>")
        assertEquals(listOf("Перваявторая"), model.blocks.map { it.text })
        assertTrue(model.htmlBody.contains("<br>"))
    }

    private fun flatten(entries: List<FlowTocEntry>): List<FlowTocEntry> =
        entries.flatMap { listOf(it) + flatten(it.children) }

    /** Тот же алгоритм, что использует webflow.js: normalize(el.textContent). */
    private fun domText(element: Element): String {
        val builder = StringBuilder()
        fun visit(node: org.jsoup.nodes.Node) {
            when (node) {
                is org.jsoup.nodes.TextNode -> builder.append(node.wholeText)
                is Element -> for (child in node.childNodes()) visit(child)
            }
        }
        visit(element)
        return builder.toString()
            .replace(Regex("[\\s\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF]+"), " ")
            .trim()
    }

    private companion object {
        val HEADINGS = setOf("h1", "h2", "h3", "h4", "h5", "h6")
    }
}
