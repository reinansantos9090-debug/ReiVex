package com.reivex.browser.nearby

import java.net.Inet4Address
import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NearbySecurityPolicyTest {
    private fun ipv4(value: String) = InetAddress.getByName(value) as Inet4Address

    @Test fun getWithoutOriginRequiresSameOriginFetchMetadataAndExactHostIsCheckedSeparately() {
        val expectedHost = "192.168.1.12:43122"
        assertTrue(NearbySecurityPolicy.validApiGetAccess(null, null, expectedHost))
        assertTrue(NearbySecurityPolicy.validApiGetAccess(null, "same-origin", expectedHost))
        assertTrue(NearbySecurityPolicy.validApiGetAccess("https://$expectedHost", "same-origin", expectedHost))
        assertFalse(NearbySecurityPolicy.validApiGetAccess(null, "cross-site", expectedHost))
        assertFalse(NearbySecurityPolicy.validApiGetAccess(null, "same-site", expectedHost))
        assertFalse(NearbySecurityPolicy.validApiGetAccess("https://attacker.example", null, expectedHost))
        assertFalse(NearbySecurityPolicy.validApiGetAccess("http://$expectedHost", "same-origin", expectedHost))
        assertTrue(NearbySecurityPolicy.validHost(expectedHost, expectedHost))
        assertFalse(NearbySecurityPolicy.validHost("attacker.example", expectedHost))
    }

    @Test fun postOriginMustMatchTheExactLocalHost() {
        val host = "192.168.1.12:43122"
        assertTrue(NearbySecurityPolicy.validOrigin("https://$host", host))
        assertFalse(NearbySecurityPolicy.validOrigin(null, host))
        assertFalse(NearbySecurityPolicy.validOrigin("http://$host", host))
        assertFalse(NearbySecurityPolicy.validOrigin("https://$host.evil", host))
    }

    @Test fun pairingAcceptsShortFallbackOrStrongUrlSafeOneTimeCredentialShape() {
        assertTrue(NearbySecurityPolicy.validPairCode("123456"))
        assertFalse(NearbySecurityPolicy.validPairCode("١٢٣٤٥٦"))
        assertFalse(NearbySecurityPolicy.validPairCode("12345"))
        assertFalse(NearbySecurityPolicy.validPairCode("1234567"))
        val token = "a".repeat(43)
        assertEquals(43, token.length)
        assertTrue(NearbySecurityPolicy.validPairingToken(token))
        assertFalse(NearbySecurityPolicy.validPairingToken("123456"))
        assertFalse(NearbySecurityPolicy.validPairingToken(token + "="))
    }

    @Test fun fileNamesLosePathMeaningAndRejectEmptyOrMalformedNames() {
        assertEquals("photo 1.png", NearbySecurityPolicy.decodeAndSanitizeFileName("..%2Ffolder%2Fphoto%201.png"))
        assertEquals("report.pdf", NearbySecurityPolicy.sanitizeFileName("C:\\private\\report.pdf"))
        assertNull(NearbySecurityPolicy.sanitizeFileName("../.."))
        assertNull(NearbySecurityPolicy.decodeAndSanitizeFileName("%ZZ"))
        assertNull(NearbySecurityPolicy.decodeAndSanitizeFileName("%00"))
    }

    @Test fun onlyPrivateLanAddressesAndSameIpv4SubnetAreEligible() {
        assertTrue(NearbySecurityPolicy.isPrivateLanAddress(ipv4("192.168.4.2")))
        assertTrue(NearbySecurityPolicy.isPrivateLanAddress(ipv4("10.7.0.2")))
        assertFalse(NearbySecurityPolicy.isPrivateLanAddress(ipv4("8.8.8.8")))
        assertTrue(NearbySecurityPolicy.isSameIpv4Subnet(ipv4("192.168.4.10"), ipv4("192.168.4.200"), 24))
        assertFalse(NearbySecurityPolicy.isSameIpv4Subnet(ipv4("192.168.4.10"), ipv4("192.168.5.2"), 24))
        assertFalse(NearbySecurityPolicy.isSameIpv4Subnet(ipv4("10.0.0.1"), ipv4("10.0.0.2"), 0))
    }
}
