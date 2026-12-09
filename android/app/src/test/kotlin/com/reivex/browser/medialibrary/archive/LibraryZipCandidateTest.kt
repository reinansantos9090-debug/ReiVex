package com.reivex.browser.medialibrary.archive

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryZipCandidateTest {
    @Test fun prefersFilenameAndUsesMimeOnlyWhenTheExtensionIsAbsent() {
        assertTrue(isLibraryZipCandidate("my.ZIP", null))
        assertTrue(isLibraryZipCandidate("download", "application/zip"))
        assertTrue(isLibraryZipCandidate("download", "application/x-zip-compressed"))
        assertFalse(isLibraryZipCandidate("download", null))
        assertFalse(isLibraryZipCandidate("book.epub", "application/zip"))
        assertFalse(isLibraryZipCandidate("app.apk", "application/zip"))
    }
}
