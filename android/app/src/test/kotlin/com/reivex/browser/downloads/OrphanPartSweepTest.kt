package com.reivex.browser.downloads

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** C-25: varredura de órfãos .part/.adaptive-* (somente leitura por padrão). */
class OrphanPartSweepTest {

    private fun tempDir(): File = Files.createTempDirectory("reivex-sweep").toFile()

    private fun aged(file: File, now: Long) {
        file.setLastModified(now - 10_000)
    }

    @Test
    fun `owner id recognizes only known partial patterns`() {
        assertEquals("abc", OrphanPartSweep.ownerId("abc.part"))
        assertEquals("abc", OrphanPartSweep.ownerId(".adaptive-abc"))
        assertNull(OrphanPartSweep.ownerId("video.mp4"))
        assertNull(OrphanPartSweep.ownerId(".part"))
        assertNull(OrphanPartSweep.ownerId(".adaptive-"))
    }

    @Test
    fun `dry run reports orphans and deletes nothing`() {
        val dir = tempDir()
        val now = System.currentTimeMillis()
        val orphan = File(dir, "gone.part").apply { writeBytes(ByteArray(10)); aged(this, now) }
        val known = File(dir, "kept.part").apply { writeBytes(ByteArray(5)); aged(this, now) }
        val other = File(dir, "notes.txt").apply { writeText("x"); aged(this, now) }

        val report = OrphanPartSweep.sweep(
            dir, knownIds = setOf("kept"), minAgeMs = 1_000, nowMs = now,
        )

        assertEquals(listOf("gone"), report.orphans.map { it.id })
        assertEquals(10, report.orphanBytes)
        assertTrue(report.deleted.isEmpty())
        assertTrue(orphan.exists() && known.exists() && other.exists())
    }

    @Test
    fun `recent partial is protected even if unknown`() {
        val dir = tempDir()
        val now = System.currentTimeMillis()
        File(dir, "fresh.part").writeBytes(ByteArray(3))

        val report = OrphanPartSweep.sweep(
            dir, knownIds = emptySet(), minAgeMs = 60_000, nowMs = now,
        )

        assertTrue(report.orphans.isEmpty())
    }

    @Test
    fun `adaptive directory orphan is removed only when not dry run`() {
        val dir = tempDir()
        val now = System.currentTimeMillis()
        val adaptive = File(dir, ".adaptive-gone").apply { mkdirs() }
        File(adaptive, "seg0").writeBytes(ByteArray(7))
        aged(File(adaptive, "seg0"), now)
        aged(adaptive, now)

        val report = OrphanPartSweep.sweep(
            dir, knownIds = emptySet(), minAgeMs = 1_000, nowMs = now,
            dryRun = false,
        )

        assertEquals(listOf("gone"), report.deleted.map { it.id })
        assertFalse(adaptive.exists())
    }
}
