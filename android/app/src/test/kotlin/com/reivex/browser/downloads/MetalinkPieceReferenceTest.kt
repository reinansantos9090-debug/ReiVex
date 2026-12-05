package com.reivex.browser.downloads

import android.app.Application
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class MetalinkPieceReferenceTest {
    private val samplePieces = listOf("ABCD", "xyz")
    private val bytes = samplePieces.joinToString("")
    private val fullHash = sha("SHA-512", bytes)
    private val mirrors = listOf("https://one.example.org/asset.bin", "https://two.example.net/asset.bin")
    private val candidateSize = bytes.length.toLong()

    @Test fun roundTripPreservesSha256AndSha512AndShortFinalPiece() {
        for (pieceType in listOf("SHA-256", "SHA-512")) {
            val fullType = if (pieceType == "SHA-256") "SHA-512" else "SHA-256"
            val checksum = sha(fullType, bytes)
            val table = requireNotNull(MetalinkPieceTable.create(candidateSize, 4L, pieceType,
                samplePieces.map { sha(pieceType, it).uppercase() }))
            val reference = requireNotNull(MetalinkPieceReference.bind(table, candidateSize, fullType, checksum.uppercase()))
            val decoded = requireNotNull(MetalinkPieceReference.decode(JSONObject(reference.encode().toString()),
                candidateSize, fullType, checksum))
            assertEquals(pieceType, decoded.table.algorithm)
            assertEquals(2, decoded.table.pieceCount)
            assertEquals(4L..6L, decoded.table.rangeFor(1))
            assertTrue(decoded.table.matchesPiece(0, samplePieces[0].byteInputStream()))
            assertTrue(decoded.table.matchesPiece(1, samplePieces[1].byteInputStream()))
            assertFalse(decoded.table.matchesPiece(1, (samplePieces[1] + "p").byteInputStream()))
        }
    }

    @Test fun malformedOrDifferentReferenceNeverDecodes() {
        val ref = approvedReference()
        val decode: (JSONObject?) -> MetalinkPieceReference? = {
            MetalinkPieceReference.decode(it, candidateSize, "SHA-512", fullHash)
        }
        assertNull(decode(null))
        listOf(
            "version" to 2, "version" to "1",
            "size" to "7", "size" to 7.5, "size" to Long.MAX_VALUE,
            "pieceLength" to 0, "pieceLength" to (MetalinkPieceTable.MAX_PIECE_BYTES + 1),
            "pieceAlgorithm" to "SHA-1", "pieceAlgorithm" to JSONObject(),
            "pieceDigests" to "0".repeat(128 * MetalinkPieceTable.MAX_PIECES + 1),
            "pieceDigests" to "z".repeat(128), "pieceDigests" to JSONObject(),
            "fullAlgorithm" to "SHA-256", "fullHash" to sha("SHA-512", "different"),
        ).forEach { (key, value) -> assertNull(key, decode(ref.encode().put(key, value))) }
        assertNull(MetalinkPieceReference.decode(ref.encode(), candidateSize + 1, "SHA-512", fullHash))
        assertNull(MetalinkPieceReference.decode(ref.encode(), candidateSize, "SHA-256", sha("SHA-256", bytes)))
        assertNull(MetalinkPieceReference.decode(ref.encode(), candidateSize, "SHA-512", sha("SHA-512", "different")))
        val oversized = ref.encode().put("size", MetalinkPieceTable.MAX_PIECES + 1L).put("pieceLength", 1)
        assertNull(MetalinkPieceReference.decode(oversized, MetalinkPieceTable.MAX_PIECES + 1L, "SHA-512", fullHash))
    }

    @Test fun parsedTableOnlyReachesASelectedWholeHashCandidate() {
        val plan = readPlan()
        val review = MetalinkImportReview.create(plan)
        assertNotNull(review.selectedQueueCandidates().single().pieceReference)
        assertTrue(review.toggle(0).selectedQueueCandidates().isEmpty())
        val source = plan.files.single()
        val incompatible = MetalinkImportReview.create(plan.copy(files = listOf(source.copy(size = candidateSize + 1))))
        assertNull(incompatible.selectedQueueCandidates().single().pieceReference)
    }

    @Test fun onlyNewApprovedRequestsStorePiecesAndRenewalDropsBinding() = runBlocking<Unit> {
        val context = RuntimeEnvironment.getApplication()
        val codec = OpaqueTestCodec()
        val store = DownloadStore(context, codec)
        val candidate = MetalinkImportReview.create(readPlan()).selectedQueueCandidates().single()
        val reference = requireNotNull(candidate.pieceReference)
        val first = store.enqueue(candidate.url, candidate.name, "", candidate.expectedHash, candidate.hashType,
            emptyMap(), detectedSize = candidate.declaredSize, preserveExisting = true,
            metalinkSources = candidate.sourceUrls, metalinkDeclaredSize = candidate.declaredSize,
            metalinkPieceReference = reference, recordQueueActivity = false)
        val original = DownloadStore(context, codec).get(first.id)!!
        assertFalse(original.json.has(METALINK_PIECE_REFERENCE))
        assertFalse(original.json.toString().contains(sha("SHA-256", samplePieces.first())))
        assertFalse(original.json.toString().contains(mirrors.last()))
        assertEquals(-1L, original.json.optLong("total"))
        assertFalse(original.json.optBoolean("detectedSizeExact"))
        assertEquals(mirrors.last(), store.secret(original).getJSONArray("metalinkSources").getString(1))
        assertNotNull(decodeQueue(store, original))

        store.mutate(first.id) { it.put("state", "PAUSED") }
        val before = store.get(first.id)!!
        val replacementHash = sha("SHA-512", "new bytes")
        val table = reference.table
        val replacement = requireNotNull(MetalinkPieceReference.bind(table, candidateSize, "SHA-512", replacementHash))
        val duplicate = store.enqueue(candidate.url, candidate.name, "", replacementHash, "SHA-512", emptyMap(),
            detectedSize = candidateSize, metalinkSources = listOf(candidate.url),
            metalinkDeclaredSize = candidateSize, metalinkPieceReference = replacement, recordQueueActivity = false)
        assertEquals(before.json.getString("secret"), duplicate.json.getString("secret"))
        val shared = store.enqueue(candidate.url, candidate.name, "", "", "SHA-256", emptyMap(),
            detectedExact = true, detectedSize = candidateSize + 4, recordQueueActivity = false)
        assertEquals(first.id, shared.id)
        assertEquals("PAUSED", shared.state)
        assertEquals(candidateSize, shared.json.optLong("detectedSize"))
        assertEquals(before.json.getString("secret"), shared.json.getString("secret"))

        store.updateSource(first.id, "https://one.example.org/new.bin", emptyMap(), "", "SHA-256", "")
        val renewed = store.get(first.id)!!
        assertFalse(store.secret(renewed).has(METALINK_PIECE_REFERENCE))
        assertFalse(store.secret(renewed).has("metalinkSources"))
        assertNull(decodeQueue(store, renewed))
    }

    @Test fun enqueueRejectsUnboundSizeDigestAndSourcesWithoutCreatingAJob() = runBlocking<Unit> {
        val store = DownloadStore(RuntimeEnvironment.getApplication(), OpaqueTestCodec())
        val ref = approvedReference()
        suspend fun submit(size: Long?, hash: String, sources: List<String>) = store.enqueue(
            mirrors.first(), "sample.bin", "", hash, "SHA-512", emptyMap(), detectedSize = candidateSize,
            metalinkSources = sources, metalinkPieceReference = ref, metalinkDeclaredSize = size,
            recordQueueActivity = false,
        )
        assertThrows(IllegalArgumentException::class.java) { runBlocking { submit(null, fullHash, mirrors) } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { submit(candidateSize + 1, fullHash, mirrors) } }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { submit(candidateSize, sha("SHA-512", "wrong"), mirrors) }
        }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { submit(candidateSize, fullHash, emptyList()) } }
        assertTrue(store.all().isEmpty())
    }

    private fun approvedReference(): MetalinkPieceReference = requireNotNull(
        MetalinkImportReview.create(readPlan()).selectedQueueCandidates().single().pieceReference,
    )

    private fun readPlan(): MetalinkImportParser.Plan {
        val pieces = samplePieces.joinToString("") { "<hash>${sha("SHA-256", it)}</hash>" }
        val xml = """
            <metalink xmlns="urn:ietf:params:xml:ns:metalink">
              <file name="sample.bin">
                <size>$candidateSize</size>
                <hash type="sha-512">$fullHash</hash>
                <pieces length="4" type="sha-256">$pieces</pieces>
                <url priority="1">${mirrors.first()}</url>
                <url priority="2">${mirrors.last()}</url>
              </file>
            </metalink>
        """.trimIndent()
        val parsed = MetalinkImportParser.parse(xml.toByteArray())
        check(parsed is MetalinkImportParser.Outcome.Accepted) { "Fixture manifest rejected: $parsed" }
        return parsed.plan
    }

    private fun decodeQueue(store: DownloadStore, item: DownloadItem): MetalinkPieceReference? =
        MetalinkPieceReference.decode(store.secret(item).optJSONObject(METALINK_PIECE_REFERENCE),
            item.json.optLong("detectedSize"), item.json.optString("hashType"), item.json.optString("expectedHash"))

    private fun sha(type: String, value: String): String =
        MessageDigest.getInstance(type).digest(value.toByteArray()).joinToString("") { "%02x".format(it) }

    /** Proves the store passes the entire payload through its existing codec; AndroidKeyStore is unchanged. */
    private class OpaqueTestCodec : DownloadSecretCodec {
        private val values = java.util.concurrent.ConcurrentHashMap<String, String>()
        private val next = java.util.concurrent.atomic.AtomicInteger()
        override fun encrypt(text: String): String = "sealed-${next.incrementAndGet()}".also { values[it] = text }
        override fun decrypt(text: String): String = values.getValue(text)
    }
}
