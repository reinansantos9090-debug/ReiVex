package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Test

class FileLibraryIndexTest {
    @Test fun splitPackagesAreGroupedEvenIfServerCallsThemZip() {
        for (ext in listOf("apk", "apks", "apkm", "xapk", "aab"))
            org.junit.Assert.assertEquals(FileLibraryCategory.APKS, FileLibraryCategory.classify("application/zip", "app.$ext"))
    }

    @Test fun keepsExactlySixPresentationCategories() {
        val cases = mapOf(
            ("application/octet-stream" to "episodio.MKV") to FileLibraryCategory.VIDEOS,
            ("audio/flac" to "album") to FileLibraryCategory.MUSIC,
            ("image/webp" to "foto") to FileLibraryCategory.IMAGES,
            ("application/zip" to "livro.epub") to FileLibraryCategory.DOCUMENTS,
            ("application/zip" to "programa.APK") to FileLibraryCategory.APKS,
            ("application/x-msdownload" to "setup.exe") to FileLibraryCategory.OTHER,
            ("application/zip" to "backup.zip") to FileLibraryCategory.OTHER,
        )
        assertEquals(6, FileLibraryCategory.entries.size)
        cases.forEach { (sample, category) -> assertEquals(category, FileLibraryCategory.classify(sample.first, sample.second)) }
    }

    @Test fun normalizesOnlyShortFilenameExtensions() {
        assertEquals("mkv", normalizedLibraryExtension(" Episódio.MKV "))
        assertEquals("", normalizedLibraryExtension(".profile"))
        assertEquals("", normalizedLibraryExtension("comprimido.nome não é formato"))
    }

    @Test fun deDuplicatesOutputsNotNamesAndExcludesIncompleteOrUnsupportedRecords() {
        data class Row(val id: String, val state: String, val output: String)
        val rows = listOf(
            Row("1", "DOWNLOADING", "content://example/one/song.mp3"),
            Row("2", "COMPLETE", "content://example/one/song.mp3"),
            Row("3", "COMPLETE", "CONTENT://example/one/song.mp3"),
            Row("4", "COMPLETE", "content://example/two/song.mp3"),
            Row("5", "COMPLETE", "https://example/song.mp3"),
            Row("6", "COMPLETE", ""),
        )
        assertEquals(listOf("2", "4"), uniqueLibraryOutputs(rows, { it.state == "COMPLETE" }, { it.output }).map { it.id })
    }
}
