package com.reivex.browser.offline

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

internal class OfflineManifestTooLarge : IOException("Manifest too large")

/**
 * Versioned offline transfer package.
 *
 * Callers must copy an imported SAF stream to a bounded local staging file before decode().
 * Export should encode to a cache staging file, then copy that completed file to the SAF URI.
 * Neither operation performs network access or opens an imported page.
 */
internal object OfflinePackageCodec {
    const val VERSION = 1
    private const val FOLDER_VERSION = 2
    private const val HIGHLIGHT_VERSION = 3
    const val MAX_PAGES = 50
    const val MAX_PAGE_BYTES = BrowserOfflineStore.MAX_PAGE
    const val MAX_TOTAL_BYTES = 200L * 1024 * 1024
    const val MAX_MANIFEST_BYTES = 64L * 1024
    const val MAX_PACKAGE_BYTES = MAX_TOTAL_BYTES + 1024L * 1024
    private const val MANIFEST = "manifest.json"
    private const val PAYLOAD_PREFIX = "pages/"
    private const val READ_BUFFER = 32 * 1024

    internal data class ExportItem(val page: OfflinePage, val archive: File)

    internal data class ImportedPage(
        val title: String,
        val site: String,
        val savedAt: Long,
        val collection: String,
        val tags: List<String>,
        val notes: String,
        val isRead: Boolean,
        val isArticle: Boolean,
        val archive: File,
        val bytes: Long,
        val sha256: String,
        val folderComponents: List<String> = emptyList(),
        val articleHighlights: OfflineArticleHighlightPolicy.PortableMarks? = null,
    )

    internal data class DecodedPackage(val pages: List<ImportedPage>, val totalBytes: Long)

    /**
     * Writes a complete local staging package via a same-directory temporary file.
     * `allowedArchiveRoot` must be the store's profile directory.
     */
    @Throws(IOException::class)
    fun encode(
        items: List<ExportItem>,
        allowedArchiveRoot: File,
        stagingDestination: File,
        stagingDirectory: File,
        checkpoint: () -> Unit = {},
        makeHighlights: ((OfflinePage, String) -> OfflineArticleHighlightPolicy.PortableMarks?)? = null,
    ) {
        require(items.size in 1..MAX_PAGES) { "Invalid page count" }
        require(items.map { it.page.id }.distinct().size == items.size) { "Duplicate page IDs" }
        require(stagingDirectory.isDirectory) { "Staging directory unavailable" }
        require(stagingDestination.parentFile?.canonicalFile == stagingDirectory.canonicalFile) {
            "Destination must be in staging directory"
        }
        require(!stagingDestination.exists()) { "Destination already exists" }

        val allowedRoot = allowedArchiveRoot.canonicalFile
        var total = 0L
        val severalLevels = items.any { it.page.folderComponents.isNotEmpty() }
        var hasHighlights = false
        val entries = items.mapIndexed { index, item ->
            checkpoint()
            val source = item.archive.canonicalFile
            require(source.parentFile == allowedRoot && source.isFile) { "Archive outside profile store" }
            val length = source.length()
            require(length in 1..MAX_PAGE_BYTES) { "Invalid archive size" }
            total = checkedAdd(total, length)
            require(total <= MAX_TOTAL_BYTES) { "Package exceeds size limit" }

            val page = sanitizePage(item.page)
            val name = payloadName(index)
            val digest = digestFile(source, checkpoint)
            val marks = if (page.isArticle) makeHighlights?.invoke(page, digest) else null
            if (marks != null) hasHighlights = true
            JSONObject()
                .put("entry", name)
                .put("bytes", length)
                .put("sha256", digest)
                .put("title", page.title)
                .put("site", page.site)
                .put("savedAt", page.savedAt)
                .put("collection", page.collection)
                .put("tags", JSONArray(page.tags))
                .put("notes", page.notes)
                .put("isRead", page.isRead)
                .put("isArticle", page.isArticle)
                .apply {
                    if (severalLevels || makeHighlights != null) {
                        val folder = OfflineFolderPathPolicy.create(page.collection, page.folderComponents)
                            ?: throw IOException("Invalid folder metadata")
                        put("folderComponents", JSONArray(folder.components))
                    }
                    if (makeHighlights != null) put("articleHighlights", marks?.let(::encodeHighlights) ?: JSONObject.NULL)
                }
        }

        if (!hasHighlights && makeHighlights != null) entries.forEach {
            it.remove("articleHighlights")
            if (!severalLevels) it.remove("folderComponents")
        }
        val manifest = JSONObject()
            .put("format", "reivex-offline")
            .put("version", if (hasHighlights) HIGHLIGHT_VERSION else if (severalLevels) FOLDER_VERSION else VERSION)
            .put("pages", JSONArray(entries))
            .toString()
            .toByteArray(Charsets.UTF_8)
        if (manifest.size.toLong() > MAX_MANIFEST_BYTES) throw OfflineManifestTooLarge()

        val temp = File(stagingDirectory, stagingDestination.name + ".part")
        require(temp.parentFile?.canonicalFile == stagingDirectory.canonicalFile && !temp.exists())
        try {
            ZipOutputStream(FileOutputStream(temp)).use { zip ->
                zip.putNextEntry(ZipEntry(MANIFEST))
                zip.write(manifest)
                zip.closeEntry()

                items.forEachIndexed { index, item ->
                    checkpoint()
                    val expected = entries[index].getString("sha256")
                    val expectedBytes = entries[index].getLong("bytes")
                    zip.putNextEntry(ZipEntry(payloadName(index)))
                    val digest = MessageDigest.getInstance("SHA-256")
                    var copied = 0L
                    item.archive.inputStream().buffered().use { input ->
                        val buffer = ByteArray(READ_BUFFER)
                        while (true) {
                            checkpoint()
                            val count = input.read(buffer)
                            if (count < 0) break
                            copied = checkedAdd(copied, count.toLong())
                            if (copied > expectedBytes) throw IOException("Archive changed during export")
                            digest.update(buffer, 0, count)
                            zip.write(buffer, 0, count)
                        }
                    }
                    zip.closeEntry()
                    if (copied != expectedBytes || hex(digest.digest()) != expected) {
                        throw IOException("Archive changed during export")
                    }
                }
            }
            checkpoint()
            if (temp.length() > MAX_PACKAGE_BYTES) throw IOException("Package exceeds size limit")
            if (stagingDestination.exists() || !temp.renameTo(stagingDestination)) {
                throw IOException("Cannot finalize package")
            }
        } catch (failure: Exception) {
            temp.delete()
            if (failure is IOException || failure is CancellationException) throw failure
            throw IOException("Cannot create offline package", failure)
        } finally {
            temp.delete()
        }
    }

    /**
     * Validates a local staged ZIP and extracts payloads into an empty private staging directory.
     * The caller must treat the returned MHTML files as untrusted and apply its own storage quota
     * and duplicate policy before committing any page to the profile store.
     */
    @Throws(IOException::class)
    fun decode(
        packageFile: File, stagingDirectory: File, nowMillis: Long = System.currentTimeMillis(),
        checkpoint: () -> Unit = {},
    ): DecodedPackage {
        require(packageFile.isFile && packageFile.length() in 1..MAX_PACKAGE_BYTES) {
            "Invalid package size"
        }
        require(stagingDirectory.isDirectory && stagingDirectory.list()?.isEmpty() == true) {
            "Staging directory must be empty"
        }

        val stagedRoot = stagingDirectory.canonicalFile
        try {
            checkpoint()
            checkDirectorySize(packageFile)
            ZipFile(packageFile).use { zip ->
                val entries = zip.entries().asSequence().take(MAX_PAGES + 2).toList()
                if (entries.size !in 2..(MAX_PAGES + 1)) throw IOException("Invalid entry count")

                val byName = LinkedHashMap<String, ZipEntry>()
                for (entry in entries) {
                    if (entry.isDirectory || entry.name.startsWith("/") ||
                        entry.name.contains('\\') || entry.name.split('/').any { it == ".." || it == "." } ||
                        entry.extra?.isNotEmpty() == true || entry.comment != null ||
                        entry.method !in setOf(ZipEntry.DEFLATED, ZipEntry.STORED) ||
                        byName.put(entry.name, entry) != null
                    ) throw IOException("Invalid archive entry")
                }

                val manifestEntry = byName[MANIFEST] ?: throw IOException("Missing manifest")
                if (manifestEntry.size !in 1..MAX_MANIFEST_BYTES) throw IOException("Invalid manifest size")
                val manifestBytes = zip.getInputStream(manifestEntry).use {
                    readBounded(it, MAX_MANIFEST_BYTES, checkpoint)
                }
                val root = try {
                    JSONObject(String(manifestBytes, Charsets.UTF_8))
                } catch (failure: Exception) {
                    throw IOException("Invalid manifest", failure)
                }
                requireKeys(root, setOf("format", "version", "pages"))
                val version = root.optInt("version", -1)
                if (root.optString("format") != "reivex-offline" ||
                    version !in setOf(VERSION, FOLDER_VERSION, HIGHLIGHT_VERSION) ||
                    (version == HIGHLIGHT_VERSION && root.opt("version") != HIGHLIGHT_VERSION)
                ) throw IOException("Unsupported package version")

                val pagesJson = root.optJSONArray("pages") ?: throw IOException("Missing page list")
                if (pagesJson.length() !in 1..MAX_PAGES || entries.size != pagesJson.length() + 1) {
                    throw IOException("Invalid page count")
                }

                val expectedNames = linkedSetOf(MANIFEST)
                val result = ArrayList<ImportedPage>(pagesJson.length())
                var total = 0L

                for (index in 0 until pagesJson.length()) {
                    checkpoint()
                    val item = pagesJson.optJSONObject(index) ?: throw IOException("Invalid page metadata")
                    requireKeys(item, setOf(
                        "entry", "bytes", "sha256", "title", "site", "savedAt", "collection",
                        "tags", "notes", "isRead", "isArticle",
                    ) + when (version) {
                        HIGHLIGHT_VERSION -> setOf("folderComponents", "articleHighlights")
                        FOLDER_VERSION -> setOf("folderComponents")
                        else -> emptySet()
                    })

                    val expectedName = payloadName(index)
                    if (item.optString("entry") != expectedName) throw IOException("Unexpected payload name")
                    expectedNames += expectedName

                    val expectedBytes = item.optLong("bytes", -1)
                    if (expectedBytes !in 1..MAX_PAGE_BYTES) throw IOException("Invalid page size")
                    total = checkedAdd(total, expectedBytes)
                    if (total > MAX_TOTAL_BYTES) throw IOException("Package exceeds size limit")

                    val zipEntry = byName[expectedName] ?: throw IOException("Missing payload")
                    if (zipEntry.size != expectedBytes) throw IOException("Payload size mismatch")
                    val hash = item.optString("sha256")
                    if (!HASH.matches(hash)) throw IOException("Invalid payload hash")

                    val title = cleanLabel(item.optString("title"), 160)
                    val site = cleanSite(item.optString("site"))
                    val savedAt = item.optLong("savedAt", 0L).coerceIn(0L, nowMillis.coerceAtLeast(0L))
                    val collection = cleanLabel(item.optString("collection"), 80).ifBlank { "Salvos" }
                    val tagsJson = item.optJSONArray("tags") ?: throw IOException("Invalid tags")
                    if (tagsJson.length() > 16) throw IOException("Too many tags")
                    val tags = (0 until tagsJson.length()).map { i ->
                        cleanLabel(tagsJson.getString(i), 40)
                    }.filter(String::isNotBlank).distinct()
                    val notes = cleanNote(item.optString("notes"))
                    val isRead = item.opt("isRead") as? Boolean ?: throw IOException("Invalid read state")
                    val isArticle = item.opt("isArticle") as? Boolean ?: throw IOException("Invalid article state")
                    val highlights = if (version == HIGHLIGHT_VERSION && !item.isNull("articleHighlights")) {
                        if (!isArticle) throw IOException("Highlights require an article")
                        decodeHighlights(item.optJSONObject("articleHighlights") ?: throw IOException("Invalid highlights"))
                    } else null

                    val output = File(stagedRoot, "import-${index.toString().padStart(8, '0')}.mhtml")
                    if (output.canonicalFile.parentFile != stagedRoot || output.exists()) {
                        throw IOException("Invalid staging path")
                    }
                    val digest = MessageDigest.getInstance("SHA-256")
                    var count = 0L
                    FileOutputStream(output).buffered().use { out ->
                        zip.getInputStream(zipEntry).buffered().use { input ->
                            val buffer = ByteArray(READ_BUFFER)
                            while (true) {
                                checkpoint()
                                val read = input.read(buffer)
                                if (read < 0) break
                                count = checkedAdd(count, read.toLong())
                                if (count > expectedBytes || count > MAX_PAGE_BYTES) {
                                    throw IOException("Payload exceeds declared size")
                                }
                                digest.update(buffer, 0, read)
                                out.write(buffer, 0, read)
                            }
                        }
                    }
                    if (count != expectedBytes || !MessageDigest.isEqual(
                            digest.digest(), decodeHex(hash),
                        )
                    ) throw IOException("Payload integrity check failed")

                    result += ImportedPage(
                        title = title,
                        site = site,
                        savedAt = savedAt,
                        collection = collection,
                        tags = tags,
                        notes = notes,
                        isRead = isRead,
                        isArticle = isArticle,
                        archive = output,
                        bytes = count,
                        sha256 = hash,
                        folderComponents = if (version >= FOLDER_VERSION) {
                            decodeOfflineFolderComponents(collection, item.optJSONArray("folderComponents"))
                                ?: throw IOException("Invalid folder metadata")
                        } else emptyList(),
                        articleHighlights = highlights,
                    )
                }

                if (version == HIGHLIGHT_VERSION && result.none { it.articleHighlights != null }) {
                    throw IOException("Missing highlights")
                }
                if (byName.keys != expectedNames) throw IOException("Unexpected archive entries")
                checkpoint()
                return DecodedPackage(result, total)
            }
        } catch (failure: Exception) {
            stagingDirectory.listFiles()?.forEach { child ->
                if (child.isFile && child.canonicalFile.parentFile == stagedRoot) child.delete()
            }
            if (failure is IOException || failure is CancellationException) throw failure
            throw IOException("Invalid offline package", failure)
        }
    }

    private fun encodeHighlights(value: OfflineArticleHighlightPolicy.PortableMarks): JSONObject =
        JSONObject().put("binding", value.binding).put("ranges", JSONArray().apply {
            value.ranges.forEach { (start, end) -> put(JSONArray().put(start).put(end)) }
        })

    private fun decodeHighlights(value: JSONObject): OfflineArticleHighlightPolicy.PortableMarks {
        requireKeys(value, setOf("binding", "ranges"))
        val binding = value.opt("binding") as? String ?: throw IOException("Invalid highlights binding")
        if (!HASH.matches(binding)) throw IOException("Invalid highlights binding")
        val ranges = value.optJSONArray("ranges") ?: throw IOException("Invalid highlights ranges")
        if (ranges.length() !in 1..OfflineArticleHighlightPolicy.STORED_MARK_LIMIT) throw IOException("Too many highlights")
        var previousEnd = 0
        val decoded = (0 until ranges.length()).map { i ->
            val pair = ranges.optJSONArray(i) ?: throw IOException("Invalid highlight range")
            if (pair.length() != 2) throw IOException("Invalid highlight range")
            val start = pair.opt(0) as? Int ?: throw IOException("Invalid highlight offset")
            val end = pair.opt(1) as? Int ?: throw IOException("Invalid highlight offset")
            if (start < previousEnd || end <= start || end > OfflineArticleHighlightPolicy.STORED_TEXT_LIMIT ||
                end - start > OfflineArticleHighlightPolicy.STORED_LENGTH_LIMIT
            ) throw IOException("Invalid highlight boundaries")
            previousEnd = end
            OfflineArticleHighlightPolicy.PortableRange(start, end)
        }
        return OfflineArticleHighlightPolicy.PortableMarks(binding, decoded)
    }

    private fun sanitizePage(page: OfflinePage): OfflinePage {
        require(page.id.matches(ID)) { "Invalid page ID" }
        return page.copy(
            title = cleanLabel(page.title, 160).ifBlank { "Página" },
            site = cleanSite(page.site),
            savedAt = page.savedAt.coerceAtLeast(0L),
            collection = cleanLabel(page.collection, 80).ifBlank { "Salvos" },
            tags = page.tags.map { cleanLabel(it, 40) }.filter(String::isNotBlank).distinct().take(16),
            notes = cleanNote(page.notes),
        )
    }

    private fun cleanSite(value: String): String {
        val safe = cleanLabel(value, 120)
        if (safe.isBlank() || safe.contains('/') || safe.contains('@') || safe.contains('?') ||
            safe.contains('#') || safe.contains(':')
        ) throw IOException("Invalid site metadata")
        return safe
    }

    private fun cleanLabel(value: String, max: Int): String = value.take(max)
        .filterNot { it.isISOControl() || it.category == CharCategory.FORMAT }.trim()

    private fun cleanNote(value: String): String = value.take(1000)
        .filterNot { (it.isISOControl() && it != '\n') || it.category == CharCategory.FORMAT }.trim()

    private fun requireKeys(value: JSONObject, keys: Set<String>) {
        val actual = value.keys().asSequence().toSet()
        if (actual != keys) throw IOException("Unexpected metadata fields")
    }

    /** Reject oversized indexes before ZipFile can allocate their entries. Packages have no ZIP comment. */
    private fun checkDirectorySize(file: File) = RandomAccessFile(file, "r").use { input ->
        val endOffset = input.length() - 22
        if (endOffset < 0) throw IOException("Missing ZIP directory")
        input.seek(endOffset)
        val end = ByteArray(22)
        input.readFully(end)
        val data = java.nio.ByteBuffer.wrap(end).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        if (data.int != 0x06054b50 || data.short.toInt() != 0 || data.short.toInt() != 0)
            throw IOException("Invalid ZIP directory")
        val diskEntries = data.short.toInt() and 0xffff
        val entries = data.short.toInt() and 0xffff
        val bytes = data.int.toLong() and 0xffffffffL
        val offset = data.int.toLong() and 0xffffffffL
        if (entries !in 2..(MAX_PAGES + 1) || diskEntries != entries ||
            bytes !in (entries * 46L)..131_072L || offset + bytes != endOffset || data.short.toInt() != 0
        ) throw IOException("Invalid ZIP directory size")
    }

    private fun digestFile(file: File, checkpoint: () -> Unit): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(READ_BUFFER)
            while (true) {
                checkpoint()
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return hex(digest.digest())
    }

    private fun readBounded(input: java.io.InputStream, limit: Long, checkpoint: () -> Unit): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(READ_BUFFER)
        var total = 0L
        while (true) {
            checkpoint()
            val count = input.read(buffer)
            if (count < 0) break
            total = checkedAdd(total, count.toLong())
            if (total > limit) throw IOException("Entry exceeds size limit")
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    private fun payloadName(index: Int) = PAYLOAD_PREFIX + index.toString().padStart(8, '0') + ".mhtml"
    private fun checkedAdd(a: Long, b: Long): Long =
        if (b < 0 || a > Long.MAX_VALUE - b) throw IOException("Size overflow") else a + b

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
    private fun decodeHex(value: String): ByteArray =
        ByteArray(value.length / 2) { i -> value.substring(i * 2, i * 2 + 2).toInt(16).toByte() }

    private val HASH = Regex("[0-9a-f]{64}")
    private val ID = Regex("[0-9a-f]{32}")
}
