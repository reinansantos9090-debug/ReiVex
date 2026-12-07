package com.reivex.browser.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DiagnosticJournalTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun rotationKeepsRecentEntriesAndNeverExceedsTwoGenerations() {
        val root = temporary.newFolder()
        val journal = DiagnosticJournal(root, 32)
        val written = (1..25).map { "evento-${it.toString().padStart(2, '0')}" }
        journal.append(written)
        val read = journal.snapshot()
        assertTrue(read.isNotEmpty())
        assertEquals(written.last(), read.last())
        assertEquals(written.takeLast(read.size), read)
        assertTrue(root.listFiles().orEmpty().size <= 2)
        assertTrue(root.listFiles().orEmpty().sumOf { it.length() } <= 64L)
    }

    @Test fun clearLeavesNoOldLogAndRecordingCanResume() {
        val root = temporary.newFolder()
        val journal = DiagnosticJournal(root, 12)
        journal.append(listOf("first-entry", "last-entry"))
        journal.clear()
        assertFalse(File(root, "previous.txt").exists())
        assertEquals(emptyList<String>(), journal.snapshot())
        journal.append(listOf("new"))
        assertEquals(listOf("new"), journal.snapshot())
    }

    @Test fun entriesAreSingleLineAndOversizedEntriesAreNotWritten() {
        val journal = DiagnosticJournal(temporary.newFolder(), 32)
        journal.append(listOf("a\nb\rc", "x".repeat(40), "mídia"))
        assertEquals(listOf("a b c", "mídia"), journal.snapshot())
    }
}
