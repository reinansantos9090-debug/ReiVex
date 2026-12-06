package com.reivex.browser.torrentsearch

import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import com.reivex.browser.util.parseBoundedXml
import com.reivex.browser.torrent.torrentMagnetInput
import okhttp3.OkHttpClient
import okhttp3.Request
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler

/** A single, explicitly supplied Torznab API endpoint. This class has no persistence. */
class TorznabSearch(
    private val client: OkHttpClient = safeClient(),
) {
    /** Search happens only when called by the user. API keys are kept only in this call's memory. */
    fun search(endpoint: String, query: String, apiKey: String = ""): List<TorznabResult> {
        val normalizedQuery = query.trim()
        require(normalizedQuery.isNotEmpty()) { "Digite o que deseja pesquisar." }
        require(normalizedQuery.length <= MAX_QUERY_CHARS) { "A pesquisa é muito longa." }
        val key = apiKey.trim()
        require(key.length <= MAX_API_KEY_CHARS) { "A chave de API é muito longa." }
        val url = buildSearchUrl(endpoint, normalizedQuery, key)
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/rss+xml, application/xml, text/xml;q=0.9")
            .header("User-Agent", "ReiVex-TorznabSearch/1.0")
            .get()
            .build()

        return client.newCall(request).execute().use { response ->
            require(response.isSuccessful) {
                // Do not include the URL or response body: both may contain provider credentials.
                "O provedor respondeu HTTP ${response.code}. Verifique o endereço e a chave configurados."
            }
            val body = requireNotNull(response.body) { "O provedor retornou uma resposta vazia." }
            require(body.contentLength() == -1L || body.contentLength() <= MAX_RESPONSE_BYTES) {
                "A resposta do provedor excede o limite de segurança."
            }
            val bytes = body.byteStream().use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8 * 1024)
                var total = 0
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    require(total <= MAX_RESPONSE_BYTES) { "A resposta do provedor excede o limite de segurança." }
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
            parseResults(bytes)
        }
    }

    companion object {
        const val MAX_RESPONSE_BYTES = 1_048_576
        const val MAX_RESULTS = 100
        const val MAX_QUERY_CHARS = 160
        private const val MAX_API_KEY_CHARS = 512
        private const val MAX_ENDPOINT_CHARS = 2_048
        private const val MAX_MAGNET_CHARS = 4_096

        /** Accept the full API endpoint copied from a user-managed Torznab provider. */
        fun buildSearchUrl(endpoint: String, query: String, apiKey: String = ""): okhttp3.HttpUrl {
            val raw = endpoint.trim()
            require(raw.length in 1..MAX_ENDPOINT_CHARS) { "Informe o endereço Torznab do seu provedor." }
            val parsed = raw.toHttpUrlOrNull() ?: throw IllegalArgumentException("O endereço do provedor não é válido.")
            require(parsed.scheme == "https" || parsed.scheme == "http") { "Use um endereço HTTP ou HTTPS." }
            require(parsed.username.isEmpty() && parsed.password.isEmpty()) { "Remova usuário e senha do endereço." }
            require(parsed.fragment == null) { "Remova o fragmento (#...) do endereço." }
            require(parsed.encodedPath.endsWith("/api", ignoreCase = true)) {
                "Use o endereço completo da API Torznab, terminado em /api."
            }
            val key = apiKey.trim()
            require(key.isEmpty() || parsed.isHttps) {
                "Por segurança, a chave de API só pode ser enviada por HTTPS."
            }
            require(query.isNotBlank() && query.length <= MAX_QUERY_CHARS) { "A pesquisa está vazia ou é muito longa." }

            val builder = parsed.newBuilder()
                // Remove any embedded key supplied as part of a copied URL. The separate in-memory field wins.
                .removeAllQueryParameters("apikey")
                .removeAllQueryParameters("t")
                .removeAllQueryParameters("q")
                .removeAllQueryParameters("extended")
                .addQueryParameter("t", "search")
                .addQueryParameter("q", query.trim())
                .addQueryParameter("extended", "1")
            if (key.isNotEmpty()) builder.addQueryParameter("apikey", key)
            return builder.build()
        }

        fun parseResults(xml: ByteArray): List<TorznabResult> {
            require(xml.size <= MAX_RESPONSE_BYTES) { "A resposta do provedor excede o limite de segurança." }
            val handler = ResultHandler()
            parseBoundedXml(xml, handler)
            return handler.results
        }

        // Magnet links use an opaque URI scheme. Reuse the same parser as
        // the Torrent editor so malformed fields and unsupported peers/trackers
        // are never offered on the search screen.
        fun validateMagnet(raw: String?): String? =
            raw?.takeIf { it.length in 1..MAX_MAGNET_CHARS }
                ?.let(::torrentMagnetInput)?.source

        private fun safeClient() = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
}

data class TorznabResult(val title: String, val magnetUri: String)

private class ResultHandler : DefaultHandler() {
    val results = mutableListOf<TorznabResult>()
    private var inItem = false
    private val text = StringBuilder()
    private var title: String? = null
    private var link: String? = null
    private var magnetAttribute: String? = null
    private var itemCount = 0

    override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes) {
        val tag = (localName?.takeIf { it.isNotBlank() } ?: qName.orEmpty()).substringAfter(':').lowercase(Locale.ROOT)
        text.setLength(0)
        if (tag == "item") {
            itemCount++
            if (itemCount > TorznabSearch.MAX_RESULTS) throw org.xml.sax.SAXException("Too many results")
            inItem = true
            title = null
            link = null
            magnetAttribute = null
        } else if (inItem && tag == "link") {
            link = attributes.getValue("href")?.take(4_096)
        } else if (inItem && tag == "enclosure") {
            val candidate = attributes.getValue("url")
            if (TorznabSearch.validateMagnet(candidate) != null) link = candidate
        } else if (inItem && tag == "attr" && attributes.getValue("name").equals("magneturl", ignoreCase = true)) {
            magnetAttribute = attributes.getValue("value")?.take(4_096)
        }
    }

    override fun characters(ch: CharArray, start: Int, length: Int) {
        if (text.length < 8_192) text.append(ch, start, minOf(length, 8_192 - text.length))
    }

    override fun endElement(uri: String?, localName: String?, qName: String?) {
        val tag = (localName?.takeIf { it.isNotBlank() } ?: qName.orEmpty()).substringAfter(':').lowercase(Locale.ROOT)
        if (inItem && tag == "title") title = text.toString().trim().take(240)
        if (inItem && tag == "link" && link.isNullOrBlank()) link = text.toString().trim().take(4_096)
        if (inItem && tag == "item") {
            val magnet = TorznabSearch.validateMagnet(magnetAttribute) ?: TorznabSearch.validateMagnet(link)
            if (magnet != null) results += TorznabResult(title?.ifBlank { null } ?: "Resultado sem título", magnet)
            inItem = false
        }
        text.setLength(0)
    }
}
