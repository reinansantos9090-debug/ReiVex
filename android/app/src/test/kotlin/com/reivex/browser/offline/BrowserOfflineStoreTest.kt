package com.reivex.browser.offline

import java.io.RandomAccessFile
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class BrowserOfflineStoreTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun storesOnlySafeLabelsAndKeepsSnapshotsSeparateByProfile() {
        val a = BrowserOfflineStore(temp.root, "default")
        val b = BrowserOfflineStore(temp.root, "work")
        val part = a.reserve().apply { writeText("local snapshot contents") }
        val page = a.finish(part, "Título\n \u202eseparado", "example.test")
        assertEquals("Título separado", page.title)
        assertFalse(part.exists())
        assertEquals(listOf(page), BrowserOfflineStore(temp.root, "default").list())
        assertEquals("local snapshot contents", a.file(page.id)?.readText())
        assertTrue(b.list().isEmpty())
        assertNull(b.file(page.id))
        assertNull(a.file("../${page.id}"))
        assertTrue(a.delete(page.id))
        assertNull(a.file(page.id))
        assertTrue(a.list().isEmpty())
    }

    @Test fun maxSnapshotSizeDoesNotPersistAnArchive() {
        val a = BrowserOfflineStore(temp.root, "default")
        val part = a.reserve()
        RandomAccessFile(part, "rw").use { it.setLength(BrowserOfflineStore.MAX_PAGE + 1L) }
        assertThrows(OfflineLimitException::class.java) { a.finish(part, "Título", "example.test") }
        assertTrue(a.list().isEmpty())
    }

    @Test fun siteLabelNeverIncludesUserInfoQueriesFragmentsOrInternalSchemes() {
        assertEquals("example.test", offlineSite("https://example.test/path?token=123#private"))
        assertNull(offlineSite("https://user:pw@example.test/path"))
        assertNull(offlineSite("file:///tmp/archive.html"))
        assertNull(offlineSite("data:text/html,secret"))
        assertNull(offlineSite("javascript:alert(1)"))
    }

    @Test fun clearingOneWorkspaceDoesNotDeleteTheOtherWorkspace() {
        val a = BrowserOfflineStore(temp.root, "default")
        val b = BrowserOfflineStore(temp.root, "work")
        a.finish(a.reserve().apply { writeText("a") }, "A", "example.test")
        b.finish(b.reserve().apply { writeText("b") }, "B", "example.test")
        assertTrue(a.clear())
        assertTrue(a.list().isEmpty())
        assertEquals("B", b.list().single().title)
    }
}
