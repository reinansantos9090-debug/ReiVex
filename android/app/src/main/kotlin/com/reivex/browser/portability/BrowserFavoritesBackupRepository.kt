package com.reivex.browser.portability

import com.reivex.browser.downloads.BROWSER_FAVORITE_LIMIT
import com.reivex.browser.downloads.BrowserFavoriteFolder
import com.reivex.browser.downloads.BrowserFavoritePortableLink
import com.reivex.browser.downloads.BrowserStartLink
import com.reivex.browser.downloads.BrowserStartPageStore
import java.io.InputStream
import java.net.URI
import java.util.Collections
import java.util.Locale

internal class BrowserFavoritesImportPreview private constructor(
    private val baseline: List<BrowserStartLink>,
    val additions: List<String>,
    val duplicates: Int,
    val noSpace: Int,
) {
    fun resolveAgainst(current: List<BrowserStartLink>): List<BrowserStartLink> {
        requirePortable(current == baseline, PortableBackupException.Reason.STALE)
        // Use neutral domain labels; no content controlled by the original webpage is reimported.
        return additions.map { BrowserStartLink(it, URI(it).host) }
    }

    companion object {
        fun create(incoming: List<String>, current: List<BrowserStartLink>): BrowserFavoritesImportPreview {
            val baseline = current.toList()
            val existing = baseline.mapTo(hashSetOf()) { BrowserFavoritesBackup.safeOrigin(it.url) }
            val missing = incoming.filterNot(existing::contains)
            val capacity = (BROWSER_FAVORITE_LIMIT - baseline.size).coerceAtLeast(0)
            val additions = Collections.unmodifiableList(missing.take(capacity))
            return BrowserFavoritesImportPreview(baseline, additions, incoming.size - missing.size,
                missing.size - additions.size)
        }
    }
}

internal class BrowserFavoritesHtmlImportPreview private constructor(
    private val baseline: List<BrowserFavoritePortableLink>,
    private val baselineFolders: List<BrowserFavoriteFolder>,
    val additions: List<BrowserFavoritePortableLink>,
    val duplicates: Int,
    val noSpace: Int,
) {
    fun resolveAgainst(
        current: List<BrowserFavoritePortableLink>,
        folders: List<BrowserFavoriteFolder>,
    ): List<BrowserFavoritePortableLink> {
        requirePortable(
            current == baseline && folders == baselineFolders,
            PortableBackupException.Reason.STALE,
        )
        return additions
    }

    companion object {
        fun create(
            incoming: List<BrowserFavoriteHtmlBookmark>,
            current: List<BrowserFavoritePortableLink>,
            folders: List<BrowserFavoriteFolder>,
        ): BrowserFavoritesHtmlImportPreview {
            val baseline = Collections.unmodifiableList(current.toList())
            val baselineFolders = Collections.unmodifiableList(folders.toList())
            val existingUrls = baseline.mapNotNullTo(hashSetOf()) { safeBookmarkUrl(it.url) }
            val seen = hashSetOf<String>()
            val candidates = mutableListOf<BrowserFavoritePortableLink>()
            var duplicates = 0

            incoming.forEach { bookmark ->
                val url = safeBookmarkUrl(bookmark.url)
                if (url.isEmpty()) return@forEach
                val path = bookmark.folderPath.map { segment ->
                    segment.trim().filterNot(Char::isISOControl).take(64)
                }.filter(String::isNotBlank)
                val flatPath = path.joinToString(" / ").take(64).trimEnd(' ', '/')
                if (url in existingUrls || !seen.add(url)) {
                    duplicates++
                    return@forEach
                }
                val title = bookmark.title.trim().filterNot(Char::isISOControl).take(160)
                    .ifBlank { runCatching { URI(url).host.orEmpty() }.getOrDefault("") }
                candidates += BrowserFavoritePortableLink(url, title, flatPath.ifBlank { null })
            }

            val folderKeys = baselineFolders.mapTo(hashSetOf()) { it.name.lowercase(Locale.ROOT) }
            val incomingFolderKeys = hashSetOf<String>()
            val availableFavorites = (BROWSER_FAVORITE_LIMIT - baseline.size).coerceAtLeast(0)
            val additions = mutableListOf<BrowserFavoritePortableLink>()
            var noSpace = 0
            candidates.forEach { candidate ->
                val key = candidate.folderName?.lowercase(Locale.ROOT)
                val needsFolder = key != null && key !in folderKeys && key !in incomingFolderKeys
                val folderLimitReached = needsFolder &&
                    baselineFolders.size + incomingFolderKeys.size >= MAX_FOLDERS
                if (additions.size >= availableFavorites || folderLimitReached) {
                    noSpace++
                } else {
                    additions += candidate
                    if (key != null && key !in folderKeys) incomingFolderKeys += key
                }
            }
            return BrowserFavoritesHtmlImportPreview(
                baseline,
                baselineFolders,
                Collections.unmodifiableList(additions),
                duplicates,
                noSpace,
            )
        }

        private const val MAX_FOLDERS = 40
    }
}

internal class BrowserFavoritesBackupRepository(private val store: BrowserStartPageStore) {
    fun export(): ByteArray = BrowserFavoritesBackup.encode(BrowserFavoritesBackup.originsFromFavorites(
        store.backupFavorites().map { it.url },
    ))

    fun preview(input: InputStream): BrowserFavoritesImportPreview =
        BrowserFavoritesImportPreview.create(BrowserFavoritesBackup.decode(input), store.backupFavorites())

    fun apply(preview: BrowserFavoritesImportPreview): Int =
        store.importFavorites(preview::resolveAgainst)

    fun exportHtml(): ByteArray = BrowserFavoritesHtml.encode(
        store.backupFavoriteRecords().map { favorite ->
            val url = safeBookmarkUrl(favorite.url)
            BrowserFavoriteHtmlBookmark(
                url = url,
                title = favorite.title,
                folderPath = favorite.folderName?.let(::listOf).orEmpty(),
            )
        }.filter { it.url.isNotEmpty() },
    )

    fun previewHtml(input: InputStream): BrowserFavoritesHtmlImportPreview {
        val incoming = BrowserFavoritesHtml.decode(input)
        val current = store.backupFavoriteRecords()
        return BrowserFavoritesHtmlImportPreview.create(incoming, current, store.favoriteFolders())
    }

    fun applyHtml(preview: BrowserFavoritesHtmlImportPreview): Int =
        store.importFavoriteRecords { current, folders ->
            preview.resolveAgainst(current, folders)
        }
}

private fun safeBookmarkUrl(value: String): String {
    val url = portableBookmarkUrl(value)
    return url.takeIf { it.length <= 2048 } ?: ""
}
