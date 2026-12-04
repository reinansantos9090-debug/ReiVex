package com.reivex.browser.filehub.peer

import org.junit.Assert.*
import org.junit.Test

class NearbyPeerAddressTest {
    private val fingerprint = "ab".repeat(32)

    @Test fun onlyLocalHttpsIsAccepted() {
        listOf("http://192.168.0.1:443/", "https://example.test:1234/", "https://8.8.8.8:1234/",
            "https://172.32.0.5:5555/", "https://0172.16.20.2:5555/", "https://192.168.0.2/",
            "https://user@192.168.0.2:443/", "https://192.168.0.2:443/offer",
            "https://192.168.0.2:443/?fp=$fingerprint").forEach {
            assertNull(it, NearbyPeerAddress.parse(it, fingerprint))
        }
        assertNotNull(NearbyPeerAddress.parse("https://192.168.0.2:443/", fingerprint))
        assertNotNull(NearbyPeerAddress.parse("https://172.31.0.17:5555/", fingerprint))
    }

    @Test fun pairingLinkNeverSendsItsFragmentToTheServer() {
        val parsed = checkNotNull(NearbyPeerAddress.parse("https://10.0.0.2:50721/#fp=$fingerprint&pair=593325", ""))
        assertEquals("https://10.0.0.2:50721", parsed.origin)
        assertNull(parsed.url.fragment)
        assertEquals("593325", parsed.code)
        assertEquals(fingerprint, parsed.fingerprint)
    }

    @Test fun refusesConflictingOrUntrustedFingerprintShape() {
        val address = "https://192.168.0.2:443/"
        assertNull(NearbyPeerAddress.parse(address, "abc"))
        assertNull(NearbyPeerAddress.parse(address, ""))
        assertNull(NearbyPeerAddress.parse("$address#fp=$fingerprint", "bc".repeat(32)))
        assertNull(NearbyPeerAddress.parse("$address#fp=$fingerprint&fp=$fingerprint", ""))
        assertNull(NearbyPeerAddress.parse("$address#fp=$fingerprint&pair=%26inject", ""))
        assertEquals(fingerprint, NearbyPeerAddress.parse(address, "AB:".repeat(31) + "AB")?.fingerprint)
    }
}
