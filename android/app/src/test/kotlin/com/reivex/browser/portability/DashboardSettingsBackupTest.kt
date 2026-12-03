package com.reivex.browser.portability

import android.util.JsonWriter
import com.reivex.browser.dashboard.DashboardCard
import com.reivex.browser.dashboard.DashboardShortcut
import com.reivex.browser.dashboard.DashboardLayout
import java.io.StringWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(application = android.app.Application::class, sdk = [35])
class DashboardSettingsBackupTest {
    private val defaults = DashboardLayout.decode("", "")

    @Test fun roundTripsReorderingAndVisibility() {
        val saved = defaults.move(DashboardCard.GITHUB_COUNTS, -2).toggle(DashboardCard.ACTIVITY)
        assertEquals(saved, DashboardSettingsBackup.decode(DashboardSettingsBackup.encode(saved).inputStream()))
        assertEquals(saved, DashboardSettingsBackup.applyTo(defaults, saved))
    }

    @Test fun versionTwoRestoresOnlyBuiltInShortcutsAndDistinguishesEmptyFromAbsent() {
        val saved = DashboardPortableSettings(defaults, listOf(DashboardShortcut.BROWSER, DashboardShortcut.GITHUB))
        assertEquals(saved, DashboardSettingsBackup.decodeSettings(DashboardSettingsBackup.encode(saved).inputStream()))
        val hidden = DashboardPortableSettings(defaults, emptyList())
        assertEquals(hidden, DashboardSettingsBackup.decodeSettings(DashboardSettingsBackup.encode(hidden).inputStream()))
        assertEquals(null, DashboardSettingsBackup.decodeSettings(DashboardSettingsBackup.encode(defaults).inputStream()).shortcuts)
        assertReason(PortableBackupException.Reason.FORMAT) {
            DashboardSettingsBackup.decodeSettings(envelope(
                """{"order":["downloads","projects","activity","updates","github_counts"],"hidden":[],"shortcuts":["password"]}""",
                version = 2,
            ).byteInputStream())
        }
    }

    @Test fun rejectsWrongFormatVersionChecksumSizeAndUnexpectedSettings() {
        val saved = DashboardSettingsBackup.encode(defaults).toString(Charsets.UTF_8)
        assertReason(PortableBackupException.Reason.CHECKSUM) {
            DashboardSettingsBackup.decode(saved.replace("github_counts", "github_countx").byteInputStream())
        }
        assertReason(PortableBackupException.Reason.VERSION) {
            DashboardSettingsBackup.decode(saved.replace("\"version\":1", "\"version\":99").byteInputStream())
        }
        assertReason(PortableBackupException.Reason.SIZE) {
            DashboardSettingsBackup.decode(ByteArray(DashboardSettingsBackup.MAX_BYTES + 1).inputStream())
        }
        assertReason(PortableBackupException.Reason.FORMAT) {
            DashboardSettingsBackup.decode(PortableBackupCodec.encode(PortableSnapshot()).inputStream())
        }
        assertReason(PortableBackupException.Reason.FORMAT) {
            DashboardSettingsBackup.decode(envelope(
                """{"order":["downloads","projects","activity","updates","github_counts"],"hidden":[],"customUrl":"https://example.com"}""",
            ).byteInputStream())
        }
        assertReason(PortableBackupException.Reason.FORMAT) {
            DashboardSettingsBackup.decode(envelope(
                """{"order":["downloads","downloads","activity","updates","github_counts"],"hidden":[]}""",
            ).byteInputStream())
        }
        assertReason(PortableBackupException.Reason.FORMAT) {
            DashboardSettingsBackup.decode(envelope(
                """{"order":["downloads","projects","activity","updates","github_counts"],"hidden":["activity","activity"]}""",
            ).byteInputStream())
        }
        assertReason(PortableBackupException.Reason.FORMAT) {
            DashboardSettingsBackup.decode(envelope(
                """{"order":["downloads","projects","activity","updates","github_counts"],"hidden":["password"]}""",
            ).byteInputStream())
        }
    }

    private fun envelope(layout: String, version: Long = 1): String {
        val out = StringWriter()
        JsonWriter(out).use {
            it.beginObject().name("format").value("reivex-dashboard-layout").name("version").value(version)
                .name("sha256").value(sha256(layout.toByteArray(Charsets.UTF_8))).name("layout").value(layout).endObject()
        }
        return out.toString()
    }

    private fun assertReason(reason: PortableBackupException.Reason, action: () -> Unit) {
        assertEquals(reason, assertThrows(PortableBackupException::class.java, action).reason)
    }
}
