package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MetalinkImportParserTest {
    private fun xml(fileBody: String) =
        """<metalink xmlns="urn:ietf:params:xml:ns:metalink">$fileBody</metalink>"""

    private fun file(body: String, name: String = "episode.mp4") =
        """<file name="$name">$body</file>"""

    private fun digest(type: String = "sha-256", value: String = "a".repeat(64)) =
        """<hash type="$type">$value</hash>"""

    private fun accepted(xml: String): MetalinkImportParser.Plan {
        val result = MetalinkImportParser.parse(xml.toByteArray(Charsets.UTF_8))
        assertTrue("Expected Accepted but got $result", result is MetalinkImportParser.Outcome.Accepted)
        return (result as MetalinkImportParser.Outcome.Accepted).plan
    }

    @Test fun acceptsOneWholeFileWithValidatedSizeTrustedDigestAndExactHttpsSource() {
        val url = "https://mirror.example.org/releases/episode.mp4?token=a%2Fb"
        val plan = accepted(xml(file(
            """<size>140000000</size>${digest("sha-512", "B".repeat(128))}<url priority="2">$url</url>"""
        )))
        val item = plan.files.single()
        assertEquals("episode.mp4", item.name)
        assertEquals(140_000_000L, item.size)
        assertEquals("SHA-512", item.digest?.algorithm)
        assertEquals("b".repeat(128), item.digest?.hex)
        assertEquals(url, item.sources.single().exactUrl)
        assertTrue(plan.explicitApprovalRequired)
    }

    @Test fun sortsMirrorsByPriorityAndKeepsEqualPriorityDocumentOrderWhenDigestProvesIdentity() {
        val first = "https://one.example.org/file.bin"
        val second = "https://two.example.org/file.bin"
        val third = "https://three.example.org/file.bin"
        val plan = accepted(xml(file(
            """<size>3</size>${digest()}<url priority="8">$first</url>""" +
                """<url priority="1">$second</url><url priority="1">$third</url>"""
        )))
        assertEquals(listOf(second, third, first), plan.files.single().sources.map { it.exactUrl })
    }

    @Test fun withoutTrustedDigestOnlyTheFirstMirrorIsRetained() {
        val first = "https://one.example.org/file.bin"
        val plan = accepted(xml(file(
            """<size>3</size><url priority="2">$first</url>""" +
                """<url priority="1">https://two.example.org/file.bin</url>"""
        )))
        assertEquals(first, plan.files.single().sources.single().exactUrl)
        assertTrue(plan.warnings.any { it.contains("no trusted SHA-256/SHA-512") })
    }

    @Test fun skipsFtpAndFeedMetadataWithClearWarningWhenHttpSourceExists() {
        val plan = accepted(xml(file(
            """<size>0</size><url>ftp://mirror.example.org/file.bin</url>""" +
                """<metaurl mediatype="application/metalink4+xml">https://feed.example.org/list.meta4</metaurl>""" +
                """<url>https://mirror.example.org/file.bin</url>"""
        )))
        assertEquals("https://mirror.example.org/file.bin", plan.files.single().sources.single().exactUrl)
        assertTrue(plan.warnings.any { it.contains("FTP") })
        assertTrue(plan.warnings.any { it.contains("feed or metadata URLs") })
    }

    @Test fun rejectsCustomHeadersThatCouldBeSharedAcrossMirrorOrigins() {
        val source = xml(file(
            """<size>1</size>""" +
                """<url>https://one.example.org/file<header name="Authorization">secret</header></url>""" +
                """<url>https://two.example.org/file</url>"""
        ))
        val result = MetalinkImportParser.parse(source.toByteArray())
        assertTrue(result is MetalinkImportParser.Outcome.Rejected)
        assertTrue((result as MetalinkImportParser.Outcome.Rejected).reason.contains("custom source headers"))
    }

    @Test fun rejectsUnsupportedOnlySourcesAndDoesNotFallBackToFtpOrFeed() {
        val result = MetalinkImportParser.parse(xml(file(
            """<size>12</size><url>ftp://mirror.example.org/file.bin</url>"""
        )).toByteArray())
        assertTrue(result is MetalinkImportParser.Outcome.Rejected)
        assertTrue((result as MetalinkImportParser.Outcome.Rejected).reason.contains("no supported public HTTP or HTTPS"))
    }

    @Test fun rejectsUnsafeOrNonPublicLookingAddressesAndCredentials() {
        val badUrls = listOf(
            "http://localhost/file", "http://127.0.0.1/file",
            "http://printer.local/file", "https://name:pass@mirror.example.org/file",
            "https://mirror.example.org:8443/file", "https://mirror.example.org/file#part"
        )
        for (url in badUrls) {
            val result = MetalinkImportParser.parse(xml(file(
                """<size>1</size><url>$url</url>"""
            )).toByteArray())
            assertTrue("$url should be rejected: $result", result is MetalinkImportParser.Outcome.Rejected)
        }
    }

    @Test fun rejectsMissingOrInvalidSizeAndUnsafeFilename() {
        val malformed = listOf(
            file("""<url>https://mirror.example.org/f</url>"""),
            file("""<size>-1</size><url>https://mirror.example.org/f</url>"""),
            file("""<size>1</size><url>https://mirror.example.org/f</url>""", "../escape")
        )
        for (body in malformed) {
            assertTrue(MetalinkImportParser.parse(xml(body).toByteArray()) is MetalinkImportParser.Outcome.Rejected)
        }
    }

    @Test fun acceptsZeroLengthFileButRejectsBadOrConflictingTrustedDigests() {
        val empty = accepted(xml(file(
            """<size>0</size><url>https://mirror.example.org/empty</url>""")
        ))
        assertEquals(0L, empty.files.single().size)
        val invalid = MetalinkImportParser.parse(xml(file(
            """<size>1</size>${digest(value = "abc")}<url>https://mirror.example.org/f</url>"""
        )).toByteArray())
        assertTrue(invalid is MetalinkImportParser.Outcome.Rejected)
        val conflicting = MetalinkImportParser.parse(xml(file(
            """<size>1</size>${digest()}<hash type="sha-256">${"b".repeat(64)}</hash>""" +
                """<url>https://mirror.example.org/f</url>"""
        )).toByteArray())
        assertTrue(conflicting is MetalinkImportParser.Outcome.Rejected)
    }

    @Test fun dtdEntitiesAndOversizedDocumentsAreRejectedWithoutResolvingAnything() {
        val dtd = """<!DOCTYPE metalink [ <!ENTITY x SYSTEM "file:///etc/passwd"> ]>""" +
            """<metalink xmlns="urn:ietf:params:xml:ns:metalink"><file name="x">""" +
            """<size>&x;</size><url>https://mirror.example.org/x</url></file></metalink>"""
        assertTrue(MetalinkImportParser.parse(dtd.toByteArray()) is MetalinkImportParser.Outcome.Rejected)
        assertTrue(MetalinkImportParser.parse(ByteArray(512 * 1024 + 1)) is MetalinkImportParser.Outcome.Rejected)
    }

    @Test fun rejectsWrongNamespaceAndDocumentsExceedingFileLimit() {
        val wrongNamespace = """<metalink><file name="x"><size>1</size>""" +
            """<url>https://mirror.example.org/x</url></file></metalink>"""
        assertTrue(MetalinkImportParser.parse(wrongNamespace.toByteArray()) is MetalinkImportParser.Outcome.Rejected)
        val tooMany = xml((1..201).joinToString("") {
            file("""<size>1</size><url>https://mirror.example.org/$it</url>""", "f$it")
        })
        assertTrue(MetalinkImportParser.parse(tooMany.toByteArray()) is MetalinkImportParser.Outcome.Rejected)
    }
    @Test fun importsLegacyMetalinkWithSha256AndRanksItsResources() {
        val xml = """
            <metalink xmlns="http://www.metalinker.org/" version="3.0"><files>
              <file name="file.zip"><size>100</size><verification>
                <hash type="sha512">${"b".repeat(128)}</hash><hash type="sha256">${"a".repeat(64)}</hash>
              </verification><resources>
                <url type="http" preference="20">https://two.example.org/file.zip</url>
                <url type="http" preference="85">https://one.example.org/file.zip</url>
                <url type="bittorrent" preference="100">https://third.example.org/file.torrent</url>
              </resources></file>
            </files></metalink>
        """.trimIndent()
        val accepted = MetalinkImportParser.parse(xml.toByteArray()) as MetalinkImportParser.Outcome.Accepted
        val file = accepted.plan.files.single()
        assertEquals("SHA-256", file.digest?.algorithm)
        assertEquals(listOf("https://one.example.org/file.zip", "https://two.example.org/file.zip"),
            file.sources.map { it.exactUrl })
    }
    @Test fun completeV4PieceTableReachesTheApprovedQueueSelection() {
        val bytes = "abcdefghijklmn".toByteArray()
        val pieceHashes = bytes.toList().chunked(4).map { part ->
            calculateDownloadDigests(part.toByteArray().inputStream(), setOf("SHA-256")).getValue("SHA-256")
        }
        val hashes = pieceHashes.joinToString("") { "<hash>$it</hash>" }
        val sources = "<url>https://downloads.example.org/a</url><url>https://mirror.example.org/b</url>"
        val base = "<size>14</size>" + digest() + sources
        val table = """<pieces length="4" type="sha-256">$hashes</pieces>"""
        val candidate = MetalinkImportReview.create(accepted(xml(file(base + table))))
            .selectedQueueCandidates().single()
        val pieces = requireNotNull(candidate.sourceUrls.pieces)
        assertEquals(8L, pieces.verifiedPrefix(bytes.inputStream(), 10L) { true })
        assertEquals(14L, pieces.verifiedPrefix(bytes.inputStream(), 14L) { true })
        assertNull(pieces.verifiedPrefix(bytes.inputStream(), 14L) { false })
        val changed = bytes.copyOf().apply { this[5] = 0 }
        assertEquals(4L, pieces.verifiedPrefix(changed.inputStream(), 14L) { true })

        val incomplete = """<pieces length="4" type="sha-256"><hash>${pieceHashes.first()}</hash></pieces>"""
        val invalidPlan = accepted(xml(file(base + incomplete)))
        assertNull(invalidPlan.files.single().pieces)
        assertEquals(2, invalidPlan.files.single().sources.size)
    }

}
