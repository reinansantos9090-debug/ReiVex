package com.reivex.browser.downloads

import android.app.Application
import com.reivex.browser.filehub.ftps.FtpsEndpoint
import com.reivex.browser.filehub.ftps.FtpsFile
import com.reivex.browser.filehub.ftps.FtpsQueuedSecret
import com.reivex.browser.filehub.ftps.FtpsQueuedSource
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class DownloadFtpsQueueTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val destination = "content://com.android.externalstorage.documents/tree/primary%3ADownload"
    // A deterministic stand-in exercising the queue's secret codec boundary, not production encryption.
    private val codec = object : DownloadSecretCodec {
        override fun encrypt(text: String) = Base64.getEncoder().encodeToString(text.toByteArray())
        override fun decrypt(text: String) = String(Base64.getDecoder().decode(text))
    }
    private fun reviewed(size: Long = 6L): FtpsQueuedSecret {
        val endpoint = requireNotNull(FtpsEndpoint.parse("files.example.org", "21", "/base"))
        val source = requireNotNull(FtpsQueuedSource.review(endpoint, listOf("private_folder"),
            FtpsFile("report.bin", size, null), UUID.randomUUID()))
        return requireNotNull(FtpsQueuedSecret.create(source, "private_user", "private_password"))
    }

    @Test fun reviewedRequestPersistsOnlyThroughSecretCodecAndDeduplicatesAtomically() = runBlocking<Unit> {
        val store = DownloadStore(context, codec)
        val request = reviewed()
        val queued = store.enqueueReviewedFtps(request, destination)
        assertEquals(queued.id, store.enqueueReviewedFtps(request, destination).id)
        val reopened = DownloadStore(context, codec)
        val item = requireNotNull(reopened.get(queued.id))
        assertTrue(item.json.optBoolean(DOWNLOAD_FTPS_SOURCE))
        assertFalse(item.isSubjectToHttpTarget())
        assertFalse(item.json.canEditOrdinaryHttpTimeouts())
        val raw = item.json.toString()
        for (sensitive in listOf("private_user", "private_password", "private_folder", "files.example.org")) {
            assertFalse(raw.contains(sensitive))
        }
        assertEquals("private_password", reopened.reviewedFtpsRequest(item)?.password)
        assertTrue(reopened.ftpsPrivateStage(item).name.endsWith(".0.ftps.part"))
        assertNotEquals(reopened.partial(item.id), reopened.ftpsPrivateStage(item))
    }

    @Test fun pendingFtpsVideoCannotBeReadThroughProgressiveOrContinuedAfterRequeue() {
        val row = org.json.JSONObject().put("id", UUID.randomUUID().toString())
            .put(DOWNLOAD_FTPS_SOURCE, true).put("name", "preview.mp4").put("mime", "video/mp4")
            .put("generation", 4).put("state", "DOWNLOADING")
        assertFalse(isProgressiveMediaCandidate(DownloadItem(row)))
        assertFalse(downloadCopyEligibleState(row))
        assertTrue(row.canFinishFtpsAttempt(4, "DOWNLOADING"))
        row.put("state", "PAUSED")
        assertFalse(row.canFinishFtpsAttempt(4, "DOWNLOADING", "VERIFYING", "SAVING"))
        row.put("state", "QUEUED")
        assertFalse(row.canFinishFtpsAttempt(4, "DOWNLOADING", "VERIFYING", "SAVING"))
        row.put("state", "VERIFYING").put("generation", 5)
        assertFalse(row.canFinishFtpsAttempt(4, "VERIFYING"))
        row.put("state", "COMPLETE")
        assertTrue(isProgressiveMediaCandidate(DownloadItem(row)))
    }

    @Test fun persistedOutputMakesFtpsRetryFailClosedInsteadOfOverwriting() {
        val row = org.json.JSONObject().put(DOWNLOAD_FTPS_SOURCE, true).put("state", "QUEUED")
        assertTrue(ftpsMayCreateNewOutput(DownloadItem(row)))
        row.put("output", "content://example.documents/document/already-renamed")
        assertFalse(ftpsMayCreateNewOutput(DownloadItem(row)))
        row.put("output", "content://example.documents/document/possibly-pending")
        assertFalse(ftpsMayCreateNewOutput(DownloadItem(row)))
    }

    @Test fun queueRejectsEmptySourcesAndNonSafDestinationsAndPurgesOnCancel() = runBlocking<Unit> {
        val store = DownloadStore(context, codec)
        assertTrue(runCatching { store.enqueueReviewedFtps(reviewed(0), destination) }.isFailure)
        assertTrue(runCatching { store.enqueueReviewedFtps(reviewed(), "file:///unreviewed") }.isFailure)
        val queued = store.enqueueReviewedFtps(reviewed(), destination)
        val stage = store.ftpsPrivateStage(queued)
        stage.writeBytes(byteArrayOf(1, 2, 3))
        store.control(queued.id, "cancel")
        val cancelled = requireNotNull(store.get(queued.id))
        assertEquals("CANCELLED", cancelled.state)
        assertFalse(cancelled.json.has("secret"))
        assertFalse(stage.exists())
        assertNull(store.reviewedFtpsRequest(cancelled))
    }
}
