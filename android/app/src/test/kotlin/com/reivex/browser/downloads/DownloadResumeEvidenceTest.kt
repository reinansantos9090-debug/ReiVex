package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadResumeEvidenceTest {
    @Test fun headIsAnIndicationNeverAVerifiedContinuation() {
        assertEquals(DownloadResumeEvidence.ADVERTISED,
            downloadResumeEvidence("HEAD", null, 200, null, 4096, null, "application/octet-stream", "bytes"))
        assertEquals(DownloadResumeEvidence.NOT_ADVERTISED,
            downloadResumeEvidence("HEAD", null, 200, null, 4096, null, "application/octet-stream", "none"))
        assertEquals(DownloadResumeEvidence.UNKNOWN,
            downloadResumeEvidence("HEAD", null, 403, null, 4096, null, null, "bytes"))
    }

    @Test fun strictPartialResponseAndActualNonzeroOffsetDetermineConfidence() {
        assertEquals(DownloadResumeEvidence.RANGE_OBSERVED,
            downloadResumeEvidence("GET", 0L, 206, "bytes 0-0/4096", 1, null, "video/mp4", null))
        assertEquals(DownloadResumeEvidence.RESUME_OBSERVED,
            downloadResumeEvidence("GET", 1L, 206, "bytes 1-1/4096", 1, "identity", "video/mp4", null))
        assertEquals(DownloadResumeEvidence.RANGE_IGNORED,
            downloadResumeEvidence("GET", 1L, 200, null, 4096, null, "video/mp4", "bytes"))
        assertEquals(DownloadResumeEvidence.UNKNOWN,
            downloadResumeEvidence("GET", 1L, 206, "bytes 0-0/4096", 1, null, "video/mp4", "bytes"))
        assertEquals(DownloadResumeEvidence.UNKNOWN,
            downloadResumeEvidence("GET", 1L, 206, "bytes 1-1/4096", 1, "gzip", "video/mp4", null))
        assertEquals(DownloadResumeEvidence.UNKNOWN,
            downloadResumeEvidence("GET", 1L, 206, "bytes 1-1/4096", 1, null, "multipart/byteranges", null))
    }
}
