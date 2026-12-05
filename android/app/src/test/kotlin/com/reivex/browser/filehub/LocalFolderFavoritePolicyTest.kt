package com.reivex.browser.filehub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalFolderFavoritePolicyTest {
    private val policy = LocalFolderFavoritePolicy

    @Test
    fun acceptsOnlyTheNarrowLocalSafProviderSet() {
        assertTrue(policy.isLocalProvider("com.android.externalstorage.documents"))
        assertTrue(policy.isLocalProvider("com.android.providers.downloads.documents"))
        assertTrue(policy.isLocalProvider("com.android.providers.media.documents"))
        assertFalse(policy.isLocalProvider("com.android.apps.docs.storage"))
        assertFalse(policy.isLocalProvider("smb.documents"))
        assertFalse(policy.isLocalProvider(null))
    }

    @Test
    fun addRequiresExistingReadGrantAndReadableDirectory() {
        assertEquals(LocalFolderFavoritePolicy.AddResult.ACCESS_UNAVAILABLE, policy.addResult(
            isTreeUri = true, localProvider = true, existingReadGrant = false,
            isDirectory = true, canRead = true, alreadySaved = false, count = 0,
        ))
        assertEquals(LocalFolderFavoritePolicy.AddResult.NOT_DIRECTORY, policy.addResult(
            isTreeUri = true, localProvider = true, existingReadGrant = true,
            isDirectory = true, canRead = false, alreadySaved = false, count = 0,
        ))
        assertEquals(LocalFolderFavoritePolicy.AddResult.NOT_LOCAL_TREE, policy.addResult(
            isTreeUri = false, localProvider = true, existingReadGrant = true,
            isDirectory = true, canRead = true, alreadySaved = false, count = 0,
        ))
        assertTrue(policy.isUriWithinLimit("content://provider/tree/root"))
        assertFalse(policy.isUriWithinLimit("x".repeat(policy.MAX_URI_LENGTH + 1)))
    }

    @Test
    fun renamedDirectoryUsesItsCurrentProviderName() {
        assertEquals("Projeto renomeado", policy.displayLabel(
            LocalFolderFavoritePolicy.Availability.AVAILABLE, "Projeto renomeado",
        ))
    }

    @Test
    fun invalidAndRevokedEntriesHaveSafeGenericLabels() {
        assertEquals(LocalFolderFavoritePolicy.Availability.INVALID,
            policy.availability(false, false, false, false))
        assertEquals(LocalFolderFavoritePolicy.Availability.ACCESS_UNAVAILABLE,
            policy.availability(true, false, true, false))
        assertEquals("Pasta inválida", policy.displayLabel(LocalFolderFavoritePolicy.Availability.INVALID, "/raw/path"))
        assertEquals("Pasta indisponível", policy.displayLabel(LocalFolderFavoritePolicy.Availability.ACCESS_UNAVAILABLE, null))
    }

    @Test
    fun favoriteLimitIsBoundedAndUnavailableEntriesRemainResolvable() {
        assertEquals(LocalFolderFavoritePolicy.AddResult.LIMIT_REACHED, policy.addResult(
            isTreeUri = true, localProvider = true, existingReadGrant = true,
            isDirectory = true, canRead = true, alreadySaved = false,
            count = LocalFolderFavoritePolicy.MAX_FAVORITES,
        ))
        // Resolution only changes availability/label. Store deletion is exposed as an explicit UI action.
        assertEquals("Pasta indisponível", policy.displayLabel(
            policy.availability(true, false, true, false), null,
        ))
    }
}
