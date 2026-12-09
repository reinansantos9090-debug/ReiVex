package com.reivex.browser.torrent

import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TorrentPublicReferenceReceiptTest {
    @Test fun onlyExplicitManualImportsCreateReceipts() {
        val pair = descriptor("7:privatei0e")
        val proof = requireNotNull(TorrentPublicReferenceReceipt.fromImport(pair.first, pair.second, true))
        assertTrue(proof.stored.startsWith("public-torrent-v1|btih:"))
        assertNull(TorrentPublicReferenceReceipt.fromImport(pair.first, pair.second, false))
        val absent = descriptor("")
        assertNull(TorrentPublicReferenceReceipt.fromImport(absent.first, absent.second, true))
        val private = descriptor("7:privatei1e")
        assertNull(TorrentPublicReferenceReceipt.fromImport(private.first, private.second, true))
        assertNull(TorrentPublicReferenceReceipt.fromImport(pair.first, emptySet(), true))
    }

    @Test fun restoreAcceptsOnlyKnownVersionAndExactCanonicalHashes() {
        val ids = setOf(TorrentIdentity("btih", "c".repeat(40)), TorrentIdentity("btmh", "d".repeat(64)))
        val canonical = "public-torrent-v1|btih:" + "c".repeat(40) + "|btmh:" + "d".repeat(64)
        assertEquals(canonical, TorrentPublicReferenceReceipt.restore(canonical, ids)?.stored)
        assertNull(TorrentPublicReferenceReceipt.restore(canonical.replace("-v1", "-v2"), ids))
        assertNull(TorrentPublicReferenceReceipt.restore(listOf(canonical), ids))
        assertNull(TorrentPublicReferenceReceipt.restore(canonical.uppercase(), ids))
        assertNull(TorrentPublicReferenceReceipt.restore(canonical, setOf(ids.first())))
        assertNull(TorrentPublicReferenceReceipt.restore(canonical + "|peer:SECRET", ids))
        assertNull(TorrentPublicReferenceReceipt.restore(canonical + " ", ids))
    }

    @Test fun snapshotMismatchOrRemovalRefusesWholeExportAndFileIsOnlyHashes() {
        val pair = descriptor("7:privatei0e")
        val id = pair.second.single().storedValue()
        val proof = requireNotNull(TorrentPublicReferenceReceipt.fromImport(pair.first, pair.second, true))
        val current = mapOf("private-device-task-id" to proof)
        val selection = mapOf("private-device-task-id" to proof.stored)
        val actual = TorrentPublicReferenceReceipt.export(selection, current)?.decodeToString()
        assertEquals("ReiVex-Public-Torrent-References/1\n$id\n", actual)
        assertNull(TorrentPublicReferenceReceipt.export(emptyMap(), current))
        assertNull(TorrentPublicReferenceReceipt.export(selection, emptyMap()))
        assertNull(TorrentPublicReferenceReceipt.export(selection + ("missing" to proof.stored), current))
        assertNull(TorrentPublicReferenceReceipt.export(selection.mapValues { "other" }, current))
    }

    @Test fun selectionIsBoundedAndOutputCanContainOneCompleteHybridRow() {
        val v1 = TorrentIdentity("btih", "e".repeat(40))
        val v2 = TorrentIdentity("btmh", "f".repeat(64))
        val expected = "public-torrent-v1|${v1.storedValue()}|${v2.storedValue()}"
        val proof = requireNotNull(TorrentPublicReferenceReceipt.restore(expected, setOf(v1, v2)))
        val tooMany = (1..201).associate { it.toString() to expected }
        assertNull(TorrentPublicReferenceReceipt.export(tooMany, tooMany.mapValues { proof }))
        val bytes = TorrentPublicReferenceReceipt.export(mapOf("local-id" to expected), mapOf("local-id" to proof))
        assertEquals("ReiVex-Public-Torrent-References/1\n${v1.storedValue()} ${v2.storedValue()}\n", bytes?.decodeToString())
    }

    @Test fun savedPickerPlanRejectsOverflowDuplicateAndMalformedInput() {
        val validId = "00000000-0000-4000-8000-000000000001"
        val token = "public-torrent-v1|btih:" + "a".repeat(40)
        val selected = mapOf(validId to token)
        val plan = requireNotNull(TorrentPublicReferenceReceipt.freeze(selected))
        assertEquals(selected, TorrentPublicReferenceReceipt.thaw(plan))
        assertNull(TorrentPublicReferenceReceipt.freeze(mapOf(validId to "invalid marker")))
        assertNull(TorrentPublicReferenceReceipt.freeze(mapOf("bad/id" to token)))
        assertNull(TorrentPublicReferenceReceipt.thaw(plan + plan))
        assertNull(TorrentPublicReferenceReceipt.thaw(listOf("x".repeat(9999))))
        assertNull(TorrentPublicReferenceReceipt.thaw(listOf("$validId:$token")))
        assertNull(TorrentPublicReferenceReceipt.thaw(List(201) { plan.single() }))
    }

    private fun descriptor(privacy: String): Pair<ByteArray, Set<TorrentIdentity>> {
        val info = ("d6:lengthi1e4:name1:a12:piece lengthi16384e6:pieces20:" + "a".repeat(20) + privacy + "e")
        val hash = MessageDigest.getInstance("SHA-1").digest(info.encodeToByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        return "d8:announce22:https://x.test/secret!4:info${info}e".encodeToByteArray() to setOf(TorrentIdentity("btih", hash))
    }
}
