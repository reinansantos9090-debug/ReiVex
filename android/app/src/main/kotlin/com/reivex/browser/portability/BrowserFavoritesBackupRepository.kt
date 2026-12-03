package com.reivex.browser.portability

import com.reivex.browser.downloads.BROWSER_FAVORITE_LIMIT
import com.reivex.browser.downloads.BrowserStartLink
import com.reivex.browser.downloads.BrowserStartPageStore
import java.io.InputStream
import java.net.URI
import java.util.Collections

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

internal class BrowserFavoritesBackupRepository(private val store: BrowserStartPageStore) {
    fun export(): ByteArray = BrowserFavoritesBackup.encode(BrowserFavoritesBackup.originsFromFavorites(
        store.backupFavorites().map { it.url },
    ))

    fun preview(input: InputStream): BrowserFavoritesImportPreview =
        BrowserFavoritesImportPreview.create(BrowserFavoritesBackup.decode(input), store.backupFavorites())

    fun apply(preview: BrowserFavoritesImportPreview): Int =
        store.importFavorites(preview::resolveAgainst)
}
