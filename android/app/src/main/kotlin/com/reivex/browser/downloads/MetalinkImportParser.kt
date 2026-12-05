package com.reivex.browser.downloads

import org.w3c.dom.Element
import org.w3c.dom.Node
import java.net.URI
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Parses a bounded Metalink v4 manifest into an inert import plan.
 *
 * This class does not fetch URLs or enqueue work. The caller must show the
 * selected files, names, sizes, hashes, and origins and obtain explicit
 * approval before adapting a plan to DownloadStore.
 */
internal object MetalinkImportParser {
    private const val NS = "urn:ietf:params:xml:ns:metalink"
    private const val LEGACY_NS = "http://www.metalinker.org/"
    private const val MAX_XML_BYTES = 512 * 1024
    private const val MAX_FILES = 200
    private const val MAX_URLS_PER_FILE = 32
    private const val MAX_ELEMENTS = 30_000
    private const val MAX_DEPTH = 40

    data class Digest(val algorithm: String, val hex: String)
    data class Source(val exactUrl: String, val priority: Int, val documentOrder: Int)
    data class File(
        val name: String,
        val size: Long,
        val digest: Digest?,
        val sources: List<Source>,
        val pieceTable: MetalinkPieceTable? = null,
    )
    data class Plan(
        val files: List<File>,
        val warnings: List<String>,
        val explicitApprovalRequired: Boolean = true,
    )
    sealed interface Outcome {
        data class Accepted(val plan: Plan) : Outcome
        data class Rejected(val reason: String) : Outcome
    }

    fun parse(xml: ByteArray): Outcome {
        if (xml.isEmpty() || xml.size > MAX_XML_BYTES) {
            return Outcome.Rejected("Manifest is empty or exceeds the 512 KiB limit.")
        }
        val root = secureRoot(xml) ?: return Outcome.Rejected(
            "Manifest is malformed, uses forbidden XML declarations, or has an unsupported root."
        )
        val legacy = root.namespaceURI == LEGACY_NS && root.getAttribute("version").startsWith("3.")
        if (root.localName != "metalink" || (root.namespaceURI != NS && !legacy)) {
            return Outcome.Rejected("O arquivo precisa usar Metalink v4 ou Metalink v3.")
        }
        if (!boundedTree(root)) return Outcome.Rejected("Manifest has too many or deeply nested XML elements.")

        val fileElements = if (legacy) children(root, "files").singleOrNull()?.let { children(it, "file") }.orEmpty()
            else children(root, "file")
        if (fileElements.isEmpty()) return Outcome.Rejected("Manifest contains no files.")
        if (fileElements.size > MAX_FILES) return Outcome.Rejected("Manifest contains more than 200 files.")

        val warnings = mutableListOf<String>()
        val parsed = mutableListOf<File>()
        for ((fileIndex, element) in fileElements.withIndex()) {
            val name = element.getAttribute("name")
            if (!safeName(name)) {
                return Outcome.Rejected("File ${fileIndex + 1} has an unsafe or missing name.")
            }
            val sizeText = children(element, "size").singleOrNull()?.textContent?.trim()
                ?: return Outcome.Rejected("File '$name' must have exactly one declared size.")
            val size = sizeText.toLongOrNull()?.takeIf { it >= 0L }
                ?: return Outcome.Rejected("File '$name' has an invalid declared size.")

            val hashes = if (legacy) children(element, "verification").flatMap { children(it, "hash") }
                else children(element, "hash")
            val digestResult = parseDigest(name, hashes, warnings)
            if (digestResult is DigestResult.Invalid) return Outcome.Rejected(digestResult.reason)
            val digest = (digestResult as DigestResult.Value).digest

            val urls = if (legacy) children(element, "resources").flatMap { children(it, "url") }
                else children(element, "url")
            if (urls.any { children(it, "header").isNotEmpty() }) {
                return Outcome.Rejected("File '$name' contains custom source headers; cross-origin header sharing is unsupported.")
            }
            if (urls.size > MAX_URLS_PER_FILE) {
                return Outcome.Rejected("File '$name' has more than 32 source URLs.")
            }
            if (children(element, "metaurl").isNotEmpty()) {
                warnings += "File '$name': feed or metadata URLs were skipped; they are not download sources."
            }
            val sources = mutableListOf<Source>()
            for ((urlIndex, urlElement) in urls.withIndex()) {
                val raw = urlElement.textContent.trim()
                val type = urlElement.getAttribute("type").lowercase()
                if (legacy && type.isNotBlank() && type !in setOf("http", "https")) {
                    warnings += "Fonte ${urlIndex + 1} de '$name' ignorada: tipo $type não é HTTP ou HTTPS."
                    continue
                }
                val priority = if (legacy) urlElement.getAttribute("preference").toIntOrNull()?.takeIf { it in 0..100 }
                    ?.let { (101 - it).toString() }.orEmpty() else urlElement.getAttribute("priority")
                val source = parseSource(raw, priority, urlIndex)
                if (source == null) {
                    val scheme = runCatching { URI(raw).scheme?.lowercase() }.getOrNull()
                    val cause = when (scheme) {
                        "ftp", "ftps" -> "FTP source skipped."
                        else -> "Unsupported, non-public, or invalid source URL skipped."
                    }
                    warnings += "File '$name': $cause"
                } else {
                    sources += source
                }
            }
            if (sources.isEmpty()) {
                return Outcome.Rejected("File '$name' has no supported public HTTP or HTTPS source.")
            }
            val ordered = sources.sortedWith(compareBy<Source> { it.priority }.thenBy { it.documentOrder })
            // A whole-file digest lets a future worker verify each complete
            // mirror independently. Without one, only one endpoint is safe.
            val safeSources = if (digest != null) ordered else sources.take(1).also {
                if (ordered.size > 1) warnings +=
                    "File '$name': extra mirrors were skipped because no trusted SHA-256/SHA-512 digest can prove identity."
            }
            // The queue still uses only the whole-file digest.
            val pieceElements = if (legacy) children(element, "verification").flatMap { children(it, "pieces") }
                else children(element, "pieces")
            val pieceTable = if (legacy || digest == null) null else
                pieceElements.singleOrNull()?.let { parsePieceTable(it, size) }
            if (pieceTable == null && pieceElements.isNotEmpty()) {
                warnings += "Arquivo '$name': hashes por peça ignorados. A verificação por peça não está disponível."
            }
            parsed += File(name, size, digest, safeSources, pieceTable)
        }
        return Outcome.Accepted(Plan(parsed, warnings.distinct()))
    }

    private sealed interface DigestResult {
        data class Value(val digest: Digest?) : DigestResult
        data class Invalid(val reason: String) : DigestResult
    }

    private fun parseDigest(name: String, elements: List<Element>, warnings: MutableList<String>): DigestResult {
        val accepted = mutableListOf<Digest>()
        for (element in elements) {
            val type = element.getAttribute("type").trim().lowercase()
            val algorithm = when (type) {
                "sha-256", "sha256" -> "SHA-256"
                "sha-512", "sha512" -> "SHA-512"
                else -> {
                    warnings += "File '$name': unsupported checksum '$type' was ignored."
                    continue
                }
            }
            val expectedLength = if (algorithm == "SHA-256") 64 else 128
            val hex = element.textContent.trim().lowercase()
            if (hex.length != expectedLength || !hex.all { it in '0'..'9' || it in 'a'..'f' }) {
                return DigestResult.Invalid("File '$name' has an invalid $algorithm checksum.")
            }
            accepted += Digest(algorithm, hex)
        }
        if (accepted.groupBy(Digest::algorithm).values.any { hashes -> hashes.map(Digest::hex).distinct().size > 1 }) {
            return DigestResult.Invalid("File '$name' declares conflicting trusted checksums.")
        }
        return DigestResult.Value(accepted.firstOrNull { it.algorithm == "SHA-256" } ?: accepted.firstOrNull())
    }

    private fun parsePieceTable(element: Element, size: Long): MetalinkPieceTable? {
        if (element.namespaceURI != NS || !element.hasOnlyAttributes("type", "length")) return null
        val lengthText = element.getAttribute("length")
        if (lengthText.length !in 1..8 || lengthText.any { it !in '0'..'9' }) return null
        val length = lengthText.toLongOrNull()?.takeIf { it in 1L..MetalinkPieceTable.MAX_PIECE_BYTES } ?: return null
        if (size <= 0L || (size - 1) / length >= MetalinkPieceTable.MAX_PIECES) return null
        val hashes = ArrayList<String>()
        var node = element.firstChild
        while (node != null) {
            when {
                node is Element && node.localName == "hash" && node.namespaceURI == NS -> {
                    if (!node.hasOnlyAttributes() || hashes.size >= MetalinkPieceTable.MAX_PIECES) return null
                    var part = node.firstChild
                    while (part != null) {
                        if (part.nodeType != Node.TEXT_NODE && part.nodeType != Node.CDATA_SECTION_NODE) return null
                        part = part.nextSibling
                    }
                    hashes += node.textContent
                }
                node.nodeType == Node.COMMENT_NODE -> Unit
                node.nodeType == Node.TEXT_NODE && node.nodeValue.all { it in " \t\r\n" } -> Unit
                else -> return null
            }
            node = node.nextSibling
        }
        return MetalinkPieceTable.create(size, length, element.getAttribute("type"), hashes)
    }

    private fun Element.hasOnlyAttributes(vararg names: String): Boolean =
        (0 until attributes.length).all { i ->
            val attribute = attributes.item(i)
            attribute.namespaceURI == XMLConstants.XMLNS_ATTRIBUTE_NS_URI ||
                (attribute.namespaceURI == null && attribute.nodeName in names)
        }

    private fun parseSource(raw: String, priorityText: String, order: Int): Source? {
        if (raw.isEmpty() || raw.any { it.isWhitespace() || it.isISOControl() }) return null
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        if (!uri.isAbsolute || uri.rawAuthority == null || uri.host.isNullOrBlank()) return null
        if (uri.rawUserInfo != null || uri.rawFragment != null) return null
        val port = uri.port
        if (port != -1 && port !in 1..65535) return null
        if (port != -1 && port != 80 && port != 443) return null

        val host = uri.host.lowercase()
        // Avoid local names and IP literals without doing DNS work while
        // parsing untrusted input. The eventual worker must also validate
        // resolved addresses at connection time.
        if (!host.contains('.') || host.endsWith(".") ||
            host == "localhost" || host.endsWith(".localhost") ||
            listOf(".local", ".internal", ".lan", ".onion", ".test", ".invalid", ".example")
                .any(host::endsWith) ||
            host.matches(Regex("""\d{1,3}(?:\.\d{1,3}){3}""")) ||
            host.contains(':')
        ) return null

        val priority = if (priorityText.isBlank()) 999_999 else
            priorityText.toIntOrNull()?.takeIf { it in 1..999_999 } ?: return null
        return Source(raw, priority, order)
    }

    private fun safeName(name: String): Boolean =
        name.isNotBlank() && name != "." && name != ".." && name.length <= 180 &&
            name.none { it == '/' || it == '\\' || it.isISOControl() }

    private fun children(parent: Element, localName: String): List<Element> {
        val out = mutableListOf<Element>()
        var node = parent.firstChild
        while (node != null) {
            if (node is Element && node.localName == localName && node.namespaceURI == parent.namespaceURI) out += node
            node = node.nextSibling
        }
        return out
    }

    private fun boundedTree(root: Element): Boolean {
        data class Frame(val element: Element, val depth: Int)
        val stack = ArrayDeque<Frame>()
        stack.add(Frame(root, 1))
        var count = 0
        while (stack.isNotEmpty()) {
            val (element, depth) = stack.removeLast()
            if (++count > MAX_ELEMENTS || depth > MAX_DEPTH) return false
            var node = element.firstChild
            while (node != null) {
                if (node is Element) stack.add(Frame(node, depth + 1))
                node = node.nextSibling
            }
        }
        return true
    }

    private fun secureRoot(xml: ByteArray): Element? = runCatching {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isXIncludeAware = false
            isExpandEntityReferences = false
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setFeature("http://xml.org/sax/features/external-general-entities", false)
            setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
            setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
        }
        factory.newDocumentBuilder().apply {
            setEntityResolver { _, _ -> throw org.xml.sax.SAXException("External entity is not allowed") }
        }.parse(xml.inputStream()).documentElement
    }.getOrNull()
}
