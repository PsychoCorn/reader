package io.github.psychocorn.reader.rendering.html

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HtmlSanitizerTest {
    private val richHtml = """
        <!DOCTYPE html>
        <html>
        <head>
          <title>  Заголовок   документа </title>
          <meta name="author" content="Иван Петров">
          <meta name="author" content="  Пётр   Сидоров ">
          <meta name="author" content="Иван Петров">
          <meta name="description" content="не автор">
          <meta charset="utf-8">
          <link rel="stylesheet" href="https://evil.example/x.css">
          <base href="https://evil.example/">
          <style>body { background: url(https://evil.example/x.png) }</style>
          <script>window.evil = "script-head-marker";</script>
        </head>
        <body onload="alert('onload')" class="page" style="color:red">
          <h1 id="intro" class="title" style="color:red" onclick="alert(1)">Введение</h1>
          <p title="подсказка">Первый абзац с <strong>важным</strong> текстом и <a href="https://example.com/doc">внешней ссылкой</a>.</p>
          <p><a href="#intro">К началу</a> · <a href="mailto:reader@example.com">Почта</a> · <a href="http://example.org/page">HTTP</a></p>
          <p><a href="javascript:alert('x')" onclick="alert(2)">js-ссылка</a> <a href="data:text/html,evil">data-ссылка</a> <a href="file:///etc/passwd">file-ссылка</a> <a href="/relative">относительная</a></p>
          <p><img src="https://evil.example/tracker.png" alt="внешняя" onerror="alert(3)"><img src="data:image/png;base64,iVBORw0KGgo=" alt="встроенная"></p>
          <ul><li>Первый пункт</li><li>Второй пункт</li></ul>
          <table><thead><tr><th>Ключ</th><th>Значение</th></tr></thead><tbody><tr><td>А</td><td>1</td></tr></tbody></table>
          <blockquote>Цитата</blockquote>
          <pre><code>val x = 1 &lt; 2</code></pre>
          <form action="https://evil.example/post"><input name="q" value="x"><button>Отправить</button><select><option>1</option></select><textarea>текст</textarea></form>
          <iframe src="https://evil.example/frame" srcdoc="<script>alert(4)</script>">iframe-fallback</iframe>
          <object data="https://evil.example/obj">object-fallback</object>
          <embed src="https://evil.example/embed">
          <svg onload="alert(5)"><script>alert(6)</script><circle r="1"/></svg>
          <math><mtext>math-marker</mtext></math>
          <video src="https://evil.example/v.mp4"><source src="https://evil.example/s.mp4"></video>
          <audio src="https://evil.example/a.mp3"></audio>
          <canvas>canvas-fallback</canvas>
          <template><p>template-marker</p></template>
          <noscript><p>noscript-marker</p></noscript>
          <script>window.evil2 = "script-body-marker";</script>
          <style>.x { background: url(https://evil.example/y.png) }</style>
        </body>
        </html>
    """.trimIndent()

    @Test
    fun `dangerous markup is removed and safe content is preserved`() {
        val model = HtmlSanitizer.sanitize(richHtml, "fallback.html")

        assertEquals("Заголовок документа", model.title)
        assertEquals(listOf("Иван Петров", "Пётр Сидоров"), model.authors)
        val body = model.htmlBody

        val forbidden = listOf(
            "<script", "<style", "onload", "onclick", "onerror", "style=", "class=",
            "<iframe", "<form", "<input", "<button", "<select", "<textarea", "<option",
            "<object", "<embed", "<svg", "<math", "<video", "<audio", "<canvas",
            "<template", "<noscript", "<meta", "<link", "<base",
            "javascript:", "data:text/html", "evil.example",
            "script-head-marker", "script-body-marker", "iframe-fallback", "object-fallback",
            "math-marker", "template-marker", "noscript-marker", "canvas-fallback",
        )
        for (marker in forbidden) {
            assertFalse("В очищенном HTML не должно быть «$marker»:\n$body", body.contains(marker, ignoreCase = true))
        }
        for (block in model.blocks) {
            assertFalse(block.text.contains("script-", ignoreCase = true))
            assertFalse(block.text.contains("marker", ignoreCase = true))
        }

        val parsed = Jsoup.parseBodyFragment(body)
        val heading = parsed.selectFirst("h1")
        assertNotNull(heading)
        assertEquals("intro", heading!!.id())
        assertEquals("Введение", heading.text())
        assertEquals("0", heading.attr("data-flow-block"))
        assertFalse(heading.hasAttr("style"))
        assertFalse(heading.hasAttr("class"))
        assertFalse(heading.hasAttr("onclick"))

        assertEquals(2, parsed.select("ul > li").size)
        assertEquals(listOf("Первый пункт", "Второй пункт"), parsed.select("ul > li").map { it.text() })
        assertEquals(listOf("Ключ", "Значение", "А", "1"), parsed.select("table th, table td").map { it.text() })
        assertNotNull(parsed.selectFirst("blockquote"))
        assertNotNull(parsed.selectFirst("pre > code"))
        assertTrue(parsed.selectFirst("blockquote")!!.text() == "Цитата")

        val links = parsed.select("a[href]").map { it.attr("href") }
        assertEquals(
            listOf(
                "https://example.com/doc",
                "#intro",
                "mailto:reader@example.com",
                "http://example.org/page",
                "file:///etc/passwd",
                "/relative",
            ),
            links,
        )
        assertTrue(parsed.select("a").all { it.hasAttr("href") })

        val images = parsed.select("img")
        assertEquals(1, images.size)
        assertEquals("data:image/png;base64,iVBORw0KGgo=", images.single().attr("src"))
        assertEquals("встроенная", images.single().attr("alt"))
        assertFalse(images.single().hasAttr("onerror"))

        assertTrue(model.blocks.any { it.text.contains("Первый абзац с важным текстом") })
        assertEquals("intro", model.blocks.first().id)
        assertEquals("Введение", model.blocks.first().text)
    }

    @Test
    fun `title falls back to display name and missing authors stay empty`() {
        assertEquals("file.html", HtmlSanitizer.sanitize("<p>Текст</p>", "file.html").title)
        assertEquals(
            "file.html",
            HtmlSanitizer.sanitize(
                "<html><head><title>   </title></head><body><p>Текст</p></body></html>",
                "file.html",
            ).title,
        )
        assertNull(HtmlSanitizer.sanitize("<p>Текст</p>", "   ").title)
        assertTrue(HtmlSanitizer.sanitize("<p>Текст</p>", "file.html").authors.isEmpty())

        val decoded = HtmlSanitizer.sanitize("<title>Заголовок &amp; подзаголовок</title><p>x</p>")
        assertEquals("Заголовок & подзаголовок", decoded.title)
    }

    @Test
    fun `fragment web mail file content and relative links survive`() {
        val html = """
            <p>
              <a href="#ok">1</a>
              <a href="https://ok.example/a?b=1#c">2</a>
              <a href="HTTP://OK.EXAMPLE/x">3</a>
              <a href="mailto:a@b.c">4</a>
              <a href="file:///sdcard/Download/book.fb2">5</a>
              <a href="content://reader.example/files/book.pdf">6</a>
              <a href="chapters/next.docx?download=1#page=2">7</a>
              <a href="../notes/file.pdf">8</a>
              <a href="./book.fb2">9</a>
              <a href="name.docx">10</a>
              <a href="path/with%20space/file.pdf?x=1#frag">11</a>
              <a href="//evil.example/x">12</a>
              <a href="javascript:alert(1)">13</a>
              <a href="java&#10;script:alert(1)">14</a>
              <a href="java&#9;script:alert(1)">15</a>
              <a href="data:text/html,evil">16</a>
              <a href="vbscript:msgbox(1)">17</a>
              <a href="blob:https://evil.example/id">18</a>
              <a href="intent:#Intent;scheme=evil;end">19</a>
              <a href="https://">20</a>
              <a href="https://ok.example/a b">21</a>
              <a href="mailto:">22</a>
              <a href="file:">23</a>
              <a href="content:">24</a>
              <a>25</a>
            </p>
        """.trimIndent()
        val model = HtmlSanitizer.sanitize(html)
        val parsed = Jsoup.parseBodyFragment(model.htmlBody)
        val allowed = listOf(
            "#ok",
            "https://ok.example/a?b=1#c",
            "HTTP://OK.EXAMPLE/x",
            "mailto:a@b.c",
            "file:///sdcard/Download/book.fb2",
            "content://reader.example/files/book.pdf",
            "chapters/next.docx?download=1#page=2",
            "../notes/file.pdf",
            "./book.fb2",
            "name.docx",
            "path/with%20space/file.pdf?x=1#frag",
        )
        assertEquals(
            allowed,
            parsed.select("a[href]").map { it.attr("href") },
        )
        assertEquals("Ссылки без разрешённого href должны разворачиваться в текст", allowed.size, parsed.select("a").size)
        assertTrue(parsed.text().contains("25"))
        assertFalse(model.htmlBody.contains("javascript", ignoreCase = true))
        assertFalse(model.htmlBody.contains("evil.example", ignoreCase = true))
        assertFalse(model.htmlBody.contains("vbscript", ignoreCase = true))
        assertFalse(model.htmlBody.contains("blob", ignoreCase = true))
        assertFalse(model.htmlBody.contains("intent", ignoreCase = true))
    }

    @Test
    fun `only embedded raster data images survive`() {
        val payload = "iVBORw0KGgo="
        val html = """
            <p>
              <img src="data:image/png;base64,$payload" alt="png">
              <img src="data:image/jpeg;base64,$payload" alt="jpeg">
              <img src="data:image/gif;base64,$payload" alt="gif">
              <img src="data:image/webp;base64,$payload" alt="webp">
              <img src="data:image/svg+xml;base64,$payload" alt="svg">
              <img src="https://evil.example/a.png" alt="external">
              <img src="/local.png" alt="relative">
              <img src="file:///tmp/a.png" alt="file">
              <img src="data:image/png;base64," alt="empty">
            </p>
        """.trimIndent()
        val model = HtmlSanitizer.sanitize(html)
        val parsed = Jsoup.parseBodyFragment(model.htmlBody)
        val images = parsed.select("img")
        assertEquals(listOf("png", "jpeg", "gif", "webp"), images.map { it.attr("alt") })
        assertTrue(images.all { it.attr("src").startsWith("data:image/") })
        assertFalse(model.htmlBody.contains("evil.example", ignoreCase = true))
        assertFalse(model.htmlBody.contains("svg", ignoreCase = true))

        // Слишком большая data-картинка удаляется, маленькая рядом остаётся.
        val huge = "data:image/png;base64," + "A".repeat(HtmlSanitizer.MAX_IMAGE_DATA_URL_LENGTH)
        val limited = HtmlSanitizer.sanitize(
            """<p><img src="$huge" alt="huge"><img src="data:image/png;base64,AAAA" alt="small"></p>""",
        )
        val remaining = Jsoup.parseBodyFragment(limited.htmlBody).select("img")
        assertEquals(listOf("small"), remaining.map { it.attr("alt") })
    }

    @Test
    fun `empty script-only and svg-only documents become one empty block`() {
        val inputs = listOf(
            "",
            "   \n\t ",
            "<html><body></body></html>",
            "<script>alert(1)</script>",
            "<style>p { color: red }</style>",
            "<svg><text>hidden</text></svg>",
            "<iframe src=\"https://evil.example\">hidden</iframe>",
        )
        for (html in inputs) {
            val model = HtmlSanitizer.sanitize(html, "empty.html")
            assertEquals("Для входа «$html»", 1, model.blocks.size)
            assertEquals("", model.blocks[0].text)
            assertEquals("block-0", model.blocks[0].id)
            assertTrue(model.toc.isEmpty())
            assertEquals("<p data-flow-block=\"0\"></p>", model.htmlBody)
            assertEquals("empty.html", model.title)
            assertEquals(HtmlSanitizer.FLOW_OPTIONS, model.options)
        }
    }

    @Test
    fun `nested dangerous elements do not leak their text or attributes`() {
        val html = """
            <div class="outer" style="background:url(javascript:alert(1))" onclick="alert(1)">
              Безопасный текст
              <object data="https://evil.example/x">
                <embed src="https://evil.example/y">
                <p>object-marker</p>
              </object>
              <svg><foreignObject><p>svg-marker</p></foreignObject></svg>
              <noscript><img src="https://evil.example/z.png"></noscript>
              <form><fieldset><legend>form-marker</legend><input value="x"></fieldset></form>
              <p onmouseover="alert(2)" style="color:red" class="cls">Абзац с <span onfocus="alert(3)">текстом</span></p>
            </div>
        """.trimIndent()
        val model = HtmlSanitizer.sanitize(html)
        val body = model.htmlBody
        for (marker in listOf("object-marker", "svg-marker", "form-marker", "onmouseover", "onfocus", "class=", "style=", "evil.example")) {
            assertFalse("Не должно остаться «$marker»: $body", body.contains(marker, ignoreCase = true))
        }
        assertEquals("Безопасный текст", model.blocks[0].text)
        assertEquals("Абзац с текстом", model.blocks[1].text)
        val parsed = Jsoup.parseBodyFragment(body)
        assertFalse(parsed.selectFirst("div")!!.hasAttr("class"))
        assertFalse(parsed.selectFirst("div")!!.hasAttr("style"))
        assertFalse(parsed.selectFirst("div")!!.hasAttr("onclick"))
        assertTrue(parsed.select("div [data-flow-block]").size == 2)
    }
}
