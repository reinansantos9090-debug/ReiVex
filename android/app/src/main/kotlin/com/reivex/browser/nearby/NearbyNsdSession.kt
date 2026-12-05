package com.reivex.browser.nearby

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Network
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.ext.SdkExtensions
import java.io.Closeable
import java.net.Inet4Address
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

internal data class NearbyDiscoveredEndpoint(
    val serviceName: String,
    val address: Inet4Address,
    val port: Int,
) {
    val httpsAddress: String get() = "https://" + address.hostAddress + ":" + port + "/"
}

/** Short-lived, opt-in NSD registration and scan for the active local-transfer screen. */
internal class NearbyNsdSession private constructor(
    context: Context,
    private val manager: NsdManager,
    private val network: Network,
    private val localAddress: Inet4Address,
    private val prefixLength: Int,
    private val localPort: Int?,
    private val onEndpointsChanged: (List<NearbyDiscoveredEndpoint>) -> Unit,
    private val onError: (String) -> Unit,
) : Closeable {
    private val lifetime = NearbyDiscoveryLifetime()
    private val discoveryStarted = AtomicBoolean(false)
    private val registrationStarted = AtomicBoolean(false)
    private val resolvingNames = ConcurrentHashMap.newKeySet<String>()
    private val endpoints = ConcurrentHashMap<String, NearbyDiscoveredEndpoint>()
    private val resolutionLock = Any()
    private val pendingResolution = ArrayDeque<NsdServiceInfo>()
    private var resolutionInFlight = false
    private val multicastLock: WifiManager.MulticastLock? = acquireLegacyMulticastLock(context)

    private val registrationListener = object : NsdManager.RegistrationListener {
        override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
            registrationStarted.set(true)
            if (!lifetime.isOpen) unregisterAdvertisement()
        }
        override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {
            registrationStarted.set(false)
        }
        override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
            registrationStarted.set(false)
            if (lifetime.isOpen) onError("A descoberta local não pôde anunciar esta sessão (código " + errorCode + ").")
        }
        override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
            registrationStarted.set(false)
        }
    }

    private val discoveryListener = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(serviceType: String) {
            discoveryStarted.set(true)
            if (!lifetime.isOpen) stopDiscovery()
        }
        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
            discoveryStarted.set(false)
            if (lifetime.isOpen) onError("Não foi possível procurar dispositivos próximos (código " + errorCode + ").")
        }
        override fun onDiscoveryStopped(serviceType: String) {
            discoveryStarted.set(false)
            resolvingNames.clear()
            endpoints.clear()
            publish()
        }
        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
            if (lifetime.isOpen) onError("Não foi possível encerrar a procura de dispositivos (código " + errorCode + ").")
        }
        override fun onServiceFound(serviceInfo: NsdServiceInfo) {
            if (!lifetime.isOpen || serviceInfo.serviceType.trimEnd('.') != SERVICE_TYPE ||
                !NearbyDiscoveryPolicy.mayResolve(serviceInfo.serviceName, resolvingNames.size + endpoints.size)) return
            if (serviceInfo.serviceName in endpoints.keys || !resolvingNames.add(serviceInfo.serviceName)) return
            synchronized(resolutionLock) { pendingResolution.add(serviceInfo) }
            resolveNext()
        }
        override fun onServiceLost(serviceInfo: NsdServiceInfo) {
            resolvingNames.remove(serviceInfo.serviceName)
            if (endpoints.remove(serviceInfo.serviceName) != null) publish()
        }
    }

    /** The legacy resolver may reject overlapping calls. Keep at most one request in flight. */
    @Suppress("DEPRECATION")
    private fun resolveNext() {
        val service = synchronized(resolutionLock) {
            if (!lifetime.isOpen || resolutionInFlight) return
            while (pendingResolution.firstOrNull()?.serviceName?.let { it !in resolvingNames } == true)
                pendingResolution.removeFirst()
            val next = pendingResolution.removeFirstOrNull() ?: return
            resolutionInFlight = true
            next
        }
        fun complete() {
            resolvingNames.remove(service.serviceName)
            synchronized(resolutionLock) { resolutionInFlight = false }
            resolveNext()
        }
        try {
            manager.resolveService(service, object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) { complete() }
                override fun onServiceResolved(info: NsdServiceInfo) {
                    try {
                        if (!lifetime.isOpen || info.serviceName != service.serviceName || info.serviceName !in resolvingNames) return
                        val address = info.host as? Inet4Address ?: return
                        if (!NearbyDiscoveryPolicy.isReiVexAdvertisement(
                                info.serviceName, info.serviceType, info.port, address, localAddress,
                                prefixLength, info.attributes["app"], info.attributes["v"], info.attributes["tls"],
                            )) return
                        if (address == localAddress && info.port == localPort) return
                        endpoints[info.serviceName] = NearbyDiscoveredEndpoint(info.serviceName, address, info.port)
                        publish()
                    } finally { complete() }
                }
            })
        } catch (_: RuntimeException) { complete() }
    }

    private fun publish() {
        if (lifetime.isOpen) onEndpointsChanged(endpoints.values.sortedBy { it.serviceName })
    }

    private fun stopDiscovery() {
        if (discoveryStarted.compareAndSet(true, false)) {
            runCatching { manager.stopServiceDiscovery(discoveryListener) }
        }
        resolvingNames.clear()
        synchronized(resolutionLock) { pendingResolution.clear() }
        endpoints.clear()
        publish()
    }

    private fun unregisterAdvertisement() {
        if (registrationStarted.compareAndSet(true, false)) {
            runCatching { manager.unregisterService(registrationListener) }
        }
    }

    override fun close() {
        if (!lifetime.close()) return
        stopDiscovery()
        unregisterAdvertisement()
        runCatching { multicastLock?.release() }
        endpoints.clear()
        resolvingNames.clear()
        onEndpointsChanged(emptyList())
    }

    companion object {
        private const val SERVICE_TYPE = "_reivex._tcp"
        private const val SERVICE_NAME = "ReiVex Nearby"
        private val directExecutor = Executor { command -> command.run() }

        fun start(
            context: Context,
            network: Network,
            localAddress: Inet4Address,
            prefixLength: Int,
            localPort: Int?,
            onEndpointsChanged: (List<NearbyDiscoveredEndpoint>) -> Unit,
            onError: (String) -> Unit,
        ): NearbyNsdSession {
            require(NearbySecurityPolicy.isPrivateLanAddress(localAddress))
            require(prefixLength in 1..32)
            require(localPort == null || localPort in 1..65535)
            val manager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
                ?: error("A descoberta de serviços não está disponível neste dispositivo.")
            val session = NearbyNsdSession(
                context.applicationContext, manager, network, localAddress, prefixLength,
                localPort, onEndpointsChanged, onError,
            )
            try {
                if (localPort != null) {
                    val service = NsdServiceInfo().apply {
                        serviceName = SERVICE_NAME
                        serviceType = SERVICE_TYPE
                        port = localPort
                        setAttribute("app", "reivex")
                        setAttribute("v", "1")
                        setAttribute("tls", "1")
                        if (supportsNetworkScopedApi()) setNetwork(network)
                    }
                    manager.registerService(service, NsdManager.PROTOCOL_DNS_SD, session.registrationListener)
                }
                if (supportsNetworkScopedApi()) {
                    manager.discoverServices(
                        SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, network, directExecutor,
                        session.discoveryListener,
                    )
                } else {
                    // The legacy overload scans the system's connected local networks. Resolution
                    // is still restricted below to the active host's private IPv4 subnetwork.
                    manager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, session.discoveryListener)
                }
                return session
            } catch (error: Throwable) {
                session.close()
                throw error
            }
        }

        private fun acquireLegacyMulticastLock(context: Context): WifiManager.MulticastLock? {
            if (!requiresExplicitMulticastLock()) return null
            check(context.checkSelfPermission(Manifest.permission.CHANGE_WIFI_MULTICAST_STATE) ==
                PackageManager.PERMISSION_GRANTED) {
                "O manifesto precisa permitir multicast para a descoberta nesta versão do Android."
            }
            val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                ?: error("O Wi‑Fi não está disponível para descoberta local.")
            return wifi.createMulticastLock("ReiVex-nearby-discovery").also {
                it.setReferenceCounted(false)
                it.acquire()
            }
        }

        internal fun supportsNetworkScopedApi(
            sdkInt: Int = Build.VERSION.SDK_INT,
            tExtension: Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                SdkExtensions.getExtensionVersion(Build.VERSION_CODES.TIRAMISU)
            } else {
                0
            },
        ): Boolean = sdkInt >= Build.VERSION_CODES.TIRAMISU && tExtension >= 3

        internal fun requiresExplicitMulticastLock(
            sdkInt: Int = Build.VERSION.SDK_INT,
            tExtension: Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                SdkExtensions.getExtensionVersion(Build.VERSION_CODES.TIRAMISU)
            } else {
                0
            },
        ): Boolean = sdkInt < Build.VERSION_CODES.TIRAMISU || tExtension < 7
    }
}

/** Shared gate used by asynchronous NSD callbacks so callbacks racing with close are discarded. */
internal class NearbyDiscoveryLifetime {
    private val closed = AtomicBoolean(false)
    val isOpen: Boolean get() = !closed.get()
    fun close(): Boolean = closed.compareAndSet(false, true)
}

internal object NearbyDiscoveryPolicy {
    const val MAX_DISCOVERED = 32
    private const val SERVICE_TYPE = "_reivex._tcp"
    private const val SERVICE_PREFIX = "ReiVex Nearby"

    fun mayResolve(serviceName: String, resolvingCount: Int): Boolean =
        serviceName.startsWith(SERVICE_PREFIX) && serviceName.length <= 64 &&
            resolvingCount < MAX_DISCOVERED

    fun isReiVexAdvertisement(
        serviceName: String,
        serviceType: String,
        port: Int,
        candidate: Inet4Address,
        local: Inet4Address,
        prefixLength: Int,
        app: ByteArray?,
        version: ByteArray?,
        tls: ByteArray?,
    ): Boolean {
        fun ascii(bytes: ByteArray?): String? {
            if (bytes == null || bytes.size > 16 ||
                bytes.any { (it.toInt() and 0xff) !in 0x20..0x7e }) return null
            return String(bytes, StandardCharsets.US_ASCII)
        }
        return mayResolve(serviceName, 0) &&
            serviceType.trimEnd('.') == SERVICE_TYPE &&
            port in 1..65535 &&
            NearbySecurityPolicy.isPrivateLanAddress(candidate) &&
            NearbySecurityPolicy.isSameIpv4Subnet(local, candidate, prefixLength) &&
            ascii(app) == "reivex" && ascii(version) == "1" && ascii(tls) == "1"
    }
}
