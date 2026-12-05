package com.reivex.browser.downloads

import java.security.MessageDigest
import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MetalinkPieceTableTest {
    private fun accepted(size: Long, pieces: String, wholeHash: Boolean = true): MetalinkImportParser.Plan {
        val hash = if (wholeHash) """<hash type="sha-256">${"a".repeat(64)}</hash>""" else ""
        val xml = """
            <metalink xmlns="urn:ietf:params:xml:ns:metalink"><file name="test.bin">
             <size>$size</size>$hash$pieces
             <url>https://one.example.org/test.bin</url><url>https://two.example.org/test.bin</url>
            </file></metalink>
        """
        return (MetalinkImportParser.parse(xml.toByteArray()) as MetalinkImportParser.Outcome.Accepted).plan
    }

    private fun digest(value: String, algorithm: String = "SHA-256") =
        MessageDigest.getInstance(algorithm).digest(value.toByteArray()).joinToString("") { "%02x".format(it) }

    @Test fun sizedOrderedPiecesRequireExactBytesIncludingShortLastPiece() {
        val table = requireNotNull(accepted(5, """<pieces length="3" type="sha-256">
            <hash>${digest("abc")}</hash><hash>${digest("de")}</hash></pieces>""").files.single().pieceTable)
        assertEquals(2, table.pieceCount)
        assertEquals(0L..2L, table.rangeFor(0))
        assertEquals(3L..4L, table.rangeFor(1))
        assertNull(table.rangeFor(2))
        assertTrue(table.matchesPiece(0, "abc".byteInputStream()))
        assertTrue(table.matchesPiece(1, "de".byteInputStream()))
        assertFalse(table.matchesPiece(1, "dx".byteInputStream()))
        assertFalse(table.matchesPiece(1, "d".byteInputStream()))
        assertFalse(table.matchesPiece(1, "def".byteInputStream()))
        assertThrows(CancellationException::class.java) {
            table.matchesPiece(0, "abc".byteInputStream()) { throw CancellationException() }
        }
    }

    @Test fun sha512PiecesAloneCannotAuthorizeAnExtraMirror() {
        val xml = """<pieces length="1" type="sha-512"><hash>${digest("x", "SHA-512")}</hash></pieces>"""
        val table = requireNotNull(accepted(1, xml).files.single().pieceTable)
        assertEquals("SHA-512", table.algorithm)
        assertTrue(table.matchesPiece(0, "x".byteInputStream()))
        val noWhole = accepted(1, xml, wholeHash = false).files.single()
        assertNull(noWhole.pieceTable)
        assertEquals(1, noWhole.sources.size)
    }

    @Test fun ambiguousOrMalformedOptionalPiecesDoNotRejectAValidWholeHash() {
        val hash = "b".repeat(64)
        val valid = """<pieces length="1" type="sha-256"><hash>$hash</hash></pieces>"""
        for ((size, xml) in listOf(1L to valid + valid, 2L to valid, 2049L to valid,
            Long.MAX_VALUE to valid, 1L to valid.replace("sha-256", "sha-1"),
            1L to valid.replace("length=\"1\"", "length=\"67108865\""),
            1L to valid.replace("<hash>", "<hash piece=\"0\">"),
            1L to valid.replace("<hash>", "<hash xmlns=\"urn:other\">"),
            1L to valid.replace(hash, hash.dropLast(1) + "g"))) {
            val plan = accepted(size, xml)
            assertNull(plan.files.single().pieceTable)
            assertEquals("SHA-256", plan.files.single().digest?.algorithm)
            assertEquals(2, plan.files.single().sources.size)
            assertTrue(plan.warnings.any { it.contains("hashes por peça ignorados") })
        }
    }
}
