package com.reivex.browser.downloads

import android.net.Uri
import java.text.Normalizer
import java.util.Locale
import android.provider.DocumentsContract
import org.json.JSONObject

internal const val SAF_BATCH_RENAME_LIMIT = 20

internal data class SafRenameOwnership(
    val downloadId: String,
    val generation: Long,
    val output: String,
    val keys: Set<String>,
) {
    override fun toString(): String = "SafRenameOwnership"
}

internal interface SafBatchRenameCatalog {
    fun reviewBatchOwners(uris: Set<Uri>): Map<Uri, SafRenameOwnership>
    fun withBatchFileOwnership(owner: SafRenameOwnership, action: () -> Unit): Boolean
    fun rebindBatchFile(owner: SafRenameOwnership, newUri: Uri, actualName: String)
}

internal data class SafBatchRenameTarget(
    val entry: SafFileEntry,
    val newName: String,
    val owner: SafRenameOwnership,
)

internal data class SafBatchRenamePreview(
    val before: String,
    val after: String?,
    val reason: String?,
)

internal class SafBatchRenamePlan(
    val directory: Uri,
    val previews: List<SafBatchRenamePreview>,
    internal val repository: AndroidSafFileManagerRepository,
    internal val targets: List<SafBatchRenameTarget>,
)

internal data class SafBatchRenameResult(
    val completed: Int,
    val remaining: Int,
    val problem: String? = null,
)

internal fun safRenameNameKey(name: String): String =
    Normalizer.normalize(name.uppercase(Locale.ROOT).lowercase(Locale.ROOT), Normalizer.Form.NFC)

internal fun isSafeSafBatchName(name: String): Boolean =
    DownloadRenameRule.isSafeFilename(name) && name.toByteArray(Charsets.UTF_8).size <= 240 &&
        name.none { it.category == CharCategory.FORMAT } &&
        Charsets.UTF_8.newEncoder().canEncode(name)


internal fun safBatchReferenceMatches(raw: String, uri: Uri): Boolean {
    if (raw.isEmpty()) return false
    if (raw == uri.toString()) return true
    val stored = Uri.parse(raw)
    if (stored.scheme != "content" || stored.authority != uri.authority) return false
    val previousId = runCatching { DocumentsContract.getDocumentId(stored) }.getOrNull() ?: return false
    return previousId == runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()
}

internal class SafBatchCandidateReference(val uri: Uri, val keys: Set<String>) {
    val raw: String = uri.toString()
    val documentId: String? = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()
}

internal class SafBatchRowReferences(row: JSONObject) {
    private class Reference(val raw: String) {
        private val uri = Uri.parse(raw)
        private val documentId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()
        val mediaKey = uri.pathSegments.firstOrNull()?.let { volume ->
            uri.lastPathSegment?.takeIf { uri.authority == "media" && it.toLongOrNull() != null }
                ?.let { "media:${if (volume == "external_primary") "external" else volume}:$it" }
        }

        fun matches(target: SafBatchCandidateReference) = raw == target.raw ||
            (documentId != null && documentId == target.documentId && uri.authority == target.uri.authority)
    }

    private val output = Reference(row.optString("output"))
    private val transfer = Reference(row.optString("transferUri"))
    private val storedKeys = row.optJSONArray("outputKeys")

    fun hasReference(target: SafBatchCandidateReference): Boolean =
        output.matches(target) || transfer.matches(target) ||
            output.mediaKey?.let(target.keys::contains) == true ||
            transfer.mediaKey?.let(target.keys::contains) == true ||
            (storedKeys != null && (0 until storedKeys.length()).any { storedKeys.optString(it) in target.keys })
}

internal fun safBatchRowIsCompleteOwner(row: JSONObject, output: String): Boolean =
    row.optString("output") == output && row.optString("state") == "COMPLETE" &&
        !row.optBoolean(CompletedDownloadRecordUndoPolicy.HIDDEN_KEY) && !row.optBoolean("transferCleanupPending") &&
        row.optString("transferUri").let { it.isBlank() || safBatchReferenceMatches(it, Uri.parse(output)) }
