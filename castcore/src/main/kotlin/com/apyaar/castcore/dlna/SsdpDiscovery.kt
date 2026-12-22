package com.apyaar.castcore.dlna

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.SystemClock
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketAddress
import java.net.SocketTimeoutException

/** One answer to the search, with the address of whoever sent it. */
data class SsdpHit(val response: SsdpResponse, val senderIp: String)

/**
 * Finds TVs on the local network by multicasting an SSDP search and listening for
 * answers. Blocking: call it from a background thread.
 */
class SsdpDiscovery(context: Context, private val network: Network?) {

    private val appContext = context.applicationContext

    /**
     * Searches for [durationMs], calling [onHit] for every answer. Stops early when
     * [keepGoing] returns false. Throws IOException if the network cannot be used.
     */
    fun search(
        durationMs: Long,
        keepGoing: () -> Boolean,
        targets: List<String> = DEFAULT_TARGETS,
        onHit: (SsdpHit) -> Unit,
    ) {
        val wifi = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        // Many phones ignore multicast answers unless this lock is held.
        val lock = wifi?.createMulticastLock("apyaar-ssdp")?.apply {
            setReferenceCounted(false)
            acquire()
        }
        var socket: DatagramSocket? = null
        try {
            socket = DatagramSocket(null as SocketAddress?).apply {
                reuseAddress = true
                network?.bindSocket(this)
                bind(InetSocketAddress(0))
                soTimeout = RECEIVE_TIMEOUT_MS
            }
            val target = InetSocketAddress(InetAddress.getByName(MULTICAST_ADDRESS), SSDP_PORT)
            val messages = targets.map { SsdpParser.searchMessage(it).toByteArray(Charsets.US_ASCII) }
            val buffer = ByteArray(BUFFER_BYTES)
            val deadline = SystemClock.elapsedRealtime() + durationMs
            var sends = 0
            var lastSend = 0L

            while (keepGoing() && SystemClock.elapsedRealtime() < deadline) {
                val now = SystemClock.elapsedRealtime()
                if (sends < MAX_SENDS && now - lastSend >= RESEND_EVERY_MS) {
                    for (m in messages) socket.send(DatagramPacket(m, m.size, target))
                    sends++
                    lastSend = now
                }
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                } catch (e: SocketTimeoutException) {
                    continue
                }
                val ip = packet.address?.hostAddress ?: continue
                val text = String(packet.data, 0, packet.length, Charsets.UTF_8)
                SsdpParser.parseResponse(text)?.let { onHit(SsdpHit(it, ip)) }
            }
        } finally {
            socket?.close()
            if (lock?.isHeld == true) lock.release()
        }
    }

    companion object {
        private const val MULTICAST_ADDRESS = "239.255.255.250"
        private const val SSDP_PORT = 1900
        private const val RECEIVE_TIMEOUT_MS = 400
        private const val RESEND_EVERY_MS = 1_000L
        private const val MAX_SENDS = 3
        private const val BUFFER_BYTES = 4096

        /** Samsung and most other TVs answer the first; some only answer one of the others. */
        val DEFAULT_TARGETS = listOf(
            "urn:schemas-upnp-org:device:MediaRenderer:1",
            "urn:schemas-upnp-org:service:AVTransport:1",
            "upnp:rootdevice",
        )

        /** Everything on the network that speaks UPnP; used by the "Check network" report. */
        val ALL_TARGETS = listOf("ssdp:all")

        /** The Wi-Fi network, so searches and commands go over Wi-Fi even if mobile data is on. */
        @Suppress("DEPRECATION")
        fun findWifiNetwork(context: Context): Network? {
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return null
            return cm.allNetworks.firstOrNull { n ->
                cm.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            }
        }
    }
}
