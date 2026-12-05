package com.reivex.browser.torrent

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TorrentTrackerOverridesTest {
    private val v1 = TorrentIdentity.parse("btih:${"a".repeat(40)}")!!
    private val v2 = TorrentIdentity.parse("btmh:${"b".repeat(64)}")!!
    private val embedded = "https://tracker.example/announce?passkey=embedded-secret"
    private val custom = "udp://tracker.custom:6969/announce"

    @Test fun usesStableV1IdentityForHybridAndV2WhenV1DoesNotExist() {
        assertEquals(v1.storedValue(), TorrentTrackerOverrides.stableId(setOf(v2, v1)))
        assertEquals(v2.storedValue(), TorrentTrackerOverrides.stableId(setOf(v2)))
        assertNull(TorrentTrackerOverrides.stableId(emptySet()))
    }

    @Test fun reviewSeparatesEmbeddedGlobalAndUserTrackersWithoutShowingPathOrPasskey() {
        val review = TorrentTrackerOverrides.review(
            setOf(v1), TorrentPrivacy.PUBLIC, listOf(embedded),
            listOf("https://global.example/announce"), listOf(custom),
        )
        assertTrue(review.canAdd)
        assertEquals(listOf(TorrentTrackerOrigin.EMBEDDED, TorrentTrackerOrigin.GLOBAL_DEFAULT,
            TorrentTrackerOrigin.USER_OVERRIDE), review.rows.map { it.origin })
        assertEquals(listOf(false, false, true), review.rows.map { it.removable })
        assertTrue(review.rows.all { "passkey" !in it.displayLabel && "announce" !in it.displayLabel })
        assertTrue(review.rows.all { "secret" !in it.displayLabel })
    }

    @Test fun privateAndUnknownPrivacyFailClosedButSavedOverrideCanBeRemovedLocally() {
        val privateReview = TorrentTrackerOverrides.review(setOf(v1), TorrentPrivacy.PRIVATE,
            listOf(embedded), emptyList(), listOf(custom))
        val unknownReview = TorrentTrackerOverrides.review(setOf(v1), TorrentPrivacy.UNKNOWN,
            emptyList(), emptyList(), listOf(custom))
        assertFalse(privateReview.canAdd)
        assertFalse(unknownReview.canAdd)
        assertEquals(listOf(embedded, custom), privateReview.rows.map { it.url })
        assertEquals(listOf(custom), unknownReview.rows.map { it.url })
        assertTrue(privateReview.rows.none { it.origin == TorrentTrackerOrigin.GLOBAL_DEFAULT })
        assertEquals(emptyList<String>(), TorrentTrackerOverrides.additionalTrackers(
            TorrentPrivacy.PRIVATE, listOf(embedded), listOf("https://default.example/a"), listOf(custom),
        ))
        assertEquals(emptyList<String>(), TorrentTrackerOverrides.additionalTrackers(
            TorrentPrivacy.UNKNOWN, emptyList(), emptyList(), listOf(custom),
        ))
        assertEquals(emptyList<String>(), TorrentTrackerOverrides.remove(listOf(custom), custom))
        assertFalse(privateReview.rows.first { it.origin == TorrentTrackerOrigin.EMBEDDED }.removable)
        assertTrue(privateReview.rows.last().removable)
    }

    @Test fun addAndNextStartPlanPreserveExistingTrackersAndNeverRemoveEmbeddedEntries() {
        val current = listOf(embedded, "https://default.example/announce")
        assertEquals(listOf("https://new-default.example/a?token=existing", custom), TorrentTrackerOverrides.additionalTrackers(
            TorrentPrivacy.PUBLIC, current, listOf(current.last(), "https://new-default.example/a?token=existing"), listOf(custom),
        ))
        assertEquals(listOf(custom), TorrentTrackerOverrides.add(emptyList(), custom))
        assertNull(TorrentTrackerOverrides.add(listOf(custom), custom))
        assertNull(TorrentTrackerOverrides.add(emptyList(), embedded, setOf(embedded)))
        assertEquals(listOf(custom), TorrentTrackerOverrides.remove(listOf(custom), embedded))
    }

    @Test fun overridesAreBoundToTheStableIdentityBeforeNativeRunnerCanUseThem() {
        assertEquals(listOf(custom), TorrentTrackerOverrides.verifiedOverrides(setOf(v1), v1.storedValue(), listOf(custom)))
        assertEquals(emptyList<String>(), TorrentTrackerOverrides.verifiedOverrides(setOf(v2), v1.storedValue(), listOf(custom)))
        assertEquals(emptyList<String>(), TorrentTrackerOverrides.verifiedOverrides(setOf(v1), null, listOf(custom)))
    }

    @Test fun newPublicOverridesRejectQueryAndOpaquePaths() {
        assertEquals(custom, TorrentTrackerOverrides.validateUrl(" $custom "))
        assertNull(TorrentTrackerOverrides.validateUrl("$custom?key=private"))
        assertNull(TorrentTrackerOverrides.validateUrl("https://tracker.example/opaque/announce"))
        assertNull(TorrentTrackerOverrides.validateUrl("https://user:secret@tracker.example/a"))
        assertNull(TorrentTrackerOverrides.validateUrl("https://tracker.example/a#fragment"))
        assertNull(TorrentTrackerOverrides.validateUrl("file:///private"))
        assertNull(TorrentTrackerOverrides.validateUrl("wss://tracker.example/a"))
    }

    @Test fun perTorrentLimitDoesNotTruncateOrReplaceExistingOverrides() {
        val existing = (0 until TorrentTrackerOverrides.MAX_PER_TORRENT).map {
            "https://tracker$it.example/announce"
        }
        assertNull(TorrentTrackerOverrides.add(existing, "https://overflow.example/announce"))
        assertEquals(existing, TorrentTrackerOverrides.remove(existing, "https://not-present.example/a"))
        assertEquals(existing.drop(1), TorrentTrackerOverrides.remove(existing, existing.first()))
    }

    @Test fun overrideStorageIsNamespacedByStableIdentityAndValidatesOnReadAndWrite() {
        val encoded = TorrentTrackerOverrides.encodeStore(mapOf(
            v1.storedValue() to listOf(custom, "file:///bad"),
            v2.storedValue() to listOf("https://tracker.v2/announce"),
            "not-an-identity" to listOf("https://tracker.example/a"),
        ))
        val restored = TorrentTrackerOverrides.decodeStore(encoded)
        assertEquals(mapOf(
            v1.storedValue() to listOf(custom),
            v2.storedValue() to listOf("https://tracker.v2/announce"),
        ), restored)
        assertNotEquals(restored[v1.storedValue()], restored[v2.storedValue()])
        assertTrue(TorrentTrackerOverrides.decodeStore("not-json").isEmpty())
    }
}
