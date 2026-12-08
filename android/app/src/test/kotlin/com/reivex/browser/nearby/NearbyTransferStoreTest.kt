package com.reivex.browser.nearby

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File

@RunWith(RobolectricTestRunner::class)
class NearbyTransferStoreTest {
    private lateinit var context: Context
    private lateinit var nearbyDirectory: File

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        nearbyDirectory = File(context.filesDir, "nearby")
        nearbyDirectory.deleteRecursively()
        context.getSharedPreferences("nearby-transfer", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun persistsOnlyMetadataAndKeepsTextInThisSession() {
        val privateLink = "https://private.example/path?auth=secret-cookie"
        val store = NearbyTransferStore(context)
        store.recordText(privateLink, "192.168.1.20")
        store.recordOutgoingText("message body", "Phone")

        val entries = store.history()
        assertEquals(2, entries.size)
        val linkEntry = entries.single { it.kind == "link" }
        assertTrue(entries.all { it.text == null })
        assertEquals(privateLink, store.textForExplicitUserAction(linkEntry.id))
        assertTrue(store.hasSessionText(linkEntry.id))
        assertEquals("Dispositivo", linkEntry.device)
        store.clearSessionText()
        assertFalse(store.hasSessionText(linkEntry.id))
        assertNull(store.textForExplicitUserAction(linkEntry.id))

        val snapshot = File(nearbyDirectory, "history.json").readText()
        assertFalse(snapshot.contains("private.example"))
        assertFalse(snapshot.contains("secret-cookie"))
        assertFalse(snapshot.contains("message body"))
        assertFalse(snapshot.contains("192.168.1.20"))

        val restarted = NearbyTransferStore(context)
        assertNull(restarted.textForExplicitUserAction(linkEntry.id))
        assertTrue(restarted.history().all { it.text == null })
        assertTrue(File(nearbyDirectory, "history.json").isFile)
    }

    @Test
    fun aLateTransferDoesNotRestoreClearedSessionText() {
        val store = NearbyTransferStore(context)
        val oldEpoch = store.sessionTextEpoch()
        store.clearSessionText()
        store.recordText("late transfer", "Phone", oldEpoch)
        val old = store.snapshot().first.single()
        assertNull(store.textForExplicitUserAction(old.id))

        store.recordText("new transfer", "Phone")
        assertEquals("new transfer", store.textForExplicitUserAction(store.history().first().id))
    }

    @Test
    fun aStoppedHostStartCannotInstallOnReturnToScreen() {
        val gate = NearbyHostStartEpoch()
        val previous = gate.begin()
        gate.invalidate()
        assertFalse(gate.isCurrent(previous))
        val newStart = gate.begin()
        assertFalse(gate.isCurrent(previous))
        assertTrue(gate.isCurrent(newStart))
    }

    @Test
    fun unreadableExistingSnapshotIsNotOverwrittenByTransferOrRecovery() {
        val store = NearbyTransferStore(context)
        val snapshot = File(nearbyDirectory, "history.json").apply { writeText("unreadable snapshot") }
        val candidate = File(nearbyDirectory, "incoming/0123456789abcdef0123456789abcdef.blob")
            .apply { writeText("bytes from an existing transfer") }

        store.recordOutgoing("clip.mp4", 20, "Phone")

        assertNull(store.reserveUpload("other.mp4", 20, "Phone"))
        assertTrue(candidate.isFile)
        assertEquals("unreadable snapshot", snapshot.readText())
    }

    @Test
    fun migrationDropsLegacyTextAndClearsTheOldPreference() {
        val secret = "https://legacy.example/?token=do-not-keep"
        val legacy = """[{"id":"0123456789abcdef0123456789abcdef","direction":"incoming","kind":"text","name":"Texto recebido","device":"Phone","bytes":4,"time":123,"text":"$secret"}]"""
        context.getSharedPreferences("nearby-transfer", Context.MODE_PRIVATE).edit().putString("history", legacy).commit()

        val store = NearbyTransferStore(context)

        assertEquals(1, store.history().size)
        assertNull(store.history().single().text)
        assertNull(context.getSharedPreferences("nearby-transfer", Context.MODE_PRIVATE).getString("history", null))
        val snapshot = File(nearbyDirectory, "history.json").readText()
        assertFalse(snapshot.contains("legacy.example"))
        assertFalse(snapshot.contains("do-not-keep"))
    }

    @Test
    fun reservationQuotaCountsExpectedBytesAndCancellationReleasesIt() {
        val store = NearbyTransferStore(context)
        val perReservation = NearbySecurityPolicy.MAX_FILE_BYTES
        val reservations = (0 until 4).map { index ->
            requireNotNull(store.reserveUpload("file-$index.bin", perReservation, "Phone"))
        }
        assertNull(store.reserveUpload("overflow.bin", 1, "Phone"))
        reservations.forEach(store::cancelUpload)
        assertTrue(reservations.none { it.temporaryFile.exists() })
        assertNotNull(store.reserveUpload("after-cancel.bin", perReservation, "Phone"))
    }

    @Test
    fun cancelledAndAbandonedTemporaryUploadsAreRemovedWithoutTouchingBlobs() {
        val store = NearbyTransferStore(context)
        val reservation = requireNotNull(store.reserveUpload("sample.bin", 3, "Phone"))
        reservation.temporaryFile.writeBytes(byteArrayOf(1, 2, 3))
        store.cancelUpload(reservation)
        store.cancelUpload(reservation)
        assertFalse(reservation.temporaryFile.exists())

        val abandoned = File(File(nearbyDirectory, "incoming"), "abcdef0123456789abcdef0123456789.part")
        abandoned.writeBytes(byteArrayOf(1, 2))
        abandoned.setLastModified(System.currentTimeMillis() - 25L * 60 * 60 * 1000)
        val received = File(abandoned.parentFile, "abcdef0123456789abcdef0123456789.blob")
        received.writeBytes(byteArrayOf(9))

        assertEquals(1, store.purgeAbandonedUploads())
        assertFalse(abandoned.exists())
        assertTrue(received.exists())
    }

    @Test
    fun recoveredOrphanBlobRemainsVisibleAndCanBeDeletedAfterConfirmation() {
        val store = NearbyTransferStore(context)
        val reservation = requireNotNull(store.reserveUpload("report.pdf", 4, "Phone"))
        reservation.temporaryFile.writeBytes(byteArrayOf(1, 2, 3, 4))
        val blob = File(reservation.temporaryFile.parentFile, "${reservation.id}.blob")
        assertTrue(reservation.temporaryFile.renameTo(blob)) // Simulate a crash between rename and history commit.

        val recovered = NearbyTransferStore(context).receivedFiles().single()
        assertEquals("Arquivo recuperado", recovered.name)
        assertEquals(4L, recovered.bytes)
        assertTrue(blob.exists())
        assertTrue(NearbyTransferStore(context).deleteReceivedFile(recovered.id))
        assertFalse(blob.exists())
        assertTrue(NearbyTransferStore(context).receivedFiles().isEmpty())
    }

    @Test fun historyRolloverDoesNotDiscardMetadataOfAFileStillOnDisk() {
        val store = NearbyTransferStore(context)
        val reservation = requireNotNull(store.reserveUpload("report.pdf", 3, "Phone"))
        reservation.temporaryFile.writeBytes(byteArrayOf(1, 2, 3))
        val saved = requireNotNull(store.commitUpload(reservation))
        val snapshot = File(nearbyDirectory, "history.json")
        val savedRow = org.json.JSONArray(snapshot.readText()).getJSONObject(0)
        val seeded = org.json.JSONArray()
        repeat(499) {
            seeded.put(org.json.JSONObject().put("id", java.util.UUID.randomUUID().toString())
                .put("direction", "outgoing").put("kind", "file").put("name", "old.bin"))
        }
        snapshot.writeText(seeded.put(savedRow).toString())
        store.recordOutgoing("latest.bin", 3, "Phone")

        val restarted = NearbyTransferStore(context)
        assertEquals(500, restarted.history().size)
        assertEquals(saved.id, restarted.receivedFiles().single().id)
        assertEquals("report.pdf", restarted.receivedFiles().single().name)
        assertEquals("Phone", restarted.history().single { it.id == saved.id }.device)
    }
}
