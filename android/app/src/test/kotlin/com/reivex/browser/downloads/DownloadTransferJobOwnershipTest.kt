package com.reivex.browser.downloads

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadTransferJobOwnershipTest {
    @Test fun oldCallbacksCannotFinishOrNotifyForSuccessor() {
        val ownership = DownloadTransferJobOwnership()
        val old = ownership.start()
        ownership.stop()
        val next = ownership.start()

        assertFalse(ownership.owns(old))
        assertFalse(ownership.finish(old))
        assertTrue(ownership.owns(next))
        assertTrue(ownership.finish(next))
        assertFalse(ownership.finish(next))
    }
    @Test fun stoppingInvalidatesPendingCallbacksWithoutSuccessor() {
        val ownership = DownloadTransferJobOwnership()
        val token = ownership.start()
        ownership.stop()

        assertFalse(ownership.owns(token))
        assertFalse(ownership.finish(token))
    }
}
