package com.reivex.browser.torrent

import com.frostwire.jlibtorrent.AlertListener
import com.frostwire.jlibtorrent.alerts.Alert
import com.frostwire.jlibtorrent.alerts.AlertType
import com.frostwire.jlibtorrent.alerts.DhtGetPeersReplyAlert
import com.frostwire.jlibtorrent.alerts.DhtReplyAlert
import com.frostwire.jlibtorrent.alerts.ListenFailedAlert
import com.frostwire.jlibtorrent.alerts.ListenSucceededAlert
import com.frostwire.jlibtorrent.alerts.SocketType
import com.frostwire.jlibtorrent.alerts.TrackerAlert
import com.frostwire.jlibtorrent.alerts.TrackerReplyAlert

/** Observes only the single-handle isolated preview; never reads alert.message(). */
internal class TorrentMetadataAlerts(
    private val diagnostic: TorrentMetadataLatency,
    private val wakeup: TorrentMetadataWakeup,
) : AlertListener {
    override fun types(): IntArray = arrayOf(
        AlertType.SESSION_ERROR, AlertType.LISTEN_SUCCEEDED, AlertType.LISTEN_FAILED,
        AlertType.DHT_BOOTSTRAP, AlertType.DHT_ERROR, AlertType.DHT_OUTGOING_GET_PEERS,
        AlertType.DHT_REPLY, AlertType.DHT_GET_PEERS_REPLY,
        AlertType.TRACKER_ANNOUNCE, AlertType.TRACKER_REPLY, AlertType.TRACKER_ERROR, AlertType.PEER_CONNECT,
        AlertType.METADATA_RECEIVED, AlertType.METADATA_FAILED,
    ).map { it.swig() }.toIntArray()

    override fun alert(alert: Alert<*>) {
        // Diagnostics must not break the native alert-dispatch loop.
        try {
            when (alert.type()) {
                AlertType.SESSION_ERROR -> observe(TorrentMetadataSignal.SESSION_ERROR)
                AlertType.LISTEN_SUCCEEDED -> {
                    val a = alert as ListenSucceededAlert
                    if (a.socketType() == SocketType.UTP) {
                        val address = a.address()
                        val signal = when {
                            address.isV4 -> TorrentMetadataSignal.UDP_V4_BOUND
                            address.isV6 -> TorrentMetadataSignal.UDP_V6_BOUND
                            else -> TorrentMetadataSignal.UDP_OTHER_BOUND
                        }
                        observe(signal)
                    } else if (a.socketType() == SocketType.TCP) observe(TorrentMetadataSignal.TCP_BOUND)
                }
                AlertType.LISTEN_FAILED -> {
                    val a = alert as ListenFailedAlert
                    if (a.socketType() == SocketType.UTP) {
                        val address = a.address()
                        val signal = when {
                            address.isV4 -> TorrentMetadataSignal.UDP_V4_BIND_FAILED
                            address.isV6 -> TorrentMetadataSignal.UDP_V6_BIND_FAILED
                            else -> TorrentMetadataSignal.UDP_OTHER_BIND_FAILED
                        }
                        observe(signal)
                    } else if (a.socketType() == SocketType.TCP) observe(TorrentMetadataSignal.TCP_BIND_FAILED)
                }
                AlertType.DHT_BOOTSTRAP -> observe(TorrentMetadataSignal.DHT_BOOTSTRAPPED)
                AlertType.DHT_ERROR -> observe(TorrentMetadataSignal.DHT_ERROR)
                AlertType.DHT_OUTGOING_GET_PEERS -> observe(TorrentMetadataSignal.DHT_QUERY)
                AlertType.DHT_REPLY -> observeDhtPeers((alert as DhtReplyAlert).numPeers())
                AlertType.DHT_GET_PEERS_REPLY -> observeDhtPeers((alert as DhtGetPeersReplyAlert).numPeers())
                AlertType.TRACKER_ANNOUNCE, AlertType.TRACKER_REPLY, AlertType.TRACKER_ERROR -> {
                    val scheme = (alert as TrackerAlert<*>).trackerUrl().substringBefore(':')
                    val status = alert.type()
                    observe(when {
                        scheme.equals("udp", ignoreCase = true) -> when (status) {
                            AlertType.TRACKER_REPLY -> TorrentMetadataSignal.UDP_TRACKER_REPLY
                            AlertType.TRACKER_ANNOUNCE -> TorrentMetadataSignal.UDP_TRACKER_ANNOUNCE
                            else -> TorrentMetadataSignal.UDP_TRACKER_ERROR
                        }
                        scheme.equals("http", ignoreCase = true) || scheme.equals("https", ignoreCase = true) -> when (status) {
                            AlertType.TRACKER_REPLY -> TorrentMetadataSignal.HTTP_TRACKER_REPLY
                            AlertType.TRACKER_ANNOUNCE -> TorrentMetadataSignal.HTTP_TRACKER_ANNOUNCE
                            else -> TorrentMetadataSignal.HTTP_TRACKER_ERROR
                        }
                        else -> when (status) {
                            AlertType.TRACKER_REPLY -> TorrentMetadataSignal.OTHER_TRACKER_REPLY
                            AlertType.TRACKER_ANNOUNCE -> TorrentMetadataSignal.OTHER_TRACKER_ANNOUNCE
                            else -> TorrentMetadataSignal.OTHER_TRACKER_ERROR
                        }
                    })
                    if (alert is TrackerReplyAlert && alert.numPeers() > 0) observe(TorrentMetadataSignal.TRACKER_PEERS)
                }
                AlertType.PEER_CONNECT -> diagnostic.observeConnectedPeers(1)
                AlertType.METADATA_RECEIVED -> {
                    diagnostic.metadataReceived()
                    wakeup.notifyReceived()
                }
                AlertType.METADATA_FAILED -> observe(TorrentMetadataSignal.METADATA_REJECTED)
                else -> Unit
            }
        } catch (_: RuntimeException) {
            // Missing evidence is never interpreted as a native failure by itself.
        } catch (_: LinkageError) {
            observe(TorrentMetadataSignal.JNI_ERROR)
        }
    }

    private fun observeDhtPeers(count: Int) = observe(
        if (count > 0) TorrentMetadataSignal.DHT_PEERS else TorrentMetadataSignal.DHT_EMPTY_REPLY,
    )

    private fun observe(signal: TorrentMetadataSignal) = diagnostic.observe(signal)
}
