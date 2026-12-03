package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test

class DownloadCategoryTest {
    @Test fun concreteMimeWinsOverMisleadingSuffix() {
        assertEquals(DownloadCategory.VIDEO, DownloadCategory.from(" VIDEO/MP4 ; charset=UTF-8", "image.jpg"))
        assertEquals(DownloadCategory.AUDIO, DownloadCategory.from("audio/ogg", "asset.bin"))
        assertEquals(DownloadCategory.DOCUMENT, DownloadCategory.from("application/pdf", "attachment"))
    }

    @Test fun fallsBackConservativelyForGenericContainersAndNames() {
        assertEquals(DownloadCategory.APP, DownloadCategory.from("application/zip", "ReiVex release.APK"))
        assertEquals(DownloadCategory.DOCUMENT, DownloadCategory.from("application/zip", "planilha.xlsx"))
        assertEquals(DownloadCategory.ARCHIVE, DownloadCategory.from("application/octet-stream", "backup.tar.gz"))
        assertEquals(DownloadCategory.IMAGE, DownloadCategory.from("", "photo.avif"))
        assertEquals(DownloadCategory.OTHER, DownloadCategory.from("application/octet-stream", "payload"))
    }

    @Test fun historyAndNameFilterDoNotMatchUrlsOrIncludeCancelledByDefault() {
        assertFalse(downloadLibraryMatches("CANCELLED", "image/png", "Capa.png", null, "", false))
        assertTrue(downloadLibraryMatches("CANCELLED", "image/png", "Capa.png", DownloadCategory.IMAGE, " cAp ", true))
        assertFalse(downloadLibraryMatches("COMPLETE", "image/png", "Capa.png", DownloadCategory.VIDEO, "capa", false))
        assertFalse(downloadLibraryMatches("COMPLETE", "image/png", "Capa.png", null, "token=", false))
    }
}
