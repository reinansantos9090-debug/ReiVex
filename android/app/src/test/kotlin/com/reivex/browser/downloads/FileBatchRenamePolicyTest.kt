package com.reivex.browser.downloads

import android.net.Uri
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class FileBatchRenamePolicyTest {
    private val parent = Uri.parse("content://files/tree/root")
    private fun file(id: String, name: String = id, directory: Boolean = false) =
        SafFileEntry(Uri.parse("content://files/document/$id"), name, "application/octet-stream", null, directory)
    private val files = listOf(file("one", "Original.MKV"), file("two", "audio.flac"), file("three", "README"))

    @Test fun preservesExtensionsAndSelectionOrder() {
        val plan = planFileBatchRename(files, files, "Media_", 7)
        assertEquals(listOf("Media_7.MKV", "Media_8.flac", "Media_9"), plan.map { it.newName })
        assertEquals(files, plan.map { it.source })
    }

    @Test fun preservesCompoundArchiveSuffixesAndTheirCase() {
        val archives = listOf(file("gz", "source.TAR.GZ"), file("bz", "source.tar.bz2"), file("xz", "source.tar.xz"))
        assertEquals(listOf("File1.TAR.GZ", "File2.tar.bz2", "File3.tar.xz"),
            planFileBatchRename(archives, archives, "File", 1).map { it.newName })
    }

    @Test fun enforcesBoundedOperationsBeforePlanning() {
        val many = (1..201).map { file("file$it", "$it.txt") }
        assertThrows(IllegalArgumentException::class.java) { planFileBatchRename(many, many, "New", 1) }
        assertEquals(200, planFileBatchRename(many.take(200), many, "New", 1).size)
    }

    @Test fun hiddenFilesDoNotAcquireAnInventedExtension() {
        val hidden = file("hidden", ".nomedia")
        assertEquals("File1", planFileBatchRename(listOf(hidden), listOf(hidden), "File", 1).single().newName)
    }

    @Test fun rejectsInvalidNamesAndNumberOverflow() {
        listOf("", "../", "bad\\name", "bad\nname", "a".repeat(241)).forEach { prefix ->
            assertThrows(IllegalArgumentException::class.java) { planFileBatchRename(files, files, prefix, 1) }
        }
        listOf(0, -1, Int.MAX_VALUE).forEach { number ->
            assertThrows(IllegalArgumentException::class.java) { planFileBatchRename(files, files, "File", number) }
        }
    }

    @Test fun rejectsCaseInsensitiveCollisionIncludingFolders() {
        val occupied = file("folder", "media_1.mkv", directory = true)
        assertThrows(IllegalArgumentException::class.java) {
            planFileBatchRename(files, files + occupied, "Media_", 1)
        }
    }

    @Test fun rejectsNoOpSwapsAndDuplicateTargets() {
        assertThrows(IllegalArgumentException::class.java) {
            validateFileBatchRename(listOf(FileBatchRenameItem(files[0], "ORIGINAL.mkv")), files)
        }
        assertThrows(IllegalArgumentException::class.java) {
            validateFileBatchRename(listOf(FileBatchRenameItem(files[0], files[1].name), FileBatchRenameItem(files[1], files[0].name)), files)
        }
        assertThrows(IllegalArgumentException::class.java) {
            validateFileBatchRename(listOf(FileBatchRenameItem(files[0], "new"), FileBatchRenameItem(files[1], "NEW")), files)
        }
    }

    @Test fun rejectsMissingChangedDuplicateOrDirectorySources() {
        val plan = planFileBatchRename(files, files, "New", 1)
        listOf(files.drop(1), files.map { it.copy(name = "changed") }).forEach { live ->
            assertThrows(IllegalArgumentException::class.java) { validateFileBatchRename(plan, live) }
        }
        assertThrows(IllegalArgumentException::class.java) { planFileBatchRename(files + files[0], files, "New", 1) }
        val directory = file("directory", directory = true)
        assertThrows(IllegalArgumentException::class.java) { planFileBatchRename(listOf(directory), listOf(directory), "New", 1) }
    }

    @Test fun livePreflightFailureMakesNoChanges() {
        val repo = FakeRepository().apply { blocked = files[2].uri }
        val result = executeFileBatchRename(repo, parent, planFileBatchRename(files, files, "New", 1)) { false }
        assertEquals(0, result.completed)
        assertEquals(3, result.remaining)
        assertTrue(repo.renames.isEmpty())
        assertNotNull(result.error)
    }

    @Test fun repositoryPreflightChecksEveryActivePendingGuardBeforeFirstEdit() {
        val repo = FakeRepository().apply { preflightBlocked = files[2].uri }
        val result = executeFileBatchRename(repo, parent, planFileBatchRename(files, files, "New", 1)) { false }
        assertEquals(0, result.completed)
        assertTrue(repo.renames.isEmpty())
        assertEquals(3, repo.preflightCalls)
        assertEquals(3, result.remaining)
    }

    @Test fun checksActualLiveDirectoryBeforeChangingAnything() {
        val repo = FakeRepository().apply { current = files + file("occupied", "new1.mkv") }
        val result = executeFileBatchRename(repo, parent, planFileBatchRename(files, files, "New", 1)) { false }
        assertEquals(0, result.completed)
        assertTrue(repo.renames.isEmpty())
        assertEquals(parent, repo.listedParent)
    }

    @Test fun reportsPartialCompletionWithoutRollbackAfterProviderFailure() {
        val repo = FakeRepository().apply { failAt = 2 }
        val result = executeFileBatchRename(repo, parent, planFileBatchRename(files, files, "New", 1)) { false }
        assertEquals(1, result.completed)
        assertEquals(2, result.remaining)
        assertEquals(1, repo.renames.size)
        assertNotNull(result.error)
    }

    @Test fun cancellationKeepsCompletedRenameAndDoesNotAttemptRemainingFiles() {
        val repo = FakeRepository()
        val result = executeFileBatchRename(repo, parent, planFileBatchRename(files, files, "New", 1)) { repo.renames.size == 1 }
        assertEquals(1, result.completed)
        assertEquals(2, result.remaining)
        assertTrue(result.cancelled)
    }

    @Test fun cancellationBeforeStartDoesNotEvenListTheDirectory() {
        val repo = FakeRepository()
        val result = executeFileBatchRename(repo, parent, planFileBatchRename(files, files, "New", 1)) { true }
        assertEquals(0, result.completed)
        assertEquals(3, result.remaining)
        assertNull(repo.listedParent)
    }

    @Test fun catalogFailureIsReportedAsPhysicalChangeNotAsRollbackOrCompletion() {
        val repo = FakeRepository().apply { catalogFailure = true }
        val result = executeFileBatchRename(repo, parent, planFileBatchRename(files, files, "New", 1)) { false }
        assertEquals(0, result.completed)
        assertEquals(1, result.changedWithoutConfirmedReference)
        assertEquals(2, result.remaining)
        assertNotNull(result.error)
    }

    private inner class FakeRepository : SafFileManagerRepository {
        var current = files
        var blocked: Uri? = null
        var preflightBlocked: Uri? = null
        var preflightCalls = 0
        var failAt: Int? = null
        var catalogFailure = false
        var listedParent: Uri? = null
        val renames = mutableListOf<Pair<Uri, String>>()
        override fun list(directory: Uri): List<SafFileEntry> { listedParent = directory; return current }
        override fun resolveFileForOpen(uri: Uri, parentDirectory: Uri): SafFileEntry {
            check(parentDirectory == parent)
            check(uri != blocked) { "active download" }
            return current.single { it.uri == uri }
        }
        override fun preflightRename(uri: Uri, parentDirectory: Uri, newName: String) {
            preflightCalls++
            check(uri != preflightBlocked) { "pending download" }
            resolveFileForOpen(uri, parentDirectory)
            check(current.none { it.uri != uri && it.name.equals(newName, ignoreCase = true) })
        }
        override fun rename(uri: Uri, parentDirectory: Uri, newName: String): Uri {
            check(parentDirectory == parent)
            if (failAt == renames.size + 1) error("provider failure")
            renames += uri to newName
            if (catalogFailure) throw FileManagerCatalogUpdateException(uri, IllegalStateException("catalog failure"))
            return uri
        }
        override fun delete(uri: Uri, parentDirectory: Uri) = error("never delete")
    }
}
