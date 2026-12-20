package com.reivex.browser.filehub.webdav

import android.util.Xml
import kotlinx.coroutines.CancellationException
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.Response
import org.xmlpull.v1.XmlPullParser
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import com.reivex.browser.proxy.DownloadTransferProxy
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import okio.ByteString.Companion.encodeUtf8
import java.util.concurrent.TimeUnit

/**
 * Read-only browser for one directory explicitly entered by the user.
 *
 * The supplied URL is the authorization boundary. Only HTTPS is accepted;
 * the system TLS trust store is used unchanged. Credentials live in this
 * in-memory session. An explicit queue handoff can place credentials in the
 * protected download store only after the user selects that alternative.
 */
class WebDavBrowserSession internal constructor(
    authorizedDirectoryUrl: String,
    credentials: WebDavCredentials?,
    downloadCallFactory: Call.Factory?,
    private val transferProxy: DownloadTransferProxy? = null,
) : Closeable {
    constructor(authorizedDirectoryUrl: String, credentials: WebDavCredentials? = null) :
        this(authorizedDirectoryUrl, credentials, null)

    private val sessionToken = Any()
    private val queueScope = java.util.UUID.randomUUID().toString()
    private val rootUrl: HttpUrl = WebDavAddress.authorizedRoot(authorizedDirectoryUrl)
        ?: throw IllegalArgumentException("Enter an HTTPS WebDAV directory URL without credentials, query, or fragment.")
    @Volatile private var credentials: WebDavCredentials? = credentials
    @Volatile private var closed = false
    private val callsLock = Any()
    private val calls = mutableSetOf<Call>()
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .apply { transferProxy?.configure(this, rootUrl.toUrl()) }
        .build()
    private val downloadCalls = downloadCallFactory ?: client.newBuilder()
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    /** The first directory the user explicitly authorized. */
    val root: WebDavDirectory
        get() = WebDavDirectory(sessionToken, rootUrl)

    /**
     * Lists exactly the current directory and its immediate children (Depth: 1).
     * The response body and parsed entry count are bounded.
     */
    fun list(directory: WebDavDirectory = root): WebDavListing {
        ensureOpen()
        if (directory.sessionToken !== sessionToken ||
            !WebDavAddress.isWithin(directory.url, rootUrl)
        ) return WebDavListing.Failure(WebDavFailure.OUTSIDE_AUTHORIZED_DIRECTORY)

        val body = "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
            "<d:propfind xmlns:d=\"DAV:\"><d:prop>" +
            "<d:resourcetype/><d:displayname/><d:getcontentlength/>" +
            "<d:getlastmodified/></d:prop></d:propfind>"
        val requestBuilder = Request.Builder()
            .url(directory.url)
            .header("Depth", "1")
            .header("Accept", "application/xml")
            .method("PROPFIND", body.toRequestBody("application/xml; charset=utf-8".toMediaType()))

        credentials?.let { requestBuilder.header("Authorization", it.authorizationValue()) }

        return try {
            execute(client, requestBuilder.build()) { response, _ ->
                if (response.isRedirect) return WebDavListing.Failure(WebDavFailure.REDIRECT_REFUSED)
                if (response.code != 207 && response.code != 200) {
                    return WebDavListing.Failure(WebDavFailure.SERVER_REJECTED)
                }
                val responseBody = response.body
                    ?: return WebDavListing.Failure(WebDavFailure.INVALID_RESPONSE)
                val bytes = responseBody.byteStream().use { readLimited(it, MAX_XML_BYTES) }
                    ?: return WebDavListing.Failure(WebDavFailure.RESPONSE_TOO_LARGE)
                WebDavXml.parse(bytes, directory.url, rootUrl, sessionToken)
                    ?: WebDavListing.Failure(WebDavFailure.INVALID_RESPONSE)
            }
        } catch (_: IOException) {
            WebDavListing.Failure(WebDavFailure.CONNECTION_FAILED)
        } catch (_: Exception) {
            WebDavListing.Failure(WebDavFailure.INVALID_RESPONSE)
        }
    }

    /** Parent navigation stops at the user-authorized root. */
    fun parent(directory: WebDavDirectory): WebDavDirectory? {
        ensureOpen()
        if (directory.sessionToken !== sessionToken ||
            !WebDavAddress.isWithin(directory.url, rootUrl) ||
            WebDavAddress.samePath(directory.url, rootUrl)
        ) return null
        val segments = directory.url.encodedPathSegments.filter { it.isNotEmpty() }
        val parentSegments = segments.dropLast(1)
        val parentPath = "/" + parentSegments.joinToString("/") + "/"
        val parent = directory.url.newBuilder().encodedPath(parentPath).build()
        return parent.takeIf { WebDavAddress.isWithin(it, rootUrl) }
            ?.let { WebDavDirectory(sessionToken, it) }
    }

    /** Opens a directory entry that came from this session's vetted listing. */
    fun open(entry: WebDavEntry): WebDavDirectory? {
        ensureOpen()
        if (entry.sessionToken !== sessionToken || !entry.isCollection ||
            !WebDavAddress.isWithin(entry.url, rootUrl)
        ) return null
        return WebDavDirectory(sessionToken, entry.url)
    }

    /**
     * Creates an explicit, one-use download handoff for a reviewed file.
     * Callers must consume its request headers immediately and must not persist
     * them. No enqueue occurs implicitly.
     */
    fun reviewForDownload(entry: WebDavEntry): WebDavDownloadHandoff? {
        ensureOpen()
        if (entry.sessionToken !== sessionToken || entry.isCollection ||
            !WebDavAddress.isWithin(entry.url, rootUrl)
        ) return null
        return WebDavDownloadHandoff(
            sessionToken = sessionToken,
            url = entry.url,
            displayName = entry.displayName,
            sizeBytes = entry.sizeBytes
        )
    }

    internal fun hasQueueCredentials(): Boolean = credentials != null

    /** Converts the explicit one-use review into a bounded queue request. */
    internal fun consumeForQueue(handoff: WebDavDownloadHandoff): ReviewedWebDavQueueDownload? =
        synchronized(callsLock) {
            if (closed || !WebDavAddress.isWithin(handoff.url, rootUrl) ||
                !handoff.claim(sessionToken)) return@synchronized null
            val headers = credentials?.let { mapOf("Authorization" to it.authorizationValue()) }.orEmpty()
            ReviewedWebDavQueueDownload(handoff.url.toString(), handoff.displayName,
                handoff.sizeBytes, headers, queueScope)
        }

    /**
     * Opens the selected destination only after validating the reviewed response.
     * This method owns the returned stream and closes it before reporting success.
     */
    fun downloadTo(
        handoff: WebDavDownloadHandoff,
        openOutput: () -> OutputStream?,
        checkCancellation: () -> Unit = {},
        maxBytesWhenUnknown: Long = MAX_UNKNOWN_SIZE_BYTES,
        freeSpaceBytes: (() -> Long?)? = null
    ): WebDavTransferResult {
        require(maxBytesWhenUnknown > 0)
        if (closed) return WebDavTransferResult.Failure(WebDavTransferFailure.CONNECTION_FAILED)
        if (!handoff.claim(sessionToken)) {
            return WebDavTransferResult.Failure(WebDavTransferFailure.INVALID_OR_USED_REVIEW)
        }
        if (!WebDavAddress.isWithin(handoff.url, rootUrl)) {
            return WebDavTransferResult.Failure(WebDavTransferFailure.OUTSIDE_AUTHORIZED_DIRECTORY)
        }
        val requestBuilder = Request.Builder().url(handoff.url)
            .header("Accept", "application/octet-stream")
            .header("Accept-Encoding", "identity")
            .get()
        credentials?.let { requestBuilder.header("Authorization", it.authorizationValue()) }
        var destinationMayHaveChanged = false
        return try {
            execute(downloadCalls, requestBuilder.build()) { response, call ->
                if (response.isRedirect) {
                    return@execute WebDavTransferResult.Failure(WebDavTransferFailure.REDIRECT_REFUSED)
                }
                if (response.code != 200) {
                    return@execute WebDavTransferResult.Failure(WebDavTransferFailure.SERVER_REJECTED)
                }
                val body = response.body
                    ?: return@execute WebDavTransferResult.Failure(WebDavTransferFailure.INVALID_RESPONSE)
                val expected = handoff.sizeBytes
                val declared = body.contentLength()
                if (expected != null && declared >= 0L && declared != expected) {
                    return@execute WebDavTransferResult.Failure(WebDavTransferFailure.SIZE_CHANGED)
                }
                val input = body.byteStream()
                checkCancellation()
                if (closed || call.isCanceled()) {
                    return@execute WebDavTransferResult.Failure(WebDavTransferFailure.CONNECTION_FAILED)
                }
                // A provider may truncate during the open attempt even if it returns no stream.
                destinationMayHaveChanged = true
                val output = try {
                    openOutput()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                } ?: return@execute WebDavTransferResult.Failure(
                    WebDavTransferFailure.DESTINATION_UNAVAILABLE, destinationMayHaveChanged = true
                )
                // Total ceiling even when the listing size is unknown: the
                // declared Content-Length when present, otherwise an
                // absolute cap, so a broken/hostile server cannot stream
                // until the destination fills. When the caller can report
                // free space, also stop before exhausting it.
                val ceiling = expected ?: declared.takeIf { it >= 0L } ?: maxBytesWhenUnknown
                var written = 0L
                var nextSpaceCheck = 0L
                output.use { destination ->
                    checkCancellation()
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        checkCancellation()
                        if (closed || call.isCanceled()) {
                            return@execute WebDavTransferResult.Failure(
                                WebDavTransferFailure.CONNECTION_FAILED, destinationMayHaveChanged = true
                            )
                        }
                        if (count < 0) break
                        written += count
                        if (written > ceiling) {
                            return@execute WebDavTransferResult.Failure(
                                WebDavTransferFailure.SIZE_CHANGED, destinationMayHaveChanged = true
                            )
                        }
                        if (freeSpaceBytes != null && written >= nextSpaceCheck) {
                            nextSpaceCheck = written + SPACE_CHECK_INTERVAL_BYTES
                            val free = runCatching { freeSpaceBytes() }.getOrNull()
                            if (free != null && free < MIN_FREE_SPACE_BYTES) {
                                return@execute WebDavTransferResult.Failure(
                                    WebDavTransferFailure.DESTINATION_UNAVAILABLE,
                                    destinationMayHaveChanged = true
                                )
                            }
                        }
                        destination.write(buffer, 0, count)
                    }
                    if ((expected != null && written != expected) ||
                        (expected == null && declared >= 0L && written != declared)) {
                        return@execute WebDavTransferResult.Failure(
                            WebDavTransferFailure.SIZE_CHANGED, destinationMayHaveChanged = true
                        )
                    }
                    destination.flush()
                }
                WebDavTransferResult.Success(written)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            WebDavTransferResult.Failure(WebDavTransferFailure.CONNECTION_FAILED, destinationMayHaveChanged)
        } catch (_: Exception) {
            WebDavTransferResult.Failure(WebDavTransferFailure.INVALID_RESPONSE, destinationMayHaveChanged)
        }
    }

    override fun close() {
        val pending = synchronized(callsLock) {
            credentials = null
            closed = true
            calls.toList()
        }
        pending.forEach(Call::cancel)
        client.connectionPool.evictAll()
        transferProxy?.close()
    }

    private inline fun <T> execute(callsFactory: Call.Factory, request: Request, block: (Response, Call) -> T): T {
        val call = synchronized(callsLock) {
            if (closed) throw IOException("WebDAV session closed")
            callsFactory.newCall(request).also(calls::add)
        }
        return try {
            val response = call.execute()
            response.body.use { block(response, call) }
        } finally {
            synchronized(callsLock) { calls.remove(call) }
        }
    }

    private fun ensureOpen() {
        check(!closed) { "WebDAV session is closed." }
    }

    private fun readLimited(input: java.io.InputStream, maxBytes: Int): ByteArray? {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) return output.toByteArray()
            if (output.size() + count > maxBytes) return null
            output.write(buffer, 0, count)
        }
    }

    companion object {
        private const val MAX_XML_BYTES = 256 * 1024
        /** Absolute ceiling for a download whose size is unknown (16 GiB). */
        const val MAX_UNKNOWN_SIZE_BYTES = 16L * 1024 * 1024 * 1024
        private const val SPACE_CHECK_INTERVAL_BYTES = 8L * 1024 * 1024
        private const val MIN_FREE_SPACE_BYTES = 64L * 1024 * 1024
    }
}

internal class ReviewedWebDavQueueDownload(
    val url: String,
    val displayName: String,
    val size: Long?,
    val headers: Map<String, String>,
    val scope: String,
) {
    override fun toString(): String = "ReviewedWebDavQueueDownload(<redacted>)"
}

/** Passwords are held only by the active session; toString never reveals them. */
class WebDavCredentials(username: String, password: String) {
    internal val username: String = username
    private val password: String = password

    init {
        require(username.isNotBlank() && ':' !in username && username.length <= 512 && password.length <= 2048)
        require(username.none { it.isISOControl() } && password.none { it.isISOControl() })
    }

    internal fun authorizationValue(): String {
        return "Basic " + (username + ":" + password).encodeUtf8().base64()
    }

    override fun toString(): String = "WebDavCredentials(username=<redacted>, password=<redacted>)"
}

class WebDavDirectory internal constructor(
    internal val sessionToken: Any,
    internal val url: HttpUrl
) {
    val address: String get() = url.toString()
    override fun toString(): String = "WebDavDirectory(address=<redacted>)"
}

class WebDavEntry internal constructor(
    internal val sessionToken: Any,
    internal val url: HttpUrl,
    val displayName: String,
    val isCollection: Boolean,
    val sizeBytes: Long?,
    val lastModified: String?
) {
    val address: String get() = url.toString()
    override fun toString(): String =
        "WebDavEntry(displayName=" + displayName + ", isCollection=" + isCollection + ")"
}

sealed interface WebDavListing {
    data class Success(val entries: List<WebDavEntry>) : WebDavListing
    data class Failure(val reason: WebDavFailure) : WebDavListing
}

enum class WebDavFailure {
    CONNECTION_FAILED,
    REDIRECT_REFUSED,
    SERVER_REJECTED,
    RESPONSE_TOO_LARGE,
    INVALID_RESPONSE,
    OUTSIDE_AUTHORIZED_DIRECTORY
}

sealed interface WebDavTransferResult {
    data class Success(val bytesWritten: Long) : WebDavTransferResult
    data class Failure(
        val reason: WebDavTransferFailure,
        val destinationMayHaveChanged: Boolean = false
    ) : WebDavTransferResult
}

enum class WebDavTransferFailure {
    CONNECTION_FAILED,
    REDIRECT_REFUSED,
    SERVER_REJECTED,
    SIZE_CHANGED,
    INVALID_RESPONSE,
    DESTINATION_UNAVAILABLE,
    INVALID_OR_USED_REVIEW,
    OUTSIDE_AUTHORIZED_DIRECTORY
}

/** One-use SAF handoff tied to the session that produced the reviewed entry. */
class WebDavDownloadHandoff internal constructor(
    internal val sessionToken: Any,
    internal val url: HttpUrl,
    val displayName: String,
    val sizeBytes: Long?
) {
    private var claimed = false

    @Synchronized
    internal fun claim(owner: Any): Boolean {
        if (sessionToken !== owner || claimed) return false
        claimed = true
        return true
    }

    override fun toString(): String =
        "WebDavDownloadHandoff(url=<redacted>, displayName=" + displayName + ", sizeBytes=" + sizeBytes + ")"
}

/** URL and path rules are pure so they can be verified without network access. */
internal object WebDavAddress {
    fun authorizedRoot(input: String): HttpUrl? {
        if (input.length !in 8..4096 || input.any(Char::isISOControl)) return null
        val parsed = input.toHttpUrlOrNull() ?: return null
        if (parsed.scheme != "https" || parsed.username.isNotEmpty() ||
            parsed.password.isNotEmpty() || parsed.query != null || parsed.fragment != null
        ) return null
        val encodedPath = parsed.encodedPath
        if (ENCODED_SEPARATOR.containsMatchIn(encodedPath)) return null
        val rootPath = if (encodedPath.endsWith("/")) encodedPath else encodedPath + "/"
        return parsed.newBuilder().encodedPath(rootPath).build()
    }

    fun isWithin(candidate: HttpUrl, root: HttpUrl): Boolean {
        if (!sameOrigin(candidate, root) || candidate.query != null || candidate.fragment != null) return false
        if (ENCODED_SEPARATOR.containsMatchIn(candidate.encodedPath)) return false
        val rootSegments = root.encodedPathSegments.filter { it.isNotEmpty() }
        val candidateSegments = candidate.encodedPathSegments.filter { it.isNotEmpty() }
        if (candidateSegments.size < rootSegments.size) return false
        return rootSegments.indices.all { index ->
            rootSegments[index].equals(candidateSegments[index], ignoreCase = false)
        }
    }

    fun samePath(left: HttpUrl, right: HttpUrl): Boolean =
        sameOrigin(left, right) &&
            left.encodedPath.trimEnd('/').equals(right.encodedPath.trimEnd('/'), ignoreCase = false)

    fun isDirectChild(candidate: HttpUrl, directory: HttpUrl): Boolean {
        if (!sameOrigin(candidate, directory) || candidate.query != null || candidate.fragment != null) return false
        val parentSegments = directory.encodedPathSegments.filter { it.isNotEmpty() }
        val childSegments = candidate.encodedPathSegments.filter { it.isNotEmpty() }
        return childSegments.size == parentSegments.size + 1 &&
            parentSegments.indices.all { index ->
                parentSegments[index].equals(childSegments[index], ignoreCase = false)
            }
    }

    fun resolveHref(base: HttpUrl, href: String, root: HttpUrl): HttpUrl? {
        if (href.length > 4096 || href.any { it.isISOControl() }) return null
        val resolved = base.resolve(href) ?: return null
        if (resolved.query != null || resolved.fragment != null ||
            resolved.username.isNotEmpty() || resolved.password.isNotEmpty() ||
            !isWithin(resolved, root)
        ) return null
        return resolved
    }

    private fun sameOrigin(a: HttpUrl, b: HttpUrl): Boolean =
        a.scheme == "https" && b.scheme == "https" &&
            a.host.equals(b.host, ignoreCase = true) && a.port == b.port

    private val ENCODED_SEPARATOR = Regex("(?i)%2f|%5c|\\\\")
}

internal object WebDavXml {
    private const val MAX_ENTRIES = 200

    fun parse(
        xml: ByteArray,
        requestUrl: HttpUrl,
        rootUrl: HttpUrl,
        sessionToken: Any
    ): WebDavListing? {
        if (xml.isEmpty() || xml.size > 256 * 1024) return null
        return runCatching {
            val root = readBoundedXml(xml) ?: return null
            if (root.name != "multistatus" || root.namespace != "DAV:") return null
            val responses = root.children("response")
            if (responses.isEmpty() || responses.size > MAX_ENTRIES + 1) return null
            val entries = mutableListOf<WebDavEntry>()
            val received = hashSetOf<HttpUrl>()
            for (response in responses) {
                val hrefText = response.children("href").firstOrNull()?.text?.toString()?.trim()?.takeIf(String::isNotEmpty) ?: continue
                val url = WebDavAddress.resolveHref(requestUrl, hrefText, rootUrl) ?: continue
                if (WebDavAddress.samePath(url, requestUrl)) continue
                if (!WebDavAddress.isDirectChild(url, requestUrl)) continue
                val prop = response.children("propstat").firstNotNullOfOrNull { propstat ->
                    val status = propstat.children("status").firstOrNull()?.text?.toString().orEmpty()
                    propstat.children("prop").firstOrNull().takeIf { status.contains(" 200 ") }
                } ?: continue
                val properties = prop.children("*")
                val displayName = properties.firstOrNull { it.name == "displayname" }
                    ?.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                    ?: url.pathSegments.lastOrNull { it.isNotEmpty() }
                    ?: continue
                val isCollection = properties
                    .firstOrNull { it.name == "resourcetype" }
                    ?.children("collection")?.isNotEmpty() == true
                val size = properties.firstOrNull { it.name == "getcontentlength" }
                    ?.text?.toString()?.trim()?.toLongOrNull()?.takeIf { it >= 0L }
                val modified = properties.firstOrNull { it.name == "getlastmodified" }
                    ?.text?.toString()?.trim()?.takeIf { it.isNotEmpty() && it.length <= 128 }
                val entryUrl = if (isCollection && !url.encodedPath.endsWith("/")) {
                    url.newBuilder().encodedPath(url.encodedPath + "/").build()
                } else url
                if (!received.add(entryUrl)) continue
                val safeName = displayName.filterNot { it.isISOControl() || it.category == CharCategory.FORMAT }
                    .trim().take(180).ifBlank { "Arquivo" }
                entries += WebDavEntry(sessionToken, entryUrl, safeName, isCollection, size, modified)
                if (entries.size > MAX_ENTRIES) return null
            }
            WebDavListing.Success(entries.toList())
        }.getOrNull()
    }

    private class Node(val name: String, val namespace: String) {
        val text = StringBuilder()
        val nested = mutableListOf<Node>()
        fun children(name: String): List<Node> =
            nested.filter { it.namespace == "DAV:" && (name == "*" || it.name == name) }
    }

    /** Android's pull parser explicitly rejects DTDs instead of relying on desktop JAXP flags. */
    private fun readBoundedXml(xml: ByteArray): Node? {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
        parser.setInput(xml.inputStream(), null)
        val stack = ArrayDeque<Node>()
        var root: Node? = null
        var count = 0
        while (++count <= 30_000) {
            when (parser.nextToken()) {
                XmlPullParser.DOCDECL -> return null
                XmlPullParser.START_TAG -> {
                    if (stack.size >= 20 || parser.attributeCount > 32) return null
                    val node = Node(parser.name, parser.namespace.orEmpty())
                    val parent = stack.lastOrNull()
                    if (parent == null) {
                        if (root != null) return null
                        root = node
                    } else parent.nested.add(node)
                    stack.addLast(node)
                }
                XmlPullParser.END_TAG -> if (stack.removeLastOrNull() == null) return null
                XmlPullParser.TEXT, XmlPullParser.CDSECT -> {
                    val value = parser.text.orEmpty()
                    val current = stack.lastOrNull()
                    if (current != null) {
                        if (current.text.length + value.length > 8192) return null
                        current.text.append(value)
                    } else if (value.isNotBlank()) return null
                }
                XmlPullParser.ENTITY_REF -> {
                    val name = parser.name.orEmpty()
                    if (name !in setOf("amp", "apos", "lt", "gt", "quot") && !name.startsWith("#")) return null
                    val value = parser.text ?: return null
                    val current = stack.lastOrNull() ?: return null
                    if (current.text.length + value.length > 8192) return null
                    current.text.append(value)
                }
                XmlPullParser.END_DOCUMENT -> return root.takeIf { stack.isEmpty() }
            }
        }
        return null
    }
}
