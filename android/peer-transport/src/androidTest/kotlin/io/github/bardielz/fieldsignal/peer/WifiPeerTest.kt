package io.github.bardielz.fieldsignal.peer

import androidx.test.platform.app.InstrumentationRegistry
import java.io.*
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class WifiPeerTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    // Authenticated discovery is supplied by the caller. The tunnel itself must use the Wi-Fi interface.
    private fun exchange(preferWifi: Boolean, permitted: Boolean, routeHints: Boolean = true) {
        val worker = Executors.newSingleThreadExecutor()
        try {
            ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { control ->
                val remote = worker.submit<Boolean> {
                    Socket(control.inetAddress, control.localPort).use { c ->
                        c.soTimeout = 15_000
                        val peer = WifiPeer.join(context, DataInputStream(c.inputStream), DataOutputStream(c.outputStream), permitted, routeHints)
                        peer.use {
                            val received = DataInputStream(it?.input() ?: c.inputStream).readInt()
                            DataOutputStream(it?.output() ?: c.outputStream).writeInt(received + 1)
                        }
                        peer != null
                    }
                }
                control.accept().use { c ->
                    c.soTimeout = 15_000
                    val peer = WifiPeer.host(context, DataInputStream(c.inputStream), DataOutputStream(c.outputStream), preferWifi, routeHints)
                    peer.use {
                        DataOutputStream(it?.output() ?: c.outputStream).writeInt(41)
                        assertEquals(42, DataInputStream(it?.input() ?: c.inputStream).readInt())
                    }
                    assertEquals(preferWifi && permitted, peer != null)
                    assertEquals(peer != null, remote.get(15, TimeUnit.SECONDS))
                }
            }
        } finally { worker.shutdownNow() }
    }
    @Test fun wlanTunnelWithPinnedCertificate() = exchange(true, true)
    @Test fun smallTransferKeepsOriginalStream() = exchange(false, true)
    @Test fun busyPeerKeepsOriginalStream() = exchange(true, false)
    @Test fun legacyWlanTunnel() = exchange(true, true, routeHints = false)

    @Test fun hotspotIsPreferredOverUnrelatedDefaultWifi() {
        fun subnet(ip: String, prefix: Int) = WifiPeer.Subnet(InetAddress.getByName(ip), prefix)
        val guest = subnet("10.219.145.38", 24)
        val hotspot = subnet("10.219.145.197", 24)
        val upstream = subnet("172.20.8.236", 20)
        val expected = listOf(hotspot.address)
        assertEquals(expected, WifiPeer.listenAddresses(guest, listOf(upstream, hotspot), hotspot.address))
        assertEquals(expected, WifiPeer.listenAddresses(guest, listOf(upstream), hotspot.address))
        assertEquals(expected, WifiPeer.listenAddresses(guest, listOf(upstream, hotspot), null))
        assertTrue(WifiPeer.listenAddresses(guest, listOf(upstream), upstream.address).isEmpty())
        assertTrue(WifiPeer.listenAddresses(guest, listOf(subnet("10.219.145.197", 26)), null).isEmpty())
    }
}
