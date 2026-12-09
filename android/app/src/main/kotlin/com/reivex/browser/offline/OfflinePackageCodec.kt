package com.reivex.browser.offline

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject

/**
 * Offline transfer package, with folder metadata in v2 and revision links in v3.
 *
 * Callers must copy an imported SAF stream to a bounded local staging file before decode().
 * Export should encode to a cache staging file, then copy that completed file to the SAF URI.
 * Neither operation performs network access or opens an imported page.
 */
internal object OfflinePackageCodec {
    const val VERSION = 1
    private const val FOLDER_VERSION = 2
    private const val REVISION_VERSION = 3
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
        val lineageIndex: Int = -1,
        val parentIndex: Int = -1,
    )

    internal data class DecodedPackage(val pages: List<ImportedPage>, val totalBytes: Long)

    /**
     * Writes a complete local staging package via a same-directory temporary file.
     * `allowedArchiveRoot` must be the store's profile directory.
     * `checkCancelled` may throw CancellationException to stop staging without a completed file.
     */
    @Throws(IOException::class)
    fun encode(
        items: List<ExportItem>,
        allowedArchiveRoot: File,
        stagingDestination: File,
        stagingDirectory: File,
        checkCancelled: () -> Unit = {},
    ) {
        checkCancelled()
        require(items.size in 1..MAX_PAGES) { "Invalid page count" }
        require(items.map { it.page.id }.distinct().size == items.size) { "Duplicate page IDs" }
        require(stagingDirectory.isDirectory) { "Staging directory unavailable" }
        require(stagingDestination.parentFile?.canonicalFile == stagingDirectory.canonicalFile) {
            "Destination must be in staging directory"
        }
        require(!stagingDestination.exists()) { "Destination already exists" }

        val allowedRoot = allowedArchiveRoot.canonicalFile
        var total = 0L
        val pages = items.map(ExportItem::page)
        val indexesById = pages.mapIndexed { index, page -> page.id to index }.toMap()
        // An older snapshot may have been deleted or excluded from this collection. Anchor
        // each exported group to a surviving package entry, without inventing a parent edge.
        val lineages = pages.mapNotNull(OfflinePage::lineageId).toSet()
        val anchors = linkedMapOf<String, Int>()
        val groupKeys = pages.map { page -> page.lineageId ?: page.id.takeIf(lineages::contains) }
        groupKeys.forEachIndexed { index, key -> if (key != null && key !in anchors) anchors[key] = index }
        val relations = pages.mapIndexed { index, page ->
            val group = groupKeys[index]
            val parent = indexesById[page.parentId]?.takeIf { group != null && groupKeys[it] == group }
            RevisionRef(anchors[group] ?: -1, parent ?: -1)
        }
        validateRevisionRefs(relations)
        val version = when {
            anchors.isNotEmpty() -> REVISION_VERSION
            pages.any { it.folderComponents.isNotEmpty() } -> FOLDER_VERSION
            else -> VERSION
        }
        val entries = items.mapIndexed { index, item ->
            checkCancelled()
            val source = item.archive.canonicalFile
            require(source.parentFile == allowedRoot && source.isFile) { "Archive outside profile store" }
            val length = source.length()
            require(length in 1..MAX_PAGE_BYTES) { "Invalid archive size" }
            total = checkedAdd(total, length)
            require(total <= MAX_TOTAL_BYTES) { "Package exceeds size limit" }

            val page = sanitizePage(item.page)
            val name = payloadName(index)
            val digest = digestFile(source, checkCancelled)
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
                    if (version >= FOLDER_VERSION) {
                        val folder = OfflineFolderPathPolicy.create(page.collection, page.folderComponents)
                            ?: throw IOException("Invalid folder metadata")
                        put("folderComponents", JSONArray(folder.components))
                    }
                    if (version == REVISION_VERSION) {
                        put("lineageIndex", relations[index].lineage)
                        put("parentIndex", relations[index].parent)
                    }
                }
        }

        val manifest = JSONObject()
            .put("format", "reivex-offline")
            .put("version", version)
            .put("pages", JSONArray(entries))
            .toString()
            .toByteArray(Charsets.UTF_8)
        require(manifest.size.toLong() <= MAX_MANIFEST_BYTES) { "Manifest too large" }

        val temp = File(stagingDirectory, stagingDestination.name + ".part")
        require(temp.parentFile?.canonicalFile == stagingDirectory.canonicalFile && !temp.exists())
        checkCancelled()
        try {
            ZipOutputStream(FileOutputStream(temp)).use { zip ->
                zip.putNextEntry(ZipEntry(MANIFEST))
                zip.write(manifest)
                zip.closeEntry()

                items.forEachIndexed { index, item ->
                    checkCancelled()
                    val expected = entries[index].getString("sha256")
                    val expectedBytes = entries[index].getLong("bytes")
                    zip.putNextEntry(ZipEntry(payloadName(index)))
                    val digest = MessageDigest.getInstance("SHA-256")
                    var copied = 0L
                    item.archive.inputStream().buffered().use { input ->
                        val buffer = ByteArray(READ_BUFFER)
                        while (true) {
                            checkCancelled()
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
            checkCancelled()
            if (temp.length() > MAX_PACKAGE_BYTES) throw IOException("Package exceeds size limit")
            if (stagingDestination.exists() || !temp.renameTo(stagingDestination)) {
                throw IOException("Cannot finalize package")
            }
        } catch (failure: Exception) {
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
     * A cancellation thrown by [checkpoint] removes staged payloads and propagates to the caller.
     */
    @Throws(IOException::class)
    fun decode(
        packageFile: File,
        stagingDirectory: File,
        nowMillis: Long = System.currentTimeMillis(),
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
            checkpoint()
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
                    version !in VERSION..REVISION_VERSION
                ) throw IOException("Unsupported package version")

                val pagesJson = root.optJSONArray("pages") ?: throw IOException("Missing page list")
                if (pagesJson.length() !in 1..MAX_PAGES || entries.size != pagesJson.length() + 1) {
                    throw IOException("Invalid page count")
                }

                val metadata = (0 until pagesJson.length()).map { index ->
                    pagesJson.optJSONObject(index) ?: throw IOException("Invalid page metadata")
                }
                val keys = setOf(
                    "entry", "bytes", "sha256", "title", "site", "savedAt", "collection",
                    "tags", "notes", "isRead", "isArticle",
                ) + (if (version >= FOLDER_VERSION) setOf("folderComponents") else emptySet()) +
                    (if (version == REVISION_VERSION) setOf("lineageIndex", "parentIndex") else emptySet())
                metadata.forEach { requireKeys(it, keys) }
                val refs = metadata.map { item ->
                    if (version == REVISION_VERSION) RevisionRef(
                        strictIndex(item, "lineageIndex"), strictIndex(item, "parentIndex"),
                    ) else RevisionRef(-1, -1)
                }
                validateRevisionRefs(refs)

                val expectedNames = linkedSetOf(MANIFEST)
                val result = ArrayList<ImportedPage>(pagesJson.length())
                var total = 0L

                for (index in 0 until pagesJson.length()) {
                    checkpoint()
                    val item = metadata[index]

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
                        lineageIndex = refs[index].lineage,
                        parentIndex = refs[index].parent,
                    )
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

    private fun strictIndex(item: JSONObject, key: String): Int =
        when (val value = item.opt(key)) {
            is Int -> value
            is Long -> value.toInt().takeIf { it.toLong() == value }
                ?: throw IOException("Invalid revision reference")
            else -> throw IOException("Invalid revision reference")
        }

    private data class RevisionRef(val lineage: Int, val parent: Int)

    internal fun validateImportedRevisions(pages: List<ImportedPage>) {
        validateRevisionRefs(pages.map { RevisionRef(it.lineageIndex, it.parentIndex) })
    }

    private fun validateRevisionRefs(refs: List<RevisionRef>) {
        // Bound and validate all references before walking the graph or extracting payloads.
        refs.forEachIndexed { index, ref ->
            if (ref.lineage !in -1 until refs.size || ref.parent !in -1 until refs.size ||
                (ref.lineage >= 0 && refs[ref.lineage].lineage != ref.lineage) ||
                (ref.parent >= 0 && (ref.parent == index || ref.lineage == -1 ||
                    refs[ref.parent].lineage != ref.lineage))
            ) throw IOException("Invalid revision reference")
        }
        val checked = BooleanArray(refs.size)
        val onPath = BooleanArray(refs.size)
        for (index in refs.indices) {
            var next = index
            val path = mutableListOf<Int>()
            while (next >= 0 && !checked[next]) {
                if (onPath[next]) throw IOException("Cyclic revision history")
                onPath[next] = true
                path.add(next)
                next = refs[next].parent
            }
            path.forEach { checked[it] = true; onPath[it] = false }
        }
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

    private fun digestFile(file: File, checkCancelled: () -> Unit): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(READ_BUFFER)
            while (true) {
                checkCancelled()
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
