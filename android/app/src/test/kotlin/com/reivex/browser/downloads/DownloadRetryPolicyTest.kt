package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

class DownloadRetryPolicyTest {
    @Test fun respectsDeltaSecondsWithoutBusyLoop() {
        val now=1_700_000_000_000L
        val next=DownloadRetryPolicy.nextAttempt(2,"episode-id","120",now)
        assertTrue(next>=now+120_000)
    }
    @Test fun supportsRfcHttpDate() {
        val now=1_700_000_000_000L
        val fmt=SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz",Locale.US)
        fmt.timeZone=TimeZone.getTimeZone("GMT")
        val header=fmt.format(java.util.Date(now+75_000))
        assertEquals(75_000L,DownloadRetryPolicy.retryAfterDelay(header,now))
    }
    @Test fun limitsServerDelayAndSpreadsDefaultRetries() {
        val now=1_700_000_000_000L
        assertEquals(86_400_000L,DownloadRetryPolicy.retryAfterDelay("9999999999",now))
        val next=DownloadRetryPolicy.nextAttempt(1,"id-1",null,now)
        assertTrue(next>=now+4000L && next<=now+4_800L)
    }
    @Test fun invalidHeaderIsIgnored() {
        assertNull(DownloadRetryPolicy.retryAfterDelay("not a date",0))
        assertEquals(0L,DownloadRetryPolicy.retryAfterDelay("-1000",0))
    }
    @Test fun theChosenIntervalIsAMinimumAndNeverOverridesLongerServerWait() {
        val now=1_700_000_000_000L
        assertEquals(now+30_000L,DownloadRetryPolicy.nextAttempt(1,"",null,now,30_000L))
        assertEquals(now+120_000L,DownloadRetryPolicy.nextAttempt(1,"","120",now,30_000L))
        assertEquals(now+60_000L,DownloadRetryPolicy.nextAttempt(5,"",null,now,30_000L))
        assertEquals(now+4_000L,DownloadRetryPolicy.nextAttempt(1,"",null,now))
    }
    @Test fun onlyRecognizedDelayPreferencesApply() {
        assertEquals(0L,readDownloadRetryMinimum(null))
        assertEquals(0L,readDownloadRetryMinimum("9999999999"))
        assertEquals(10_000L,readDownloadRetryMinimum("10"))
        assertEquals(300_000L,readDownloadRetryMinimum("300"))
    }

    @Test fun storageRetriesHaveAFixedCapWhileNetworkLimitRemainsConfigurable() {
        assertFalse(downloadRetryLimitReached(12,true,true,0))
        assertTrue(downloadRetryLimitReached(13,true,true,0))
        assertFalse(downloadRetryLimitReached(50,true,false,0))
        assertFalse(downloadRetryLimitReached(3,true,false,3))
        assertTrue(downloadRetryLimitReached(4,true,false,3))
        assertFalse(downloadRetryLimitReached(13,false,true,0))
        assertTrue(DownloadFailureMessage.storageExhausted().contains("arquivo parcial foi preservado"))
        assertTrue(DownloadFailureMessage.storageExhausted().contains("reautorize a pasta"))
    }

    @Test fun dnsFailureWithNoBytesStopsInsteadOfWaitingForever() {
        assertFalse(downloadDnsRetryExhausted(12,0L,true))
        assertTrue(downloadDnsRetryExhausted(13,0L,true))
        assertFalse(downloadDnsRetryExhausted(50,1024L,true))
        assertFalse(downloadDnsRetryExhausted(50,0L,false))
    }

    @org.junit.Test fun adaptiveTransportKeepsServerRetryAfterForTransientHttpStatus() {
        listOf(408, 425, 429, 500, 503, 504, 599).forEach { status ->
            val failure = org.junit.Assert.assertThrows(DownloadRetryableHttpFailure::class.java) {
                throwIfRetryableDownloadHttpStatus(status) { "45" }
            }
            org.junit.Assert.assertEquals(status, failure.status)
            org.junit.Assert.assertEquals("45", failure.retryAfter)
        }
        listOf(200, 206, 404, 416).forEach { status ->
            throwIfRetryableDownloadHttpStatus(status) { error("No retry header needed for HTTP $status") }
        }
    }

    @org.junit.Test fun incompleteHlsBodyRemainsRetryableBeforeCheckpoint() {
        org.junit.Assert.assertThrows(java.io.IOException::class.java) { checkHlsResponseBody(3, 4, null) }
        org.junit.Assert.assertThrows(java.io.IOException::class.java) { checkHlsResponseBody(3, -1, 4) }
        checkHlsResponseBody(4, -1, 4)
        checkHlsResponseBody(4, 4, null)
    }
}
