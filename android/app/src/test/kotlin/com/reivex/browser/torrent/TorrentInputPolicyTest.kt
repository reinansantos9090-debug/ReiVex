package com.reivex.browser.torrent

import org.junit.Assert.*
import org.junit.Test

class TorrentInputPolicyTest {
    @Test fun descriptorRevisionBindsReviewToTheExactFileBytes() {
        val original = "descriptor-with-first-tracker".toByteArray()
        val changed = original.clone().apply { this[lastIndex] = 0 }
        org.junit.Assert.assertEquals(torrentDescriptorRevision(original), torrentDescriptorRevision(original.clone()))
        org.junit.Assert.assertNotEquals(torrentDescriptorRevision(original), torrentDescriptorRevision(changed))
    }

    @Test fun recognizesCanonicalMagnetIdsWithoutRewritingTrackerArguments() {
        val hash="0123456789abcdef0123456789abcdef01234567"
        val signed="magnet:?xt=urn%3Abtih%3A${hash.uppercase().replace('I','i')}&tr=https%3A%2F%2Ftracker.invalid%2Fannounce%3Ftoken%3Da%252Bb"
        val input=checkNotNull(torrentMagnetInput(signed))
        assertEquals(TorrentIdentity("btih",hash),input.identities.single())
        assertEquals(signed,input.source)
        assertEquals(listOf("https://tracker.invalid/announce?token=a%2Bb"),input.trackers)
        assertEquals("0".repeat(40),torrentMagnetInput("magnet:?xt=urn:btih:${"A".repeat(32)}")?.identities?.single()?.hex)
        assertEquals("a".repeat(64),torrentMagnetInput("magnet:?xt=urn:btmh:1220${"a".repeat(64)}")?.identities?.single()?.hex)
        assertNull(torrentMagnetInput("magnet://tracker.invalid/?xt=urn:btih:$hash"))
        assertNull(torrentMagnetInput("magnet:?xt=urn:btih:missing"))
        assertNull(torrentMagnetInput("magnet:?xt=urn:btih:$hash#private"))
    }

    @Test fun rejectsAlternateFetchPathsBeforeTheNativeEngineSeesThem() {
        val magnet = "magnet:?xt=urn:btih:${"a".repeat(40)}"
        for (parameter in listOf("x.pe", "x.gt", "so", "x%2epe")) {
            assertNull(torrentMagnetInput("$magnet&$parameter=https%3A%2F%2Ftracker.invalid%2Ffile"))
        }
        assertNull(torrentMagnetInput("$magnet&tr=wss%3A%2F%2Ftracker.invalid%2Fannounce"))
        assertNull(torrentMagnetInput("$magnet&tr=https%3A%2F%2Fuser%40tracker.invalid"))
        for (parameter in listOf("ws", "xs", "as", "WS")) {
            val cleaned = torrentMagnetInput("$magnet&$parameter=https%3A%2F%2Ftracker.invalid%2Ffile")
            assertNotNull(cleaned)
            assertTrue(cleaned!!.source.contains(parameter, ignoreCase = true).not())
        }
        assertNotNull(torrentMagnetInput("$magnet&tr=udp%3A%2F%2Ftracker.invalid%3A80%2Fannounce"))
    }

    @Test fun refusesConflictingHashesAndUnsafeFileTargets() {
        assertNull(torrentMagnetInput("magnet:?xt=urn:btih:${"a".repeat(40)}&xt=urn:btih:${"b".repeat(40)}"))
        assertTrue(torrentFilePlanIsSafe(listOf(TorrentMember("Public/legal.txt",75),TorrentMember("Public/license.txt",0))))
        assertFalse(torrentFilePlanIsSafe(listOf(TorrentMember("../escape",75))))
        assertFalse(torrentFilePlanIsSafe(listOf(TorrentMember("A\\B.txt",75))))
        assertFalse(torrentFilePlanIsSafe(listOf(TorrentMember("/absolute",1))))
        assertFalse(torrentFilePlanIsSafe(listOf(TorrentMember("Dir/A",1),TorrentMember("dir/a",1))))
        assertFalse(torrentFilePlanIsSafe(listOf(TorrentMember("Dir",1),TorrentMember("Dir/A",1))))
        assertFalse(torrentFilePlanIsSafe(listOf(TorrentMember("linked",1,symbolicLink=true))))
        assertFalse(torrentFilePlanIsSafe(listOf(TorrentMember("overflow",Long.MAX_VALUE))))
    }

    @Test fun fileSelectionKeepsNativeIndicesAndRequiresAtLeastOneSafeFile() {
        val files = listOf(
            TorrentMember("folder/video.mp4", 100, index = 2),
            TorrentMember("folder/subtitle.srt", 10, index = 4),
        )
        assertEquals(files, selectTorrentMembers(files, null)) // existing all-files behavior
        assertEquals(listOf(files[1]), selectTorrentMembers(files, setOf(4)))
        assertThrows(IllegalArgumentException::class.java) { selectTorrentMembers(files, emptySet()) }
        assertThrows(IllegalArgumentException::class.java) { selectTorrentMembers(files, setOf(3)) }
        assertThrows(IllegalArgumentException::class.java) {
            selectTorrentMembers(listOf(TorrentMember("empty", 0, index = 0)), setOf(0))
        }
    }

    @Test fun retainsOnlyAliasesDeclaredByTheMagnet() {
        val v1 = "urn:btih:" + "A".repeat(32)
        val v2 = "urn:btmh:1220" + "B".repeat(64)
        val first = checkNotNull(torrentMagnetInput("magnet:?xt=$v1")).identities
        val second = checkNotNull(torrentMagnetInput("magnet:?xt=$v2")).identities
        val hybrid = checkNotNull(torrentMagnetInput("magnet:?xt=$v2&xt=$v1")).identities

        assertTrue(first.intersect(second).isEmpty())
        assertEquals(setOf(TorrentIdentity("btih", "0".repeat(40))), first)
        assertEquals(setOf(TorrentIdentity("btmh", "b".repeat(64))), second)
        assertEquals(first + second, hybrid)
    }

    @Test fun metadataPreviewRequiresDhtOrAnExplicitTracker() {
        val magnet = "magnet:?xt=urn:btih:" + "a".repeat(40)
        val trackerless = requireNotNull(torrentMagnetInput(magnet))
        val tracked = requireNotNull(torrentMagnetInput(magnet + "&tr=https%3A%2F%2Ftracker.example%2Fannounce"))
        org.junit.Assert.assertFalse(canStartMagnetMetadataDiscovery(trackerless, dhtEnabled = false))
        org.junit.Assert.assertTrue(canStartMagnetMetadataDiscovery(trackerless, dhtEnabled = true))
        org.junit.Assert.assertTrue(canStartMagnetMetadataDiscovery(tracked, dhtEnabled = false))
    }
}
