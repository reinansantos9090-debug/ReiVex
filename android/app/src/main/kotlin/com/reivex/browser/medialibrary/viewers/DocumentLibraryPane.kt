package com.reivex.browser.medialibrary.viewers

import androidx.compose.foundation.background
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.util.Xml
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.reivex.browser.downloads.normalizedLibraryExtension
import com.reivex.browser.medialibrary.archive.SafeZipPathPolicy
import com.reivex.browser.medialibrary.archive.libraryFileName
import com.reivex.browser.ui.components.VexEmptyState
import com.reivex.browser.ui.components.VexScreenHeader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URI
import java.net.URLDecoder
import java.util.zip.ZipInputStream

private data class Reading(val bitmap: Bitmap? = null, val pages: Int = 0, val renderedPage: Int = 0, val text: String? = null,
                           val truncated: Boolean = false, val error: String? = null)

internal enum class DocumentPreviewKind { PDF, EPUB, TEXT }

/** The supported formats shared by document rendering and file-manager routing. */
internal fun documentPreviewKind(name: String, mime: String?): DocumentPreviewKind? {
    val extension = normalizedLibraryExtension(name)
    val type = mime.orEmpty().substringBefore(';').trim().lowercase(java.util.Locale.ROOT)
    if (extension in setOf("doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp", "rtf") ||
        type in setOf("application/msword", "application/rtf", "application/vnd.ms-excel",
            "application/vnd.ms-powerpoint", "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            "application/vnd.oasis.opendocument.text", "application/vnd.oasis.opendocument.spreadsheet",
            "application/vnd.oasis.opendocument.presentation")) return null
    val byExtension = when {
        extension == "pdf" -> DocumentPreviewKind.PDF
        extension == "epub" -> DocumentPreviewKind.EPUB
        extension in setOf("txt", "md", "csv", "srt", "ass", "vtt", "log", "json", "xml", "html", "htm") ->
            DocumentPreviewKind.TEXT
        else -> null
    }
    val byMime = when (type) {
        "application/pdf" -> DocumentPreviewKind.PDF
        "application/epub+zip" -> DocumentPreviewKind.EPUB
        else -> if (type.startsWith("text/")) DocumentPreviewKind.TEXT else null
    }
    if (byExtension != null && byMime != null && byExtension != byMime) return null
    return byMime ?: byExtension
}

@Composable
internal fun DocumentLibraryPane(selected: Uri?, files: List<Uri>, onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    var title by remember(selected) { mutableStateOf("Documento") }
    var page by rememberSaveable(selected) { mutableIntStateOf(0) }
    var query by rememberSaveable(selected) { mutableStateOf("") }
    val present = selected?.takeIf { it in files && it.scheme == "content" }
    val requestedPage = page
    val reading by key(present, requestedPage) {
        produceState<Reading?>(null) {
            if (present == null) {
                value = Reading(error = "Documento indisponível.")
                return@produceState
            }
            val info = withContext(Dispatchers.IO) {
                libraryFileName(context, present) to runCatching { context.contentResolver.getType(present) }.getOrNull()
            }
            title = info.first
            val format = documentPreviewKind(info.first, info.second)
            value = withContext(Dispatchers.IO) {
                try {
                    when (format) {
                        DocumentPreviewKind.PDF -> readPdf(context, present, requestedPage)
                        DocumentPreviewKind.EPUB -> {
                            val stream = context.contentResolver.openInputStream(present) ?: error("Sem acesso.")
                            val active = coroutineContext
                            stream.use { readEpubText(it) { active.ensureActive() } }
                        }
                        DocumentPreviewKind.TEXT -> {
                            val stream = context.contentResolver.openInputStream(present) ?: error("Sem acesso.")
                            stream.use { input ->
                                val bytes = readBounded(input, MAX_DISPLAY + 1, truncate = true)
                                Reading(text = bytes.take(MAX_DISPLAY).toByteArray().toString(Charsets.UTF_8).removePrefix("\uFEFF"),
                                    truncated = bytes.size > MAX_DISPLAY)
                            }
                        }
                        null -> Reading(error = "Formato sem leitor interno. Use “Abrir em outro app” na lista.")
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: SecurityException) {
                    Reading(error = "O ReiVex perdeu acesso a este arquivo.")
                } catch (_: Exception) {
                    Reading(error = "Arquivo inválido, protegido ou acima do limite de leitura.")
                }
            }
        }
    }
    Column(Modifier.fillMaxSize()) {
        VexScreenHeader("Documentos", title, onBack)
        val result = reading
        when {
            result == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            result.error != null -> VexEmptyState("Não foi possível ler", result.error)
            result.bitmap != null -> {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).background(MaterialTheme.colorScheme.surfaceContainerLow, MaterialTheme.shapes.medium),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceEvenly) {
                    TextButton(enabled = result.renderedPage > 0, onClick = { page = result.renderedPage - 1 }) { Text("Anterior") }
                    Text("${result.renderedPage + 1} / ${result.pages}", style = MaterialTheme.typography.labelLarge)
                    TextButton(enabled = result.renderedPage + 1 < result.pages, onClick = { page = result.renderedPage + 1 }) { Text("Próxima") }
                }
                Image(result.bitmap.asImageBitmap(), "Página ${result.renderedPage + 1}", Modifier.weight(1f).fillMaxWidth().padding(8.dp))
            }
            else -> {
                OutlinedTextField(query, { query = it.take(120) }, label = { Text("Buscar neste documento") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
                if (result.truncated) Text("Prévia limitada aos primeiros 512 mil caracteres.", Modifier.padding(horizontal = 16.dp))
                val chunks = remember(result.text, query) {
                    documentSearchChunks(result.text.orEmpty(), query)
                }
                if (chunks.isEmpty()) VexEmptyState("Nenhum texto encontrado", "Tente outro termo ou confira o arquivo.")
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(chunks) { text -> SelectionContainer { Text(text) } }
                }
            }
        }
    }
}

private fun readPdf(context: Context, uri: Uri, index: Int): Reading {
    val descriptor = context.contentResolver.openFileDescriptor(uri, "r") ?: error("Sem acesso.")
    val renderer = try { PdfRenderer(descriptor) } catch (e: Exception) { descriptor.close(); throw e }
    return renderer.use { pdf ->
        if (pdf.pageCount == 0) return@use Reading(error = "O PDF está vazio.")
        val renderedPage = index.coerceIn(0, pdf.pageCount - 1)
        pdf.openPage(renderedPage).use { page ->
            val scale = minOf(1f, 1700f / page.width, 1700f / page.height)
            val bitmap = Bitmap.createBitmap((page.width * scale).toInt().coerceAtLeast(1),
                (page.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.WHITE)
            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            Reading(bitmap = bitmap, pages = pdf.pageCount, renderedPage = renderedPage)
        }
    }
}

private const val MAX_DISPLAY = 512 * 1024

/** Resolve an EPUB manifest reference against its OPF directory without allowing archive escape. */
internal fun resolveEpubChapterPath(opfPath: String, href: String, storedPaths: Set<String>): String? = runCatching {
    val reference = URI(href)
    if (reference.isAbsolute || reference.rawAuthority != null || reference.rawPath.isNullOrEmpty() ||
        reference.rawPath.startsWith('/') || '\\' in reference.rawPath) return null

    // Decode path escapes only after URI parsing so encoded query/fragment delimiters remain data.
    val decoded = URLDecoder.decode(reference.rawPath.replace("+", "%2B"), Charsets.UTF_8.name())
    if (decoded.startsWith('/') || '\\' in decoded || decoded.any(Char::isISOControl)) return null
    val segments = ArrayDeque<String>()
    opfPath.substringBeforeLast('/', "").split('/').filter(String::isNotEmpty).forEach(segments::addLast)
    decoded.split('/').forEach { segment ->
        when (segment) {
            "", "." -> Unit
            ".." -> if (segments.isEmpty()) return null else segments.removeLast()
            else -> segments.addLast(segment)
        }
    }
    val resolved = segments.joinToString("/")
    resolved.takeIf { it.isNotEmpty() && it in storedPaths }
}.getOrNull()

private fun readBounded(input: InputStream, max: Int, truncate: Boolean = false, checkActive: () -> Unit = {}): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (output.size() < max) {
        checkActive()
        val read = input.read(buffer, 0, minOf(buffer.size, max - output.size()))
        if (read < 0) return output.toByteArray()
        output.write(buffer, 0, read)
    }
    require(truncate || input.read() == -1) { "Documento excedeu o limite." }
    return output.toByteArray()
}

private fun readEpubText(input: InputStream, checkActive: () -> Unit): Reading {
    val sources = LinkedHashMap<String, ByteArray>()
    val seen = mutableMapOf<String, Boolean>()
    var total = 0L
    var entries = 0
    ZipInputStream(input.buffered()).use { zip ->
        while (true) {
            checkActive()
            val entry = zip.nextEntry ?: break
            require(++entries <= 1500)
            val path = SafeZipPathPolicy.register(entry.name, entry.isDirectory, seen).joinToString("/")
            if (entry.isDirectory) require(zip.read() == -1)
            else {
                val bytes = readBounded(zip, 4 * 1024 * 1024, checkActive = checkActive)
                total += bytes.size
                require(total <= 40L * 1024 * 1024)
                if (normalizedLibraryExtension(path) in setOf("xml", "opf", "xhtml", "html", "htm")) sources[path] = bytes
            }
        }
    }
    fun parse(path: String, event: (XmlPullParser, Int) -> Unit) {
        val bytes = sources[path] ?: return
        val xml = Xml.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
            setInput(bytes.inputStream(), null)
        }
        var type = xml.eventType
        while (type != XmlPullParser.END_DOCUMENT) {
            checkActive()
            event(xml, type)
            type = xml.next()
        }
    }
    var packagePath: String? = null
    parse("META-INF/container.xml") { xml, type ->
        if (type == XmlPullParser.START_TAG && xml.name == "rootfile" && packagePath == null)
            packagePath = xml.getAttributeValue(null, "full-path")?.takeIf(sources::containsKey)
    }
    val opf = packagePath ?: error("Sem índice.")
    val manifest = mutableMapOf<String, String>()
    val order = mutableListOf<String>()
    parse(opf) { xml, type ->
        if (type == XmlPullParser.START_TAG) when (xml.name) {
            "item" -> {
                val key = xml.getAttributeValue(null, "id")
                val href = xml.getAttributeValue(null, "href")
                val media = xml.getAttributeValue(null, "media-type")
                if (key != null && href != null && media in setOf("application/xhtml+xml", "text/html"))
                    resolveEpubChapterPath(opf, href, sources.keys)?.let { manifest[key] = it }
            }
            "itemref" -> xml.getAttributeValue(null, "idref")?.let(order::add)
        }
    }
    val text = StringBuilder()
    var limited = false
    for (chapter in order.distinct().mapNotNull(manifest::get)) {
        if (text.length >= MAX_DISPLAY) { limited = true; break }
        var hidden = -1
        parse(chapter) { xml, type ->
            if (type == XmlPullParser.START_TAG && hidden < 0 && xml.name in setOf("head", "script", "style", "iframe", "svg")) hidden = xml.depth
            if (type == XmlPullParser.END_TAG && hidden == xml.depth) hidden = -1
            if (hidden < 0 && text.length < MAX_DISPLAY) {
                if (type == XmlPullParser.TEXT) text.append(xml.text.orEmpty().take(MAX_DISPLAY - text.length))
                if (type == XmlPullParser.END_TAG && xml.name in setOf("p", "h1", "h2", "h3", "li", "div")) text.append('\n')
            }
        }
        if (text.length >= MAX_DISPLAY) limited = true
        if (text.length < MAX_DISPLAY) text.append("\n\n")
    }
    return Reading(text = text.toString().trim().take(MAX_DISPLAY), truncated = limited)
}
