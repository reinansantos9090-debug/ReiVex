package com.reivex.browser.downloads

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class GeneratedBlobProtocolTest {
    private val token = "0123456789abcdef0123456789abcdef"
    private val href = "blob:https://example.test/sample"
    private val original = fixtureBinding()

    @Test fun binaryChecksVersionBoundsOffsetNonceAndPayload() {
        val raw = binary(64_000L, byteArrayOf(10, 20, 30))
        val chunk = checkNotNull(GeneratedBlobProtocol.chunk(raw))
        assertEquals(token, chunk.token)
        assertEquals(64_000, chunk.offset)
        assertArrayEquals(byteArrayOf(10, 20, 30), chunk.bytes)
        raw.fill(0)
        assertArrayEquals(byteArrayOf(10, 20, 30), chunk.bytes)

        assertNull(GeneratedBlobProtocol.chunk(binary(0, byteArrayOf())))
        assertNull(GeneratedBlobProtocol.chunk(binary(0, byteArrayOf(1)).also { it[0] = 9 }))
        assertNull(GeneratedBlobProtocol.chunk(binary(0, ByteArray(65_537))))
        assertNull(GeneratedBlobProtocol.chunk(binary(4_194_304L, byteArrayOf(1))))
        assertNull(GeneratedBlobProtocol.chunk(binary(4_194_303L, byteArrayOf(1, 2))))
        assertNull(GeneratedBlobProtocol.chunk(binary(0xffff_ffffL, byteArrayOf(1))))
        assertNotNull(GeneratedBlobProtocol.chunk(binary(4_194_303L, byteArrayOf(1))))
    }

    @Test fun validatesCompletionAgainstBoundScopeNonceAndOrder() {
        var now = 100L
        val lease = lease(now) { now }
        val first = GeneratedBlobProtocol.Event.Start(token, href, "text/plain", 2)
        assertEquals(GeneratedBlobProtocol.Reply.Ignore,
            lease.receive(original, GeneratedBlobProtocol.Event.Finish("00000000000000000000000000000000")))
        assertEquals(GeneratedBlobProtocol.Reply.AcceptBody, lease.receive(original, first))
        assertEquals(GeneratedBlobProtocol.Reply.Continue,
            lease.receive(original, GeneratedBlobProtocol.Event.Chunk(token, 0, byteArrayOf(65, 66))))
        now = 16_099
        val result = lease.receive(original, GeneratedBlobProtocol.Event.Finish(token)) as GeneratedBlobProtocol.Reply.Complete
        assertArrayEquals(byteArrayOf(65, 66), result.file.bytes)
        assertEquals(GeneratedBlobProtocol.Reply.Ignore, lease.receive(original, first))
    }

    @Test fun preservesPayloadDigestAcrossSeveralDecodedPackets() {
        val payload = ByteArray(161_907) { ((it * 101) and 255).toByte() }
        val lease = lease(10L) { 11L }
        assertEquals(GeneratedBlobProtocol.Reply.AcceptBody,
            lease.receive(original, GeneratedBlobProtocol.Event.Start(token, href, "image/png", payload.size)))
        var offset = 0
        for (part in listOf(7, 65_536, 65_536, 30_828)) {
            val chunk = checkNotNull(GeneratedBlobProtocol.chunk(binary(offset.toLong(), payload.copyOfRange(offset, offset + part))))
            assertEquals(GeneratedBlobProtocol.Reply.Continue, lease.receive(original, chunk))
            offset += part
        }
        val result = lease.receive(original, GeneratedBlobProtocol.Event.Finish(token)) as GeneratedBlobProtocol.Reply.Complete
        val sha = java.security.MessageDigest.getInstance("SHA-256")
        assertArrayEquals(sha.digest(payload), sha.digest(result.file.bytes))
    }

    @Test fun expiresAtDeadlineAndFailsClosedForMalformedOrStaleScope() {
        val start = GeneratedBlobProtocol.Event.Start(token, href, "text/plain", 1)
        val finish = GeneratedBlobProtocol.Event.Finish(token)
        val part = GeneratedBlobProtocol.Event.Chunk(token, 0, byteArrayOf(65))

        var now = 100L
        val expired = lease(now) { now }
        assertEquals(GeneratedBlobProtocol.Reply.AcceptBody, expired.receive(original, start))
        assertEquals(GeneratedBlobProtocol.Reply.Continue, expired.receive(original, part))
        now = 16_100
        assertEquals(GeneratedBlobProtocol.Reply.Failed, expired.receive(original, finish))
        assertEquals(GeneratedBlobProtocol.Reply.Ignore, expired.receive(original, finish))

        val malformed = lease(now) { now }
        assertEquals(GeneratedBlobProtocol.Reply.AcceptBody, malformed.receive(original, start))
        assertEquals(GeneratedBlobProtocol.Reply.Failed, malformed.receive(original, null))
        assertEquals(GeneratedBlobProtocol.Reply.Ignore, malformed.receive(original, part))

        val stale = lease(now) { now }
        assertEquals(GeneratedBlobProtocol.Reply.AcceptBody, stale.receive(original, start))
        assertEquals(GeneratedBlobProtocol.Reply.Failed, stale.receive(fixtureBinding(), part))
        assertEquals(GeneratedBlobProtocol.Reply.Ignore, stale.receive(original, finish))

        val wrongOrder = lease(now) { now }
        assertEquals(GeneratedBlobProtocol.Reply.Failed, wrongOrder.receive(original, part))
        assertEquals(GeneratedBlobProtocol.Reply.Ignore, wrongOrder.receive(original, start))
    }

    private fun lease(startedAt: Long, now: () -> Long): GeneratedBlobProtocol.ReceiveLease {
        val chooser = checkNotNull(GeneratedBlobDownloadPolicy.Chooser.review(original,
            listOf(GeneratedBlobDownloadPolicy.Offer(1, href, "Relatório", "relatorio.txt"))))
        return GeneratedBlobProtocol.ReceiveLease(checkNotNull(chooser.choose(original, 1, token)), startedAt, now)
    }

    private fun fixtureBinding(): GeneratedBlobDownloadPolicy.Binding {
        val scope = checkNotNull(GeneratedBlobDownloadPolicy.Scope.create(
            Any(), "tab", "normal", 1, "https://example.test/page", true))
        return checkNotNull(GeneratedBlobDownloadPolicy.Binding.create(scope, Any(), "https://example.test", true))
    }

    private fun binary(offset: Long, payload: ByteArray) = ByteArray(21 + payload.size).also { buffer ->
        buffer[0] = 1
        token.chunked(2).forEachIndexed { index, hex -> buffer[index + 1] = hex.toInt(16).toByte() }
        for (i in 0..3) buffer[17 + i] = (offset ushr ((3 - i) * 8)).toByte()
        payload.copyInto(buffer, 21)
    }
}
