package io.github.psychocorn.reader.rendering.fb2

import java.io.File
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Fb2SecurityTest {
    @Test
    fun `active markup and event attributes are removed while safe text stays`() {
        val model = Fb2TestSupport.parse(
            wrap(
                """
                <body>
                  <section>
                    <title><p>Безопасность</p></title>
                    <p onclick="evil()" style="background:url(javascript:alert(1))" class="injected">Абзац<script>alert('script')</script><iframe src="https://evil.example">iframe-text</iframe><object data="x">object-text</object><style>p{color:red}</style><svg onload="evil()">svg-text</svg></p>
                    <script>blockScript()</script>
                    <p><a l:href="javascript:alert(1)" onclick="evil()">плохая ссылка</a> и <a l:href="data:text/html,evil">data-ссылка</a> и <a l:href="https://example.org/ok" onclick="evil()">хорошая ссылка</a></p>
                    <p><![CDATA[<script>alert('cdata')</script>]]></p>
                  </section>
                </body>
                """.trimIndent(),
            ),
        )

        val html = model.htmlBody
        val lower = html.lowercase()
        val parsed = Jsoup.parseBodyFragment(html).body()

        assertTrue("script из источника не должен попасть в DOM", parsed.select("script").isEmpty())
        assertTrue(parsed.select("iframe, object, embed, svg, form, input, link, meta, base").isEmpty())
        assertEquals("Остаётся только собственный статический style конвертера", 1, parsed.select("style").size)
        assertFalse(parsed.selectFirst("style")!!.data().contains("color:red"))

        assertFalse("Текст script не должен попадать в вывод", lower.contains("alert('script')"))
        assertFalse("Содержимое iframe не должно попадать в вывод", lower.contains("iframe-text"))
        assertFalse("Содержимое object не должно попадать в вывод", lower.contains("object-text"))
        assertFalse("Содержимое svg не должно попадать в вывод", lower.contains("svg-text"))
        assertFalse(lower.contains("blockscript"))
        assertFalse(lower.contains("javascript:"))
        assertFalse(lower.contains("onclick"))
        assertFalse(lower.contains("onload"))
        assertFalse(lower.contains("onmouseover"))
        assertFalse(lower.contains("data:text/html"))
        assertFalse("Атрибут class источника не копируется", lower.contains("injected"))
        assertFalse("Атрибут style источника не копируется", lower.contains("color:red"))

        parsed.select("*").forEach { element ->
            element.attributes().asList().forEach { attribute ->
                assertFalse(
                    "Событийный или style-атрибут недопустим: ${attribute.key}",
                    attribute.key.lowercase().startsWith("on") || attribute.key.equals("style", ignoreCase = true),
                )
            }
        }

        assertEquals(listOf("https://example.org/ok"), parsed.select("a[href]").map { it.attr("href") })
        val anchors = parsed.select("a")
        assertEquals("Ссылки с отклонённым href не должны оставаться элементами a", 1, anchors.size)
        assertEquals("хорошая ссылка", anchors.single().text())
        parsed.select("a[href]").forEach { anchor ->
            assertEquals(setOf("href", "rel"), anchor.attributes().asList().map { it.key }.toSet())
        }

        assertEquals(
            listOf("Безопасность", "Абзац", "плохая ссылка и data-ссылка и хорошая ссылка", "<script>alert('cdata')</script>"),
            model.blocks.map { it.text },
        )
        Fb2TestSupport.assertBlocksMatchHtml(model)
    }

    @Test
    fun `internal web mail local and relative links keep href`() {
        val links = listOf(
            "#note1" to true,
            "http://example.org/a" to true,
            "https://example.org/b" to true,
            "mailto:reader@example.org" to true,
            "HTTPS://EXAMPLE.ORG/C" to true,
            "file:///etc/passwd" to true,
            "content://reader.example/files/book.pdf" to true,
            "chapter2.html" to true,
            "./chapters/next.fb2" to true,
            "../notes/file.pdf?download=1#page=2" to true,
            "path/to/file.pdf" to true,
            "path/with%20space/file.pdf?x=1#frag" to true,
            "javascript:alert(1)" to false,
            "JaVaScRiPt:alert(1)" to false,
            "java\nscript:alert(1)" to false,
            "data:text/html,evil" to false,
            "vbscript:msgbox(1)" to false,
            "blob:https://example.org/id" to false,
            "intent:#Intent;scheme=evil;end" to false,
            "//evil.example/path" to false,
            "\\\\evil.example\\path" to false,
            "https://example.org/space here" to false,
            "#" to false,
            "#bad id" to false,
            "mailto:" to false,
            "file:" to false,
            "content:" to false,
            "https://" to false,
        )
        val body = buildString {
            append("<body><section><p>")
            links.forEachIndexed { index, (href, _) ->
                if (index > 0) append(" ")
                val attribute = if (index % 2 == 0) "l:href" else "href"
                append("<a $attribute=\"${xmlEscape(href)}\">ссылка$index</a>")
            }
            append("</p></section></body>")
        }
        val model = Fb2TestSupport.parse(wrap(body))
        val parsed = Jsoup.parseBodyFragment(model.htmlBody).body()

        val expected = links.filter { it.second }.map { it.first }
        assertEquals(expected, parsed.select("a[href]").map { it.attr("href") })
        assertEquals("Отклонённые ссылки разворачиваются в текст", expected.size, parsed.select("a").size)
        parsed.select("a").forEach { assertTrue("У ссылки не должно быть href, кроме разрешённых", it.attr("href") in expected) }
        assertEquals(links.indices.joinToString(" ") { "ссылка$it" }, model.blocks.single().text)
        Fb2TestSupport.assertBlocksMatchHtml(model)
    }

    @Test
    fun `embedded raster images are accepted and svg or garbage is rejected`() {
        val svg = """<svg xmlns="http://www.w3.org/2000/svg" onload="alert(1)"><script>alert(1)</script></svg>"""
        val jpeg = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10,
            0x4A, 0x46, 0x49, 0x46, 0x00, 0x01, 0x01, 0x00,
        )
        val model = Fb2TestSupport.parse(
            wrap(
                body = """
                    <body>
                      <section>
                        <image l:href="#png1" alt="Картинка"/>
                        <image l:href="#svg1"/>
                        <image l:href="#svgAsPng"/>
                        <image l:href="#garbage1"/>
                        <image l:href="#badBase64"/>
                        <image l:href="#pngAsJpeg"/>
                        <image l:href="#jpg1"/>
                        <image l:href="#missing"/>
                        <image l:href="https://evil.example/x.png"/>
                      </section>
                    </body>
                """.trimIndent(),
                binaries = """
                    <binary id="png1" content-type="image/png">${Fb2TestSupport.PNG_BASE64}</binary>
                    <binary id="svg1" content-type="image/svg+xml">${Fb2TestSupport.base64(svg)}</binary>
                    <binary id="svgAsPng" content-type="image/png">${Fb2TestSupport.base64(svg)}</binary>
                    <binary id="garbage1" content-type="image/png">${Fb2TestSupport.base64("not an image")}</binary>
                    <binary id="badBase64" content-type="image/png">!!!not-base64!!!</binary>
                    <binary id="pngAsJpeg" content-type="image/jpeg">${Fb2TestSupport.PNG_BASE64}</binary>
                    <binary id="jpg1" content-type="image/jpeg; charset=binary">${Fb2TestSupport.base64(jpeg)}</binary>
                """.trimIndent(),
            ),
        )

        val parsed = Jsoup.parseBodyFragment(model.htmlBody).body()
        val images = parsed.select("img")
        assertEquals("Встраиваются только валидные растровые PNG и JPEG", 2, images.size)
        assertEquals("data:image/png;base64," + Fb2TestSupport.PNG_BASE64, images[0].attr("src"))
        assertEquals("Картинка", images[0].attr("alt"))
        assertEquals("fb2-image", images[0].className())
        assertEquals(Fb2TestSupport.dataUri(jpeg, "image/jpeg"), images[1].attr("src"))
        assertEquals("", images[1].attr("alt"))

        assertTrue(parsed.select("svg").isEmpty())
        assertFalse(model.htmlBody.contains("image/svg"))
        assertFalse(model.htmlBody.contains("https://evil.example"))
        assertEquals("Каждая разрешённая картинка — отдельный пустой по тексту блок", 2, model.blocks.size)
        assertTrue(model.blocks.all { it.text.isEmpty() })
        Fb2TestSupport.assertBlocksMatchHtml(model)
    }

    @Test
    fun `oversized image is skipped without breaking the book`() {
        val big = ByteArray(Fb2ImageStore.MAX_IMAGE_BYTES + 1).also {
            it[0] = 0x89.toByte()
            it[1] = 0x50
            it[2] = 0x4E
            it[3] = 0x47
            it[4] = 0x0D
            it[5] = 0x0A
            it[6] = 0x1A
            it[7] = 0x0A
        }
        val model = Fb2TestSupport.parse(
            wrap(
                body = """
                    <body><section><p>Текст.</p><image l:href="#big"/></section></body>
                """.trimIndent(),
                binaries = """<binary id="big" content-type="image/png">${Fb2TestSupport.base64(big)}</binary>""",
            ),
        )
        val parsed = Jsoup.parseBodyFragment(model.htmlBody).body()
        assertTrue("Слишком большое изображение не встраивается", parsed.select("img").isEmpty())
        assertEquals(listOf("Текст."), model.blocks.map { it.text })
        Fb2TestSupport.assertBlocksMatchHtml(model)
    }

    @Test
    fun `doctype is accepted but external entity never leaks file contents`() {
        val secret = File.createTempFile("fb2-secret-", ".txt").apply {
            writeText("TOP-SECRET-FB2-42")
            deleteOnExit()
        }
        val xxe = """
            <?xml version="1.0" encoding="utf-8"?>
            <!DOCTYPE FictionBook [ <!ENTITY xxe SYSTEM "${secret.toURI()}"> ]>
            <FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0">
              <description><title-info><book-title>XXE</book-title></title-info></description>
              <body><section><p>Начало &xxe; конец.</p></section></body>
            </FictionBook>
        """.trimIndent()
        val model = try {
            Fb2DocumentParser.parse(Fb2TestSupport.source(xxe))
        } catch (_: Fb2ParseException) {
            null
        }
        assertFalse(
            "Внешняя сущность не должна раскрывать файл",
            model?.htmlBody?.contains("TOP-SECRET-FB2-42") == true,
        )
        model?.let { Fb2TestSupport.assertBlocksMatchHtml(it) }

        val internal = """
            <?xml version="1.0" encoding="utf-8"?>
            <!DOCTYPE FictionBook [ <!ENTITY secret "TOP-SECRET-INTERNAL-77"> ]>
            <FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0">
              <description><title-info><book-title>Entity</book-title></title-info></description>
              <body><section><p>Начало &secret; конец.</p></section></body>
            </FictionBook>
        """.trimIndent()
        val internalModel = try {
            Fb2DocumentParser.parse(Fb2TestSupport.source(internal))
        } catch (_: Fb2ParseException) {
            null
        }
        assertFalse(
            "Объявленная в DOCTYPE сущность не должна подставляться конвертером",
            internalModel?.htmlBody?.contains("TOP-SECRET-INTERNAL-77") == true,
        )
        internalModel?.let { Fb2TestSupport.assertBlocksMatchHtml(it) }
    }

    @Test
    fun `ordinary fb2 doctype with external dtd is accepted`() {
        val model = Fb2TestSupport.parse(
            """
            <?xml version="1.0" encoding="utf-8"?>
            <!DOCTYPE FictionBook PUBLIC "-//NLM//DTD FictionBook 2.0//EN" "http://www.niso.org/schemas/fictionbook/fictionbook20.dtd">
            <FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0">
              <description><title-info><book-title>С DTD</book-title></title-info></description>
              <body><section><title><p>Глава</p></title><p>Текст.</p></section></body>
            </FictionBook>
            """.trimIndent(),
        )
        assertEquals("С DTD", model.title)
        assertEquals(listOf("Глава", "Текст."), model.blocks.map { it.text })
        assertEquals(listOf("Глава"), model.toc.map { it.title })
    }

    // Декларация должна начинать документ: тело и binary вставляются уже в
    // готовый заголовок, без общего trimIndent, который иначе оставит отступ.
    private fun wrap(body: String, binaries: String = ""): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
        append("<FictionBook xmlns=\"http://www.gribuser.ru/xml/fictionbook/2.0\" xmlns:l=\"http://www.w3.org/1999/xlink\">\n")
        append("  <description><title-info><book-title>Книга</book-title></title-info></description>\n")
        append(body.trim()).append('\n')
        if (binaries.isNotBlank()) append(binaries.trim()).append('\n')
        append("</FictionBook>")
    }

    private fun xmlEscape(value: String): String =
        value.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;")
}
