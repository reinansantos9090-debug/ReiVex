package com.reivex.browser.nearby

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.LinkedHashMap
import java.util.UUID

internal data class NearbyHistoryEntry(
    val id: String,
    val direction: String,
    val kind: String,
    val name: String,
    val device: String,
    val bytes: Long,
    val timeMillis: Long,
    /** Always null for entries returned by the store. Text is session-only and separately revealed. */
    val text: String? = null,
)

internal data class NearbyReceivedFile(
    val id: String,
    val name: String,
    val bytes: Long,
    val device: String,
    val timeMillis: Long,
    val file: File,
)

/**
 * Persistent transfer metadata and received files. Text payloads are deliberately excluded from
 * persistence; [textForExplicitUserAction] exposes only text received during this process session.
 */
internal class NearbyTransferStore(context: Context) {
    private val appContext = context.applicationContext
    private val preferences = appContext.getSharedPreferences("nearby-transfer", Context.MODE_PRIVATE)
    private val nearbyDirectory = File(appContext.filesDir, "nearby")
    private val incomingDirectory = File(nearbyDirectory, "incoming")
    private val historyFile = AtomicFile(File(nearbyDirectory, "history.json"))
    private val lock = storageLock
    private var reservedBytes = 0L
    private val reservations = mutableMapOf<String, UploadReservation>()
    private val sessionText = LinkedHashMap<String, String>()
    private val textLock = Any()
    private var textEpoch = 0L

    internal class UploadReservation internal constructor(
        val id: String,
        val safeName: String,
        val expectedBytes: Long,
        val device: String,
        val temporaryFile: File,
    )

    init {
        synchronized(lock) {
            ensureDirectoriesLocked()
            migrateLegacyHistoryLocked()
            recoverOrphanedBlobsLocked()
        }
    }

    fun reserveUpload(name: String, bytes: Long, device: String): UploadReservation? = synchronized(lock) {
        if (bytes < 0 || bytes > NearbySecurityPolicy.MAX_FILE_BYTES) return null
        if (!ensureDirectoriesLocked()) return null
        recoverOrphanedBlobsLocked()
        val entries = readEntriesLocked() ?: return null
        val incomingCount = entries.count { it.kind == "file" && it.direction == "incoming" }
        val diskFiles = incomingDirectory.listFiles()?.filter { it.isFile } ?: return null
        val diskBytes = diskFiles.filter { it.extension == "blob" }.sumOf { it.length() } +
            diskFiles.filter { it.extension == "part" && it.nameWithoutExtension !in reservations }
                .sumOf { it.length() }
        val abandonedCount = diskFiles.count { it.extension == "part" && it.nameWithoutExtension !in reservations }
        if (incomingCount + abandonedCount + reservations.size >= NearbySecurityPolicy.MAX_ITEMS ||
            diskBytes + reservedBytes + bytes > NearbySecurityPolicy.MAX_TOTAL_BYTES) return null

        val safeName = NearbySecurityPolicy.sanitizeFileName(name) ?: return null
        val safeDevice = persistedDeviceLabel(device)
        val id = UUID.randomUUID().toString().replace("-", "")
        val temp = File(incomingDirectory, "$id.part")
        if (!temp.createNewFile()) return null
        val reservation = UploadReservation(id, safeName, bytes, safeDevice, temp)
        reservations[id] = reservation
        reservedBytes += bytes
        reservation
    }

    fun commitUpload(reservation: UploadReservation): NearbyReceivedFile? = synchronized(lock) {
        val active = reservations[reservation.id]
        if (active !== reservation) return null
        releaseReservationLocked(reservation)
        if (!reservation.temporaryFile.isFile || reservation.temporaryFile.length() != reservation.expectedBytes) {
            reservation.temporaryFile.delete()
            return null
        }
        val destination = File(incomingDirectory, "${reservation.id}.blob")
        if (destination.exists() || !reservation.temporaryFile.renameTo(destination)) return null

        val entry = NearbyHistoryEntry(
            id = reservation.id,
            direction = "incoming",
            kind = "file",
            name = reservation.safeName,
            device = reservation.device,
            bytes = reservation.expectedBytes,
            timeMillis = System.currentTimeMillis(),
        )
        // Keep the verified blob and original snapshot when storage is temporarily unreadable.
        val existing = readEntriesLocked() ?: return null
        val entries = existing.toMutableList().apply { add(0, entry) }
        if (!writeEntriesLocked(entries)) {
            // Keep the bytes. A later store instance will surface this blob as a recovered item.
            return null
        }
        NearbyReceivedFile(entry.id, entry.name, entry.bytes, entry.device, entry.timeMillis, destination)
    }

    fun cancelUpload(reservation: UploadReservation) = synchronized(lock) {
        val active = reservations[reservation.id]
        if (active === reservation) releaseReservationLocked(reservation)
        reservation.temporaryFile.delete()
        Unit
    }

    fun recordOutgoing(name: String, bytes: Long, device: String) = synchronized(lock) {
        val safeName = NearbySecurityPolicy.sanitizeFileName(name) ?: "Arquivo compartilhado"
        recordLocked(NearbyHistoryEntry(
            id = UUID.randomUUID().toString(), direction = "outgoing", kind = "file",
            name = safeName, device = persistedDeviceLabel(device), bytes = bytes.coerceAtLeast(0),
            timeMillis = System.currentTimeMillis(),
        ))
    }

    /** Records metadata only; call [textForExplicitUserAction] from an explicit show/copy action. */
    fun recordOutgoingText(text: String, device: String, epoch: Long = sessionTextEpoch()) = synchronized(lock) {
        recordTextMetadataLocked(text, device, direction = "outgoing", epoch = epoch)
    }

    /** Records metadata only; received content stays in memory until the app process ends. */
    fun recordText(text: String, device: String, epoch: Long = sessionTextEpoch()) = synchronized(lock) {
        recordTextMetadataLocked(text, device, direction = "incoming", epoch = epoch)
    }

    fun sessionTextEpoch(): Long = synchronized(textLock) { textEpoch }

    /**
     * Returns session text only when invoked by an explicit user action such as Show or Copy.
     * The content is never read from disk and disappears when this store/process session ends.
     */
    fun textForExplicitUserAction(entryId: String): String? = synchronized(textLock) {
        sessionText[entryId]
    }

    /** Availability check for UI controls; does not return or inspect the text value. */
    fun hasSessionText(entryId: String): Boolean = synchronized(textLock) {
        sessionText.containsKey(entryId)
    }

    /** Clears all received and outgoing text kept in memory for this LAN session. */
    fun clearSessionText() = synchronized(textLock) {
        textEpoch++
        sessionText.clear()
    }

    fun history(): List<NearbyHistoryEntry> = synchronized(lock) { readEntriesLocked().orEmpty() }

    fun snapshot(): Pair<List<NearbyHistoryEntry>, List<NearbyReceivedFile>> = synchronized(lock) {
        recoverOrphanedBlobsLocked()
        val entries = readEntriesLocked() ?: throw IOException("Histórico local indisponível.")
        entries to receivedFilesLocked(entries)
    }

    fun receivedFiles(): List<NearbyReceivedFile> = synchronized(lock) {
        recoverOrphanedBlobsLocked()
        receivedFilesLocked(readEntriesLocked().orEmpty())
    }

    private fun receivedFilesLocked(entries: List<NearbyHistoryEntry>): List<NearbyReceivedFile> =
        entries.asSequence()
            .filter { it.direction == "incoming" && it.kind == "file" }
            .mapNotNull { entry ->
                val file = receivedBlob(entry.id)
                if (file?.isFile == true) NearbyReceivedFile(entry.id, entry.name, entry.bytes, entry.device, entry.timeMillis, file)
                else null
            }
            .toList()

    fun findReceivedFile(id: String): NearbyReceivedFile? = receivedFiles().firstOrNull { it.id == id }

    /** Removes a received file and its persistent inbox row after the caller confirms deletion. */
    fun deleteReceivedFile(id: String): Boolean = synchronized(lock) {
        if (!isValidId(id)) return false
        val entries = readEntriesLocked() ?: return false
        val target = entries.firstOrNull { it.id == id && it.direction == "incoming" && it.kind == "file" }
            ?: return false
        val file = receivedBlob(id)
        if (file?.exists() == true && !file.delete()) return false
        val remaining = entries.filterNot { it.id == target.id }
        writeEntriesLocked(remaining)
    }

    /** Removes abandoned upload parts older than 24 hours. Returns the number removed. */
    fun purgeAbandonedUploads(nowMillis: Long = System.currentTimeMillis()): Int = synchronized(lock) {
        cleanupAbandonedPartsLocked(nowMillis)
    }

    private fun recordTextMetadataLocked(text: String, device: String, direction: String, epoch: Long) {
        val id = UUID.randomUUID().toString()
        val kind = if (text.trimStart().startsWith("http://", true) || text.trimStart().startsWith("https://", true)) "link" else "text"
        recordLocked(NearbyHistoryEntry(
            id = id, direction = direction, kind = kind,
            name = if (direction == "incoming") "Texto recebido" else "Texto compartilhado",
            device = persistedDeviceLabel(device), bytes = text.toByteArray(Charsets.UTF_8).size.toLong(),
            timeMillis = System.currentTimeMillis(),
        ))
        // Bound process memory independently from persistent history.
        if (text.toByteArray(Charsets.UTF_8).size <= NearbySecurityPolicy.MAX_TEXT_BYTES) synchronized(textLock) {
            if (epoch == textEpoch) {
                sessionText[id] = text
                while (sessionText.size > SESSION_TEXT_LIMIT) sessionText.remove(sessionText.keys.first())
            }
        }
    }

    private fun recordLocked(entry: NearbyHistoryEntry) {
        val existing = readEntriesLocked() ?: return
        val entries = existing.toMutableList().apply { add(0, entry.copy(text = null)) }
        writeEntriesLocked(entries)
    }

    /** Empty means missing; null means an existing snapshot could not be decoded. */
    private fun readEntriesLocked(): List<NearbyHistoryEntry>? {
        if (!hasStoredHistorySnapshotLocked()) return emptyList()
        return runCatching {
            val json = JSONArray(historyFile.openRead().bufferedReader(Charsets.UTF_8).use { it.readText() })
            List(json.length()) { index ->
                val item = json.getJSONObject(index)
                NearbyHistoryEntry(
                    id = item.getString("id"), direction = item.getString("direction"),
                    kind = item.getString("kind"), name = item.getString("name"),
                    device = persistedDeviceLabel(item.optString("device", "Dispositivo")),
                    bytes = item.optLong("bytes").coerceAtLeast(0),
                    timeMillis = item.optLong("time").coerceAtLeast(0), text = null,
                )
            }.filter { isValidId(it.id) && it.direction in DIRECTIONS && it.kind in KINDS }
                .take(HISTORY_LIMIT)
        }.getOrNull()
    }

    private fun retainedHistoryLocked(entries: List<NearbyHistoryEntry>): List<NearbyHistoryEntry> {
        if (entries.size <= HISTORY_LIMIT) return entries
        // Keep the label and sender of retained files even when optional history rolls over.
        val live = entries.asSequence().filter {
            it.direction == "incoming" && it.kind == "file" && receivedBlob(it.id)?.isFile == true
        }.map { it.id }.toHashSet()
        var remaining = (HISTORY_LIMIT - live.size).coerceAtLeast(0)
        return entries.filter {
            if (it.id in live) true
            else if (remaining > 0) { remaining--; true }
            else false
        }.take(HISTORY_LIMIT)
    }

    /** AtomicFile provides write/rename/rollback semantics for the history snapshot. */
    private fun writeEntriesLocked(entries: List<NearbyHistoryEntry>): Boolean {
        if (!ensureDirectoriesLocked()) return false
        val json = JSONArray()
        retainedHistoryLocked(entries).forEach { entry ->
            json.put(JSONObject().apply {
                put("id", entry.id)
                put("direction", entry.direction)
                put("kind", entry.kind)
                put("name", safePersistedLabel(entry.name, "Transferência"))
                put("device", persistedDeviceLabel(entry.device))
                put("bytes", entry.bytes.coerceAtLeast(0))
                put("time", entry.timeMillis.coerceAtLeast(0))
            })
        }
        var stream: FileOutputStream? = null
        return try {
            stream = historyFile.startWrite()
            stream.write(json.toString().toByteArray(Charsets.UTF_8))
            stream.fd.sync()
            historyFile.finishWrite(stream)
            true
        } catch (_: Exception) {
            stream?.let(historyFile::failWrite)
            false
        }
    }

    private fun migrateLegacyHistoryLocked() {
        val legacy = preferences.getString("history", null)
        if (legacy != null) {
            val migrated = runCatching {
                val json = JSONArray(legacy)
                List(json.length()) { index ->
                    val item = json.getJSONObject(index)
                    NearbyHistoryEntry(
                        id = item.optString("id").takeIf(::isValidId) ?: UUID.randomUUID().toString(),
                        direction = item.optString("direction"), kind = item.optString("kind"),
                        name = safePersistedLabel(item.optString("name"), "Transferência"),
                        device = persistedDeviceLabel(item.optString("device", "Dispositivo")),
                        bytes = item.optLong("bytes").coerceAtLeast(0),
                        timeMillis = item.optLong("time").coerceAtLeast(0),
                        // Deliberately ignore the legacy text property and never copy it to disk.
                    )
                }.filter { it.direction in DIRECTIONS && it.kind in KINDS }
                    .take(HISTORY_LIMIT)
            }.getOrDefault(emptyList())
            // An existing atomic snapshot wins; otherwise migrate metadata while dropping text.
            if (!hasStoredHistorySnapshotLocked()) writeEntriesLocked(migrated)
            // Clear legacy text even if migration failed, so it cannot remain on disk.
            preferences.edit().remove("history").commit()
        }
    }

    /** Recover visible rows for blobs left after a crash or failed metadata write. */
    private fun recoverOrphanedBlobsLocked() {
        if (!incomingDirectory.isDirectory) return
        val entries = readEntriesLocked()?.toMutableList() ?: return
        val knownIds = entries.asSequence().filter { it.direction == "incoming" && it.kind == "file" }.map { it.id }.toHashSet()
        val recovered = incomingDirectory.listFiles()
            ?.filter { it.isFile && it.extension == "blob" && isValidId(it.nameWithoutExtension) && it.nameWithoutExtension !in knownIds }
            .orEmpty()
            .sortedByDescending { it.lastModified() }
            .map { file ->
                NearbyHistoryEntry(
                    id = file.nameWithoutExtension, direction = "incoming", kind = "file",
                    name = "Arquivo recuperado", device = "Dispositivo", bytes = file.length(),
                    timeMillis = file.lastModified().coerceAtLeast(0),
                )
            }
        if (recovered.isNotEmpty()) {
            entries.addAll(0, recovered)
            writeEntriesLocked(entries)
        }
    }

    private fun cleanupAbandonedPartsLocked(nowMillis: Long): Int {
        val staleBefore = nowMillis - ABANDONED_PART_TTL_MS
        var removed = 0
        incomingDirectory.listFiles()
            ?.filter { it.isFile && it.extension == "part" && it.nameWithoutExtension !in reservations }
            ?.forEach { file ->
                if (file.lastModified() <= staleBefore && file.delete()) removed++
            }
        return removed
    }

    private fun releaseReservationLocked(reservation: UploadReservation) {
        reservations.remove(reservation.id)
        reservedBytes = (reservedBytes - reservation.expectedBytes).coerceAtLeast(0)
    }

    private fun ensureDirectoriesLocked(): Boolean =
        (nearbyDirectory.isDirectory || nearbyDirectory.mkdirs()) &&
            (incomingDirectory.isDirectory || incomingDirectory.mkdirs())

    private fun receivedBlob(id: String): File? = if (isValidId(id)) File(incomingDirectory, "$id.blob") else null

    private fun hasStoredHistorySnapshotLocked(): Boolean =
        historyFile.baseFile.exists() || File("${historyFile.baseFile.path}.bak").exists()

    private fun persistedDeviceLabel(input: String?): String {
        val clean = NearbySecurityPolicy.sanitizeDeviceName(input)
        // Network addresses and opaque credential-like values are not useful device labels.
        if (IPV4_REGEX.matches(clean) || clean.length >= 32 && clean.matches(TOKEN_LIKE_REGEX)) return "Dispositivo"
        return safePersistedLabel(clean, "Dispositivo").take(NearbySecurityPolicy.MAX_DEVICE_NAME_CHARS)
    }

    private fun safePersistedLabel(input: String?, fallback: String): String =
        input.orEmpty().filterNot(Char::isISOControl).trim()
            .replace(IPV4_REGEX, "Dispositivo")
            .take(160).ifBlank { fallback }

    private fun isValidId(id: String): Boolean = ID_REGEX.matches(id)

    private companion object {
        private val storageLock = Any()
        const val HISTORY_LIMIT = 500
        const val SESSION_TEXT_LIMIT = 100
        const val ABANDONED_PART_TTL_MS = 24L * 60 * 60 * 1000
        val ID_REGEX = Regex("[a-fA-F0-9]{32}|[a-fA-F0-9]{8}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{12}")
        val IPV4_REGEX = Regex("(?<![0-9])(?:[0-9]{1,3}\\.){3}[0-9]{1,3}(?::[0-9]{1,5})?(?![0-9])")
        val TOKEN_LIKE_REGEX = Regex("[A-Za-z0-9_=-]+")
        val DIRECTIONS = setOf("incoming", "outgoing")
        val KINDS = setOf("file", "text", "link")
    }
}
