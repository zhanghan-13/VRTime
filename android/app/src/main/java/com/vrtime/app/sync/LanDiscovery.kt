package com.vrtime.app.sync

import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * Zero-config UDP LAN discovery client.
 * Broadcasts `VRTIME_DISCOVER_V1` on UDP port 8788 across the home Wi-Fi / Hotspot LAN
 * so wireless VR headsets (Meta Quest / PICO) automatically find the user's PC VRTime
 * server without typing any IP address or plugging in a USB cable.
 */
object LanDiscovery {
    private const val DISCOVERY_MAGIC = "VRTIME_DISCOVER_V1"
    const val DEFAULT_DISCOVERY_PORT = 8788

    fun discoverServerUrl(
        discoveryPort: Int = DEFAULT_DISCOVERY_PORT,
        timeoutMs: Int = 900
    ): String? {
        var socket: DatagramSocket? = null
        return try {
            socket = DatagramSocket().apply {
                broadcast = true
                soTimeout = timeoutMs
            }
            val probe = DISCOVERY_MAGIC.toByteArray(Charsets.UTF_8)

            // Collect both global broadcast and per-interface directed subnet broadcasts
            // (Android Wi-Fi stacks sometimes require subnet broadcast like 192.168.1.255).
            val targets = linkedSetOf<InetAddress>()
            runCatching { targets += InetAddress.getByName("255.255.255.255") }
            runCatching {
                val ifaces = NetworkInterface.getNetworkInterfaces()
                while (ifaces != null && ifaces.hasMoreElements()) {
                    val iface = ifaces.nextElement()
                    if (!iface.isUp || iface.isLoopback) continue
                    for (ia in iface.interfaceAddresses) {
                        val bcast = ia.broadcast
                        if (bcast is Inet4Address) {
                            targets += bcast
                        }
                    }
                }
            }

            for (target in targets) {
                runCatching {
                    socket.send(DatagramPacket(probe, probe.size, target, discoveryPort))
                }
            }

            val buf = ByteArray(512)
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                val remaining = (deadline - System.currentTimeMillis()).toInt().coerceAtLeast(50)
                socket.soTimeout = remaining
                val reply = DatagramPacket(buf, buf.size)
                socket.receive(reply)
                val text = String(reply.data, 0, reply.length, Charsets.UTF_8).trim()
                val json = runCatching { JSONObject(text) }.getOrNull() ?: continue
                if (json.optString("app") != "VRTime") continue
                val httpPort = json.optInt("port", 8787)
                val hostIp = reply.address?.hostAddress?.trim().orEmpty()
                if (hostIp.isNotEmpty() && httpPort in 1..65535) {
                    return "http://$hostIp:$httpPort"
                }
            }
            null
        } catch (_: Exception) {
            null
        } finally {
            runCatching { socket?.close() }
        }
    }
}
