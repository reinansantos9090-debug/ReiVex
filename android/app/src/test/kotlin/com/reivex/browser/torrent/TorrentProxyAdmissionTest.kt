package com.reivex.browser.torrent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class TorrentProxyAdmissionTest {
    @Test fun explicitProtectionBlocksDirectSessionsAcrossAllConsumers() {
        val admission = TorrentProxyAdmission()
        var required = false
        admission.setRequired(true) { required = true }
        repeat(3) { assertThrows(TorrentProxyUnavailable::class.java) { admission.enter { required } } }
        admission.setRequired(false) { required = false }
        admission.enter { required }.close()
    }

    @Test fun enablingCannotRaceAnExistingPreviewOrSharedSession() {
        val admission = TorrentProxyAdmission()
        var required = false
        val preview = admission.enter { required }
        val shared = admission.enter { required }
        preview.close()
        preview.close()
        assertThrows(IllegalStateException::class.java) {
            admission.setRequired(true) { required = true }
        }
        assertFalse(required)
        shared.close()
        admission.setRequired(true) { required = true }
        assertTrue(required)
        assertThrows(TorrentProxyUnavailable::class.java) { admission.enter { required } }
    }

    @Test fun failedPreferenceWriteDoesNotPreventLaterExplicitActivation() {
        val admission = TorrentProxyAdmission()
        var required = false
        assertThrows(IllegalStateException::class.java) {
            admission.setRequired(true) { error("write failed") }
        }
        admission.enter { required }.close()
        admission.setRequired(true) { required = true }
        assertTrue(required)
    }
}
