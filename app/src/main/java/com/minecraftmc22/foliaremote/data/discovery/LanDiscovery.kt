package com.minecraftmc22.foliaremote.data.discovery

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException

/** 局域网里搜到的一台电脑（电脑端模组的发现模块回的 announce）。 */
data class DiscoveredComputer(
    val name: String,
    val host: String,
    val port: Int,
    val version: String = "",
    val devices: Int = 0,
)

/**
 * 局域网自动发现：往广播地址发一条 UDP 探测，等电脑端回 announce。
 *
 * 为什么不用 mDNS：电脑端是纯 Node 的模组，没有现成的 mDNS 实现（要引第三方包），
 * 而 UDP 广播两边都是标准库就能做。协议也简单到只有两种包：
 *
 *   手机 → `{"folia":"remote.discover","v":1}`（发到 255.255.255.255 与各网卡的子网广播地址）
 *   电脑 → `{"folia":"remote.announce","v":1,"name":…,"host":…,"port":…,"version":…,"devices":…}`
 *
 * 发现只解决「在哪儿」，配对仍然要电脑上那张 6 位码——广播本身不携带任何凭据。
 * 全程不发任何设备信息，只收；收不到的常见原因是电脑端防火墙拦了 UDP 47823。
 */
object LanDiscovery {
    const val PORT = 47823
    private const val TAG = "LanDiscovery"
    private const val PROBE = """{"folia":"remote.discover","v":1}"""
    /** 首包之外每 400ms 补发一次：UDP 丢包很常见，手机端的等待窗口只有两秒多。 */
    private const val RESEND_MS = 400L

    suspend fun scan(timeoutMs: Long = 2500): List<DiscoveredComputer> = withContext(Dispatchers.IO) {
        // 用 host 做键去重：同一台电脑可能在多张网卡上各回一条（有线 + 无线）。
        val found = LinkedHashMap<String, DiscoveredComputer>()
        var socket: DatagramSocket? = null
        try {
            socket = DatagramSocket().apply {
                broadcast = true
                soTimeout = 200
            }
            val probe = PROBE.toByteArray(Charsets.UTF_8)
            val targets = broadcastTargets()
            val buffer = ByteArray(2048)
            val deadline = System.currentTimeMillis() + timeoutMs
            var lastSentAt = 0L
            while (System.currentTimeMillis() < deadline) {
                val now = System.currentTimeMillis()
                if (now - lastSentAt >= RESEND_MS) {
                    lastSentAt = now
                    for (address in targets) {
                        try {
                            socket.send(DatagramPacket(probe, probe.size, address, PORT))
                        } catch (e: Exception) {
                            // 某张网卡不可达很正常（虚拟网卡、已断开的 Wi-Fi），继续发别的。
                            Log.d(TAG, "probe to $address failed: ${e.message}")
                        }
                    }
                }
                try {
                    val packet = DatagramPacket(buffer, buffer.size)
                    socket.receive(packet)
                    val text = String(packet.data, 0, packet.length, Charsets.UTF_8)
                    parseAnnounce(text, packet.address?.hostAddress.orEmpty())?.let { computer ->
                        found[computer.host] = computer
                    }
                } catch (_: SocketTimeoutException) {
                    // 200ms 一个窗口，用来让 while 条件有机会判断是否到点了。
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "LAN discovery failed", e)
        } finally {
            try {
                socket?.close()
            } catch (_: Exception) {
                // 已经关了
            }
        }
        found.values.toList()
    }

    private fun parseAnnounce(text: String, sender: String): DiscoveredComputer? = try {
        val json = JSONObject(text)
        if (json.optString("folia") != "remote.announce") {
            null
        } else {
            // host 一般就是回应方自己报的局域网地址；没报就用包的来源地址兜底。
            val host = json.optString("host").ifBlank { sender }
            val port = json.optInt("port", 0)
            if (host.isBlank() || port !in 1..65535) {
                null
            } else {
                DiscoveredComputer(
                    name = json.optString("name").ifBlank { host },
                    host = host,
                    port = port,
                    version = json.optString("version"),
                    devices = json.optInt("devices", 0),
                )
            }
        }
    } catch (e: Exception) {
        Log.d(TAG, "ignoring non-announce packet: ${e.message}")
        null
    }

    /** 255.255.255.255 + 每张网卡自己的子网广播地址（有些路由器会拦受限广播）。 */
    private fun broadcastTargets(): List<InetAddress> {
        val targets = LinkedHashSet<InetAddress>()
        try {
            targets.add(InetAddress.getByName("255.255.255.255"))
        } catch (e: Exception) {
            Log.d(TAG, "no limited broadcast: ${e.message}")
        }
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return targets.toList()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addresses = try {
                    iface.interfaceAddresses
                } catch (e: Exception) {
                    Log.d(TAG, "cannot read ${iface.name}: ${e.message}")
                    continue
                }
                for (item in addresses) {
                    // broadcast 为空的是点对点网卡（VPN），没有广播地址可用。
                    item.broadcast?.let { targets.add(it) }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "cannot enumerate network interfaces", e)
        }
        return targets.toList()
    }
}
