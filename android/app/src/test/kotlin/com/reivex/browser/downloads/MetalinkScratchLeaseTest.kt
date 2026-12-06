package com.reivex.browser.downloads

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MetalinkScratchLeaseTest {
    @get:Rule val temp = TemporaryFolder()
    private val now = 1_800_000_000_000L
    private val cutoff = now - MetalinkScratchLease.MIN_ORPHAN_AGE_MS

    @Test fun closesOnlyTheOwnedScratchAndCanCloseTwice() {
        val cache = temp.newFolder()
        val unrelated = File(cache, "metalink-piece-unrelated.part").apply { writeText("retain") }
        val first = MetalinkScratchLease.open(cache, now)
        val second = MetalinkScratchLease.open(cache, now)
        val stage = File.createTempFile("metalink-piece-", ".part", first.directory)
        assertEquals(File(cache.canonicalFile, MetalinkScratchLease.ROOT_NAME), first.directory.parentFile)
        assertNotEquals(first.directory, second.directory)
        first.close()
        first.close()
        assertFalse(stage.exists())
        assertFalse(first.directory.exists())
        assertTrue(second.directory.isDirectory)
        assertEquals("retain", unrelated.readText())
        second.close()
        assertFalse(second.directory.exists())
    }

    @Test fun reapsOnlyOldRegisteredInactiveSessions() {
        val cache = temp.newFolder()
        val stale = fixture(cache, cutoff)
        val recent = fixture(cache, cutoff + 1_000)
        val mixed = fixture(cache, cutoff).also { assertTrue(it.piece.setLastModified(cutoff + 1_000)) }
        MetalinkScratchLease.open(cache, now).use { assertTrue(it.directory.isDirectory) }
        assertFalse(stale.directory.exists())
        assertTrue(recent.piece.isFile)
        assertTrue(mixed.piece.isFile)
    }

    @Test fun leavesAgedActiveLeasesAndExternallyLockedSessions() {
        val cache = temp.newFolder()
        MetalinkScratchLease.open(cache, now).use { active ->
            val locked = fixture(cache, cutoff)
            val part = File.createTempFile("metalink-piece-", ".part", active.directory)
            val marker = File(active.directory, MetalinkScratchLease.MARKER_NAME)
            listOf(marker, part, active.directory).forEach { assertTrue(it.setLastModified(cutoff)) }
            RandomAccessFile(locked.marker, "rw").use { handle ->
                handle.channel.lock().use {
                    MetalinkScratchLease.open(cache, now).close()
                    assertTrue(part.isFile)
                    assertTrue(locked.piece.isFile)
                }
            }
            MetalinkScratchLease.open(cache, now).close()
            assertFalse(locked.directory.exists())
            assertTrue(part.isFile)
        }
    }

    @Test fun leavesUnknownEntriesAndUnprovenOwnersAlone() {
        val cache = temp.newFolder()
        val unknown = fixture(cache, cutoff)
        val foreign = File(unknown.directory, "unrecognized.dat").apply { writeText("retain") }
        assertTrue(unknown.directory.setLastModified(cutoff))
        val wrongOwner = fixture(cache, cutoff, wrongMarker = true)
        val unregistered = fixture(cache, cutoff).also {
            assertTrue(it.marker.delete())
            assertTrue(it.directory.setLastModified(cutoff))
        }
        MetalinkScratchLease.open(cache, now).close()
        assertTrue(unknown.piece.isFile)
        assertEquals("retain", foreign.readText())
        assertTrue(wrongOwner.piece.isFile)
        assertTrue(unregistered.piece.isFile)
    }

    @Test fun rejectsSymlinkRootAndLeavesASessionWithLinkedEntriesUntouched() {
        val cache = temp.newFolder()
        val outside = temp.newFolder()
        val victim = File(outside, "original").apply { writeText("outside") }
        val linkRoot = File(cache, MetalinkScratchLease.ROOT_NAME)
        Files.createSymbolicLink(linkRoot.toPath(), outside.toPath())
        try {
            assertThrows(IOException::class.java) { MetalinkScratchLease.open(cache, now) }
        } finally {
            Files.delete(linkRoot.toPath())
        }
        val session = fixture(cache, cutoff)
        val link = File(session.directory, "metalink-piece-link.part")
        Files.createSymbolicLink(link.toPath(), victim.toPath())
        try {
            assertTrue(session.directory.setLastModified(cutoff))
            MetalinkScratchLease.open(cache, now).close()
            assertTrue(session.piece.isFile)
            assertTrue(Files.isSymbolicLink(link.toPath()))
            assertEquals("outside", victim.readText())
        } finally {
            Files.delete(link.toPath())
        }
    }

    private data class Session(val directory: File, val marker: File, val piece: File)

    private fun fixture(cache: File, timestamp: Long, wrongMarker: Boolean = false): Session {
        val root = File(cache, MetalinkScratchLease.ROOT_NAME)
        assertTrue(root.isDirectory || root.mkdir())
        val dir = File(root, "session-${UUID.randomUUID()}")
        assertTrue(dir.mkdir())
        val name = if (wrongMarker) "session-${UUID.randomUUID()}" else dir.name
        val marker = File(dir, MetalinkScratchLease.MARKER_NAME)
            .apply { writeText("reivex-metalink-scratch-v1\n$name\n") }
        val piece = File(dir, "metalink-piece-12345.part").apply { writeText("test scratch") }
        listOf(marker, piece, dir).forEach { assertTrue(it.setLastModified(timestamp)) }
        return Session(dir, marker, piece)
    }
}
