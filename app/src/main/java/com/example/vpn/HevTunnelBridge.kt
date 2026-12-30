package com.example.vpn

import android.content.Context
import android.os.ParcelFileDescriptor
import hev.htproxy.TProxyService
import java.io.File

/**
 * Native C TUN-to-SOCKS5 wrapper backed by `heiher/hev-socks5-tunnel` v2.21.0
 * (lwIP TCP stack + epoll event loop + SOCKS5 pipeline + Fake-IP mapdns).
 */
object HevTunnelBridge {

    const val TUN_IPV4 = "198.18.0.1"
    const val TUN_IPV6 = "fd00:10:10::2"
    const val MAPDNS_IPV4 = "198.18.0.2"

    fun buildConfigYaml(
        socksPort: Int,
        mtu: Int,
        ipv4: String = TUN_IPV4,
        ipv6: String = TUN_IPV6,
        udpMode: String = "tcp",
        pipeline: Boolean = true,
    ): String {
        val safeMtu = mtu.coerceIn(1280, 1500)
        return """
            tunnel:
              name: tun0
              mtu: $safeMtu
              multi-queue: false
              ipv4: $ipv4
              ipv6: '$ipv6'
              icmp: 'off'
            socks5:
              port: $socksPort
              address: 127.0.0.1
              udp: '$udpMode'
              pipeline: $pipeline
            mapdns:
              address: $MAPDNS_IPV4
              port: 53
              network: 100.64.0.0
              netmask: 255.192.0.0
              cache-size: 8192
            misc:
              tcp-buffer-size: 131072
              connect-timeout: 10000
              tcp-read-write-timeout: 180000
              max-session-count: 768
              log-level: warn
        """.trimIndent() + "\n"
    }

    fun start(
        context: Context,
        tunFd: ParcelFileDescriptor,
        socksPort: Int,
        mtu: Int,
        udpMode: String = "tcp",
        pipeline: Boolean = true,
    ): Boolean {
        return try {
            if (TProxyService.TProxyIsRunning()) {
                TProxyService.TProxyStopService()
            }
            val configFile = File(context.filesDir, "hev_tun.yml")
            configFile.writeText(
                buildConfigYaml(
                    socksPort = socksPort,
                    mtu = mtu,
                    udpMode = udpMode,
                    pipeline = pipeline,
                ),
            )
            TProxyService.TProxyStartService(configFile.absolutePath, tunFd.fd)
        } catch (_: Throwable) {
            false
        }
    }

    fun stop() {
        runCatching {
            if (TProxyService.TProxyIsRunning()) {
                TProxyService.TProxyStopService()
            }
        }
    }

    fun isRunning(): Boolean = try {
        TProxyService.TProxyIsRunning()
    } catch (_: Throwable) {
        false
    }
}
