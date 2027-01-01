package io.github.psychocorn.reader.rendering.epub

import android.net.Uri
import io.github.psychocorn.reader.rendering.api.model.DocumentDescriptor
import io.github.psychocorn.reader.rendering.api.model.DocumentFormat
import io.github.psychocorn.reader.rendering.api.model.DocumentId
import io.github.psychocorn.reader.rendering.api.model.DocumentSource
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Генератор минимального валидного EPUB 3 для тестов. Никаких бинарных
 * ресурсов в репозитории: контейнер собирается в памяти и пишется во
 * временный каталог.
 */
internal object TestEpub {
    fun write(
        directory: File,
        fileName: String = "book.epub",
        title: String? = "Тестовая книга",
        authors: List<String> = listOf("Автор Один", "Автор Два"),
        chapters: Int = 4,
        withToc: Boolean = true,
        withNestedTocEntry: Boolean = true,
    ): File {
        directory.mkdirs()
        val file = File(directory, fileName)
        ZipOutputStream(FileOutputStream(file)).use { zip ->
            put(zip, "mimetype", "application/epub+zip", stored = true)
            put(
                zip,
                "META-INF/container.xml",
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>
                """.trimIndent(),
            )

            val metadata = buildString {
                appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
                appendLine("""<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="pub-id">""")
                appendLine("""  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">""")
                appendLine("""    <dc:identifier id="pub-id">urn:uuid:${UUID.nameUUIDFromBytes(fileName.toByteArray())}</dc:identifier>""")
                if (title != null) {
                    appendLine("""    <dc:title>$title</dc:title>""")
                }
                authors.forEach { author ->
                    appendLine("""    <dc:creator>$author</dc:creator>""")
                }
                appendLine("""    <dc:language>ru</dc:language>""")
                appendLine("""    <meta property="dcterms:modified">2026-01-01T00:00:00Z</meta>""")
                appendLine("""  </metadata>""")
            }
            val navItem = if (withToc) {
                """    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>"""
            } else {
                ""
            }
            val ncxItem = if (withToc) {
                """    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>"""
            } else {
                ""
            }
            val chapterItems = (1..chapters).joinToString("\n") { number ->
                """    <item id="ch$number" href="chapter$number.xhtml" media-type="application/xhtml+xml"/>"""
            }
            val spineItems = (1..chapters).joinToString("\n") { number ->
                """    <itemref idref="ch$number"/>"""
            }
            put(
                zip,
                "OEBPS/content.opf",
                metadata + """
                <manifest>
                $navItem
                $ncxItem
                $chapterItems
                </manifest>
                <spine>
                $spineItems
                </spine>
                </package>
                """.trimIndent(),
            )

            if (withToc) {
                val nested = if (withNestedTocEntry) {
                    """<ol><li><a href="chapter1.xhtml#part">Часть главы 1</a></li></ol>"""
                } else {
                    ""
                }
                val first = if (chapters >= 1) {
                    val title1 = "Глава 1"
                    """<li><a href="chapter1.xhtml">$title1</a>$nested</li>"""
                } else {
                    ""
                }
                val rest = (2..chapters).joinToString("\n") { number ->
                    """<li><a href="chapter$number.xhtml">Глава $number</a></li>"""
                }
                put(
                    zip,
                    "OEBPS/nav.xhtml",
                    """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
                      <head><title>Оглавление</title></head>
                      <body>
                        <nav epub:type="toc">
                          <ol>
                            $first
                            $rest
                          </ol>
                        </nav>
                      </body>
                    </html>
                    """.trimIndent().trim(),
                )
                val ncPoints = (1..chapters).joinToString("\n") { number ->
                    val nested = if (number == 1 && withNestedTocEntry) {
                        """<navPoint id="np-part" playOrder="1"><navLabel><text>Часть главы 1</text></navLabel><content src="chapter1.xhtml#part"/></navPoint>"""
                    } else {
                        ""
                    }
                    val order = number + 1
                    """<navPoint id="np$number" playOrder="$order"><navLabel><text>Глава $number</text></navLabel><content src="chapter$number.xhtml"/>$nested</navPoint>"""
                }
                put(
                    zip,
                    "OEBPS/toc.ncx",
                    """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
                      <head><meta name="dtb:uid" content="urn:uuid:test"/></head>
                      <docTitle><text>Оглавление</text></docTitle>
                      <navMap>
                        $ncPoints
                      </navMap>
                    </ncx>
                    """.trimIndent().trim(),
                )
            }

            repeat(chapters) { index ->
                val number = index + 1
                val paragraphs = (1..42).joinToString("\n") { paragraph ->
                    "<p id=\"p$paragraph\">Глава $number, абзац $paragraph. " +
                        "Уникальный текст ${uniqueFiller(number, paragraph)} для проверки " +
                        "позиций, оглавления и переходов без сети.</p>"
                }
                put(
                    zip,
                    "OEBPS/chapter$number.xhtml",
                    """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <html xmlns="http://www.w3.org/1999/xhtml">
                      <head><title>Глава $number</title></head>
                      <body>
                        <h1 id="part">Глава $number</h1>
                        $paragraphs
                      </body>
                    </html>
                    """.trimIndent(),
                )
            }
        }
        return file
    }

    fun sourceFor(
        file: File,
        format: DocumentFormat = DocumentFormat.EPUB,
        id: DocumentId = DocumentId("test:epub"),
        displayName: String = "book.epub",
    ): DocumentSource = TestSource(
        descriptor = DocumentDescriptor(
            id = id,
            displayName = displayName,
            format = format,
            sizeBytes = file.length(),
        ),
        file = file,
        uri = Uri.fromFile(file),
    )

    private fun uniqueFiller(chapter: Int, paragraph: Int): String {
        val alphabet = "абвгдежзиклмнопрстуфхцчшщэюя"
        val seed = chapter * 1009 + paragraph * 9176
        return buildString {
            var state = seed
            repeat(14) {
                state = (state * 1103515245 + 12345) and 0x7fffffff
                append(alphabet[state % alphabet.length])
                append((state shr 7) % 10)
            }
        }
    }

    private fun put(
        zip: ZipOutputStream,
        name: String,
        content: String,
        stored: Boolean = false,
    ) {
        val bytes = content.toByteArray(Charsets.UTF_8)
        val entry = ZipEntry(name)
        if (stored) {
            entry.method = ZipEntry.STORED
            entry.size = bytes.size.toLong()
            entry.compressedSize = bytes.size.toLong()
            entry.crc = CRC32().apply { update(bytes) }.value
        } else {
            entry.method = ZipEntry.DEFLATED
        }
        zip.putNextEntry(entry)
        zip.write(bytes)
        zip.closeEntry()
    }
}

internal class TestSource(
    override val descriptor: DocumentDescriptor,
    override val file: File,
    override val uri: Uri,
) : DocumentSource
