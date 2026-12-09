package com.reivex.browser.downloads

import android.content.Intent
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FileManagerOpenPolicyTest {
    @Test fun supportedMimeAndExtensionRouteDirectlyToExistingReaders() {
        assertEquals(FileManagerOpenRoute.Internal(FileLibraryCategory.VIDEOS),
            fileManagerOpenRoute("video/mp4", "video.mp4"))
        assertEquals(FileManagerOpenRoute.Internal(FileLibraryCategory.MUSIC),
            fileManagerOpenRoute("application/octet-stream", "track.flac"))
        assertEquals(FileManagerOpenRoute.Internal(FileLibraryCategory.IMAGES),
            fileManagerOpenRoute("image/jpeg", "photo.jpg"))
        assertEquals(FileManagerOpenRoute.Internal(FileLibraryCategory.DOCUMENTS),
            fileManagerOpenRoute("application/pdf", "report.pdf"))
        assertEquals(FileManagerOpenRoute.Internal(FileLibraryCategory.DOCUMENTS),
            fileManagerOpenRoute("text/plain", "notes.txt"))
        assertEquals(FileManagerOpenRoute.Internal(FileLibraryCategory.DOCUMENTS),
            fileManagerOpenRoute("text/x-markdown", "notes.md"))
        assertEquals(FileManagerOpenRoute.Internal(FileLibraryCategory.VIDEOS),
            fileManagerOpenRoute("application/x-matroska", "episode.mkv"))
    }

    @Test fun unsupportedOrConflictingMetadataUsesExternalRoute() {
        assertEquals(FileManagerOpenRoute.External, fileManagerOpenRoute("video/mp4", "report.pdf"))
        assertEquals(FileManagerOpenRoute.External, fileManagerOpenRoute("image/jpeg", "notes.txt"))
        assertEquals(FileManagerOpenRoute.External,
            fileManagerOpenRoute("application/vnd.openxmlformats-officedocument.wordprocessingml.document", "report.docx"))
        assertEquals(FileManagerOpenRoute.External, fileManagerOpenRoute("application/x-unknown", "clip.mp4"))
        assertEquals(FileManagerOpenRoute.External, fileManagerOpenRoute("application/octet-stream", "archive.bin"))
        assertEquals(FileManagerOpenRoute.External, fileManagerOpenRoute("image/svg+xml", "drawing.svg"))
        assertEquals(FileManagerOpenRoute.External, fileManagerOpenRoute("video/*", "clip.mp4"))
        assertEquals(FileManagerOpenRoute.External, fileManagerOpenRoute("text/plain", "report.docx"))
        assertEquals(FileManagerOpenRoute.External, fileManagerOpenRoute("application/pdf", "notes.txt"))
        assertEquals(FileManagerOpenRoute.External, fileManagerOpenRoute("application/msword", "report.pdf"))
    }

    @Test fun externalIntentGrantsReadAccessOnlyToTheExactValidatedItem() {
        val uri = Uri.parse("content://example.provider/tree/root/document/root/photo.jpg")
        val intent = fileManagerExternalViewIntent(uri, "photo.jpg", "image/jpeg")
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(uri, intent.data)
        assertEquals("image/jpeg", intent.type)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, intent.flags)
        assertFalse(intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0)
        assertFalse(intent.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION != 0)
        assertFalse(intent.flags and Intent.FLAG_GRANT_PREFIX_URI_PERMISSION != 0)
        assertNotNull(intent.clipData)
        assertEquals(uri, intent.clipData!!.getItemAt(0).uri)
    }

    @Test fun internalPreviewUsesAnExplicitActivityAndDoesNotGrantAccessExternally() {
        val context = RuntimeEnvironment.getApplication()
        val uri = Uri.parse("content://example.provider/tree/root/document/root/clip.mp4")
        val intent = FileManagerPreviewActivity.createIntent(context, uri, FileLibraryCategory.VIDEOS)
        assertEquals(FileManagerPreviewActivity::class.java.name, intent.component?.className)
        assertEquals(context.packageName, intent.component?.packageName)
        assertEquals(uri, intent.data)
        assertEquals(0, intent.flags)
        assertFalse(intent.action == Intent.ACTION_CHOOSER)
    }

    @Test fun malformedMimeFallsBackToGenericTypeWithoutWideningTheGrant() {
        val uri = Uri.parse("content://example.provider/tree/root/document/root/file.bin")
        val intent = fileManagerExternalViewIntent(uri, "file.bin", "text/plain\nvideo/*")
        assertEquals("application/octet-stream", intent.type)
        assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertFalse(intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0)
    }

    @Test fun genericMimeUsesStrictApkAndZipExtensionsWithoutChangingReadGrants() {
        val uri = Uri.parse("content://example.provider/tree/root/document/root/file")
        val apk = fileManagerExternalViewIntent(uri, "App.APK", "application/octet-stream")
        val zip = fileManagerExternalViewIntent(uri, "Archive.zip", null)
        val conflicting = fileManagerExternalViewIntent(uri, "App.apk", "application/pdf")
        val split = fileManagerExternalViewIntent(uri, "Bundle.apks", "*/*")
        assertEquals("application/vnd.android.package-archive", apk.type)
        assertEquals("application/zip", zip.type)
        assertEquals("application/pdf", conflicting.type)
        assertEquals("application/octet-stream", split.type)
        for (intent in listOf(apk, zip, conflicting, split)) {
            assertEquals(uri, intent.data)
            assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, intent.flags)
        }
    }
}
