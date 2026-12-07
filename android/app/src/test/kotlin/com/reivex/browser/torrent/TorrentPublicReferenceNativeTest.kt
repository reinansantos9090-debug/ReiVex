package com.reivex.browser.torrent

import com.frostwire.jlibtorrent.TorrentInfo
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt-in Linux JNI parity check: descriptor parsing only, no session, handle, files or network. */
class TorrentPublicReferenceNativeTest {
    @Test fun matchesNativeRawInfoIdentitiesForV1V2AndHybrid() {
        assumeTrue(System.getenv("REIVEX_TORRENT_SMOKE") == "1")
        for ((v1, v2) in listOf(true to false, false to true, true to true)) {
            val expectedAlgorithms = buildSet {
                if (v1) add("btih")
                if (v2) add("btmh")
            }
            val descriptor = descriptor(v1, v2, privacy = 0)
            val (ids, nativePrivate) = native(descriptor)
            assertEquals(expectedAlgorithms, ids.map { it.algorithm }.toSet())
            assertFalse(nativePrivate)
            val proof = requireNotNull(TorrentPublicReferenceProof.verify(descriptor, ids))
            assertTrue(proof.matches(ids))
        }
    }

    @Test fun absenceIsOrdinaryPublicToNativeButIsNotPositiveEvidenceHere() {
        assumeTrue(System.getenv("REIVEX_TORRENT_SMOKE") == "1")
        val absent = descriptor(true, false, privacy = null)
        val private = descriptor(true, false, privacy = 1)
        val (absentIds, absentFlag) = native(absent)
        val (privateIds, privateFlag) = native(private)
        assertFalse(absentFlag)
        assertTrue(privateFlag)
        assertNull(TorrentPublicReferenceProof.verify(absent, absentIds))
        assertNull(TorrentPublicReferenceProof.verify(private, privateIds))
        val explicit = descriptor(true, false, privacy = 0)
        assertNull(TorrentPublicReferenceProof.verify(explicit, absentIds))
        assertNotNull(TorrentPublicReferenceProof.verify(explicit, native(explicit).first))
    }

    private fun native(bytes: ByteArray): Pair<Set<TorrentIdentity>, Boolean> {
        val info = TorrentInfo(bytes)
        try {
            // Mirror TorrentNativeRunner.torrentIdentities: use the flags and hashes as a complete set.
            val hashes = info.infoHashType()
            return buildSet {
                if (hashes.has_v1()) add(checkNotNull(TorrentIdentity.parse("btih:${info.infoHashV1()?.toHex()}")))
                if (hashes.has_v2()) add(checkNotNull(TorrentIdentity.parse("btmh:${info.infoHashV2()?.toHex()}")))
            } to info.isPrivate
        } finally {
            info.swigParams().delete()
        }
    }

    private fun descriptor(v1: Boolean, v2: Boolean, privacy: Int?): ByteArray {
        val payload = byteArrayOf(97)
        return ByteArrayOutputStream().apply {
            fun ascii(value: String) = write(value.toByteArray(Charsets.US_ASCII))
            ascii("d4:infod")
            if (v2) {
                ascii("9:file treed1:ad0:d6:lengthi1e11:pieces root32:")
                write(MessageDigest.getInstance("SHA-256").digest(payload))
                ascii("eee")
            }
            if (v1) ascii("6:lengthi1e")
            if (v2) ascii("12:meta versioni2e")
            ascii("4:name1:a12:piece lengthi16384e")
            if (v1) {
                ascii("6:pieces20:")
                write(MessageDigest.getInstance("SHA-1").digest(payload))
            }
            if (privacy != null) ascii("7:privatei${privacy}e")
            ascii("ee")
        }.toByteArray()
    }
}
