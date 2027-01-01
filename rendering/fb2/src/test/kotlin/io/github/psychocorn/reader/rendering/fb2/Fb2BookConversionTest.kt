package io.github.psychocorn.reader.rendering.fb2

import io.github.psychocorn.reader.rendering.webflow.FlowTocEntry
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Fb2BookConversionTest {
    @Test
    fun `small russian book is converted with metadata blocks toc and anchors`() {
        val model = Fb2TestSupport.parse(BOOK)

        assertEquals("Тестовая книга", model.title)
        assertEquals(listOf("Иван Петрович Сидоров", "Лев Толстой"), model.authors)

        val expectedTexts = listOf(
            "Часть первая",
            "Эпиграф курсивом.",
            "Автор эпиграфа",
            "Первый абзац с жирным, курсивом, зачёркнутым, кодом, верхним и нижним.",
            "Подзаголовок",
            "Глава 1",
            "Текст главы со ссылкой на примечание, внешней ссылкой и почтой.",
            "Стихотворение",
            "Строфа-эпиграф",
            "Первая строка",
            "Вторая строка",
            "Поэт",
            "Цитата.",
            "Цитируемый",
            "",
            "Заголовок Значение А Б",
            "",
            "Пробел и неразрывность.",
            "Глава 2",
            "Ещё один абзац.",
            "Примечания",
            "1",
            "Текст примечания.",
        )
        assertEquals("Состав и порядок блоков", expectedTexts, model.blocks.map { it.text })
        Fb2TestSupport.assertBlocksMatchHtml(model)

        // Вложенность секций и дополнительное тело примечаний.
        assertEquals(2, model.toc.size)
        val part = model.toc[0]
        assertEquals("Часть первая", part.title)
        assertEquals("part-1", part.id)
        assertEquals(listOf("Глава 1", "Глава 2"), part.children.map { it.title })
        assertEquals(listOf("chapter-1", "chapter-2"), part.children.map { it.id })
        assertEquals(0, part.blockIndex)
        assertEquals(5, part.children[0].blockIndex)
        assertEquals(18, part.children[1].blockIndex)

        val notes = model.toc[1]
        assertEquals("Примечания", notes.title)
        assertEquals("fb2-body-notes", notes.id)
        assertEquals(20, notes.blockIndex)
        assertEquals(listOf("1"), notes.children.map { it.title })
        assertEquals("note1", notes.children.single().id)
        assertEquals(21, notes.children.single().blockIndex)

        val allEntries = model.toc.flatten()
        assertEquals("id оглавления должны быть непустыми и уникальными", allEntries.size, allEntries.map { it.id }.toSet().size)
        allEntries.forEach { entry ->
            assertTrue(entry.title.isNotBlank())
            assertTrue(entry.id.isNotBlank())
            assertEquals("Цель оглавления должна указывать на свой заголовок", entry.title, model.blocks[entry.blockIndex].text)
            assertEquals(0, entry.charOffset)
        }

        val parsed = Jsoup.parseBodyFragment(model.htmlBody).body()
        assertEquals("h1", parsed.selectFirst("section[data-fb2-body=main] h1.fb2-heading")?.tagName())
        assertEquals(
            listOf("Глава 1", "Глава 2", "1"),
            parsed.select("h2.fb2-heading").map { it.text() },
        )
        assertEquals(listOf("Часть первая", "Примечания"), parsed.select("h1").map { it.text() })

        // Контейнеры не помечены как блоки — иначе текст задваивался бы.
        val marked = Fb2TestSupport.marked(model.htmlBody)
        assertTrue(marked.none { it.tagName() in setOf("section", "blockquote") })
        assertTrue(marked.filter { it.tagName() == "div" }.all { it.hasClass("fb2-empty-line") })
        assertEquals(1, marked.count { it.tagName() == "table" })

        // Эпиграф есть и у части, и внутри стихотворения.
        assertEquals(2, parsed.select("blockquote.fb2-epigraph").size)
        assertEquals(1, parsed.select("blockquote.fb2-cite").size)
        assertEquals(1, parsed.select("div.fb2-poem").size)
        assertEquals(1, parsed.select("div.fb2-stanza").size)
        assertEquals(1, parsed.select("div.fb2-empty-line").size)
        assertEquals(1, parsed.select("table.fb2-table").size)
        assertEquals(listOf("Заголовок", "Значение", "А", "Б"), parsed.select("table th, table td").map { it.text() })

        // Встроенные стили FB2 → безопасные HTML-теги.
        assertEquals(listOf("жирным"), parsed.select("strong").map { it.text() })
        assertTrue(parsed.select("em").map { it.text() }.contains("курсивом"))
        assertEquals("зачёркнутым", parsed.select("s").text())
        assertEquals("кодом", parsed.select("code").text())
        assertEquals("верхним", parsed.select("sup").text())
        assertEquals("нижним", parsed.select("sub").text())

        // Внутренняя ссылка ведёт на существующий якорь примечания.
        val internal = checkNotNull(parsed.selectFirst("a[href='#note1']")) { "Нет внутренней ссылки на #note1" }
        assertEquals("примечание", internal.text())
        val target = checkNotNull(parsed.getElementById("note1")) { "Нет якоря note1" }
        assertEquals("section", target.tagName())
        assertTrue(target.text().contains("Текст примечания."))

        val external = checkNotNull(parsed.selectFirst("a[href='https://example.org/book']")) { "Нет внешней ссылки" }
        assertEquals("noopener noreferrer", external.attr("rel"))
        val mail = checkNotNull(parsed.selectFirst("a[href='mailto:reader@example.org']")) { "Нет mailto-ссылки" }
        assertEquals("noopener noreferrer", mail.attr("rel"))
        assertEquals(3, parsed.select("a[href]").size)

        // Встроенное PNG: data-URI с тем же MIME и тем же содержимым.
        val img = checkNotNull(parsed.selectFirst("img")) { "Нет встроенного изображения" }
        assertEquals("data:image/png;base64," + Fb2TestSupport.PNG_BASE64, img.attr("src"))
        assertEquals("Картинка", img.attr("alt"))
        assertEquals("fb2-image", img.className())

        assertTrue(model.options.textScale)
        assertTrue(model.options.theme)
        assertTrue(model.options.fontFamily)
        assertTrue(model.options.lineHeight)
        assertTrue(model.options.margins)
        assertTrue(model.options.selection)
        assertTrue(model.options.internalLinks)
        assertFalse(model.options.search)
    }

    @Test
    fun `document without headings has empty toc and keeps paragraphs`() {
        val model = Fb2TestSupport.parse(
            book(
                body = """
                    <body>
                      <section><p>Первый абзац.</p><p>Второй абзац.</p></section>
                    </body>
                """.trimIndent(),
            ),
        )
        assertTrue(model.toc.isEmpty())
        assertEquals(listOf("Первый абзац.", "Второй абзац."), model.blocks.map { it.text })
        Fb2TestSupport.assertBlocksMatchHtml(model)
    }

    @Test
    fun `empty title is not in toc and empty paragraphs create no blocks`() {
        val model = Fb2TestSupport.parse(
            book(
                body = """
                    <body>
                      <section id="s1">
                        <title><p> </p></title>
                        <p>   </p>
                        <p>Текст.</p>
                      </section>
                    </body>
                """.trimIndent(),
            ),
        )
        assertTrue(model.toc.isEmpty())
        assertEquals(listOf("Текст."), model.blocks.map { it.text })
        Fb2TestSupport.assertBlocksMatchHtml(model)
    }

    @Test
    fun `fb2 without body opens with empty model`() {
        val model = Fb2TestSupport.parse(
            book(body = """<body name="notes"/>"""),
        )
        assertTrue(model.blocks.isEmpty())
        assertTrue(model.toc.isEmpty())
        assertTrue(Fb2TestSupport.marked(model.htmlBody).isEmpty())
    }

    @Test
    fun `duplicate section ids do not produce duplicate html ids`() {
        val model = Fb2TestSupport.parse(
            book(
                body = """
                    <body>
                      <section id="dup"><title><p>Первая</p></title><p>Текст 1.</p></section>
                      <section id="dup"><title><p>Вторая</p></title><p>Текст 2.</p></section>
                    </body>
                """.trimIndent(),
            ),
        )
        val parsed = Jsoup.parseBodyFragment(model.htmlBody).body()
        assertEquals(1, parsed.select("#dup").size)
        assertEquals(listOf("Первая", "Вторая"), model.toc.map { it.title })
        assertTrue(model.toc.all { it.id.isNotBlank() })
        assertEquals(2, model.toc.map { it.id }.toSet().size)
        Fb2TestSupport.assertBlocksMatchHtml(model)
    }

    @Test
    fun `poem stanza and epigraph become leaf blocks`() {
        val model = Fb2TestSupport.parse(
            book(
                body = """
                    <body>
                      <section>
                        <epigraph><p>Эпиграф.</p><text-author>Автор</text-author></epigraph>
                        <poem>
                          <title><p>Название</p></title>
                          <stanza><v>Раз</v><v>Два</v></stanza>
                          <stanza><v>Три</v></stanza>
                        </poem>
                      </section>
                    </body>
                """.trimIndent(),
            ),
        )
        assertEquals(listOf("Эпиграф.", "Автор", "Название", "Раз", "Два", "Три"), model.blocks.map { it.text })
        assertTrue(model.toc.isEmpty())
        Fb2TestSupport.assertBlocksMatchHtml(model)
    }

    // XML-декларация обязана начинаться с первого символа, поэтому тело
    // подставляется в уже готовый заголовок, а не в общий trimIndent-шаблон.
    private fun book(body: String): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
        append("<FictionBook xmlns=\"http://www.gribuser.ru/xml/fictionbook/2.0\" xmlns:l=\"http://www.w3.org/1999/xlink\">\n")
        append("  <description><title-info><book-title>Книга</book-title></title-info></description>\n")
        append(body.trim()).append('\n')
        append("</FictionBook>")
    }

    private fun List<FlowTocEntry>.flatten(): List<FlowTocEntry> =
        flatMap { listOf(it) + it.children.flatten() }

    private companion object {
        val BOOK = """
            <?xml version="1.0" encoding="utf-8"?>
            <!DOCTYPE FictionBook PUBLIC "-//NLM//DTD FictionBook 2.0//EN" "http://www.niso.org/schemas/fictionbook/fictionbook20.dtd">
            <FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0" xmlns:l="http://www.w3.org/1999/xlink">
              <description>
                <title-info>
                  <genre>sf</genre>
                  <author><first-name>Иван</first-name><middle-name>Петрович</middle-name><last-name>Сидоров</last-name></author>
                  <author><first-name>Лев</first-name><last-name>Толстой</last-name></author>
                  <book-title>Тестовая книга</book-title>
                  <lang>ru</lang>
                </title-info>
                <document-info><author><nickname>Не автор</nickname></author></document-info>
              </description>
              <body>
                <section id="part-1">
                  <title><p>Часть первая</p></title>
                  <epigraph>
                    <p>Эпиграф <emphasis>курсивом</emphasis>.</p>
                    <text-author>Автор эпиграфа</text-author>
                  </epigraph>
                  <p id="p1">Первый абзац с <strong>жирным</strong>, <emphasis>курсивом</emphasis>, <strikethrough>зачёркнутым</strikethrough>, <code>кодом</code>, <sup>верхним</sup> и <sub>нижним</sub>.</p>
                  <subtitle>Подзаголовок</subtitle>
                  <section id="chapter-1">
                    <title><p>Глава 1</p></title>
                    <p>Текст главы со ссылкой на <a l:href="#note1" type="note">примечание</a>, <a l:href="https://example.org/book">внешней ссылкой</a> и <a l:href="mailto:reader@example.org">почтой</a>.</p>
                    <poem>
                      <title><p>Стихотворение</p></title>
                      <epigraph><p>Строфа-эпиграф</p></epigraph>
                      <stanza>
                        <v>Первая строка</v>
                        <v>Вторая строка</v>
                      </stanza>
                      <text-author>Поэт</text-author>
                    </poem>
                    <cite><p>Цитата.</p><text-author>Цитируемый</text-author></cite>
                    <empty-line/>
                    <table>
                      <tr><th>Заголовок</th><th>Значение</th></tr>
                      <tr><td>А</td><td>Б</td></tr>
                    </table>
                    <image l:href="#pic1" alt="Картинка"/>
                    <p>Пробел&#160;и&#160;неразрывность.</p>
                  </section>
                  <section id="chapter-2">
                    <title><p>Глава 2</p></title>
                    <p>Ещё один абзац.</p>
                  </section>
                </section>
              </body>
              <body name="notes">
                <section id="note1">
                  <title><p>1</p></title>
                  <p>Текст примечания.</p>
                </section>
              </body>
              <binary id="pic1" content-type="image/png">${Fb2TestSupport.PNG_BASE64}</binary>
            </FictionBook>
        """.trimIndent()
    }
}
