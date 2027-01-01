package io.github.psychocorn.reader.rendering.txt

import io.github.psychocorn.reader.rendering.webflow.FlowContentKind
import io.github.psychocorn.reader.rendering.webflow.FlowOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TxtDocumentModelBuilderTest {
    private val expectedOptions = FlowOptions(
        textScale = true,
        theme = true,
        fontFamily = true,
        lineHeight = true,
        margins = true,
        selection = true,
        search = false,
        internalLinks = false,
        stepChars = 900,
    )

    @Test
    fun `model declares html flow without toc title or authors`() {
        val model = TxtTestSupport.buildModel("Первый абзац.\n\nВторой абзац.")

        assertEquals(FlowContentKind.HTML, model.kind)
        assertTrue(model.toc.isEmpty())
        assertNull(model.title)
        assertTrue(model.authors.isEmpty())
        assertEquals(expectedOptions, model.options)
        assertEquals(expectedOptions, TxtDocumentModelBuilder.OPTIONS)
        assertEquals(listOf("txt-block-0", "txt-block-1"), model.blocks.map { it.id })
        assertEquals(listOf(0, 1), TxtTestSupport.blockIndices(model.htmlBody))
    }

    @Test
    fun `paragraphs are separated by blank lines including whitespace only lines`() {
        val model = TxtTestSupport.buildModel(
            "Первый абзац.\nС продолжением.\n\n   \n\t\nВторой абзац.\n\n\nТретий.",
        )

        assertEquals(
            listOf("Первый абзац. С продолжением.", "Второй абзац.", "Третий."),
            model.blocks.map { it.text },
        )
        assertEquals(
            listOf(
                "Первый абзац.<br> С продолжением.",
                "Второй абзац.",
                "Третий.",
            ),
            TxtTestSupport.blockInnerHtml(model.htmlBody),
        )
    }

    @Test
    fun `single newlines inside paragraph become br and spaces are normalized`() {
        val model = TxtTestSupport.buildModel("Первая   строка\n\tвторая  строка  ")

        val block = model.blocks.single()
        assertEquals("Первая строка вторая строка", block.text)
        assertEquals("Первая строка<br> вторая строка", TxtTestSupport.blockInnerHtml(model.htmlBody).single())
        assertEquals(block.text, TxtTestSupport.renderedText(TxtTestSupport.blockInnerHtml(model.htmlBody).single()))
        assertEquals("Первая строка", TxtTestSupport.buildModel("Первая\u00A0строка").blocks.single().text)
    }

    @Test
    fun `empty file produces one empty block and empty paragraph`() {
        val model = TxtTestSupport.buildModel("")

        assertEquals(1, model.blocks.size)
        assertEquals("txt-block-0", model.blocks.single().id)
        assertEquals("", model.blocks.single().text)
        assertEquals("""<p data-flow-block="0"></p>""", model.htmlBody)
    }

    @Test
    fun `whitespace and newlines only file also produces one empty block`() {
        val model = TxtTestSupport.buildModel("\n\n   \n\t\n")

        assertEquals(1, model.blocks.size)
        assertEquals("", model.blocks.single().text)
        assertEquals("""<p data-flow-block="0"></p>""", model.htmlBody)
    }

    @Test
    fun `long solid text is split into bounded chunks without losing characters`() {
        val text = "абвгд".repeat(1000)
        val model = TxtTestSupport.buildModel(text)

        val sizes = model.blocks.map { it.text.length }
        assertEquals(listOf(1200, 1200, 1200, 1200, 200), sizes)
        assertEquals(text, model.blocks.joinToString("") { it.text })
        model.blocks.forEach { assertTrue(it.text.length <= TxtDocumentModelBuilder.MAX_BLOCK_CHARS) }
        assertBlockHtmlMatchesText(model)
    }

    @Test
    fun `hard cut does not split a surrogate pair`() {
        val text = "а" + "😀".repeat(700)
        val model = TxtTestSupport.buildModel(text)

        val sizes = model.blocks.map { it.text.length }
        assertEquals(listOf(1199, 202), sizes)
        assertEquals(text, model.blocks.joinToString("") { it.text })
        model.blocks.forEach { block ->
            assertFalse("Порция не должна заканчиваться старшим суррогатом", block.text.last().isHighSurrogate())
            assertFalse("Порция не должна начинаться с младшего суррогата", block.text.first().isLowSurrogate())
        }
        assertBlockHtmlMatchesText(model)
    }

    @Test
    fun `long paragraph prefers sentence boundary within target range`() {
        val text = "А".repeat(848) + ". " + "слово ".repeat(300)
        val model = TxtTestSupport.buildModel(text)

        val sizes = model.blocks.map { it.text.length }
        assertEquals(listOf(849, 1199, 599), sizes)
        assertEquals("А".repeat(848) + ".", model.blocks.first().text)
        assertTrue(model.blocks[1].text.endsWith("слово"))
        assertTrue(model.blocks.first().text.endsWith("."))
        assertTrue(model.blocks.dropLast(1).all { it.text.length in 800..1200 })
        assertEquals(text.trim(), model.blocks.joinToString(" ") { it.text })
        assertBlockHtmlMatchesText(model)
    }

    @Test
    fun `long paragraph without sentence punctuation splits at word boundaries`() {
        val text = "слово ".repeat(600)
        val model = TxtTestSupport.buildModel(text)

        assertEquals(listOf(1199, 1199, 1199), model.blocks.map { it.text.length })
        model.blocks.forEach { block ->
            assertTrue(block.text.split(" ").all { it == "слово" })
        }
        assertEquals(text.trim(), model.blocks.joinToString(" ") { it.text })
        assertBlockHtmlMatchesText(model)
    }

    @Test
    fun `long multi line paragraph keeps br inside chunks and matches block text`() {
        val lines = List(400) { "строка номер $it" }
        val text = lines.joinToString("\n")
        val model = TxtTestSupport.buildModel(text)

        assertTrue(model.blocks.size >= 3)
        assertTrue(model.blocks.any { it.text.length in 800..1200 })
        assertEquals(lines.joinToString(" "), model.blocks.joinToString(" ") { it.text })
        assertTrue(model.htmlBody.contains("<br> "))
        model.blocks.forEach { assertFalse(it.text.contains('\n')) }
        assertBlockHtmlMatchesText(model)
    }

    @Test
    fun `html special characters are escaped and no active markup survives`() {
        val raw = """<script>alert("x&y")</script> & 'quote' > <img src=x onerror=alert(1)>"""
        val model = TxtTestSupport.buildModel(raw)

        val block = model.blocks.single()
        assertEquals(raw, block.text)
        val inner = TxtTestSupport.blockInnerHtml(model.htmlBody).single()
        assertEquals(
            "&lt;script&gt;alert(&quot;x&amp;y&quot;)&lt;/script&gt; &amp; &#39;quote&#39; &gt; " +
                "&lt;img src=x onerror=alert(1)&gt;",
            inner,
        )
        assertFalse(model.htmlBody.contains("<script"))
        assertFalse(model.htmlBody.contains("<img"))
        assertFalse(inner.contains('"'))
        assertFalse(inner.contains('\''))
        TxtTestSupport.assertOnlyGeneratedTags(model.htmlBody)
        assertEquals(raw, TxtTestSupport.renderedText(inner))
    }

    @Test
    fun `quotes in text cannot break out of generated paragraph attributes`() {
        val raw = "\" onmouseover=\"alert(1)\" data-x='y'"
        val model = TxtTestSupport.buildModel(raw)

        TxtTestSupport.assertOnlyGeneratedTags(model.htmlBody)
        assertEquals(
            listOf("""<p data-flow-block="0">"""),
            Regex("""<p [^>]*>""").findAll(model.htmlBody).map { it.value }.toList(),
        )
        assertEquals(raw, model.blocks.single().text)
        assertEquals(raw, TxtTestSupport.renderedText(TxtTestSupport.blockInnerHtml(model.htmlBody).single()))
    }

    @Test
    fun `mixed document keeps texts and html in sync for every block`() {
        val text = buildString {
            append("Заголовок & <разметка>.\n\n")
            append("Строка один\nстрока два\n\n")
            append("Очень длинный абзац без пустых строк. ".repeat(90))
        }
        val model = TxtTestSupport.buildModel(text)

        assertTrue(model.blocks.size >= 4)
        assertBlockHtmlMatchesText(model)
        TxtTestSupport.assertOnlyGeneratedTags(model.htmlBody)
        assertEquals(model.blocks.indices.toList(), TxtTestSupport.blockIndices(model.htmlBody))
        model.blocks.forEach { block ->
            assertEquals(block.text, block.text.trim())
            assertFalse(block.text.contains("  "))
            assertFalse(block.text.contains('\n'))
            assertFalse(block.text.contains('\t'))
        }
    }

    @Test
    fun `short paragraph is not split even when only a few sentences`() {
        val model = TxtTestSupport.buildModel("Первое. Второе. Третье.")

        assertEquals(listOf("Первое. Второе. Третье."), model.blocks.map { it.text })
    }

    private fun assertBlockHtmlMatchesText(model: io.github.psychocorn.reader.rendering.webflow.FlowDocumentModel) {
        val inner = TxtTestSupport.blockInnerHtml(model.htmlBody)
        assertEquals(model.blocks.size, inner.size)
        model.blocks.forEachIndexed { index, block ->
            assertEquals(
                "Текст блока $index должен совпадать с текстом, который увидит webflow.js",
                block.text,
                TxtTestSupport.renderedText(inner[index]),
            )
        }
    }
}
