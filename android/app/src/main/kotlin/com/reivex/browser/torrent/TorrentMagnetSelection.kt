package com.reivex.browser.torrent

import java.io.DataOutputStream
import java.io.IOException
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest

internal class TorrentMagnetSelectionChanged : IOException(
    "Os metadados do magnet não correspondem à seleção revisada. Revise os arquivos novamente.",
)

private val magnetRevisionFormat = Regex("magnet-files-v1:[0-9a-f]{64}")

internal fun isTorrentMagnetRevision(value: String) = magnetRevisionFormat.matches(value)

/** A versioned, unambiguous encoding of native file indices, paths, lengths, offsets and verified identities. */
internal fun torrentMagnetRevision(
    identities: Set<TorrentIdentity>,
    files: List<TorrentMember>,
): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val sink = object : OutputStream() {
        override fun write(b: Int) = Unit
        override fun write(b: ByteArray, off: Int, len: Int) = Unit
    }
    DataOutputStream(DigestOutputStream(sink, digest)).use { encoded ->
        val hashValues = identities.map(TorrentIdentity::storedValue).sorted()
        encoded.writeUTF("magnet-files-v1")
        encoded.writeInt(hashValues.size)
        hashValues.forEach(encoded::writeUTF)
        encoded.writeInt(files.size)
        for (file in files) {
            encoded.writeInt(file.index)
            encoded.writeUTF(file.path)
            encoded.writeLong(file.length)
            encoded.writeLong(file.fileOffset)
            encoded.writeBoolean(file.symbolicLink)
        }
    }
    return "magnet-files-v1:" + digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
}

internal data class ReviewedTorrentMagnetSelection(
    val identities: Set<TorrentIdentity>,
    val indices: Set<Int>,
    val highPriority: Set<Int>,
    val revision: String,
)

internal fun reviewTorrentMagnetSelection(
    input: TorrentMagnetInput,
    manifest: TorrentManifest,
    selected: Set<Int>,
    highPriority: Set<Int>,
): ReviewedTorrentMagnetSelection {
    verifyTorrentMagnetSelection(input, manifest.identities, manifest.files, manifest.descriptorRevision)
    val indices = selectTorrentMembers(manifest.files, selected).mapTo(linkedSetOf()) { it.index }
    require(highPriority.all { it in indices }) { "A prioridade alta só vale para arquivos selecionados." }
    return ReviewedTorrentMagnetSelection(manifest.identities.toSet(), indices, highPriority.toSet(),
        manifest.descriptorRevision)
}

internal fun verifyTorrentMagnetSelection(
    input: TorrentMagnetInput,
    identities: Set<TorrentIdentity>,
    files: List<TorrentMember>,
    expectedRevision: String?,
) {
    val matching = expectedRevision != null && isTorrentMagnetRevision(expectedRevision) &&
        identities.containsAll(input.identities) && torrentFilePlanIsSafe(files) &&
        files.all { it.index >= 0 && it.fileOffset >= 0 } &&
        files.map { it.index }.toSet().size == files.size &&
        expectedRevision == torrentMagnetRevision(identities, files)
    if (!matching) throw TorrentMagnetSelectionChanged()
}
