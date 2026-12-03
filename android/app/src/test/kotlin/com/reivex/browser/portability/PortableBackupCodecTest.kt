package com.reivex.browser.portability

import android.util.JsonWriter
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.StringWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [35])
class PortableBackupCodecTest {
    private val sample = PortableSnapshot(
        projects = listOf(PortableProject("project-a", "ReiVex 🎬", tags = listOf("Android"), priority = "HIGH", sortOrder = 3)),
        entries = listOf(PortableEntry("entry-a", "project-a", "TASK", "Teste", "Texto\nacentuação",
            priority = "NORMAL", status = "DONE", created = 12, completedAt = 99)),
    )

    @Test fun preservesProjectAndCompletedEntryWithoutLocalRevision() {
        val bytes = PortableBackupCodec.encode(sample.copy(localRevision = "never serialized"))
        assertEquals(sample, PortableBackupCodec.decode(bytes.inputStream()))
        assertFalse(bytes.toString(Charsets.UTF_8).contains("never serialized"))
    }

    @Test fun rejectsCorruptIncompatibleOversizeAndTrailingContent() {
        val bytes = PortableBackupCodec.encode(sample)
        val changed = bytes.toString(Charsets.UTF_8).replace("Teste", "Tosta").toByteArray()
        assertReason(PortableBackupException.Reason.CHECKSUM) { PortableBackupCodec.decode(changed.inputStream()) }
        assertReason(PortableBackupException.Reason.VERSION) {
            PortableBackupCodec.decode(bytes.toString(Charsets.UTF_8).replace("\"version\":1", "\"version\":2").byteInputStream())
        }
        assertReason(PortableBackupException.Reason.SIZE) {
            PortableBackupCodec.decode(object : InputStream() {
                private var remaining = PortableBackupCodec.MAX_BYTES + 1
                override fun read(): Int = if (remaining-- > 0) 32 else -1
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (remaining <= 0) return -1
                    return minOf(remaining, len).also { remaining -= it }
                }
            })
        }
        assertReason(PortableBackupException.Reason.FORMAT) {
            PortableBackupCodec.decode(ByteArrayInputStream(bytes + "[]".toByteArray()))
        }
    }

    @Test fun rejectsUnknownKeysDuplicateObjectsDeepTreesAndOrphans() {
        val raw = """{"projects":[],"entries":[],"favorites":[],"history":[],"preferences":{"browserProtection":null}}"""
        listOf(
            raw.replace("\"projects\":[]", "\"projects\":[],\"projects\":[]"),
            raw.replace("\"history\":[]", "\"privateHistory\":[]"),
            raw.replace("\"entries\":[]", "\"entries\":[[[[[[[]]]]]]]"),
            raw.replace("\"browserProtection\":null", "\"browserProtection\":\"true\""),
        ).forEach { payload ->
            assertReason(PortableBackupException.Reason.FORMAT) { PortableBackupCodec.decode(envelope(payload)) }
        }
        assertReason(PortableBackupException.Reason.FORMAT) {
            PortableBackupCodec.encode(sample.copy(projects = emptyList()))
        }
        assertReason(PortableBackupException.Reason.SIZE) {
            PortableBackupCodec.encode(sample.copy(projects = sample.projects.map { it.copy(tags = List(33) { "tag" }) }))
        }
    }

    @Test fun mergesAdditionsKeepsConflictsAndRejectsStalePreview() {
        val current = sample.copy(localRevision = "current")
        val revised = sample.copy(
            projects = sample.projects.map { it.copy(name = "Novo") } + PortableProject("project-b", "Adicional"),
            entries = sample.entries + PortableEntry("child", "project-a", "NOTE", "Adiado"),
        )
        val preview = PortableRestorePreview.create(revised, current)
        assertEquals(1, preview.conflicts)
        val merged = preview.resolve(current, PortableRestoreMode.MERGE_KEEP_LOCAL)
        assertEquals(listOf("ReiVex 🎬", "Adicional"), merged.projects.map { it.name })
        assertEquals(sample.entries, merged.entries)
        assertEquals(revised.canonical(), preview.resolve(current, PortableRestoreMode.REPLACE_PORTABLE))
        assertReason(PortableBackupException.Reason.STALE) {
            preview.resolve(current.copy(localRevision = "other"), PortableRestoreMode.MERGE_KEEP_LOCAL)
        }
    }

    @Test fun stripsPrivateUrlPartsAndNeutralizesCsvFormula() {
        assertEquals("https://example.test", portableWebUrl("https://example.test/download/opaque?token=secret#fragment"))
        assertEquals("https://example.test", portableWebUrl("https://example.test/download/opaque"))
        assertEquals("https://github.com/person/project", portableWebUrl("https://github.com/person/project"))
        assertEquals("", portableWebUrl("https://user:password@example.test/"))
        assertEquals("", portableWebUrl("content://com.example.provider/file"))
        val csv = PortableExport.encode(
            sample.copy(projects = listOf(PortableProject("p", " =A1")), entries = emptyList()),
            PortableExportSection.PROJECTS, PortableExportFormat.CSV,
        ).toString(Charsets.UTF_8)
        assertTrue(csv.contains("\"' =A1\""))
    }

    @Test fun selectedJsonReportsCannotBeMistakenForRestorableBackups() {
        val bytes = PortableExport.encode(sample, PortableExportSection.TASKS, PortableExportFormat.JSON)
        val json = bytes.toString(Charsets.UTF_8)
        assertTrue(json.contains("reivex-report"))
        assertTrue(json.contains("Teste"))
        assertFalse(json.contains("project-a"))
        assertReason(PortableBackupException.Reason.FORMAT) { PortableBackupCodec.decode(bytes.inputStream()) }
    }

    private fun envelope(payload: String): InputStream {
        val output = StringWriter()
        JsonWriter(output).use {
            it.beginObject().name("format").value("reivex-portable-backup")
                .name("version").value(1).name("sha256").value(sha256(payload.toByteArray()))
                .name("payload").value(payload).endObject()
        }
        return output.toString().byteInputStream()
    }

    private fun assertReason(reason: PortableBackupException.Reason, action: () -> Unit) {
        assertEquals(reason, assertThrows(PortableBackupException::class.java, action).reason)
    }
}
