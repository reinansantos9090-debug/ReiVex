package com.reivex.browser.nearby

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.LinkProperties
import java.io.Closeable
import java.net.Inet4Address
import java.util.concurrent.atomic.AtomicBoolean

internal data class NearbyWifiChoice(
    val network: Network,
    val address: Inet4Address,
    val prefixLength: Int,
    val key: String = "${network.networkHandle}@${address.hostAddress}/$prefixLength",
    val label: String = "Wi‑Fi · ${address.hostAddress}/$prefixLength",
)

internal object NearbyWifiNetworks {
    fun current(context: Context): List<NearbyWifiChoice> {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        return manager.allNetworks.flatMap { network ->
            val capabilities = manager.getNetworkCapabilities(network) ?: return@flatMap emptyList()
            if (!capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return@flatMap emptyList()
            val properties = manager.getLinkProperties(network) ?: return@flatMap emptyList()
            properties.linkAddresses.mapNotNull { link ->
                val address = link.address as? Inet4Address ?: return@mapNotNull null
                if (!NearbySecurityPolicy.isPrivateLanAddress(address)) return@mapNotNull null
                NearbyWifiChoice(network, address, link.prefixLength)
            }
        }.distinctBy { it.key }
    }
}

/** Binds the TLS-wrapped transfer listener to the chosen private Wi‑Fi address and closes it when that link changes. */
internal class NearbyNetworkHost private constructor(
    private val connectivity: ConnectivityManager,
    private val choice: NearbyWifiChoice,
    val http: NearbyHttpServer,
    private val onStopped: (String) -> Unit,
) : Closeable {
    private val stopped = AtomicBoolean(false)
    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onLost(network: Network) {
            if (network == choice.network) stop("A rede Wi‑Fi selecionada foi desconectada.")
        }

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            if (network == choice.network && !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                stop("A conexão deixou de ser Wi‑Fi.")
            }
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            if (network == choice.network && linkProperties.linkAddresses.none { it.address == choice.address && it.prefixLength == choice.prefixLength }) {
                stop("O endereço da rede Wi‑Fi mudou.")
            }
        }
    }

    val baseUrl: String get() = http.baseUrl
    val hostHeader: String get() = http.hostHeader
    val fingerprint: String get() = http.fingerprint
    val certificatePem: String get() = http.certificatePem
    val pairingToken: String get() = http.pairingToken
    val pairingUrl: String get() = "${http.baseUrl}#fp=${http.fingerprint}&pair=${http.pairingToken}"
    val pairingCode: String get() = http.pairingCode
    val isRunning: Boolean get() = !stopped.get() && http.isRunning
    fun sessions(): List<NearbyDeviceSession> = http.currentSessions()
    fun revoke(sessionId: String): Boolean = http.revoke(sessionId)
    fun setQueueStatusAllowed(sessionId: String, allowed: Boolean): Boolean = http.setQueueStatusAllowed(sessionId, allowed)
    fun rotatePairingCredentials(): Boolean = http.rotatePairingCredentials()

    init {
        connectivity.registerNetworkCallback(
            NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), callback,
        )
        if (!isChoiceAvailable(connectivity, choice)) stop("A rede Wi‑Fi selecionada não está mais disponível.")
    }

    private fun stop(reason: String) {
        if (!stopped.compareAndSet(false, true)) return
        runCatching { connectivity.unregisterNetworkCallback(callback) }
        http.close()
        onStopped(reason)
    }

    override fun close() {
        if (!stopped.compareAndSet(false, true)) return
        runCatching { connectivity.unregisterNetworkCallback(callback) }
        http.close()
    }

    companion object {
        fun start(
            context: Context,
            choice: NearbyWifiChoice,
            catalog: NearbyShareCatalog,
            store: NearbyTransferStore,
            tlsIdentity: NearbyTlsIdentity,
            onSessionsChanged: (List<NearbyDeviceSession>) -> Unit,
            onTransferChanged: () -> Unit,
            onStopped: (String) -> Unit,
            queueStatusSnapshot: () -> NearbyQueueStatus = { NearbyQueueStatusPolicy.snapshot(emptyList()) },
            textEpoch: Long = store.sessionTextEpoch(),
        ): NearbyNetworkHost {
            val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            require(NearbySecurityPolicy.isPrivateLanAddress(choice.address)) { "Escolha um endereço Wi‑Fi privado." }
            check(isChoiceAvailable(manager, choice)) { "A rede Wi‑Fi selecionada não está disponível." }
            val webPage = context.applicationContext.assets.open("nearby/index.html").use { it.readBytes() }
            require(choice.prefixLength in 1..32) { "Prefixo da rede Wi‑Fi inválido." }
            val server = NearbyHttpServer(choice.address, choice.prefixLength, catalog = catalog, store = store, webPage = webPage,
                tlsIdentity = tlsIdentity,
                onSessionsChanged = onSessionsChanged, onTransferChanged = onTransferChanged,
                queueStatusSnapshot = queueStatusSnapshot, textEpoch = textEpoch)
            return try {
                NearbyNetworkHost(manager, choice, server, onStopped)
            } catch (error: Throwable) {
                server.close()
                throw error
            }
        }

        private fun isChoiceAvailable(connectivity: ConnectivityManager, choice: NearbyWifiChoice): Boolean {
            val capabilities = connectivity.getNetworkCapabilities(choice.network) ?: return false
            if (!capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return false
            val properties = connectivity.getLinkProperties(choice.network) ?: return false
            return properties.linkAddresses.any { it.address == choice.address && it.prefixLength == choice.prefixLength }
        }
    }
}
