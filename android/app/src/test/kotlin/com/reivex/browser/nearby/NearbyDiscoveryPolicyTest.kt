package com.reivex.browser.nearby

import java.net.Inet4Address
import java.net.InetAddress
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NearbyDiscoveryPolicyTest {
    private fun ip(value: String) = InetAddress.getByName(value) as Inet4Address
    private val app = "reivex".toByteArray(Charsets.US_ASCII)
    private val version = "1".toByteArray(Charsets.US_ASCII)
    private val tls = "1".toByteArray(Charsets.US_ASCII)

    private fun accepted(
        name: String = "ReiVex Nearby",
        type: String = "_reivex._tcp",
        port: Int = 44321,
        address: String = "192.168.1.8",
        local: String = "192.168.1.3",
        prefix: Int = 24,
        marker: ByteArray? = app,
        versionMarker: ByteArray? = version,
        tlsMarker: ByteArray? = tls,
    ) = NearbyDiscoveryPolicy.isReiVexAdvertisement(
        name, type, port, ip(address), ip(local), prefix, marker, versionMarker, tlsMarker,
    )

    @Test fun acceptsOnlyMatchingPrivateLanReiVexTlsAdvertisement() {
        assertTrue(accepted())
        assertTrue(accepted(type = "_reivex._tcp."))
    }

    @Test fun rejectsWrongServiceNameTypeAndMarkers() {
        assertFalse(accepted(name = "Printer"))
        assertFalse(accepted(type = "_https._tcp"))
        assertFalse(accepted(marker = "other".toByteArray()))
        assertFalse(accepted(versionMarker = "2".toByteArray()))
        assertFalse(accepted(tlsMarker = null))
    }

    @Test fun rejectsUnsafeAddressesSubnetsAndPorts() {
        assertFalse(accepted(address = "8.8.8.8", local = "8.8.8.1"))
        assertFalse(accepted(address = "192.168.2.8"))
        assertFalse(accepted(address = "192.168.1.8", prefix = 0))
        assertFalse(accepted(port = 0))
        assertFalse(accepted(port = 65536))
    }

    @Test fun capsNamesAndResolutionCount() {
        assertTrue(NearbyDiscoveryPolicy.mayResolve("ReiVex Nearby (2)", 0))
        assertFalse(NearbyDiscoveryPolicy.mayResolve("ReiVex Nearby", NearbyDiscoveryPolicy.MAX_DISCOVERED))
        assertFalse(NearbyDiscoveryPolicy.mayResolve("ReiVex Nearby" + "x".repeat(60), 0))
    }

    @Test fun networkScopingUsesTExtension3() {
        assertFalse(NearbyNsdSession.supportsNetworkScopedApi(sdkInt = 32, tExtension = 0))
        assertFalse(NearbyNsdSession.supportsNetworkScopedApi(sdkInt = 33, tExtension = 2))
        assertTrue(NearbyNsdSession.supportsNetworkScopedApi(sdkInt = 33, tExtension = 3))
    }

    @Test fun multicastLockThresholdMatchesAndroidExtensionGuidance() {
        assertTrue(NearbyNsdSession.requiresExplicitMulticastLock(sdkInt = 32, tExtension = 0))
        assertTrue(NearbyNsdSession.requiresExplicitMulticastLock(sdkInt = 33, tExtension = 6))
        assertFalse(NearbyNsdSession.requiresExplicitMulticastLock(sdkInt = 33, tExtension = 7))
    }

    @Test fun closedLifetimeRejectsLateCallbacksAndIsIdempotent() {
        val lifetime = NearbyDiscoveryLifetime()
        assertTrue(lifetime.isOpen)
        assertTrue(lifetime.close())
        assertFalse(lifetime.close())
        assertFalse(lifetime.isOpen)
    }
}
