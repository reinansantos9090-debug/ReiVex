package com.reivex.browser.downloads

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeneratedBlobDownloadPolicyTest {
    private val origin = "https://example.test"
    private val href = "blob:https://example.test/1a907c69-b537-4689-9685-7774f527cdda"
    private val key = "0123456789abcdef0123456789abcdef"
    private val view = Any()
    private val channel = Any()

    private fun scope(
        page: String = "$origin/page", tab: String = "tab", profile: String = "normal",
        epoch: Long = 1, owner: Any = view, eligible: Boolean = true,
    ) = GeneratedBlobDownloadPolicy.Scope.create(owner, tab, profile, epoch, page, eligible)

    private fun bind(
        scope: GeneratedBlobDownloadPolicy.Scope = checkNotNull(scope()),
        source: String = origin, main: Boolean = true, owner: Any = channel,
    ) = GeneratedBlobDownloadPolicy.Binding.create(scope, owner, source, main)

    private fun offer(
        id: Int = 1, url: String = href, label: String = "Report", name: String? = "report.apk",
    ) = GeneratedBlobDownloadPolicy.Offer(id, url, label, name)

    private fun choose(
        binding: GeneratedBlobDownloadPolicy.Binding = checkNotNull(bind()),
    ) = checkNotNull(GeneratedBlobDownloadPolicy.Chooser.review(binding, listOf(offer()))?.choose(binding, 1, key))

    @Test fun bindsOnlyToEligibleHttpsMainDocumentAndExactPort() {
        assertNull(scope(eligible = false))
        assertNull(scope(page = "http://example.test/page"))
        assertNull(scope(page = "https://alice@example.test/page"))
        assertNull(scope(page = "https://example.test:/page"))
        assertNull(scope(page = "https://example.test:0/page"))
        assertNull(bind(main = false))
        assertNull(bind(source = "$origin/iframe.html"))
        assertNull(bind(source = "https://example.test.attacker.test"))
        assertNull(bind(source = "https://example.test:444"))
        assertNotNull(bind(source = "https://EXAMPLE.test:443/"))
        val nonDefault = checkNotNull(scope(page = "$origin:8443/top"))
        assertNotNull(bind(scope = nonDefault, source = "$origin:8443"))
        assertNull(bind(scope = nonDefault))
    }

    @Test fun rejectsOpaqueCrossOriginOrAmbiguousOffersBeforeSelection() {
        val binding = checkNotNull(bind())
        fun review(vararg offers: GeneratedBlobDownloadPolicy.Offer) =
            GeneratedBlobDownloadPolicy.Chooser.review(binding, offers.toList())

        for (wrongUrl in listOf(
            "blob:null/id", "blob:http://example.test/id", "blob:https://example.test:8443/id",
            "blob:https://example.test.attacker.test/id", "blob:https://user@example.test/id",
            "$href?v=1", "$href#part", "$href/next", "blob:https://example.test/%2fhidden",
            "blob:blob:https://example.test/id", "https://example.test/file.txt",
        )) assertNull(wrongUrl, review(offer(url = wrongUrl)))

        assertNull(review())
        assertNull(review(offer(), offer(url = "${href}a")))
        assertNull(review(offer(), offer(id = 2)))
        assertNull(review(offer(id = GeneratedBlobDownloadPolicy.MAX_LINKS + 1)))
        assertNull(review(offer(label = "A".repeat(161))))
        assertNull(review(offer(name = "A".repeat(161))))
        val chooser = checkNotNull(review(offer(label = "Relatório\u202E\n final")))
        assertEquals("Relatório   final", chooser.links.single().label)
        assertNull(chooser.choose(binding, 2, key))
        assertNull(chooser.choose(binding, 1, key))
    }

    @Test fun selectionAndMessagesRequireCurrentTabPageEpochProfileViewAndChannel() {
        val active = checkNotNull(bind())
        val invalid = listOf(
            bind(scope = checkNotNull(scope(page = "$origin/next"))),
            bind(scope = checkNotNull(scope(tab = "different"))),
            bind(scope = checkNotNull(scope(profile = "work"))),
            bind(scope = checkNotNull(scope(epoch = 2))),
            bind(scope = checkNotNull(scope(owner = Any()))),
            bind(owner = Any()),
        ).map { checkNotNull(it) }
        for (binding in invalid) {
            val chooser = checkNotNull(GeneratedBlobDownloadPolicy.Chooser.review(active, listOf(offer())))
            assertNull(chooser.choose(binding, 1, key))
            val transfer = choose(active)
            assertFalse(transfer.start(binding, key, href, "text/plain", 1))
            assertFalse(transfer.start(active, "invalid", href, "text/plain", 1))
            assertTrue(transfer.start(active, key, href, "text/plain", 1))
            assertFalse(transfer.append(binding, key, 0, byteArrayOf(65)))
            assertTrue(transfer.append(active, key, 0, byteArrayOf(65)))
            assertNull(transfer.finish(binding, key))
            assertNotNull(transfer.finish(active, key))
            assertNull(transfer.finish(active, key))
        }
    }

    @Test fun assemblesBytesExactlyOnceWithBoundedChunksAndSafeFileName() {
        val active = checkNotNull(bind())
        val transfer = choose(active)
        val first = ByteArray(GeneratedBlobDownloadPolicy.MAX_CHUNK_BYTES) { it.toByte() }
        val second = byteArrayOf(9, 8, 7)
        assertTrue(transfer.start(active, key, href, "IMAGE/PNG", first.size + second.size))
        assertTrue(transfer.append(active, key, 0, first))
        assertTrue(transfer.append(active, key, first.size, second))
        val file = checkNotNull(transfer.finish(active, key))
        assertEquals("report.png", file.fileName)
        assertEquals("image/png", file.mimeType)
        assertArrayEquals(first + second, file.bytes)
        assertNull(transfer.finish(active, key))
    }

    @Test fun closesOnBadMetadataMismatchedLengthOrChunkOrder() {
        val active = checkNotNull(bind())
        for (mime in listOf("video/unknown", "text/html", "image/svg+xml", "application/dash+xml",
            "application/vnd.apple.mpegurl", "application/octet-stream", "text/plain;base64",
            "text/plain,A")) {
            val transfer = choose(active)
            assertFalse(mime, transfer.start(active, key, href, mime, 1))
            assertFalse(transfer.start(active, key, href, "image/png", 1))
        }
        for (size in listOf(-1, 0, GeneratedDataDownloadPolicy.MAX_DECODED_BYTES + 1)) {
            assertFalse(choose(active).start(active, key, href, "image/png", size))
        }
        assertFalse(choose(active).start(active, key, "${href}a", "image/png", 1))
        val atCapacity = choose(active)
        assertTrue(atCapacity.start(active, key, href, "image/png", GeneratedDataDownloadPolicy.MAX_DECODED_BYTES))
        atCapacity.cancel()
        assertFalse(atCapacity.append(active, key, 0, byteArrayOf(1)))

        val duplicateStart = choose(active)
        assertTrue(duplicateStart.start(active, key, href, "image/png", 1))
        assertFalse(duplicateStart.start(active, key, href, "image/png", 1))
        val tooLargeChunk = choose(active)
        val overLimit = GeneratedBlobDownloadPolicy.MAX_CHUNK_BYTES + 1
        assertTrue(tooLargeChunk.start(active, key, href, "image/png", overLimit))
        assertFalse(tooLargeChunk.append(active, key, 0, ByteArray(overLimit)))
        val wrongOffset = choose(active)
        assertTrue(wrongOffset.start(active, key, href, "image/png", 2))
        assertFalse(wrongOffset.append(active, key, 1, byteArrayOf(1)))
        assertFalse(wrongOffset.append(active, key, 0, byteArrayOf(1, 2)))
        val incomplete = choose(active)
        assertTrue(incomplete.start(active, key, href, "image/png", 2))
        assertTrue(incomplete.append(active, key, 0, byteArrayOf(1)))
        assertNull(incomplete.finish(active, key))
        assertFalse(incomplete.append(active, key, 1, byteArrayOf(2)))
        val overflow = choose(active)
        assertTrue(overflow.start(active, key, href, "image/png", 1))
        assertFalse(overflow.append(active, key, 0, byteArrayOf(1, 2)))
    }

    @Test fun appliesGeneratedTextRulesWithoutReencodingBinaryPayload() {
        val active = checkNotNull(bind())
        fun save(bytes: ByteArray): ByteArray? {
            val transfer = choose(active)
            assertTrue(transfer.start(active, key, href, "text/plain", bytes.size))
            assertTrue(transfer.append(active, key, 0, bytes))
            return transfer.finish(active, key)?.bytes
        }
        val valid = ("é" + "a".repeat(2_048) + "\n\t€").toByteArray()
        assertArrayEquals(valid, save(valid))
        assertNull(save(byteArrayOf(0, 65)))
        assertNull(save(byteArrayOf(0xC3.toByte(), 0x28)))
    }
}
