package com.reivex.browser.portability

import com.reivex.browser.downloads.BROWSER_FAVORITE_LIMIT
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Locale

internal data class BrowserFavoriteHtmlBookmark(
    val url: String,
    val title: String,
    val folderPath: List<String>,
)

/**
 * Netscape bookmark HTML is treated only as bounded text. It is never handed to a WebView,
 * DOM renderer, script engine, or navigation component.
 */
internal object BrowserFavoritesHtml {
    private const val MAX_BYTES = 512 * 1024
    private const val MAX_TOKENS = 12_288
    private const val MAX_IMPORT_BOOKMARKS = 500
    private const val MAX_DEPTH = 12
    private const val MAX_TITLE = 160
    private const val MAX_URL = 2048
    private const val MAX_FOLDER_NAME = 64
    private const val MAX_FOLDER_PATH = 384

    fun decode(input: InputStream): List<BrowserFavoriteHtmlBookmark> {
        val bytes = readLimited(input)
        val html = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: Exception) {
            throw PortableBackupException(PortableBackupException.Reason.FORMAT)
        }
        val tokens = tokenize(html)
        if (tokens.size > MAX_TOKENS) throw PortableBackupException(PortableBackupException.Reason.SIZE)

        val result = mutableListOf<BrowserFavoriteHtmlBookmark>()
        val folders = mutableListOf<String>()
        var pendingFolder: String? = null
        val directoryDepth = ArrayDeque<Boolean>()
        var anchorUrl: String? = null
        var anchorText = StringBuilder()
        var folderText: StringBuilder? = null

        for (token in tokens) {
            if (!token.isTag) {
                if (anchorUrl != null) appendText(anchorText, token.text, MAX_TITLE)
                folderText?.let { appendText(it, token.text, MAX_FOLDER_NAME) }
                continue
            }
            when (token.name) {
                "H3" -> if (!token.closing) folderText = StringBuilder()
                    else {
                        pendingFolder = cleanText(decodeEntities(folderText?.toString().orEmpty()), MAX_FOLDER_NAME)
                            .takeIf(String::isNotBlank)
                        folderText = null
                    }
                "DL" -> if (!token.closing) {
                    if (directoryDepth.size >= MAX_DEPTH + 1)
                        throw PortableBackupException(PortableBackupException.Reason.SIZE)
                    val folder = pendingFolder
                    if (folder != null) folders.add(folder)
                    directoryDepth.addLast(folder != null)
                    pendingFolder = null
                } else {
                    if (directoryDepth.removeLastOrNull() == true) folders.removeAt(folders.lastIndex)
                    pendingFolder = null
                }
                "A" -> if (!token.closing) {
                    anchorUrl = token.attributes["href"]?.take(MAX_URL + 1)
                    anchorText = StringBuilder()
                } else {
                    val href = anchorUrl
                    if (href != null && href.length <= MAX_URL) {
                        val cleanUrl = portableBookmarkUrl(decodeEntities(href))
                        val title = cleanText(decodeEntities(anchorText.toString()), MAX_TITLE).ifBlank {
                            runCatching { URI(cleanUrl).host.orEmpty() }.getOrDefault("")
                        }
                        val path = folders.toList()
                        if (cleanUrl.isNotEmpty() &&
                            path.size <= MAX_DEPTH &&
                            path.all { it.length in 1..MAX_FOLDER_NAME && it.none(Char::isISOControl) } &&
                            path.joinToString(" / ").length <= MAX_FOLDER_PATH
                        ) {
                            if (result.size >= MAX_IMPORT_BOOKMARKS)
                                throw PortableBackupException(PortableBackupException.Reason.SIZE)
                            result.add(BrowserFavoriteHtmlBookmark(cleanUrl, title, path))
                        }
                    }
                    anchorUrl = null
                    anchorText = StringBuilder()
                }
            }
        }
        if (anchorUrl != null || folderText != null) throw PortableBackupException(PortableBackupException.Reason.FORMAT)
        return result
    }

    fun encode(bookmarks: List<BrowserFavoriteHtmlBookmark>): ByteArray {
        if (bookmarks.size > BROWSER_FAVORITE_LIMIT) throw PortableBackupException(PortableBackupException.Reason.SIZE)
        val out = StringBuilder(512)
        out.append("<!DOCTYPE NETSCAPE-Bookmark-file-1>\n")
            .append("<!-- This is an automatically generated file. -->\n")
            .append("<META HTTP-EQUIV=\"Content-Type\" CONTENT=\"text/html; charset=UTF-8\">\n")
            .append("<TITLE>Bookmarks</TITLE>\n<H1>Bookmarks</H1>\n<DL><p>\n")
        val opened = mutableListOf<String>()
        val seen = hashSetOf<String>()
        bookmarks.forEach { bookmark ->
            val url = portableBookmarkUrl(bookmark.url)
            if (url.isEmpty() || !seen.add(url)) return@forEach
            val path = bookmark.folderPath.take(MAX_DEPTH).map { cleanText(it, MAX_FOLDER_NAME) }
                .filter(String::isNotBlank)
            var common = 0
            while (common < opened.size && common < path.size && opened[common] == path[common]) common++
            while (opened.size > common) {
                out.append("</DL><p>\n")
                opened.removeAt(opened.lastIndex)
            }
            while (opened.size < path.size) {
                val name = path[opened.size]
                out.append("<DT><H3>").append(escape(name)).append("</H3>\n<DL><p>\n")
                opened.add(name)
            }
            val title = cleanText(bookmark.title, MAX_TITLE).ifBlank {
                runCatching { URI(url).host.orEmpty() }.getOrDefault("")
            }
            out.append("<DT><A HREF=\"").append(escape(url)).append("\">")
                .append(escape(title)).append("</A>\n")
        }
        while (opened.isNotEmpty()) {
            out.append("</DL><p>\n")
            opened.removeAt(opened.lastIndex)
        }
        out.append("</DL><p>\n")
        return out.toString().toByteArray(Charsets.UTF_8).also {
            if (it.size > MAX_BYTES) throw PortableBackupException(PortableBackupException.Reason.SIZE)
        }
    }

    private data class Token(
        val isTag: Boolean,
        val text: String,
        val name: String = "",
        val closing: Boolean = false,
        val attributes: Map<String, String> = emptyMap(),
    )

    private fun tokenize(html: String): List<Token> {
        val out = ArrayList<Token>()
        var cursor = 0
        while (cursor < html.length) {
            val open = html.indexOf('<', cursor)
            if (open < 0) {
                out += Token(false, html.substring(cursor))
                break
            }
            if (open > cursor) out += Token(false, html.substring(cursor, open))
            if (html.startsWith("<!--", open)) {
                val end = html.indexOf("-->", open + 4)
                if (end < 0) throw PortableBackupException(PortableBackupException.Reason.FORMAT)
                cursor = end + 3
                continue
            }
            val close = findTagEnd(html, open + 1)
                ?: throw PortableBackupException(PortableBackupException.Reason.FORMAT)
            val raw = html.substring(open + 1, close).trim()
            cursor = close + 1
            if (raw.isEmpty() || raw.startsWith("!") || raw.startsWith("?")) continue
            val closing = raw.startsWith("/")
            val body = raw.removePrefix("/").trim()
            val name = body.takeWhile { it.isLetterOrDigit() }.uppercase(Locale.ROOT)
            if (name.isEmpty()) continue
            if (!closing && name in setOf("SCRIPT", "STYLE")) {
                val end = Regex("</$name\\s*>", RegexOption.IGNORE_CASE).find(html, cursor)
                    ?: throw PortableBackupException(PortableBackupException.Reason.FORMAT)
                cursor = end.range.last + 1
                continue
            }
            out += Token(true, "", name, closing, if (!closing) parseAttributes(body.drop(name.length)) else emptyMap())
            if (out.size > MAX_TOKENS) throw PortableBackupException(PortableBackupException.Reason.SIZE)
        }
        return out
    }

    private fun findTagEnd(text: String, from: Int): Int? {
        var quote: Char? = null
        for (i in from until text.length) {
            val ch = text[i]
            if (quote != null) {
                if (ch == quote) quote = null
            } else when (ch) {
                '"', '\'' -> quote = ch
                '>' -> return i
            }
        }
        return null
    }

    private fun parseAttributes(input: String): Map<String, String> {
        val out = linkedMapOf<String, String>()
        var i = 0
        while (i < input.length) {
            while (i < input.length && (input[i].isWhitespace() || input[i] == '/')) i++
            val start = i
            while (i < input.length && (input[i].isLetterOrDigit() || input[i] in "-_:")) i++
            if (start == i) { i++; continue }
            val name = input.substring(start, i).lowercase(Locale.ROOT)
            while (i < input.length && input[i].isWhitespace()) i++
            if (i >= input.length || input[i] != '=') continue
            i++
            while (i < input.length && input[i].isWhitespace()) i++
            val value = if (i < input.length && input[i] in "\"'") {
                val quote = input[i++]
                val valueStart = i
                while (i < input.length && input[i] != quote) i++
                input.substring(valueStart, i).also { if (i < input.length) i++ }
            } else {
                val valueStart = i
                while (i < input.length && !input[i].isWhitespace() && input[i] != '>') i++
                input.substring(valueStart, i)
            }
            if (value.length <= MAX_URL && name !in out) out[name] = value
        }
        return out
    }

    private fun cleanText(value: String, max: Int): String =
        value.filterNot { it.isISOControl() || it.category == CharCategory.FORMAT }.trim().take(max)

    private fun appendText(target: StringBuilder, value: String, max: Int) {
        val remaining = (max * 12 - target.length).coerceAtLeast(0)
        target.append(value, 0, minOf(remaining, value.length))
    }

    private fun decodeEntities(value: String): String = Regex("&(#x[0-9a-fA-F]{1,6}|#\\d{1,7}|amp|lt|gt|quot|apos|nbsp);")
        .replace(value) { match ->
            val entity = match.groupValues[1]
            when {
                entity.equals("amp", true) -> "&"
                entity.equals("lt", true) -> "<"
                entity.equals("gt", true) -> ">"
                entity.equals("quot", true) -> "\""
                entity.equals("apos", true) -> "'"
                entity.equals("nbsp", true) -> " "
                entity.startsWith("#x", true) -> entity.drop(2).toIntOrNull(16)?.let(::codePoint) ?: ""
                entity.startsWith("#") -> entity.drop(1).toIntOrNull()?.let(::codePoint) ?: ""
                else -> ""
            }
        }

    private fun codePoint(value: Int): String =
        if (value in 1..0x10FFFF && value !in 0xD800..0xDFFF) String(Character.toChars(value)) else ""

    private fun escape(value: String): String = buildString {
        value.forEach {
            append(when (it) {
                '&' -> "&amp;"
                '<' -> "&lt;"
                '>' -> "&gt;"
                '"' -> "&quot;"
                '\'' -> "&#39;"
                else -> it.toString()
            })
        }
    }

    private fun readLimited(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(2048)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) return out.toByteArray()
            if (count == 0) {
                val next = input.read()
                if (next < 0) return out.toByteArray()
                if (out.size() >= MAX_BYTES) throw PortableBackupException(PortableBackupException.Reason.SIZE)
                out.write(next)
            } else {
                if (out.size() + count > MAX_BYTES) throw PortableBackupException(PortableBackupException.Reason.SIZE)
                out.write(buffer, 0, count)
            }
        }
    }
}

/** Preserves navigable page paths; drops credentials and URL parameters in exported backups. */
internal fun portableBookmarkUrl(raw: String): String {
    val input = raw.trim()
    if (input.length !in 8..2048 || input.any { it.isISOControl() || it.category == CharCategory.FORMAT }) return ""
    val uri = runCatching { URI(input) }.getOrNull() ?: return ""
    val scheme = uri.scheme?.lowercase(Locale.ROOT)
    if (scheme !in setOf("https", "http") || uri.host.isNullOrBlank() || uri.rawUserInfo != null ||
        uri.port !in -1..65535 || uri.port == 0) return ""
    val port = if (uri.port != -1 && !(scheme == "https" && uri.port == 443) &&
        !(scheme == "http" && uri.port == 80)) ":${uri.port}" else ""
    val path = uri.rawPath.orEmpty().takeUnless { it == "/" }.orEmpty()
    // These common credential-bearing route segments have no place in the export.
    val eligible = path.split('/').none {
        it.equals("token", true) || it.equals("reset-password", true) || it.equals("oauth", true)
    }
    return "$scheme://${uri.host.lowercase(Locale.ROOT)}$port" + if (eligible) path else ""
}
