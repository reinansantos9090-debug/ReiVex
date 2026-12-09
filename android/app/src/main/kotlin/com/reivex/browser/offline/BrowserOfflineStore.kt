package com.reivex.browser.offline

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal data class OfflinePage(
    val id: String,
    val title: String,
    val site: String,
    val savedAt: Long,
    val bytes: Long,
    val collection: String = "Salvos",
    val tags: List<String> = emptyList(),
    val notes: String = "",
    val isRead: Boolean = false,
    val isArticle: Boolean = false,
    /** Trusted only when supplied by finishLocalNormalPage; absent on legacy/imported snapshots. */
    val sourceUrl: String? = null,
    /** Stable group key shared by immutable recapture revisions, even if the anchor was deleted. */
    val lineageId: String? = null,
    /** Immediate same-profile parent for a revision. */
    val parentId: String? = null,
    val folderComponents: List<String> = emptyList(),
)

internal data class OfflineStorageUsage(val pageCount: Int, val usedBytes: Long, val ceilingBytes: Long)

internal data class OfflineDuplicateScanResult(
    val groups: List<List<OfflinePage>>,
    val comparableCount: Int,
    val unavailableCount: Int,
)

internal class OfflineLimitException : IOException()

internal class BrowserOfflineStore(private val root: File, private val workspace: String) {
    private val dir = File(root, MessageDigest.getInstance("SHA-256")
        .digest(workspace.toByteArray(Charsets.UTF_8))
        .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') })

    private data class IndexedPage(val bytes: Long, val modified: Long, val text: String)
    private val searchCache = object : android.util.LruCache<String, IndexedPage>(2_000_000) {
        override fun sizeOf(key: String, value: IndexedPage): Int = value.text.length.coerceAtLeast(1)
    }

    fun list(): List<OfflinePage> = synchronized(lock) { listUnlocked() }

    fun exportCollection(
        collection: String?,
        destination: File,
        staging: File,
        checkCancelled: () -> Unit = {},
    ) {
        checkCancelled()
        val items = synchronized(lock) {
            listUnlocked().filter { collection == null || it.collection == collection }.map { page ->
                OfflinePackageCodec.ExportItem(page, File(dir, "${page.id}.mhtml"))
            }
        }
        OfflinePackageCodec.encode(items, dir, destination, staging, checkCancelled)
    }

    /** Decoded archive files live in a private staging directory until this succeeds. */
    fun importPages(bundle: OfflinePackageCodec.DecodedPackage, checkCancelled: () -> Unit = {}): Int = synchronized(lock) {
        checkCancelled()
        OfflinePackageCodec.validateImportedRevisions(bundle.pages)
        val current = listUnlocked()
        val global = root.listFiles()?.asSequence().orEmpty()
            .filter { it.isDirectory && it.name.length == 64 }.flatMap { it.listFiles()?.asSequence().orEmpty() }
            .filter { it.isFile && it.name.endsWith(".mhtml") && !it.name.endsWith(".part.mhtml") }
            .map { it.length() }.take(MAX_GLOBAL_FILES + 1).toList()
        if (current.size + bundle.pages.size > MAX_PER_WORKSPACE ||
            global.size + bundle.pages.size > MAX_GLOBAL_FILES ||
            current.sumOf(OfflinePage::bytes) + bundle.totalBytes > ceilingUnlocked() ||
            global.sum() + bundle.totalBytes > MAX_GLOBAL_BYTES
        ) throw OfflineLimitException()
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Offline directory unavailable")
        val created = mutableListOf<File>()
        try {
            val ids = List(bundle.pages.size) { UUID.randomUUID().toString().replace("-", "") }
            if (ids.distinct().size != ids.size) throw IOException("Duplicate import identifiers")
            val buffer = ByteArray(32 * 1024)
            val imports = bundle.pages.mapIndexed { position, item ->
                checkCancelled()
                val id = ids[position]
                val index = File(dir, "$id.json")
                val archive = File(dir, "$id.mhtml")
                val part = File(dir, "$id.part.mhtml")
                if (index.exists() || archive.exists() || !part.createNewFile()) {
                    throw IOException("Offline page conflict")
                }
                created.add(part)
                if (item.archive.length() != item.bytes || item.bytes !in 1..MAX_PAGE) {
                    throw IOException("Staged page changed")
                }
                item.archive.inputStream().use { input ->
                    part.outputStream().use { output ->
                        while (true) {
                            checkCancelled()
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                        }
                    }
                }
                if (part.length() != item.bytes || !part.renameTo(archive)) {
                    throw IOException("Cannot move offline page")
                }
                created.add(archive)
                val page = OfflinePage(id, item.title, item.site, item.savedAt, item.bytes, item.collection,
                    item.tags, item.notes, item.isRead, item.isArticle,
                    lineageId = ids.getOrNull(item.lineageIndex),
                    parentId = ids.getOrNull(item.parentIndex),
                    folderComponents = item.folderComponents)
                page to index
            }
            for ((page, index) in imports) {
                checkCancelled()
                if (!writeJsonAtomically(index, metadata(page))) throw IOException("Cannot save offline page index")
                created.add(index)
            }
            checkCancelled()
            imports.size
        } catch (failure: Exception) {
            created.asReversed().forEach(File::delete)
            throw failure
        }
    }

    /** Counts the calling profile's existing snapshots; callers do this on Dispatchers.IO. */
    fun usage(): OfflineStorageUsage = synchronized(lock) {
        val pages = listUnlocked()
        OfflineStorageUsage(pages.size, pages.sumOf(OfflinePage::bytes), ceilingUnlocked())
    }

    /** Lowering the ceiling only affects future saves and never removes existing snapshots. */
    fun setStorageCeiling(bytes: Long): Boolean = synchronized(lock) {
        if (bytes !in STORAGE_CEILING_OPTIONS) return@synchronized false
        if (!dir.isDirectory && !dir.mkdirs()) return@synchronized false
        writeJsonAtomically(File(dir, QUOTA_FILE), JSONObject().put("ceilingBytes", bytes))
    }

    /** Text fingerprints are transient, profile-local, and never include the source URL. */
    fun scanDuplicatePages(checkpoint: () -> Unit = {}): OfflineDuplicateScanResult {
        val pages = list()
        val groups = mutableMapOf<String, MutableList<OfflinePage>>()
        var comparable = 0
        for (page in pages) {
            checkpoint()
            val fingerprint = fingerprint(searchText(page.id)) ?: continue
            comparable++
            groups.getOrPut(fingerprint) { mutableListOf() }.add(page)
        }
        return OfflineDuplicateScanResult(groups.values.filter { it.size > 1 }, comparable, pages.size - comparable)
    }

    fun possibleDuplicatePages(checkpoint: () -> Unit = {}): List<List<OfflinePage>> =
        scanDuplicatePages(checkpoint).groups

    fun reserve(): File = synchronized(lock) {
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Offline directory unavailable")
        val cutoff = System.currentTimeMillis() - TEMP_MIN_AGE
        dir.listFiles()?.filter { file ->
            file.lastModified() < cutoff && (
                file.name.endsWith(".part.mhtml") || file.name.endsWith(".part.json") ||
                    (file.extension == "mhtml" && validId(file.nameWithoutExtension) &&
                        !File(dir, "${file.nameWithoutExtension}.json").exists())
                )
        }?.forEach { it.delete() }
        if (listUnlocked().size >= MAX_PER_WORKSPACE) throw OfflineLimitException()
        File(dir, UUID.randomUUID().toString().replace("-", "") + ".part.mhtml").also {
            if (!it.createNewFile()) throw IOException("Cannot reserve snapshot")
        }
    }

    fun finish(temp: File, title: String, site: String, isArticle: Boolean = false): OfflinePage = synchronized(lock) {
        finishUnlocked(temp, title, site, isArticle)
    }

    /**
     * Commit a newly captured normal-profile page. The caller must already have enforced normal
     * profile mode and completed a local top-level WebView capture. Imported packages and legacy
     * finish() calls never gain a trusted refresh URL from MHTML metadata.
     */
    fun finishLocalNormalPage(
        temp: File,
        title: String,
        site: String,
        sourceUrl: String? = null,
        isArticle: Boolean = false,
    ): OfflinePage = synchronized(lock) {
        val safeUrl = sourceUrl?.let { OfflinePageVersionPolicy.validatedSourceUrl(it)
            ?: throw IllegalArgumentException("Unsupported source URL") }
        finishUnlocked(temp, title, site, isArticle, sourceUrl = safeUrl)
    }

    /**
     * Commits a caller-confirmed, successful top-level recapture as a new immutable revision.
     * This method performs no navigation or network access. The parent must still exist in this
     * exact store/profile and have the same trusted URL and page type.
     */
    fun finishTopLevelVersion(
        temp: File,
        parentId: String,
        title: String,
        sourceUrl: String,
        isArticle: Boolean,
        userConfirmed: Boolean,
        topLevelCaptureSucceeded: Boolean,
    ): OfflinePage = synchronized(lock) {
        if (!userConfirmed) throw IllegalStateException("Refresh was not confirmed")
        if (!topLevelCaptureSucceeded) throw IOException("Top-level recapture failed")
        val safeUrl = OfflinePageVersionPolicy.validatedSourceUrl(sourceUrl)
            ?: throw IllegalArgumentException("Unsupported source URL")
        val existingPages = listUnlocked()
        val parent = existingPages.firstOrNull { it.id == parentId }
            ?: throw IllegalArgumentException("Refresh parent is unavailable in this profile")
        if (!OfflinePageVersionPolicy.matchesParent(parent, safeUrl, isArticle)) {
            throw IllegalArgumentException("Refresh source does not match its parent")
        }
        finishUnlocked(
            temp, title, parent.site, isArticle,
            sourceUrl = safeUrl,
            parentId = parent.id,
            lineageId = parent.lineageId ?: parent.id,
            copyAnnotationsFrom = parent,
        )
    }

    private fun finishUnlocked(
        temp: File,
        title: String,
        site: String,
        isArticle: Boolean = false,
        sourceUrl: String? = null,
        parentId: String? = null,
        lineageId: String? = null,
        copyAnnotationsFrom: OfflinePage? = null,
    ): OfflinePage {
        val id = temp.name.removeSuffix(".part.mhtml")
        require(validId(id) && File(dir, "$id.part.mhtml").canonicalFile == temp.canonicalFile)
        val size = temp.length()
        if (size <= 0L) throw IOException("Empty web archive")
        val global = root.listFiles()?.asSequence().orEmpty()
            .filter { it.isDirectory && it.name.length == 64 }.flatMap { it.listFiles()?.asSequence().orEmpty() }
            .filter { it.isFile && it.name.endsWith(".mhtml") && !it.name.endsWith(".part.mhtml") }
            .map { it.length() }.take(MAX_GLOBAL_FILES + 1).toList()
        val currentPages = listUnlocked()
        if (size > MAX_PAGE || global.size >= MAX_GLOBAL_FILES || global.sum() + size > MAX_GLOBAL_BYTES ||
            currentPages.size >= MAX_PER_WORKSPACE || currentPages.sumOf(OfflinePage::bytes) + size > ceilingUnlocked())
            throw OfflineLimitException()
        val page = OfflinePage(
            id = id,
            title = label(title, 160).ifBlank { label(site, 120).ifBlank { "Página" } },
            site = label(site, 120),
            savedAt = System.currentTimeMillis(),
            bytes = size,
            collection = copyAnnotationsFrom?.collection ?: "Salvos",
            tags = copyAnnotationsFrom?.tags.orEmpty(),
            notes = copyAnnotationsFrom?.notes.orEmpty(),
            isRead = copyAnnotationsFrom?.isRead ?: false,
            isArticle = isArticle,
            folderComponents = copyAnnotationsFrom?.folderComponents.orEmpty(),
            sourceUrl = sourceUrl,
            lineageId = lineageId,
            parentId = parentId,
        )
        val dest = File(dir, "$id.mhtml")
        val index = File(dir, "$id.json")
        if (dest.exists() || index.exists()) throw IOException("Offline snapshot already exists")
        return try {
            if (!temp.renameTo(dest)) throw IOException("Cannot save snapshot")
            val json = metadata(page)
            if (!writeJsonAtomically(index, json)) {
                dest.delete()
                throw IOException("Cannot save snapshot index")
            }
            page
        } finally {
            temp.delete()
        }
    }

    fun file(id: String): File? = synchronized(lock) {
        if (!validId(id) || !File(dir, "$id.json").isFile) return@synchronized null
        File(dir, "$id.mhtml").takeIf { it.isFile && it.length() in 1..MAX_PAGE }
    }

    /** Uses a bounded RAM-only index, with archive parsing outside the shared mutation lock. */
    fun searchText(id: String): String {
        val archive = file(id) ?: return ""
        val originalBytes = archive.length()
        val originalModified = archive.lastModified()
        val cached = searchCache.get(id)
        if (cached != null && cached.bytes == originalBytes && cached.modified == originalModified) return cached.text

        val text = OfflineSearchText.normalize(OfflineSearchText.extract(archive))
        return synchronized(lock) {
            val current = file(id)
            if (current == null || current.length() != originalBytes || current.lastModified() != originalModified) ""
            else text.also { searchCache.put(id, IndexedPage(originalBytes, originalModified, it)) }
        }
    }

    data class ArticleMarking(
        val key: OfflineArticleHighlightPolicy.PageKey,
        val text: String,
        val truncated: Boolean,
        val marks: List<OfflineArticleHighlightPolicy.Highlight>,
        internal val encodedMarks: String,
    )

    /** Uses extracted plain text only; opening this surface never loads an HTML/WebView resource. */
    fun articleMarking(id: String): ArticleMarking? {
        val archive = synchronized(lock) {
            if (!validId(id) || readMetadata(File(dir, "$id.json"))?.optBoolean("isArticle") != true) return null
            file(id)
        } ?: return null
        val size = archive.length()
        val stamp = archive.lastModified()
        val fullText = OfflineSearchText.extract(archive)
        if (fullText.isBlank()) return null
        val boundary = ARTICLE_MARKING_TEXT_LIMIT.coerceAtMost(fullText.length)
        val end = if (boundary < fullText.length && Character.isHighSurrogate(fullText[boundary - 1]) &&
            Character.isLowSurrogate(fullText[boundary])) boundary - 1 else boundary
        val text = fullText.substring(0, end)
        val key = OfflineArticleHighlightPolicy.PageKey(workspace, id)
        return synchronized(lock) {
            val meta = readMetadata(File(dir, "$id.json")) ?: return@synchronized null
            if (!meta.optBoolean("isArticle") || file(id) == null || archive.length() != size ||
                archive.lastModified() != stamp) return@synchronized null
            val array = meta.optJSONArray("articleMarks") ?: JSONArray()
            val entries = (0 until minOf(array.length(), ARTICLE_MARK_LIMIT)).mapNotNull { index ->
                val entry = array.optJSONObject(index) ?: return@mapNotNull null
                val start = entry.optInt("start", -1)
                val endExclusive = entry.optInt("end", -1)
                if (start !in 0 until text.length || endExclusive !in (start + 1)..text.length ||
                    endExclusive - start > ARTICLE_MARK_LENGTH_LIMIT) return@mapNotNull null
                OfflineArticleHighlightPolicy.create(key, text, start, endExclusive)?.takeIf {
                    it.articleFingerprint == entry.optString("article") && it.rangeFingerprint == entry.optString("range")
                }
            }.sortedBy { it.start }
            var lastEnd = 0
            val usable = entries.filter { mark ->
                (mark.start >= lastEnd).also { accepted -> if (accepted) lastEnd = mark.endExclusive }
            }
            ArticleMarking(key, text, end < fullText.length, usable, array.toString())
        }
    }

    /** Re-reads the exact article, never moves ranges, and refuses stale annotation state. */
    fun setArticleMark(
        expected: ArticleMarking,
        start: Int,
        end: Int,
        remove: Boolean,
    ): ArticleMarking? {
        if (expected.key.profileId != workspace || end.toLong() - start.toLong() !in 1L..ARTICLE_MARK_LENGTH_LIMIT.toLong()) return null
        val current = articleMarking(expected.key.pageId) ?: return null
        if (current != expected) return null
        val mark = OfflineArticleHighlightPolicy.create(current.key, current.text, start, end) ?: return null
        val updated = if (remove) {
            if (mark !in current.marks) return null
            current.marks - mark
        } else {
            if (current.marks.size >= ARTICLE_MARK_LIMIT ||
                current.marks.any { it.start < mark.endExclusive && mark.start < it.endExclusive }) return null
            (current.marks + mark).sortedBy { it.start }
        }
        // Recheck metadata with the same mutation lock used by other article edits. Only the
        // marks field changes; notes, reading state, and the immutable MHTML are untouched.
        return synchronized(lock) {
            val id = current.key.pageId
            val target = File(dir, "$id.json")
            val meta = readMetadata(target) ?: return@synchronized null
            if (!meta.optBoolean("isArticle") || file(id) == null) return@synchronized null
            if ((meta.optJSONArray("articleMarks")?.toString() ?: "[]") != current.encodedMarks) return@synchronized null
            val array = JSONArray()
            updated.forEach { item ->
                array.put(JSONObject().put("start", item.start).put("end", item.endExclusive)
                    .put("article", item.articleFingerprint).put("range", item.rangeFingerprint))
            }
            meta.put("articleMarks", array)
            if (writeJsonAtomically(target, meta)) current.copy(marks = updated, encodedMarks = array.toString()) else null
        }
    }

    fun updateDetails(
        id: String, collection: String, tags: List<String>, notes: String,
        folderComponents: List<String>? = null,
    ): Boolean =
        synchronized(lock) {
            if (!validId(id) || !File(dir, "$id.mhtml").isFile) return@synchronized false
            val metaFile = File(dir, "$id.json")
            val json = readMetadata(metaFile) ?: return@synchronized false
            val selectedCollection = label(collection, 80).ifBlank { "Salvos" }
            if (folderComponents != null) {
                val path = OfflineFolderPathPolicy.create(selectedCollection, folderComponents) ?: return@synchronized false
                if (path.components.isEmpty()) json.remove("folderComponents")
                else json.put("folderComponents", JSONArray(path.components))
            }
            json.put("collection", selectedCollection)
            json.put("tags", JSONArray(tags.asSequence().map { label(it, 40) }.filter { it.isNotBlank() }
                .map { it.take(40) }.distinct().take(16).toList()))
            json.put("notes", note(notes))
            writeJsonAtomically(metaFile, json)
        }

    fun setRead(id: String, isRead: Boolean): Boolean = synchronized(lock) {
        if (!validId(id) || !File(dir, "$id.mhtml").isFile) return@synchronized false
        val metaFile = File(dir, "$id.json")
        val json = readMetadata(metaFile) ?: return@synchronized false
        json.put("isRead", isRead)
        writeJsonAtomically(metaFile, json)
    }

    fun delete(id: String): Boolean = synchronized(lock) {
        if (!validId(id)) return@synchronized false
        val archive = File(dir, "$id.mhtml")
        val meta = File(dir, "$id.json")
        if (archive.exists() && !archive.delete()) return@synchronized false
        searchCache.remove(id)
        !meta.exists() || meta.delete()
    }

    /** Must be called when the corresponding browser workspace is actually deleted. */
    fun clear(): Boolean = synchronized(lock) {
        searchCache.evictAll()
        !dir.exists() || dir.deleteRecursively()
    }

    private fun listUnlocked(): List<OfflinePage> = dir.listFiles()?.asSequence().orEmpty()
        .filter { it.extension == "json" && it.length() in 1..MAX_METADATA_BYTES }
        .mapNotNull { meta ->
            val id = meta.name.removeSuffix(".json")
            if (!validId(id)) return@mapNotNull null
            val archive = File(dir, "$id.mhtml")
            val length = archive.length()
            if (length !in 1..MAX_PAGE) return@mapNotNull null
            runCatching {
                val json = JSONObject(meta.readText())
                val tagsJson = json.optJSONArray("tags")
                val tags = (0 until (tagsJson?.length() ?: 0)).mapNotNull { tagsJson?.optString(it) }
                    .map { label(it, 40) }.filter(String::isNotBlank).take(16)
                val collection = label(json.optString("collection", "Salvos"), 80).ifBlank { "Salvos" }
                OfflinePage(id, label(json.optString("title"), 160), label(json.optString("site"), 120),
                    json.optLong("savedAt"), length, collection, tags, note(json.optString("notes")),
                    json.optBoolean("isRead", false), if (json.has("isArticle")) json.optBoolean("isArticle") else legacyArticle(archive),
                    if (json.has("sourceUrl")) OfflinePageVersionPolicy.validatedSourceUrl(json.optString("sourceUrl")) else null,
                    json.optString("lineageId").takeIf(::validId),
                    json.optString("parentId").takeIf(::validId),
                    decodeOfflineFolderComponents(collection, json.optJSONArray("folderComponents")).orEmpty())
            }.getOrNull()
        }.sortedByDescending(OfflinePage::savedAt).take(MAX_PER_WORKSPACE).toList()

    private fun metadata(page: OfflinePage) = JSONObject()
        .put("title", page.title).put("site", page.site).put("savedAt", page.savedAt)
        .put("collection", page.collection).put("tags", JSONArray(page.tags))
        .put("notes", page.notes).put("isRead", page.isRead).put("isArticle", page.isArticle)
        .apply {
            page.sourceUrl?.let { put("sourceUrl", it) }
            page.lineageId?.let { put("lineageId", it) }
            page.parentId?.let { put("parentId", it) }
            if (page.folderComponents.isNotEmpty()) put("folderComponents", JSONArray(page.folderComponents))
        }

    private fun readMetadata(file: File): JSONObject? =
        if (!file.isFile || file.length() !in 1..MAX_METADATA_BYTES) null
        else runCatching { JSONObject(file.readText()) }.getOrNull()

    private fun ceilingUnlocked(): Long = runCatching {
        val file = File(dir, QUOTA_FILE)
        val value = if (file.isFile && file.length() in 1..MAX_METADATA_BYTES)
            JSONObject(file.readText()).optLong("ceilingBytes", DEFAULT_STORAGE_CEILING) else DEFAULT_STORAGE_CEILING
        STORAGE_CEILING_OPTIONS.firstOrNull { it == value } ?: DEFAULT_STORAGE_CEILING
    }.getOrDefault(DEFAULT_STORAGE_CEILING)

    private fun legacyArticle(archive: File): Boolean = runCatching {
        if (!archive.isFile || archive.length() > MAX_PAGE) return@runCatching false
        archive.inputStream().use { input ->
            val header = ByteArray(16 * 1024)
            val count = input.read(header)
            count > 0 && String(header, 0, count, Charsets.ISO_8859_1)
                .contains(LEGACY_ARTICLE_MARKER, ignoreCase = true)
        }
    }.getOrDefault(false)

    private fun fingerprint(text: String): String? = runCatching {
        val safeText = OfflineSearchText.normalize(text.replace(URL_PATTERN, " ").replace(CREDENTIAL_PATTERN, " "))
        if (safeText.length < MIN_DUPLICATE_TEXT_CHARS) return@runCatching null
        MessageDigest.getInstance("SHA-256").digest(safeText.toByteArray(Charsets.UTF_8))
            .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
    }.getOrNull()

    /** Same-directory rename makes a complete replacement visible in one filesystem operation. */
    private fun writeJsonAtomically(target: File, json: JSONObject): Boolean {
        if (!dir.isDirectory && !dir.mkdirs()) return false
        val temp = File(dir, target.name + ".part.json")
        return try {
            val encoded = json.toString().toByteArray(Charsets.UTF_8)
            if (encoded.size > MAX_METADATA_BYTES) return false
            temp.writeBytes(encoded)
            temp.renameTo(target)
        } catch (_: Exception) {
            false
        } finally {
            temp.delete()
        }
    }

    companion object {
        private val lock = Any()
        const val MAX_PAGE = 12L * 1024 * 1024
        const val DEFAULT_STORAGE_CEILING = 200L * 1024 * 1024
        val STORAGE_CEILING_OPTIONS = listOf(10L, 25L, 50L, 100L, 200L).map { it * 1024 * 1024 }
        private const val QUOTA_FILE = "quota.json"
        private const val LEGACY_ARTICLE_MARKER = "https://reivex.invalid/offline-article"
        private const val MIN_DUPLICATE_TEXT_CHARS = 80
        private val URL_PATTERN = Regex("""(?i)\b(?:https?|ftp)://[^\s<>"']+""")
        private val CREDENTIAL_PATTERN = Regex(
            """(?i)\b(?:password|passwd|passcode|token|authorization|api[_ -]?key|secret|credential)\s*[:=]\s*\S+""",
        )
        private const val MAX_PER_WORKSPACE = 50
        private const val MAX_GLOBAL_FILES = 120
        private const val MAX_GLOBAL_BYTES = 200L * 1024 * 1024
        const val ARTICLE_MARK_LIMIT = 24
        const val ARTICLE_MARK_LENGTH_LIMIT = 400
        private const val ARTICLE_MARKING_TEXT_LIMIT = 32_000
        private const val MAX_METADATA_BYTES = 16_384L
        private const val TEMP_MIN_AGE = 60 * 60 * 1_000L
        private fun validId(id: String) = id.length == 32 && id.all { it in '0'..'9' || it in 'a'..'f' }
        private fun note(value: String) = value.take(1000)
            .filterNot { (it.isISOControl() && it != '\n') || it.category == CharCategory.FORMAT }.trim()
        private fun label(value: String, max: Int) = value.take(max)
            .filterNot { it.isISOControl() || it.category == CharCategory.FORMAT }.trim()
    }
}

internal fun offlineSite(url: String): String? = runCatching {
    val value = java.net.URI(url)
    if (value.scheme?.lowercase(Locale.ROOT) !in setOf("http", "https") || value.rawUserInfo != null) null
    else value.host?.take(120)
}.getOrNull()
