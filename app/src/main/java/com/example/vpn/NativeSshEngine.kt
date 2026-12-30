package com.example.vpn

import android.content.Context
import com.example.data.ProtocolMode
import com.example.data.ServerNode
import com.example.data.VpnSettings
import com.imad.library.ImadServerEntry
import com.imad.library.ImadSshTunnelEngine
import java.net.Socket

/**
 * PulseVPN adapter wrapping [ImadSshTunnelEngine] from `:imadlibrary`
 * (standalone pure-Java multi-tunnel SSH engine).
 */
class NativeSshEngine(
    context: Context,
    protectSocket: (Socket) -> Boolean,
    enableHttpProxy: Boolean,
    enableBufferbloatGuard: Boolean = true,
    enableHedgedConnect: Boolean = true,
    enableSshBannerSplit: Boolean = true,
    enableTcpQuickAck: Boolean = true,
    enableParallelStartRace: Boolean = true,
    dscpTos: Int = com.imad.library.ImadSocketTuner.DSCP_CS0,
    overrideDialHost: String = "",
    overrideDialPort: Int = 0,
    enableSmartMultiHop: Boolean = false,
    relayExitRegion: String = "",
    onRouteLabelChanged: (String) -> Unit = {},
    onSocksPortReady: (Int) -> Unit,
    onHttpPortReady: (Int) -> Unit,
    onConnectedNode: (ServerNode, Long) -> Unit,
    onActiveTunnelCountChanged: (Int) -> Unit,
    onFailoverEvent: () -> Unit,
    onBytesTransferred: (sent: Long, received: Long) -> Unit,
    onLog: (tag: String, message: String, isError: Boolean) -> Unit,
    onDisconnected: (reason: String) -> Unit,
) {
    @Volatile
    private var sourceNodesByIp: Map<String, ServerNode> = emptyMap()

    private val delegate = ImadSshTunnelEngine(
        context = context,
        protectSocket = protectSocket,
        enableHttpProxy = enableHttpProxy,
        enableBufferbloatGuard = enableBufferbloatGuard,
        enableHedgedConnect = enableHedgedConnect,
        enableSshBannerSplit = enableSshBannerSplit,
        enableTcpQuickAck = enableTcpQuickAck,
        enableParallelStartRace = enableParallelStartRace,
        dscpTos = dscpTos,
        overrideDialHost = overrideDialHost,
        overrideDialPort = overrideDialPort,
        enableSmartMultiHop = enableSmartMultiHop,
        relayExitRegion = relayExitRegion,
        onRouteLabelChanged = onRouteLabelChanged,
        onSocksPortReady = onSocksPortReady,
        onHttpPortReady = onHttpPortReady,
        onConnectedNode = { entry, ms ->
            val mapped = sourceNodesByIp[entry.ip] ?: ServerNode(
                id = entry.id,
                ip = entry.ip,
                region = entry.region,
                sshPort = entry.sshPort,
                osshPort = 0,
                tlsPort = 0,
                quicPort = 0,
                meekPort = 0,
                shadowsocksPort = 0,
                capabilities = listOf("IMAD-SSH"),
                sshOpen = entry.sshOpen,
                osshOpen = false,
                tlsOpen = false,
                meekOpen = false,
                online = entry.online,
                latencyMs = entry.latencyMs,
                sshBanner = entry.sshBanner,
                hasUsernameBug = false,
                entryIndex = entry.entryIndex,
                probed = entry.probed,
            )
            onConnectedNode(mapped, ms)
        },
        onActiveTunnelCountChanged = onActiveTunnelCountChanged,
        onFailoverEvent = onFailoverEvent,
        onBytesTransferred = onBytesTransferred,
        onLog = onLog,
        onDisconnected = onDisconnected,
    )

    val listeningPort: Int
        get() = delegate.listeningSocksPort

    val listeningHttpPort: Int
        get() = delegate.listeningHttpPort

    fun start(candidates: List<ServerNode>, settings: VpnSettings, poolSizeOverride: Int? = null) {
        sourceNodesByIp = candidates.associateBy { it.ip }
        val pinnedIp = if (settings.pinnedServerId.isNotBlank()) {
            candidates.firstOrNull { it.id == settings.pinnedServerId }?.ip.orEmpty()
        } else {
            ""
        }
        val mapped = candidates.mapNotNull { node ->
            if (!node.sshOpen || node.sshPort <= 0 || node.hasUsernameBug) return@mapNotNull null
            ImadServerEntry(
                id = node.id,
                ip = node.ip,
                region = node.region,
                sshPort = node.sshPort,
                sshUsername = "",
                sshPassword = "",
                sshHostKey = "",
                sshOpen = node.sshOpen,
                online = node.online,
                latencyMs = node.latencyMs,
                sshBanner = node.sshBanner,
                entryIndex = node.entryIndex,
                probed = node.probed,
            )
        }
        val effectivePoolSize = poolSizeOverride ?: when (settings.protocolMode) {
            ProtocolMode.IMAD_SINGLE -> 1
            ProtocolMode.IMAD_MAX_POOL -> maxOf(settings.tunnelPoolSize, 6)
            else -> settings.tunnelPoolSize
        }
        delegate.start(
            preRankedCandidates = mapped,
            regionFilter = settings.selectedRegion,
            pinnedIp = pinnedIp,
            tunnelPoolSize = effectivePoolSize,
        )
    }

    fun triggerPoolFailover() {
        delegate.triggerPoolFailover()
    }

    fun notifyNetworkChanged() {
        delegate.notifyNetworkChanged()
    }

    fun scalePoolTo(target: Int) {
        delegate.scalePoolTo(target)
    }

    fun stop() {
        delegate.stop()
    }
}
