package com.example.data

enum class TunnelStatus {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    STOPPING,
    ERROR,
}

enum class ProtocolMode(
    val displayName: String,
    val badge: String,
    val description: String,
) {
    IMAD_TURBO(
        displayName = "Imadlibrary Turbo",
        badge = "TURBO",
        description = "Multi-tunnel Imadlibrary SSH + 2MB window + HTTP Fast-Path",
    ),
    IMAD_SINGLE(
        displayName = "Imadlibrary Single-IP",
        badge = "1xIP",
        description = "Single dedicated SSH tunnel — fixed exit IP for games & logins",
    ),
    IMAD_FAST_PATH(
        displayName = "Imadlibrary Direct HTTP",
        badge = "FAST",
        description = "Zero-overhead HTTP CONNECT fast-path for browsers & benchmarks",
    ),
    IMAD_MAX_POOL(
        displayName = "Imadlibrary Max Pool",
        badge = "6x",
        description = "Up to 6 parallel SSH tunnels with instant automatic failover",
    ),
    WARP_MASQUE(
        displayName = "WARP MASQUE (Lowest Ping)",
        badge = "WARP",
        description = "Cloudflare MASQUE H3/H2 via usque — ~1ms added ping, zero VPS (ARM64)",
    ),
    BYEDPI_DESYNC(
        displayName = "ByeDPI Direct (Zero Overhead)",
        badge = "DPI",
        description = "Local TLS/HTTP DPI split via ciadpi — 0ms added ping, keeps your IP",
    ),
}

enum class WarpTransport(
    val displayName: String,
    val badge: String,
) {
    AUTO("Auto (H3 → H2)", "AUTO"),
    HTTP3("HTTP/3 QUIC", "H3"),
    HTTP2("HTTP/2 TCP", "H2"),
}

enum class ByeDpiStrategy(
    val displayName: String,
    val flags: List<String>,
) {
    BALANCED("SNI + Record Split", listOf("-s1+s", "-r1+s")),
    SNI_SPLIT("Disorder + SNI", listOf("-d1", "-s1+s")),
    DISORDER_OOB("Disorder + OOB", listOf("-d1", "-o1")),
    AUTO_DETECT("Auto Detect", listOf("-A", "torst,redirect,ssl_err,none", "-s1+s", "-r1+s")),
}

enum class SpeedProfile(
    val displayName: String,
    val subtitle: String,
    val latencyLambda: Double,
    val defaultWorkers: Int,
) {
    MAX_THROUGHPUT(
        displayName = "Max Speed",
        subtitle = "Downloads & Uploads",
        latencyLambda = 0.9,
        defaultWorkers = 14,
    ),
    BALANCED(
        displayName = "Balanced",
        subtitle = "Daily Browsing",
        latencyLambda = 0.4,
        defaultWorkers = 8,
    ),
    LOW_LATENCY(
        displayName = "Low Ping",
        subtitle = "Gaming & Calls",
        latencyLambda = 0.1,
        defaultWorkers = 6,
    ),
}

enum class DnsProvider(
    val displayName: String,
    val primaryIp: String,
    val secondaryIp: String,
) {
    CLOUDFLARE("Cloudflare", "1.1.1.1", "1.0.0.1"),
    GOOGLE("Google", "8.8.8.8", "8.8.4.4"),
    QUAD9("Quad9", "9.9.9.9", "149.112.112.112"),
}

data class ServerNode(
    val id: String,
    val ip: String,
    val region: String,
    val sshPort: Int,
    val osshPort: Int,
    val tlsPort: Int,
    val quicPort: Int,
    val meekPort: Int,
    val shadowsocksPort: Int,
    val capabilities: List<String>,
    val sshOpen: Boolean,
    val osshOpen: Boolean,
    val tlsOpen: Boolean,
    val meekOpen: Boolean,
    val online: Boolean,
    val latencyMs: Int,
    val sshBanner: String,
    val hasUsernameBug: Boolean,
    val entryIndex: Int,
    val probed: Boolean = false,
) {
    val supportsQuic: Boolean
        get() = capabilities.any { it.contains("QUIC", ignoreCase = true) } || quicPort > 0
    val supportsTls: Boolean
        get() = capabilities.any { it == "TLS" } || tlsPort > 0
    val supportsShadowsocks: Boolean
        get() = capabilities.any { it == "SHADOWSOCKS" } || shadowsocksPort > 0
    val supportsOssh: Boolean
        get() = capabilities.any { it == "OSSH" } || osshPort > 0
    val supportsMeek: Boolean
        get() = capabilities.any { it.contains("MEEK", ignoreCase = true) } || meekPort > 0
}

data class RegionSummary(
    val code: String,
    val name: String,
    val flag: String,
    val totalCount: Int,
    val onlineCount: Int,
    val cleanOnlineCount: Int,
    val bestLatencyMs: Int,
)

enum class SplitTunnelMode(
    val displayName: String,
    val subtitle: String,
) {
    FULL_DEVICE(
        displayName = "Full Device",
        subtitle = "All apps go through VPN",
    ),
    SELECTED_GAMES_ONLY(
        displayName = "Games Only",
        subtitle = "GearUP-style: only boosted games use tunnel",
    ),
    BYPASS_SELECTED(
        displayName = "Bypass Selected",
        subtitle = "Selected games bypass tunnel for direct ping",
    ),
}

enum class LoadBalanceMode(
    val displayName: String,
    val badge: String,
    val subtitle: String,
    val tunnelCount: Int,
    val recommendedWorkers: Int,
) {
    SINGLE(
        displayName = "Single",
        badge = "1x",
        subtitle = "1 tunnel • Lowest RAM & fixed exit IP",
        tunnelCount = 1,
        recommendedWorkers = 6,
    ),
    BALANCED(
        displayName = "Smart 2x",
        badge = "2x",
        subtitle = "2 parallel tunnels • Best for Syria 4G+/Wi-Fi",
        tunnelCount = 2,
        recommendedWorkers = 10,
    ),
    SPREAD(
        displayName = "Multi 4x",
        badge = "4x",
        subtitle = "Spreads flows across up to 4 servers",
        tunnelCount = 4,
        recommendedWorkers = 14,
    ),
    TURBO_POOL(
        displayName = "Turbo 6x",
        badge = "6x",
        subtitle = "Max parallel pool with rapid failover",
        tunnelCount = 6,
        recommendedWorkers = 16,
    );

    companion object {
        fun fromPoolSize(poolSize: Int): LoadBalanceMode = when {
            poolSize <= 1 -> SINGLE
            poolSize <= 3 -> BALANCED
            poolSize <= 5 -> SPREAD
            else -> TURBO_POOL
        }
    }
}

enum class PoolHealth(val label: String) {
    OFFLINE("Offline"),
    SINGLE("Single"),
    WARMING("Warming"),
    HEALTHY("Healthy"),
    DEGRADED("Failing Over"),
}

data class AirNodeResult(
    val serverId: String,
    val ip: String,
    val region: String,
    val avgMs: Double,
    val jitterMs: Double,
    val lossCount: Int,
    val airScore: Double,
) {
    companion object {
        fun computeScore(avgMs: Double, jitterMs: Double, lossCount: Int): Double =
            avgMs + (jitterMs * 2.0) + (lossCount * 50.0)

        fun computeGameScore(
            avgMs: Double,
            jitterMs: Double,
            p95SpreadMs: Double,
            lossCount: Int,
        ): Double = avgMs + (jitterMs * 3.0) + (p95SpreadMs * 1.5) + (lossCount * 100.0)
    }
}

/**
 * Target-Aware game server hubs (ExitLag-style):
 * Routes through SSH nodes co-located with the game server city rather than just nearest to client.
 */
enum class GameTargetRegion(
    val label: String,
    val flag: String,
    val primaryRegion: String,
    val fallbackRegions: List<String>,
) {
    EU_FRANKFURT("Frankfurt", "🇩🇪", "DE", listOf("DE", "NL", "CH", "AT")),
    EU_PARIS("Paris", "🇫🇷", "FR", listOf("FR", "BE", "ES", "IT")),
    EU_LONDON("London", "🇬🇧", "GB", listOf("GB", "IE", "NL")),
    ME_LOWEST("ME / Low", "🌍", "DE", listOf("DE", "IT", "AT", "RS", "FR")),
    NA_EAST("US East", "🇺🇸", "US", listOf("US", "CA")),
    ASIA_SG("Asia SG", "🇸🇬", "SG", listOf("SG", "JP", "IN", "ID")),
}

enum class SpeedTestDataMode(
    val label: String,
    val badge: String,
    val dlStreams: Int,
    val dlBytesPerStream: Long,
    val upStreams: Int,
    val upBytesPerStream: Long,
    val maxPhaseSeconds: Double,
    val pingProbes: Int,
) {
    ECO(
        label = "Eco (~4 MB)",
        badge = "~4 MB",
        dlStreams = 2,
        dlBytesPerStream = 1_500_000L,
        upStreams = 2,
        upBytesPerStream = 500_000L,
        maxPhaseSeconds = 3.5,
        pingProbes = 4,
    ),
    FULL(
        label = "Full (~22 MB)",
        badge = "~22 MB",
        dlStreams = 4,
        dlBytesPerStream = 4_000_000L,
        upStreams = 4,
        upBytesPerStream = 1_500_000L,
        maxPhaseSeconds = 9.0,
        pingProbes = 6,
    ),
}

data class VpnSettings(
    val selectedRegion: String = "", // empty = Fastest Auto (races all clean nodes; nearby EU wins naturally)
    val pinnedServerId: String = "", // empty = pool mode
    val protocolMode: ProtocolMode = ProtocolMode.IMAD_TURBO,
    val speedProfile: SpeedProfile = SpeedProfile.BALANCED,
    val dnsProvider: DnsProvider = DnsProvider.CLOUDFLARE,
    val workerPoolSize: Int = 10, // Optimal workers without saturating 4G cellular uplink
    val tunnelPoolSize: Int = 2, // 2x multipath: proven low loaded latency without uplink congestion
    val loadBalanceMode: LoadBalanceMode = LoadBalanceMode.BALANCED,
    val loadBalanceFailover: Boolean = true, // Retries stalled TCP flows across healthy pool tunnels
    val mtu: Int = 1320, // Syria Telecom & 4G/LTE safe MTU (avoids outer tunnel fragmentation)
    val enableDnsCache: Boolean = true,
    val gameUdpDirectRelay: Boolean = false, // OFF by default (Zero-Leak: prevents Syrian IP leak to Wild Rift/geo-blocked games)
    val splitTunnelMode: SplitTunnelMode = SplitTunnelMode.FULL_DEVICE,
    val selectedGamePackages: Set<String> = emptySet(),
    val activeGameName: String = "",
    val onlyCleanEntries: Boolean = true,
    val httpProxyAssist: Boolean = true,
    val autoReconnect: Boolean = true,
    val bufferbloatGuardEnabled: Boolean = true, // R-TCP-inspired client-side RTT-inflation pacing guard
    val hedgedConnectEnabled: Boolean = true, // OpenFlux/DarkTunnel-inspired dual-tunnel connect & DNS race
    val sshBannerSplitEnabled: Boolean = true, // ByeDPI-style 4-byte SSH-2.0- handshake split
    val nativeCTunnelEnabled: Boolean = true, // Native C lwIP/epoll core (hev-socks5-tunnel) when shields are off
    val dynamicPoolScalingEnabled: Boolean = true, // Scales 2x -> 4x under heavy throughput, trims down when idle
    val dataSaverEnabled: Boolean = true, // Marks VPN metered (stops Android background preloads) & saves duplicate DNS bytes
    val speedTestDataMode: SpeedTestDataMode = SpeedTestDataMode.ECO, // Eco ~4 MB default vs Full ~22 MB
    val rootOptimizationEnabled: Boolean = false, // Optional kernel BBR/sysctl tuning (requires real root later)
    // Gaming Ping Pro client-side optimizations (immediate, works on all SSH:22 nodes & Wi-Fi/4G+)
    val tcpQuickAckEnabled: Boolean = true, // Linux TCP_QUICKACK + 8s TCP_USER_TIMEOUT + DSCP EF (0xB8)
    val lowLatencyWifiLockEnabled: Boolean = true, // WifiManager.WIFI_MODE_FULL_LOW_LATENCY (stops Wi-Fi DTIM sleep spikes)
    val parallelStartRaceEnabled: Boolean = true, // RFC 8305 Happy Eyeballs parallel 2-node initial dial race
    // Optional xtaci/kcptun (KCP over UDP + Reed-Solomon FEC) bridge — requires KCP-capable VPS/server & costs +20-40% MB
    val kcptunEnabled: Boolean = false,
    val kcptunServerHost: String = "",
    val kcptunServerPort: Int = 29900,
    val kcptunKey: String = "nasme",
    val kcptunMode: String = "fast3",
    val kcptunCrypt: String = "aes-128",
    val kcptunDataShards: Int = 10,
    val kcptunParityShards: Int = 3,
    // Alternative high-speed engines (usque WARP MASQUE & ByeDPI local DPI split)
    val warpTransport: WarpTransport = WarpTransport.AUTO,
    val byeDpiStrategy: ByeDpiStrategy = ByeDpiStrategy.BALANCED,
    // GearUP AIR-inspired 2-Hop SSH overlay relay (races Entry A -> Exit B vs direct 1-Hop Exit B)
    val smartMultiHopEnabled: Boolean = false,
    val relayExitRegion: String = "DE",
    // Optional privacy shields — ALL OFF by default per user choice
    val fullProtectionEnabled: Boolean = false,
    val stealthAdBlockerEnabled: Boolean = false,
    val simShieldEnabled: Boolean = false,
) {
    val isSmartAuto: Boolean
        get() = selectedRegion.isBlank() &&
            pinnedServerId.isBlank() &&
            protocolMode == ProtocolMode.IMAD_TURBO &&
            splitTunnelMode == SplitTunnelMode.FULL_DEVICE &&
            mtu == 1320 &&
            tunnelPoolSize == 2 &&
            loadBalanceMode == LoadBalanceMode.BALANCED &&
            loadBalanceFailover &&
            enableDnsCache &&
            bufferbloatGuardEnabled &&
            hedgedConnectEnabled &&
            sshBannerSplitEnabled &&
            nativeCTunnelEnabled &&
            dynamicPoolScalingEnabled &&
            dataSaverEnabled &&
            tcpQuickAckEnabled &&
            lowLatencyWifiLockEnabled &&
            parallelStartRaceEnabled &&
            !kcptunEnabled &&
            !smartMultiHopEnabled &&
            !gameUdpDirectRelay &&
            onlyCleanEntries &&
            httpProxyAssist &&
            !stealthAdBlockerEnabled &&
            !simShieldEnabled &&
            autoReconnect
}

data class SpeedSample(
    val downBytesPerSec: Long,
    val upBytesPerSec: Long,
)

data class TunnelMetrics(
    val status: TunnelStatus = TunnelStatus.DISCONNECTED,
    val activeRegion: String = "",
    val activeServerIp: String = "",
    val activeServerLabel: String = "",
    val exitIp: String = "",
    val clientRegion: String = "",
    val localSocksPort: Int = 0,
    val localHttpPort: Int = 0,
    val bytesSent: Long = 0L,
    val bytesReceived: Long = 0L,
    val downBytesPerSec: Long = 0L,
    val upBytesPerSec: Long = 0L,
    val peakDownBytesPerSec: Long = 0L,
    val peakUpBytesPerSec: Long = 0L,
    val dnsCacheHits: Long = 0L,
    val activeUdpFlows: Int = 0,
    val activeTunnelCount: Int = 0,
    val targetTunnelCount: Int = 2,
    val activeTcpFlows: Int = 0,
    val peakTcpFlows: Int = 0,
    val retriedTcpFlows: Long = 0L,
    val failedTcpFlows: Long = 0L,
    val failoverCount: Int = 0,
    val poolHealth: PoolHealth = PoolHealth.OFFLINE,
    val adsBlockedCount: Long = 0L,
    val carrierLeaksBlocked: Long = 0L,
    val lastBlockedDomain: String = "",
    val cameraInUseAlert: Boolean = false,
    val activeCameraLabel: String = "",
    val screenCaptureAlert: Boolean = false,
    val connectedSinceMs: Long = 0L,
    val activeProtocolLabel: String = "",
    val tunCoreLabel: String = "",
    val kcptunActive: Boolean = false,
    val wifiLockActive: Boolean = false,
    val serverRateLimitKnown: Boolean = false,
    val serverUpstreamLimitBps: Long = 0L,
    val serverDownstreamLimitBps: Long = 0L,
    val sshChannelWindowPackets: Int = 64,
    val errorMessage: String = "",
    val availableRegions: List<String> = emptyList(),
    val samples: List<SpeedSample> = emptyList(),
)

data class TunnelLogEntry(
    val timestampMs: Long,
    val tag: String,
    val message: String,
    val isError: Boolean = false,
)

enum class SpeedTestPhase {
    IDLE,
    PING,
    DOWNLOAD,
    UPLOAD,
    DONE,
    FAILED,
}

data class SpeedTestRecord(
    val timestampMs: Long,
    val viaVpn: Boolean,
    val regionLabel: String,
    val pingMs: Double,
    val jitterMs: Double,
    val downloadMbps: Double,
    val uploadMbps: Double,
    val exitIp: String,
    val colo: String,
    val bytesUsed: Long = 0L,
    val dataModeLabel: String = "Eco",
)

data class SpeedTestState(
    val phase: SpeedTestPhase = SpeedTestPhase.IDLE,
    val progress: Float = 0f,
    val liveMbps: Double = 0.0,
    val pingMs: Double = 0.0,
    val jitterMs: Double = 0.0,
    val downloadMbps: Double = 0.0,
    val uploadMbps: Double = 0.0,
    val exitIp: String = "",
    val colo: String = "",
    val viaVpn: Boolean = false,
    val error: String = "",
    val dataMode: SpeedTestDataMode = SpeedTestDataMode.ECO,
    val bytesUsed: Long = 0L,
    val sessionBytesUsed: Long = 0L,
    val curvePoints: List<Float> = emptyList(),
    val history: List<SpeedTestRecord> = emptyList(),
)

data class ProbeProgress(
    val isProbing: Boolean = false,
    val completed: Int = 0,
    val total: Int = 0,
    val onlineFound: Int = 0,
)
