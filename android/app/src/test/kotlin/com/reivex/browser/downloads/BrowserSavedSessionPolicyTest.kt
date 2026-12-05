package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test

class BrowserSavedSessionPolicyTest {
    @Test fun saveKeepsOnlyCurrentPolicySafeNormalPages() {
        val urls = listOf(
            "https://example.com/docs",
            "https://example.com/private?token=secret",
            "https://example.com/private#session",
            "https://user:pass@example.com/docs",
            "https://example.com/docs;jsessionid=secret",
            "https://example.com/video.mp4",
            "https://example.com/session/abc",
            "http://example.com/docs",
        )
        val preview = BrowserSavedSessionPolicy.prepareSave(
            "  Work   research ",
            urls.mapIndexed { index, url ->
                BrowserSavedSessionPage(url, hasExternalHeaders = index == 0)
            },
        )
        assertNull(preview)

        val valid = BrowserSavedSessionPolicy.prepareSave(
            "  Work   research ",
            listOf(
                BrowserSavedSessionPage("https://example.com/docs"),
                BrowserSavedSessionPage("https://example.com/other", hasExternalHeaders = true),
                BrowserSavedSessionPage("https://example.com/private?token=secret"),
            ),
        )!!
        assertEquals("Work research", valid.session.name)
        assertEquals(listOf("https://example.com/docs"), valid.session.addresses)
        assertEquals(2, valid.excludedCount)
    }

    @Test fun duplicateNameNeedsExplicitReplacementAndSessionCountIsBounded() {
        val first = BrowserSavedSession("Work", listOf("https://example.com/docs"))
        assertNull(BrowserSavedSessionPolicy.upsert(listOf(first), first, replaceSameName = false))
        assertEquals(
            listOf(first),
            BrowserSavedSessionPolicy.upsert(listOf(first), first, replaceSameName = true),
        )
        val full = (1..BrowserSavedSessionPolicy.MAX_SESSIONS)
            .map { BrowserSavedSession("S$it", listOf("https://example.com/$it")) }
        assertNull(BrowserSavedSessionPolicy.upsert(full, first, replaceSameName = false))
    }

    @Test fun codecRoundTripsDeterministicallyAndStoresOnlyNamesAndAddresses() {
        val sessions = listOf(
            BrowserSavedSession(
                "Research",
                listOf("https://example.com/docs", "https://example.net/notes"),
            ),
        )
        val encoded = BrowserSavedSessionCodec.encode(sessions)!!
        assertEquals(encoded, BrowserSavedSessionCodec.encode(sessions))
        assertEquals(sessions, BrowserSavedSessionCodec.decode(encoded))
        assertFalse(encoded.contains("Cookie"))
        assertFalse(encoded.contains("Authorization"))
    }

    @Test fun codecRejectsCorruptOrUnsafeContentsWithoutPartialRestore() {
        val good = BrowserSavedSession("Good", listOf("https://example.com/docs"))
        val encoded = BrowserSavedSessionCodec.encode(listOf(good))!!
        assertEquals(emptyList<BrowserSavedSession>(), BrowserSavedSessionCodec.decode(encoded + "junk\n"))
        assertEquals(
            emptyList<BrowserSavedSession>(),
            BrowserSavedSessionCodec.decode(
                BrowserSavedSessionCodec.encode(
                    listOf(BrowserSavedSession("Bad", listOf("https://example.com/docs?token=x")))
                ),
            ),
        )
        assertEquals(emptyList<BrowserSavedSession>(), BrowserSavedSessionCodec.decode("bad"))
    }

    @Test fun restorePreviewAppendsOnlyWithinCapacityAndNeverReplacesExistingTabs() {
        val session = BrowserSavedSession(
            "Research",
            listOf(
                "https://example.com/a",
                "https://example.com/b",
                "https://example.com/c",
            ),
        )
        val preview = BrowserSavedSessionPolicy.previewRestore(
            session,
            existingTabCount = 23,
            maxTabCount = 24,
        )
        assertTrue(preview.addressesToAppend.isEmpty())
        assertEquals(2, preview.omittedForCapacityCount)
        assertEquals(23, preview.existingTabCount)
        assertFalse(preview.canRestore)
        assertEquals(session.addresses, BrowserSavedSessionPolicy.previewRestore(session, 21).addressesToAppend)

        val full = BrowserSavedSessionPolicy.previewRestore(session, 24, 24)
        assertFalse(full.canRestore)
        assertEquals(3, full.omittedForCapacityCount)
    }

    @Test fun overlongNamesAndUrlsAreNotSaved() {
        assertNull(
            BrowserSavedSessionPolicy.prepareSave(
                "x".repeat(BrowserSavedSessionPolicy.MAX_NAME_LENGTH + 1),
                listOf(BrowserSavedSessionPage("https://example.com/docs")),
            ),
        )
        assertNull(
            BrowserSavedSessionPolicy.prepareSave(
                "Docs",
                listOf(BrowserSavedSessionPage("https://example.com/" + "a".repeat(5000))),
            ),
        )
    }
}
