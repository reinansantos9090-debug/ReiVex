package com.reivex.browser.portability

import com.reivex.browser.downloads.BROWSER_FAVORITE_LIMIT
import android.util.JsonWriter
import com.reivex.browser.downloads.BrowserStartLink
import java.io.StringWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(application = android.app.Application::class, sdk = [35])
class BrowserFavoritesBackupTest {
    @Test fun exportsOnlySanitizedDeduplicatedOrigins() {
        val sites = BrowserFavoritesBackup.originsFromFavorites(listOf(
            "https://Example.com:443/folder/token?query=secret#private",
            "https://example.com/another",
            "https://user:secret@private.test",
            "content://local",
            "http://unchanged.test:8080/path",
        ))
        assertEquals(listOf("https://example.com", "http://unchanged.test:8080"), sites)
        assertEquals(sites, BrowserFavoritesBackup.decode(BrowserFavoritesBackup.encode(sites).inputStream()))
    }

    @Test fun validatesVersionChecksumSchemaBoundsAndProjectSeparation() {
        val content = BrowserFavoritesBackup.encode(listOf("https://example.com")).toString(Charsets.UTF_8)
        assertReason(PortableBackupException.Reason.CHECKSUM) {
            BrowserFavoritesBackup.decode(content.replace("example", "changed").byteInputStream())
        }
        assertReason(PortableBackupException.Reason.VERSION) {
            BrowserFavoritesBackup.decode(content.replace("\"version\":1", "\"version\":2").byteInputStream())
        }
        assertReason(PortableBackupException.Reason.SIZE) {
            BrowserFavoritesBackup.decode(ByteArray(BrowserFavoritesBackup.MAX_BYTES + 1).inputStream())
        }
        assertReason(PortableBackupException.Reason.FORMAT) {
            BrowserFavoritesBackup.decode(PortableBackupCodec.encode(PortableSnapshot()).inputStream())
        }
        assertReason(PortableBackupException.Reason.FORMAT) {
            PortableBackupCodec.decode(content.byteInputStream())
        }
        assertReason(PortableBackupException.Reason.FORMAT) {
            BrowserFavoritesBackup.decode(content.replace("\"version\":1", "\"version\":1,\"version\":1").byteInputStream())
        }
        assertReason(PortableBackupException.Reason.FORMAT) {
            BrowserFavoritesBackup.decode(payload("""["https://example.com/private?key=value"]""").byteInputStream())
        }
        assertReason(PortableBackupException.Reason.FORMAT) {
            BrowserFavoritesBackup.decode(payload("""[{"url":"https://example.com"}]""").byteInputStream())
        }
    }

    @Test fun previewsOnlyAdditionsWithinCapacityAndRejectsStaleViews() {
        val existing = (0 until BROWSER_FAVORITE_LIMIT - 1).map {
            BrowserStartLink("https://existing$it.test/old?private=token", "Old title")
        }
        val preview = BrowserFavoritesImportPreview.create(
            listOf("https://existing0.test", "https://new.test", "https://other.test"), existing,
        )
        assertEquals(listOf("https://new.test"), preview.additions)
        assertEquals(1, preview.duplicates)
        assertEquals(1, preview.noSpace)
        assertEquals(listOf(BrowserStartLink("https://new.test", "new.test")), preview.resolveAgainst(existing))
        assertReason(PortableBackupException.Reason.STALE) {
            preview.resolveAgainst(existing.dropLast(1))
        }
    }

    private fun payload(sites: String): String {
        val out = StringWriter()
        JsonWriter(out).use {
            it.beginObject().name("format").value("reivex-browser-favorite-sites")
                .name("version").value(1).name("sha256").value(sha256(sites.toByteArray(Charsets.UTF_8)))
                .name("sites").value(sites).endObject()
        }
        return out.toString()
    }

    private fun assertReason(reason: PortableBackupException.Reason, action: () -> Unit) {
        assertEquals(reason, assertThrows(PortableBackupException::class.java, action).reason)
    }
}
