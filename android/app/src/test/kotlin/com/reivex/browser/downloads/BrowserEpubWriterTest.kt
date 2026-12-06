package com.reivex.browser.downloads

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserEpubWriterTest {
    @Test fun writesEpub3WithStoredFirstMimetypeAndWellFormedPackageDocuments() {
        val output = ByteArrayOutputStream()
        BrowserEpubWriter.write(article(), output)

        val entries = linkedMapOf<String, ByteArray>()
        val order = mutableListOf<String>()
        ZipInputStream(ByteArrayInputStream(output.toByteArray()), Charsets.UTF_8).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                order += entry.name
                entries[entry.name] = zip.readBytes()
            }
        }

        assertEquals("mimetype", order.first())
        assertEquals("application/epub+zip", entries.getValue("mimetype").toString(Charsets.US_ASCII))
        assertEquals(listOf("mimetype", "META-INF/container.xml", "EPUB/package.opf", "EPUB/nav.xhtml", "EPUB/article.xhtml"), order)
        for (name in order.drop(1)) parseXml(entries.getValue(name))
        val container = parseXml(entries.getValue("META-INF/container.xml"))
        val rootfile = container.getElementsByTagNameNS(
            "urn:oasis:names:tc:opendocument:xmlns:container", "rootfile",
        ).item(0) as org.w3c.dom.Element
        assertEquals("EPUB/package.opf", rootfile.getAttribute("full-path"))
        val packageDoc = parseXml(entries.getValue("EPUB/package.opf"))
        assertEquals("3.0", packageDoc.documentElement.getAttribute("version"))
        assertEquals("pub-id", packageDoc.documentElement.getAttribute("unique-identifier"))
        val metadata = packageDoc.getElementsByTagNameNS("http://www.idpf.org/2007/opf", "metadata").item(0)
        assertEquals(1, metadata.childNodes.let { nodes ->
            (0 until nodes.length).count { nodes.item(it).localName == "identifier" }
        })
        assertEquals(1, metadata.childNodes.let { nodes ->
            (0 until nodes.length).count { nodes.item(it).localName == "title" }
        })
        assertEquals(1, metadata.childNodes.let { nodes ->
            (0 until nodes.length).count { nodes.item(it).localName == "language" }
        })
        val modified = packageDoc.getElementsByTagNameNS("http://www.idpf.org/2007/opf", "meta").item(0) as org.w3c.dom.Element
        assertEquals("dcterms:modified", modified.getAttribute("property"))
        assertTrue(modified.textContent.matches(Regex("""\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z""")))
        val manifest = packageDoc.getElementsByTagNameNS("http://www.idpf.org/2007/opf", "manifest").item(0)
        assertEquals(2, manifest.childNodes.let { nodes -> (0 until nodes.length).count { nodes.item(it).nodeType == org.w3c.dom.Node.ELEMENT_NODE } })
        val nav = manifest.childNodes.let { nodes -> (0 until nodes.length).map { nodes.item(it) }
            .filterIsInstance<org.w3c.dom.Element>().single { it.getAttribute("properties") == "nav" } }
        assertEquals("nav.xhtml", nav.getAttribute("href"))
        val spineRef = packageDoc.getElementsByTagNameNS("http://www.idpf.org/2007/opf", "itemref").item(0) as org.w3c.dom.Element
        assertEquals("article", spineRef.getAttribute("idref"))
        val navDoc = parseXml(entries.getValue("EPUB/nav.xhtml"))
        assertEquals(1, navDoc.getElementsByTagNameNS("http://www.w3.org/1999/xhtml", "nav").length)
        val zipBytes = output.toByteArray()
        assertEquals(0, (zipBytes[8].toInt() and 0xff) or ((zipBytes[9].toInt() and 0xff) shl 8))
        assertEquals("application/epub+zip", BrowserEpubWriter.MIME_TYPE)
    }

    @Test fun articleUsesSemanticHeadingsAndEscapesUntrustedTextAsText() {
        val output = ByteArrayOutputStream()
        val document = BrowserReaderDocument(
            "A & <title>",
            listOf(BrowserReaderBlock("Heading <script>alert(1)</script> & \"quoted\"", true),
                BrowserReaderBlock("Paragraph > text\u0001 and 😀", false)),
        )
        BrowserEpubWriter.write(document, output)
        val articleBytes = unzip(output.toByteArray()).getValue("EPUB/article.xhtml")
        val article = parseXml(articleBytes)

        assertEquals("A & <title>", article.getElementsByTagNameNS("http://www.w3.org/1999/xhtml", "title").item(0).textContent)
        assertEquals(1, article.getElementsByTagNameNS("http://www.w3.org/1999/xhtml", "h2").length)
        assertEquals("Heading <script>alert(1)</script> & \"quoted\"",
            article.getElementsByTagNameNS("http://www.w3.org/1999/xhtml", "h2").item(0).textContent)
        assertEquals("Paragraph > text and 😀",
            article.getElementsByTagNameNS("http://www.w3.org/1999/xhtml", "p").item(0).textContent)
        assertFalse(String(articleBytes, Charsets.UTF_8).contains("<script>"))
    }

    @Test fun rejectsEmptyArticleAndPropagatesOutputFailures() {
        assertThrows(IllegalArgumentException::class.java) {
            BrowserEpubWriter.write(BrowserReaderDocument("Empty", emptyList()), ByteArrayOutputStream())
        }
        val failing = object : ByteArrayOutputStream() {
            override fun write(b: ByteArray, off: Int, len: Int) { throw IOException("storage failed") }
        }
        val error = assertThrows(IOException::class.java) { BrowserEpubWriter.write(article(), failing) }
        assertEquals("storage failed", error.message)
    }

    private fun article() = BrowserReaderDocument(
        "Sample article & title",
        listOf(BrowserReaderBlock("A heading", true), BrowserReaderBlock("Readable plain text.", false)),
    )

    private fun unzip(bytes: ByteArray): Map<String, ByteArray> = buildMap {
        ZipInputStream(ByteArrayInputStream(bytes), Charsets.UTF_8).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                put(entry.name, zip.readBytes())
            }
        }
    }

    private fun parseXml(bytes: ByteArray): org.w3c.dom.Document {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setFeature("http://xml.org/sax/features/external-general-entities", false)
            setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            setAttribute("http://javax.xml.XMLConstants/property/accessExternalDTD", "")
            setAttribute("http://javax.xml.XMLConstants/property/accessExternalSchema", "")
        }
        return factory.newDocumentBuilder().parse(ByteArrayInputStream(bytes))
    }
}
