package com.reivex.browser.downloads

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DownloadPartialStorageInventoryTest {
    @get:Rule val temporary = TemporaryFolder()
    private val known = "00000000-0000-4000-8000-000000000001"
    private val unknown = "00000000-0000-4000-8000-000000000002"

    @Test fun measuresBothNamespacesAndNeverDeletesPartialData() {
        val root = scratch()
        val regular = Files.write(root.resolve("$known.part"), ByteArray(7))
        val verified = Files.write(root.resolve("$unknown.metalink.part"), ByteArray(13))
        Files.write(root.resolve("my-video.part"), ByteArray(25))
        Files.createDirectory(root.resolve("00000000-0000-4000-8000-000000000003.part"))
        val result = DownloadPartialStorageInventory.scan(root) { ids ->
            assertEquals(setOf(known, unknown), ids)
            setOf(known)
        }
        assertEquals(DownloadPartialStorageInventory.Result(2, 20, 1, true), result)
        assertEquals(7L, Files.size(regular))
        assertEquals(13L, Files.size(verified))
    }

    @Test fun missingDirectoryDoesNotCreateFilesOrReadTheDatabase() {
        val path = scratch().resolve("missing")
        assertEquals(DownloadPartialStorageInventory.Result(0, 0, 0, true),
            DownloadPartialStorageInventory.scan(path) { error("Unexpected database read") })
        assertTrue(Files.notExists(path))
    }

    @Test fun doesNotFollowLinksAtRootOrAmongChildren() {
        val root = scratch()
        val external = scratch()
        val target = Files.write(external.resolve("real.data"), ByteArray(17))
        Files.createSymbolicLink(root.resolve("$known.part"), target)
        Files.createSymbolicLink(root.resolve("subdir"), external)
        assertEquals(DownloadPartialStorageInventory.Result(0, 0, 0, true),
            DownloadPartialStorageInventory.scan(root) { error("Unexpected database read") })
        assertThrows(IOException::class.java) {
            DownloadPartialStorageInventory.scan(root.resolve("subdir")) { emptySet() }
        }
    }

    @Test fun databaseFailureDoesNotClassifyEveryFileAsUnregistered() {
        val root = scratch()
        Files.write(root.resolve("$known.part"), ByteArray(12))
        assertThrows(IOException::class.java) {
            DownloadPartialStorageInventory.scan(root) { throw IOException("Unavailable") }
        }
    }

    private fun scratch(): Path = temporary.newFolder().canonicalFile.toPath()
}
