package com.reivex.browser.torrent

import android.app.Application
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class TorrentIpBlocklistStoreTest {
    @Test fun importsAndRemovesOnlyCanonicalPrivateSnapshotAndRetainsLastGoodOnInvalidInput() {
        val context = RuntimeEnvironment.getApplication()
        val store = TorrentIpBlocklistStore(context)
        assertTrue(store.read().isEmpty())
        val review = TorrentIpBlocklist.readDocument("# comment\n192.0.2.3\n2001:db8::/126".byteInputStream())
        store.replace(review)
        assertEquals(review.rules, TorrentIpBlocklistStore(context).read())
        assertThrows(TorrentIpBlocklist.Invalid::class.java) {
            store.replace(TorrentIpBlocklist.readDocument("invalid.example.test".byteInputStream()))
        }
        assertEquals(review.rules, TorrentIpBlocklistStore(context).read())
        store.remove()
        assertTrue(TorrentIpBlocklistStore(context).read().isEmpty())
    }

    @Test fun corruptConfiguredSnapshotIsAnErrorNotAnEmptyFilterAndCanBeReplaced() {
        val context = RuntimeEnvironment.getApplication()
        val store = TorrentIpBlocklistStore(context)
        val review = TorrentIpBlocklist.readDocument("192.0.2.3".byteInputStream())
        store.replace(review)
        val file = context.noBackupFilesDir.listFiles().orEmpty().single { it.name.startsWith("torrent-peer-blocklist-") }
        file.appendText("\n192.0.2.200")
        val error = assertThrows(IOException::class.java) { TorrentIpBlocklistStore(context).read() }
        assertFalse(error.message.orEmpty().contains(file.absolutePath))
        assertFalse(error.message.orEmpty().contains("192.0.2.200"))
        store.replace(review)
        assertEquals(review.rules, TorrentIpBlocklistStore(context).read())
    }
}
