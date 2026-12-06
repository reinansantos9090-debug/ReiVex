package com.reivex.browser.downloads

import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Writes the reader's already-sanitized plain text as a minimal EPUB 3 publication. */
internal object BrowserEpubWriter {
    const val MIME_TYPE = "application/epub+zip"

    /** The stream is closed after writing. Errors are deliberately propagated to the caller. */
    fun write(document: BrowserReaderDocument, output: OutputStream) {
        require(document.blocks.isNotEmpty()) { "Article has no readable text" }
        ZipOutputStream(output).use { zip ->
            val mimetype = "application/epub+zip".toByteArray(Charsets.US_ASCII)
            val entry = ZipEntry("mimetype").apply {
                method = ZipEntry.STORED
                size = mimetype.size.toLong()
                compressedSize = mimetype.size.toLong()
                crc = crc32(mimetype)
            }
            zip.putNextEntry(entry)
            zip.write(mimetype)
            zip.closeEntry()
            add(zip, "META-INF/container.xml", containerXml)
            add(zip, "EPUB/package.opf", packageXml(document))
            add(zip, "EPUB/nav.xhtml", navXhtml(document))
            add(zip, "EPUB/article.xhtml", articleXhtml(document))
            zip.finish()
        }
    }

    private fun add(zip: ZipOutputStream, path: String, content: String) {
        zip.putNextEntry(ZipEntry(path))
        zip.write(content.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
    }

    private fun packageXml(document: BrowserReaderDocument): String = """
        <?xml version="1.0" encoding="UTF-8"?>
        <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="pub-id" xml:lang="und">
          <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
            <dc:identifier id="pub-id">urn:uuid:${UUID.randomUUID()}</dc:identifier>
            <dc:title>${xml(document.title)}</dc:title>
            <dc:language>und</dc:language>
            <meta property="dcterms:modified">${modifiedUtc()}</meta>
          </metadata>
          <manifest>
            <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
            <item id="article" href="article.xhtml" media-type="application/xhtml+xml"/>
          </manifest>
          <spine><itemref idref="article"/></spine>
        </package>
    """.trimIndent()

    private fun navXhtml(document: BrowserReaderDocument): String = """
        <?xml version="1.0" encoding="UTF-8"?>
        <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="und" lang="und">
          <head><title>${xml(document.title)}</title></head>
          <body><nav epub:type="toc" id="toc"><h1>Contents</h1><ol><li><a href="article.xhtml">${xml(document.title)}</a></li></ol></nav></body>
        </html>
    """.trimIndent()

    private fun articleXhtml(document: BrowserReaderDocument): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8"?>
            <html xmlns="http://www.w3.org/1999/xhtml" xml:lang="und" lang="und">
              <head><title>${xml(document.title)}</title></head>
              <body><main><h1>${xml(document.title)}</h1>
        """.trimIndent())
        for (block in document.blocks) {
            val tag = if (block.heading) "h2" else "p"
            append("<$tag>${xml(block.text)}</$tag>\n")
        }
        append("</main></body></html>")
    }

    /** XML 1.0 escaping also removes code points that cannot legally appear in XML text. */
    private fun xml(value: String): String = buildString(value.length) {
        var offset = 0
        while (offset < value.length) {
            val codePoint = value.codePointAt(offset)
            offset += Character.charCount(codePoint)
            when (codePoint) {
                '&'.code -> append("&amp;")
                '<'.code -> append("&lt;")
                '>'.code -> append("&gt;")
                '"'.code -> append("&quot;")
                '\''.code -> append("&apos;")
                else -> if (codePoint == 0x9 || codePoint == 0xA || codePoint == 0xD ||
                    codePoint in 0x20..0xD7FF || codePoint in 0xE000..0xFFFD ||
                    codePoint in 0x10000..0x10FFFF) appendCodePoint(codePoint)
            }
        }
    }

    // EPUB requires UTC to whole seconds. Keep Android 7 (API 24) compatibility.
    private fun modifiedUtc(): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT)
        .apply { timeZone = TimeZone.getTimeZone("UTC") }
        .format(Date())

    private fun crc32(bytes: ByteArray): Long = java.util.zip.CRC32().run {
        update(bytes)
        value
    }

    private val containerXml = """
        <?xml version="1.0" encoding="UTF-8"?>
        <container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0">
          <rootfiles><rootfile full-path="EPUB/package.opf" media-type="application/oebps-package+xml"/></rootfiles>
        </container>
    """.trimIndent()
}
