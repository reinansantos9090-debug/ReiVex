package com.reivex.browser.portability

import com.reivex.browser.projects.Project
import com.reivex.browser.projects.ProjectsBackup
import com.reivex.browser.projects.ProjectsStore
import com.reivex.browser.projects.SavedProjectFilter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [35])
class ProjectsPortableBackupSourceTest {
    @Test fun mergePreservesFullLocalLinkAndRejectsStaleReplace() = runBlocking {
        val store = ProjectsStore.get(RuntimeEnvironment.getApplication())
        val project = Project(id = "existing", name = "Existente", website = "https://example.com/file?token=private")
        val filter = SavedProjectFilter(name = "Meu filtro")
        store.restoreSnapshot(ProjectsBackup(listOf(project), emptyList(), listOf(filter)))
        val adapter = ProjectsPortableBackupSource(store)
        val before = adapter.snapshot()
        val bytes = PortableBackupCodec.encode(before)
        assertFalse(bytes.toString(Charsets.UTF_8).contains("private"))
        val incoming = PortableBackupCodec.decode(bytes.inputStream()).copy(
            projects = before.projects + PortableProject("new", "Novo", favorite = true),
            localRevision = null,
        )
        adapter.restore(PortableRestorePreview.create(incoming, before), PortableRestoreMode.MERGE_KEEP_LOCAL)
        val merged = store.exportSnapshot()
        assertEquals(project, merged.projects.first { it.id == project.id })
        assertEquals(listOf(filter), merged.filters)
        assertEquals(true, merged.projects.first { it.id == "new" }.favorite)

        val replace = PortableRestorePreview.create(incoming, adapter.snapshot())
        store.save(project.copy(website = "https://example.com/changed?token=other"))
        try {
            adapter.restore(replace, PortableRestoreMode.REPLACE_PORTABLE)
            fail("A changed full link must make the preview stale")
        } catch (error: PortableBackupException) {
            assertEquals(PortableBackupException.Reason.STALE, error.reason)
        }
        assertEquals("https://example.com/changed?token=other", store.project("existing")?.website)
    }
}
