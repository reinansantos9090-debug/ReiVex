package com.reivex.browser.downloads

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DownloadGeneratedBatchTest {
    private fun plan(end: String): DownloadTemplatePlan = (
        DownloadNumberedTemplate.prepare(
            "https://example.test/file-{n}.zip",
            mapOf("n" to DownloadTemplateRange("1", end, "1", "4")),
        ) as DownloadTemplatePreparation.Ready
    ).plan

    @Test fun lazilyPreviewsAndAdmitsMoreThanFiftyWithoutTruncating() = runBlocking {
        val model = plan("137")
        assertEquals(137L, model.count)
        assertNull(DownloadNumberedTemplate.previewAsManualBatch(model))
        val lastPage = generatedBatchPage(model.count, generatedBatchPageCount(model.count) - 1)
        assertEquals(120L..136L, lastPage)
        assertEquals("https://example.test/file-0137.zip", model.urlAt(lastPage.last))
        var admissions = 0L
        var wakes = 0
        val progress = mutableListOf<Long>()
        val report = admitGeneratedDownloadBatch(
            plan = model, indices = (0L until model.count).iterator(), selected = model.count,
            shouldStop = { false },
            enqueue = { url -> assertEquals(model.urlAt(admissions++), url) },
            schedule = { wakes++ },
            onProgress = { progress.add(it.processed) },
        )
        assertEquals(137L, report.accepted)
        assertEquals(0L, report.remaining)
        assertEquals(1, wakes)
        assertEquals(listOf(24L, 48L, 72L, 96L, 120L), progress)
    }

    @Test fun modelsHugeRangesWithoutGeneratingPrecedingUrlsAndRejectsArithmeticOverflow() {
        val dimension = DownloadTemplateRange("0", "999999999")
        val huge = DownloadNumberedTemplate.prepare(
            "https://example.test/{n1}/{n2}",
            mapOf("n1" to dimension, "n2" to dimension),
        ) as DownloadTemplatePreparation.Ready
        assertEquals(1_000_000_000_000_000_000L, huge.plan.count)
        val finalPage = generatedBatchPage(huge.plan.count, generatedBatchPageCount(huge.plan.count) - 1)
        assertTrue(finalPage.count() <= 24)
        assertEquals("https://example.test/999999999/999999999", huge.plan.urlAt(finalPage.last))
        assertTrue(DownloadNumberedTemplate.prepare(
            "https://example.test/{n1}/{n2}/{n3}",
            mapOf("n1" to dimension, "n2" to dimension, "n3" to dimension),
        ) is DownloadTemplatePreparation.Invalid)
    }

    @Test fun cancellationKeepsOnlyAlreadyAcceptedRowsAndSchedulesOnce() = runBlocking {
        val model = plan("10000")
        var attempts = 0
        var scheduled = 0
        var stopped = false
        val report = admitGeneratedDownloadBatch(
            model, (0L until model.count).iterator(), model.count, { stopped },
            enqueue = {
                attempts++
                if (attempts == 40) stopped = true
            },
            schedule = { scheduled++ },
            onProgress = {},
        )
        assertEquals(40, attempts)
        assertEquals(40L, report.accepted)
        assertEquals(9960L, report.remaining)
        assertEquals(1, scheduled)
        assertTrue(report.cancelled)
    }

    @Test fun repeatedStorageErrorsStopAdmissionWithOnlyBoundedErrorDetails() = runBlocking {
        val model = plan("500")
        val report = admitGeneratedDownloadBatch(
            model, (0L until model.count).iterator(), model.count, { false },
            enqueue = { throw java.io.IOException("storage unavailable") },
            schedule = { fail("No accepted items to schedule") },
            onProgress = {},
        )
        assertTrue(report.stoppedAfterErrors)
        assertEquals(24L, report.rejected)
        assertEquals(476L, report.remaining)
        assertEquals((1L..8L).toList(), report.failedLineSample)
    }

    @Test fun pageSubsetDoesNotTouchOtherIndices() = runBlocking {
        val model = plan("80")
        val subset = listOf(25L, 30L, 47L)
        val urls = mutableListOf<String>()
        val report = admitGeneratedDownloadBatch(
            model, subset.iterator(), subset.size.toLong(), { false },
            enqueue = { urls.add(it) }, schedule = {}, onProgress = {},
        )
        assertEquals(subset.map(model::urlAt), urls)
        assertEquals(3L, report.accepted)
        assertEquals(0L, report.remaining)
    }
}
