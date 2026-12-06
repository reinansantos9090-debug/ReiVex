package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResolvedDownloadResourceTest {
    private val source = "https://github.com/owner/project/releases/download/v1/App.apk"
    private val asset = "https://release-assets.githubusercontent.com/github-production-release-asset/123/445912df-e4dc-417c-a640-864366f7b514"
    private fun signed(suffix: String) = "$asset?sig=$suffix&se=end&sr=b&jwt=token$suffix"

    @Test fun rotatingAuthorizationDoesNotChangeTheOpaqueReleaseAsset() {
        assertEquals(asset, ResolvedDownloadResource.key(source, signed("one")))
        assertEquals(asset, ResolvedDownloadResource.key(source, signed("two")))
        val newAsset = signed("two").replace("445912df", "445912aa")
        assertNotEquals(asset, ResolvedDownloadResource.key(source, newAsset))
    }

    @Test fun genericQueryMaySelectDifferentContentAndIsNeverDiscarded() {
        val one = "https://example.com/file?id=one"
        val two = "https://example.com/file?id=two"
        assertEquals(one, ResolvedDownloadResource.key(source, one))
        assertNotEquals(ResolvedDownloadResource.key(source, one), ResolvedDownloadResource.key(source, two))
        for (candidate in listOf(
            signed("one") + "&file=another",
            signed("one") + "&sig=duplicate",
            signed("one").replace("https://", "http://"),
            signed("one").replace("release-assets.githubusercontent.com", "release-assets.githubusercontent.com.example"),
            "$asset?name=file",
        )) assertNull(ResolvedDownloadResource.publicGitHubAsset(source, candidate))
        assertNull(ResolvedDownloadResource.publicGitHubAsset("$source?file=different", signed("one")))
        assertNull(ResolvedDownloadResource.publicGitHubAsset("https://example.com/file", signed("one")))
    }

    @Test fun redirectedPrefixRequiresWholeSizeAndStrongMatchingValidator() {
        val key = ResolvedDownloadResource.key(source, signed("fresh"))
        assertTrue(RangeFallbackCheckpoint.matches(8192, "\"same\"", key, 8192, "\"same\"", asset))
        assertFalse(RangeFallbackCheckpoint.matches(8192, "W/\"same\"", key, 8192, "W/\"same\"", asset))
        assertFalse(RangeFallbackCheckpoint.matches(8192, "\"same\"", key, 4096, "\"same\"", asset))
        assertFalse(RangeFallbackCheckpoint.matches(8192, "\"same\"", key, 8192, "\"same\"", "$asset-different"))
    }
}
