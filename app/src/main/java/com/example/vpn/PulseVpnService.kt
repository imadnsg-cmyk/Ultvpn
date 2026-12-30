package com.example.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.ProxyInfo
import android.net.VpnService
import android.net.wifi.WifiManager
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.PulseVpnApp
import com.example.R
import com.example.data.ProtocolMode
import com.example.data.SpeedProfile
import com.example.data.SplitTunnelMode
import com.example.data.TunnelStatus
import com.example.data.VpnSettings
import com.imad.library.ImadRegions
import com.imad.library.ImadSocketTuner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

class PulseVpnService : VpnService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lifecycleMutex = Mutex()
    private val tunSetupMutex = Mutex()
    private val isRunning = AtomicBoolean(false)
    private var imadEngine: NativeSshEngine? = null
    private var kcptunBridge: KcptunBridge? = null
    private var usqueBridge: UsqueBridge? = null
    private var byeDpiBridge: ByeDpiBridge? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var tunInterface: ParcelFileDescriptor? = null
    private var bridge: TunToSocksBridge? = null
    private var bandwidthSamplerJob: Job? = null
    private var autoReconnectJob: Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    private var activeSettings: VpnSettings = VpnSettings()

    @Volatile
    private var socksPort: Int = 0

    @Volatile
    private var httpPort: Int = 0

    @Volatile
    private var lastNotificationUpdateMs: Long = 0L

    @Volatile
    private var lastAutoReconnectMs: Long = 0L

    @Volatile
    private var lastNetworkChangeMs: Long = 0L

    @Volatile
    private var lastNetworkHandle: Long = -1L

    @Volatile
    private var lastConnectedAtMs: Long = 0L

    @Volatile
    private var reconnectAttempt: Int = 0

    @Volatile
    private var userRequestedStop: Boolean = false

    @Volatile
    private var lastLoggedTunnelCount: Int = -1

    @Volatile
    private var usingHevTunnel: Boolean = false

    @Volatile
    private var baseConfiguredPoolSize: Int = 2

    @Volatile
    private var currentScaledPoolSize: Int = 2

    companion object {
        const val ACTION_CONNECT = "com.example.vpn.ACTION_CONNECT"
        const val ACTION_DISCONNECT = "com.example.vpn.ACTION_DISCONNECT"
        const val ACTION_RECONNECT = "com.example.vpn.ACTION_RECONNECT"
        const val ACTION_RESTART = "com.example.vpn.ACTION_RESTART"
        private const val NOTIFICATION_CHANNEL_ID = "pulsevpn_tunnel_channel"
        private const val NOTIFICATION_ID = 7001

        // Imadlibrary sets SO_RCVBUF/SSH channel window to 64 * 32KB (2MB) per channel.
        const val SSH_CHANNEL_WINDOW_PACKETS = 64
        private const val MAX_AUTO_RECONNECT_ATTEMPTS = 10
        private const val HEALTHY_SESSION_RESET_MS = 30_000L
        private const val NETWORK_CHANGE_DEBOUNCE_MS = 2_000L

        fun startConnect(context: Context) {
            val intent = Intent(context, PulseVpnService::class.java).apply {
                action = ACTION_CONNECT
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun sendDisconnect(context: Context) {
            val intent = Intent(context, PulseVpnService::class.java).apply {
                action = ACTION_DISCONNECT
            }
            try {
                context.startService(intent)
            } catch (_: Exception) {
                runCatching { context.stopService(Intent(context, PulseVpnService::class.java)) }
                TunnelStateHolder.setStatus(TunnelStatus.DISCONNECTED)
            }
        }

        fun sendReconnect(context: Context) {
            val intent = Intent(context, PulseVpnService::class.java).apply {
                action = ACTION_RECONNECT
            }
            context.startService(intent)
        }

        fun sendRestart(context: Context) {
            val intent = Intent(context, PulseVpnService::class.java).apply {
                action = ACTION_RESTART
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        registerNetworkCallback()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DISCONNECT -> {
                userRequestedStop = true
                autoReconnectJob?.cancel()
                autoReconnectJob = null
                stopTunnelAndSelf()
                return START_NOT_STICKY
            }
            ACTION_RECONNECT -> {
                userRequestedStop = false
                serviceScope.launch {
                    lifecycleMutex.withLock {
                        if (isRunning.get()) {
                            if (usqueBridge != null || byeDpiBridge != null) {
                                TunnelStateHolder.setStatus(TunnelStatus.RECONNECTING)
                                TunnelStateHolder.addLog("VPN", "Restarting ${activeSettings.protocolMode.badge} tunnel...")
                                stopTunnelInternal(updateStatusToDisconnected = false)
                                delay(150L)
                                startTunnelLocked()
                            } else {
                                TunnelStateHolder.setStatus(TunnelStatus.RECONNECTING)
                                TunnelStateHolder.addLog("IMAD", "Rotating Imadlibrary tunnel pool...")
                                runCatching { imadEngine?.triggerPoolFailover() }
                            }
                        }
                    }
                }
                return START_STICKY
            }
            ACTION_RESTART -> {
                userRequestedStop = false
                reconnectAttempt = 0
                autoReconnectJob?.cancel()
                autoReconnectJob = null
                startForegroundSafe(getString(R.string.vpn_status_reconnecting), "Applying updated VPN settings...")
                serviceScope.launch {
                    lifecycleMutex.withLock {
                        if (isRunning.get()) {
                            TunnelStateHolder.setStatus(TunnelStatus.RECONNECTING)
                            TunnelStateHolder.addLog("VPN", "Restarting Imadlibrary tunnel with updated settings...")
                            stopTunnelInternal(updateStatusToDisconnected = false)
                            delay(150L)
                        }
                        startTunnelLocked()
                    }
                }
                return START_STICKY
            }
            ACTION_CONNECT, null -> {
                userRequestedStop = false
                reconnectAttempt = 0
                autoReconnectJob?.cancel()
                autoReconnectJob = null
                startForegroundSafe(getString(R.string.vpn_status_connecting), "Racing fastest Imadlibrary nodes...")
                serviceScope.launch {
                    lifecycleMutex.withLock {
                        if (!isRunning.get()) {
                            startTunnelLocked()
                        }
                    }
                }
                return START_STICKY
            }
        }
        return START_STICKY
    }

    override fun onRevoke() {
        userRequestedStop = true
        autoReconnectJob?.cancel()
        autoReconnectJob = null
        TunnelStateHolder.addLog("VPN", "VPN permission revoked by system", isError = true)
        stopTunnelAndSelf()
        super.onRevoke()
    }

    override fun onDestroy() {
        userRequestedStop = true
        isRunning.set(false)
        autoReconnectJob?.cancel()
        autoReconnectJob = null
        bandwidthSamplerJob?.cancel()
        bandwidthSamplerJob = null
        unregisterNetworkCallback()
        cleanupResources()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun registerNetworkCallback() {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        val req = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val handle = network.networkHandle
                val prev = lastNetworkHandle
                lastNetworkHandle = handle
                if (prev == -1L || prev == handle) return
                if (!isRunning.get() || userRequestedStop) return
                val now = System.currentTimeMillis()
                if (now - lastNetworkChangeMs < NETWORK_CHANGE_DEBOUNCE_MS) return
                lastNetworkChangeMs = now
                TunnelStateHolder.addLog("NET", "Network switched — refreshing tunnel pool...")
                runCatching { (application as PulseVpnApp).container.serverRepository.invalidateProbeCache() }
                imadEngine?.notifyNetworkChanged()
            }
        }
        runCatching {
            cm.registerNetworkCallback(req, cb)
            networkCallback = cb
        }
    }

    private fun unregisterNetworkCallback() {
        val cb = networkCallback ?: return
        networkCallback = null
        runCatching {
            getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb)
        }
    }

    private suspend fun startTunnelLocked() {
        try {
            isRunning.set(true)
            TunnelStateHolder.setStatus(TunnelStatus.CONNECTING)
            val app = application as PulseVpnApp
            val settings = app.container.settingsRepository.currentSettings()
            activeSettings = settings

            val pinned = app.container.serverRepository.servers.value.firstOrNull { it.id == settings.pinnedServerId }
            val label = if (pinned != null) {
                "${ImadRegions.regionName(pinned.region)} #${pinned.entryIndex + 1}"
            } else if (settings.selectedRegion.isNotBlank()) {
                ImadRegions.regionName(settings.selectedRegion)
            } else {
                "Fastest server"
            }

            TunnelStateHolder.updateServerInfo(
                activeRegion = settings.selectedRegion.ifBlank { "AUTO" },
                activeServerLabel = label,
                protocolLabel = settings.protocolMode.badge,
            )

            // Alternate engine 1: Cloudflare WARP MASQUE (usque v5.0.0 — H3 QUIC with H2 TCP fallback)
            if (settings.protocolMode == ProtocolMode.WARP_MASQUE) {
                startWarpMasqueLocked(settings)
                return
            }

            // Alternate engine 2: ByeDPI local DPI split (ciadpi v0.17.3 — 0ms overhead, direct IP)
            if (settings.protocolMode == ProtocolMode.BYEDPI_DESYNC) {
                startByeDpiLocked(settings)
                return
            }

            // Fast live SSH:22 RTT race from THIS device's network so we pick the truly
            // lowest-ping healthy servers before dialing.
            if (settings.pinnedServerId.isBlank()) {
                val fastFound = app.container.serverRepository.fastPreProbeForConnect(settings = settings)
                if (fastFound > 0) {
                    val topNode = app.container.serverRepository.servers.value
                        .filter { it.probed && it.online && it.latencyMs > 0 }
                        .minByOrNull { it.latencyMs }
                    if (topNode != null) {
                        TunnelStateHolder.addLog(
                            "PROBE",
                            "Imadlibrary live probe ranked $fastFound online node(s) — best: ${topNode.region} ${topNode.ip} (${topNode.latencyMs}ms)",
                        )
                    }
                }
            }

            // Start optional xtaci/kcptun KCP+FEC bridge if enabled and user configured a KCP-capable server
            var kcpLocalTcpPort = 0
            if (settings.kcptunEnabled) {
                if (settings.kcptunServerHost.isBlank()) {
                    TunnelStateHolder.addLog(
                        "KCP",
                        "KCP bridge is ON but server host is empty — using direct Imadlibrary SSH",
                        false,
                    )
                } else {
                    val kcp = KcptunBridge(
                        context = applicationContext,
                        protectUdpSocket = { udpSock -> protect(udpSock) },
                        onBytesTransferred = { sent, recv ->
                            TunnelStateHolder.recordBytesTransferred(sent, recv)
                            refreshBandwidthNotification(force = false)
                        },
                        onLog = { tag, msg, err -> TunnelStateHolder.addLog(tag, msg, err) },
                    )
                    val startedPort = kcp.start(
                        KcptunBridge.Config(
                            serverHost = settings.kcptunServerHost,
                            serverPort = settings.kcptunServerPort,
                            key = settings.kcptunKey,
                            crypt = settings.kcptunCrypt,
                            mode = settings.kcptunMode,
                            mtu = minOf(settings.mtu, 1350),
                            dataShards = settings.kcptunDataShards,
                            parityShards = settings.kcptunParityShards,
                        ),
                    )
                    if (startedPort != null && startedPort > 0) {
                        kcptunBridge = kcp
                        kcpLocalTcpPort = startedPort
                        TunnelStateHolder.updatePingProState(kcptunActive = true)
                    } else {
                        TunnelStateHolder.updatePingProState(kcptunActive = false)
                    }
                }
            }

            // Acquire low-latency Wi-Fi chipset lock to eliminate DTIM sleep ping spikes
            val lockOk = acquireWifiLowLatencyLockIfEnabled(settings)
            TunnelStateHolder.updatePingProState(wifiLockActive = lockOk)

            // Standard CS0 (0x00) on multiplexed SSH TCP prevents carrier/WMM AC_VO throttling
            val dscpTos = ImadSocketTuner.DSCP_CS0

            val poolConfig = LoadBalancePolicy.computeImadPoolConfig(settings)
            val useAirHop = settings.smartMultiHopEnabled && kcpLocalTcpPort <= 0 && settings.pinnedServerId.isBlank()
            val effectivePoolSize = when {
                kcpLocalTcpPort > 0 -> 1
                useAirHop -> 1
                settings.pinnedServerId.isNotBlank() -> 1
                settings.protocolMode == ProtocolMode.IMAD_SINGLE -> 1
                settings.protocolMode == ProtocolMode.IMAD_MAX_POOL -> maxOf(poolConfig.tunnelPoolSize, 6)
                else -> poolConfig.tunnelPoolSize
            }

            lastLoggedTunnelCount = -1
            lastAutoReconnectMs = 0L
            baseConfiguredPoolSize = effectivePoolSize
            currentScaledPoolSize = effectivePoolSize
            TunnelStateHolder.configureLoadBalanceTarget(effectivePoolSize)

            val candidates = if (settings.pinnedServerId.isNotBlank()) {
                listOfNotNull(pinned)
            } else {
                app.container.serverRepository.servers.value
            }
            if (candidates.isEmpty()) {
                throw IllegalStateException("No Imadlibrary server entries available for the selected filter.")
            }

            val shieldsBlockHttpProxy = settings.stealthAdBlockerEnabled || settings.simShieldEnabled
            val wantsFastHttp = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                !shieldsBlockHttpProxy &&
                (settings.httpProxyAssist || settings.protocolMode == ProtocolMode.IMAD_FAST_PATH)

            TunnelStateHolder.addLog(
                "IMAD",
                "Starting Imadlibrary engine (mode=${settings.protocolMode.badge}, pool=${effectivePoolSize}x, quickAck=${settings.tcpQuickAckEnabled}, wifiLock=$lockOk, kcp=${kcpLocalTcpPort > 0}, saver=${settings.dataSaverEnabled}, MTU=${settings.mtu})",
            )

            if (settings.rootOptimizationEnabled) {
                serviceScope.launch {
                    val rootRes = RootTunnelTools.applyKernelTcpOptimizations()
                    TunnelStateHolder.addLog("ROOT", rootRes.summary, isError = false)
                }
            }

            var thisEngine: NativeSshEngine? = null
            val engine = NativeSshEngine(
                context = applicationContext,
                protectSocket = { sock -> protect(sock) },
                enableHttpProxy = wantsFastHttp,
                enableBufferbloatGuard = settings.bufferbloatGuardEnabled,
                enableHedgedConnect = settings.hedgedConnectEnabled,
                enableSshBannerSplit = settings.sshBannerSplitEnabled,
                enableTcpQuickAck = settings.tcpQuickAckEnabled,
                enableParallelStartRace = settings.parallelStartRaceEnabled,
                dscpTos = dscpTos,
                overrideDialHost = if (kcpLocalTcpPort > 0) "127.0.0.1" else "",
                overrideDialPort = kcpLocalTcpPort,
                enableSmartMultiHop = settings.smartMultiHopEnabled && kcpLocalTcpPort <= 0 && settings.pinnedServerId.isBlank(),
                relayExitRegion = settings.relayExitRegion,
                onRouteLabelChanged = { routeLabel ->
                    TunnelStateHolder.updateServerInfo(
                        activeServerLabel = "AIR • $routeLabel",
                        protocolLabel = if (routeLabel.contains("→")) "2-HOP" else settings.protocolMode.badge,
                    )
                },
                onSocksPortReady = { port ->
                    if (!isRunning.get() || imadEngine !== thisEngine) return@NativeSshEngine
                    socksPort = port
                    lastConnectedAtMs = System.currentTimeMillis()
                    TunnelStateHolder.updateProxyPorts(socksPort = port)
                    TunnelStateHolder.setStatus(TunnelStatus.CONNECTED)
                    serviceScope.launch { establishVpnInterfaceIfReady() }
                    startBandwidthSampler()
                    val reg = TunnelStateHolder.metrics.value.activeRegion.ifBlank { "AUTO" }
                    updateNotification(
                        title = "NASME • ${ImadRegions.regionName(reg)}",
                        text = if (wantsFastHttp) "Imadlibrary ${effectivePoolSize}x • HTTP Fast-Path" else "Imadlibrary ${effectivePoolSize}x • Ready",
                    )
                },
                onHttpPortReady = { port ->
                    if (!isRunning.get() || imadEngine !== thisEngine) return@NativeSshEngine
                    httpPort = port
                    if (wantsFastHttp) {
                        TunnelStateHolder.updateProxyPorts(httpPort = port)
                        TunnelStateHolder.addLog("PROXY", "Imadlibrary HTTP Fast-Path listening on 127.0.0.1:$port")
                    }
                },
                onConnectedNode = { node, ms ->
                    val regionDisplay = ImadRegions.regionName(node.region)
                    val nodeLabel = if (settings.pinnedServerId.isNotBlank()) {
                        "$regionDisplay #${node.entryIndex + 1}"
                    } else if (effectivePoolSize > 1) {
                        "Imad • $regionDisplay (${effectivePoolSize}x)"
                    } else {
                        "Imad • $regionDisplay"
                    }
                    val currentLabel = TunnelStateHolder.metrics.value.activeServerLabel
                    val keepAirLabel = useAirHop && currentLabel.startsWith("AIR • ")
                    TunnelStateHolder.updateServerInfo(
                        activeRegion = node.region,
                        activeServerIp = node.ip,
                        activeServerLabel = if (keepAirLabel) currentLabel else nodeLabel,
                        protocolLabel = if (keepAirLabel && currentLabel.contains("→")) "2-HOP" else settings.protocolMode.badge,
                    )
                    TunnelStateHolder.updateServerRateLimits(0L, 0L)
                    TunnelStateHolder.addLog(
                        "IMAD",
                        "Connected $regionDisplay (${node.ip}) in ${ms}ms • Unlimited throughput • 2MB SSH window",
                    )
                },
                onActiveTunnelCountChanged = { count ->
                    TunnelStateHolder.updateActiveTunnelCount(count)
                    if (count != lastLoggedTunnelCount) {
                        lastLoggedTunnelCount = count
                        TunnelStateHolder.addLog("LB", "Imadlibrary active pool: $count/$effectivePoolSize established")
                    }
                },
                onFailoverEvent = {
                    TunnelStateHolder.recordFailoverEvent()
                },
                onBytesTransferred = { sent, recv ->
                    TunnelStateHolder.recordBytesTransferred(sent, recv)
                    refreshBandwidthNotification(force = false)
                },
                onLog = { tag, msg, isErr ->
                    TunnelStateHolder.addLog(tag, msg, isErr)
                },
                onDisconnected = { reason ->
                    if (imadEngine !== thisEngine) return@NativeSshEngine
                    TunnelStateHolder.addLog("IMAD", "Disconnected: $reason", isError = true)
                    handleEngineDropOrError(reason)
                },
            )
            thisEngine = engine
            imadEngine = engine
            engine.start(candidates, settings, poolSizeOverride = effectivePoolSize)
        } catch (e: Exception) {
            val msg = e.message ?: "Failed to start Imadlibrary engine"
            TunnelStateHolder.addLog("ERROR", msg, isError = true)
            handleEngineDropOrError(msg)
        }
    }

    private suspend fun startWarpMasqueLocked(settings: VpnSettings) {
        if (!UsqueBridge.isAvailable(applicationContext)) {
            val msg = "WARP MASQUE (libusque.so) requires an ARM64 device. Switch to Imadlibrary Turbo or ByeDPI."
            TunnelStateHolder.addLog("WARP", msg, isError = true)
            handleEngineDropOrError(msg, allowRetry = false)
            return
        }
        val lockOk = acquireWifiLowLatencyLockIfEnabled(settings)
        TunnelStateHolder.updatePingProState(kcptunActive = false, wifiLockActive = lockOk)
        TunnelStateHolder.configureLoadBalanceTarget(1)
        baseConfiguredPoolSize = 1
        currentScaledPoolSize = 1
        TunnelStateHolder.updateServerInfo(
            activeRegion = "WARP",
            activeServerLabel = "WARP • ${settings.warpTransport.badge}",
            protocolLabel = ProtocolMode.WARP_MASQUE.badge,
        )
        updateNotification(
            title = "NASME • WARP MASQUE",
            text = "Connecting Cloudflare MASQUE (${settings.warpTransport.displayName})...",
        )
        var thisBridge: UsqueBridge? = null
        val bridge = UsqueBridge(
            context = applicationContext,
            protectUdpSocket = { sock -> protect(sock) },
            protectTcpSocket = { sock -> protect(sock) },
            onBytesTransferred = { sent, recv ->
                TunnelStateHolder.recordBytesTransferred(sent, recv)
                refreshBandwidthNotification(force = false)
            },
            onLog = { tag, msg, isErr -> TunnelStateHolder.addLog(tag, msg, isErr) },
            onDisconnected = { reason ->
                if (!userRequestedStop && isRunning.get() && usqueBridge === thisBridge) {
                    TunnelStateHolder.addLog("WARP", "Disconnected: $reason", isError = true)
                    handleEngineDropOrError(reason)
                }
            },
        )
        thisBridge = bridge
        usqueBridge = bridge
        val res = bridge.start(transport = settings.warpTransport, mtu = minOf(settings.mtu, 1400))
        if (res == null || !isRunning.get() || userRequestedStop) {
            usqueBridge = null
            runCatching { bridge.stop() }
            if (isRunning.get() && !userRequestedStop) {
                handleEngineDropOrError("Cloudflare WARP MASQUE failed to connect")
            }
            return
        }
        socksPort = res.socksPort
        httpPort = 0
        lastConnectedAtMs = System.currentTimeMillis()
        TunnelStateHolder.updateProxyPorts(socksPort = res.socksPort, httpPort = 0)
        TunnelStateHolder.updateActiveTunnelCount(1)
        TunnelStateHolder.updateServerInfo(
            activeRegion = "WARP",
            activeServerIp = res.endpointIp,
            activeServerLabel = "WARP • ${res.transportUsed.label}",
            protocolLabel = ProtocolMode.WARP_MASQUE.badge,
        )
        TunnelStateHolder.setStatus(TunnelStatus.CONNECTED)
        establishVpnInterfaceIfReady()
        startBandwidthSampler()
        updateNotification(
            title = "NASME • WARP (${res.transportUsed.label})",
            text = "Cloudflare MASQUE connected • Low Ping",
        )
    }

    private suspend fun startByeDpiLocked(settings: VpnSettings) {
        if (!ByeDpiBridge.isAvailable(applicationContext)) {
            val msg = "ByeDPI (libciadpi.so) is missing for this device ABI."
            TunnelStateHolder.addLog("DPI", msg, isError = true)
            handleEngineDropOrError(msg, allowRetry = false)
            return
        }
        val lockOk = acquireWifiLowLatencyLockIfEnabled(settings)
        TunnelStateHolder.updatePingProState(kcptunActive = false, wifiLockActive = lockOk)
        TunnelStateHolder.configureLoadBalanceTarget(1)
        baseConfiguredPoolSize = 1
        currentScaledPoolSize = 1
        var thisBridge: ByeDpiBridge? = null
        val bridge = ByeDpiBridge(
            context = applicationContext,
            onLog = { tag, msg, isErr -> TunnelStateHolder.addLog(tag, msg, isErr) },
            onDisconnected = { reason ->
                if (!userRequestedStop && isRunning.get() && byeDpiBridge === thisBridge) {
                    TunnelStateHolder.addLog("DPI", "Disconnected: $reason", isError = true)
                    handleEngineDropOrError(reason)
                }
            },
        )
        thisBridge = bridge
        byeDpiBridge = bridge
        val port = bridge.start(settings.byeDpiStrategy)
        if (port == null || !isRunning.get() || userRequestedStop) {
            byeDpiBridge = null
            runCatching { bridge.stop() }
            if (isRunning.get() && !userRequestedStop) {
                handleEngineDropOrError("ByeDPI failed to start")
            }
            return
        }
        socksPort = port
        httpPort = 0
        lastConnectedAtMs = System.currentTimeMillis()
        TunnelStateHolder.updateProxyPorts(socksPort = port, httpPort = 0)
        TunnelStateHolder.updateActiveTunnelCount(1)
        TunnelStateHolder.updateServerInfo(
            activeRegion = "DPI",
            activeServerIp = "Direct",
            activeServerLabel = "ByeDPI • ${settings.byeDpiStrategy.displayName}",
            protocolLabel = ProtocolMode.BYEDPI_DESYNC.badge,
        )
        TunnelStateHolder.setStatus(TunnelStatus.CONNECTED)
        establishVpnInterfaceIfReady()
        startBandwidthSampler()
        updateNotification(
            title = "NASME • ByeDPI",
            text = "${settings.byeDpiStrategy.displayName} • 0ms direct path",
        )
    }

    private fun handleEngineDropOrError(reason: String, allowRetry: Boolean = true) {
        if (userRequestedStop) return
        val canRetry = allowRetry && activeSettings.autoReconnect
        if (lastConnectedAtMs > 0L && System.currentTimeMillis() - lastConnectedAtMs >= HEALTHY_SESSION_RESET_MS) {
            reconnectAttempt = 0
        }
        val nextAttempt = reconnectAttempt + 1
        if (canRetry && nextAttempt <= MAX_AUTO_RECONNECT_ATTEMPTS) {
            reconnectAttempt = nextAttempt
            val backoffMs = minOf(15_000L, 1_500L * (1L shl (nextAttempt - 1).coerceAtMost(3)))
            autoReconnectJob?.cancel()
            autoReconnectJob = serviceScope.launch {
                lifecycleMutex.withLock {
                    if (userRequestedStop) return@withLock
                    stopTunnelInternal(updateStatusToDisconnected = false)
                    TunnelStateHolder.setStatus(TunnelStatus.RECONNECTING)
                    updateNotification(
                        title = "NASME • Reconnecting",
                        text = "Restoring tunnel (attempt $nextAttempt/$MAX_AUTO_RECONNECT_ATTEMPTS)...",
                    )
                    TunnelStateHolder.addLog(
                        "AUTO",
                        "Auto-reconnecting in ${backoffMs / 1000.0}s (attempt $nextAttempt/$MAX_AUTO_RECONNECT_ATTEMPTS)...",
                    )
                }
                delay(backoffMs)
                lifecycleMutex.withLock {
                    if (!userRequestedStop && !isRunning.get()) {
                        startTunnelLocked()
                    }
                }
            }
            return
        }
        serviceScope.launch {
            lifecycleMutex.withLock {
                if (isRunning.get() || !userRequestedStop) {
                    stopTunnelInternal(updateStatusToDisconnected = false)
                    TunnelStateHolder.setStatus(TunnelStatus.ERROR, reason)
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
    }

    private suspend fun establishVpnInterfaceIfReady() {
        tunSetupMutex.withLock {
            if (!isRunning.get() || tunInterface != null) return
            val isWarpMode = activeSettings.protocolMode == ProtocolMode.WARP_MASQUE
            val isByeDpiMode = activeSettings.protocolMode == ProtocolMode.BYEDPI_DESYNC
            val shieldsBlockHttpProxy = activeSettings.stealthAdBlockerEnabled || activeSettings.simShieldEnabled
            val wantsHttpProxy = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                !isWarpMode &&
                !isByeDpiMode &&
                !shieldsBlockHttpProxy &&
                (activeSettings.httpProxyAssist || activeSettings.protocolMode == ProtocolMode.IMAD_FAST_PATH)
            var waited = 0
            while ((socksPort <= 0 || (wantsHttpProxy && httpPort <= 0)) && waited < 1500 && isRunning.get()) {
                delay(50L)
                waited += 50
            }

            val currentSocks = socksPort
            if (currentSocks <= 0 || tunInterface != null || !isRunning.get()) return
            try {
                val effectiveMtu = activeSettings.mtu.coerceIn(1280, 1500)
                val strictZeroLeak = activeSettings.fullProtectionEnabled || activeSettings.simShieldEnabled
                val effectiveGameUdp = if (strictZeroLeak) false else activeSettings.gameUdpDirectRelay
                val wantsHevNative = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                    activeSettings.nativeCTunnelEnabled &&
                    !isByeDpiMode &&
                    !activeSettings.stealthAdBlockerEnabled &&
                    !activeSettings.simShieldEnabled &&
                    !effectiveGameUdp &&
                    activeSettings.activeGameName.isBlank() &&
                    activeSettings.protocolMode != ProtocolMode.IMAD_SINGLE

                val tunAddrIpv4 = if (wantsHevNative) HevTunnelBridge.TUN_IPV4 else "10.10.10.2"
                val builder = Builder()
                    .setSession("NASME")
                    .setMtu(effectiveMtu)
                    .addAddress(tunAddrIpv4, 32)
                    .addRoute("0.0.0.0", 0)
                    .setBlocking(!wantsHevNative)

                if (wantsHevNative) {
                    builder.addDnsServer(HevTunnelBridge.MAPDNS_IPV4)
                } else {
                    builder.addDnsServer(activeSettings.dnsProvider.primaryIp)
                    builder.addDnsServer(activeSettings.dnsProvider.secondaryIp)
                }

                // Honor metered cellular networks / Bundle Data Saver so Android Play Store & cloud sync
                // don't treat the VPN as free Wi-Fi and drain mobile data in the background.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val cm = getSystemService(ConnectivityManager::class.java)
                    val markMetered = activeSettings.dataSaverEnabled || (cm?.isActiveNetworkMetered == true)
                    builder.setMetered(markMetered)
                    if (markMetered) {
                        TunnelStateHolder.addLog("DATA", "Bundle Saver active: VPN marked metered to block OS background preloads")
                    }
                }

                // Capture IPv6 into TUN so dual-stack 4G+/Wi-Fi IPv6 traffic falls back cleanly to IPv4.
                runCatching {
                    builder.addAddress(HevTunnelBridge.TUN_IPV6, 128)
                    builder.addRoute("::", 0)
                }

                if (wantsHttpProxy && httpPort > 0) {
                    builder.setHttpProxy(ProxyInfo.buildDirectProxy("127.0.0.1", httpPort))
                    TunnelStateHolder.addLog("TURBO", "Imadlibrary HTTP Fast-Path active on 127.0.0.1:$httpPort")
                } else if (activeSettings.httpProxyAssist && shieldsBlockHttpProxy) {
                    TunnelStateHolder.addLog("SHIELD", "Bypassed HTTP proxy assist so browser DNS runs through AdBlocker/SIM Shield")
                }

                // Per-App Split Tunneling (forced to FULL_DEVICE while Full Protection or SIM Shield is ON)
                val effectiveSplitMode = if (strictZeroLeak) {
                    SplitTunnelMode.FULL_DEVICE
                } else {
                    activeSettings.splitTunnelMode
                }
                if (strictZeroLeak && activeSettings.splitTunnelMode != SplitTunnelMode.FULL_DEVICE) {
                    TunnelStateHolder.addLog("SHIELD", "Privacy shield forced FULL_DEVICE tunnel (zero app bypass)")
                }
                when (effectiveSplitMode) {
                    SplitTunnelMode.SELECTED_GAMES_ONLY -> {
                        val allowed = if (isByeDpiMode) {
                            activeSettings.selectedGamePackages - packageName
                        } else {
                            activeSettings.selectedGamePackages
                        }
                        var added = 0
                        allowed.forEach { pkg ->
                            runCatching {
                                builder.addAllowedApplication(pkg)
                                added++
                            }
                        }
                        if (added > 0) {
                            TunnelStateHolder.addLog("GAME", "Game-Only mode active for $added app(s) — zero background lag!")
                        } else {
                            if (isByeDpiMode) {
                                runCatching { builder.addDisallowedApplication(packageName) }
                            }
                            TunnelStateHolder.addLog("GAME", "No installed game packages selected; falling back to full-device VPN")
                        }
                    }
                    SplitTunnelMode.BYPASS_SELECTED -> {
                        val bypassed = if (isByeDpiMode) {
                            activeSettings.selectedGamePackages + packageName
                        } else {
                            activeSettings.selectedGamePackages
                        }
                        var skipped = 0
                        bypassed.forEach { pkg ->
                            runCatching {
                                builder.addDisallowedApplication(pkg)
                                skipped++
                            }
                        }
                        if (skipped > 0) {
                            TunnelStateHolder.addLog("GAME", "Bypassed $skipped app(s) directly to ISP")
                        }
                    }
                    SplitTunnelMode.FULL_DEVICE -> {
                        if (isByeDpiMode) {
                            runCatching { builder.addDisallowedApplication(packageName) }
                            TunnelStateHolder.addLog("DPI", "Excluded app process from TUN so ciadpi routes directly (0ms, no loop)")
                        }
                    }
                }

                val pfd = builder.establish()
                    ?: throw IllegalStateException("VpnService.Builder.establish() returned null")
                tunInterface = pfd

                val startedHev = if (wantsHevNative) {
                    val hevUdpMode = if (isWarpMode) "udp" else "tcp"
                    val hevPipeline = !isWarpMode
                    HevTunnelBridge.start(
                        context = applicationContext,
                        tunFd = pfd,
                        socksPort = currentSocks,
                        mtu = effectiveMtu,
                        udpMode = hevUdpMode,
                        pipeline = hevPipeline,
                    )
                } else false

                if (startedHev) {
                    usingHevTunnel = true
                    TunnelStateHolder.updateTunCoreLabel("C Core")
                    TunnelStateHolder.addLog(
                        "HEV",
                        if (isWarpMode) {
                            "Native C core active for WARP (udp=associate, pipeline=off, MTU=$effectiveMtu) -> SOCKS5 :$currentSocks"
                        } else {
                            "Native C core active (hev-socks5-tunnel v2.21 lwIP/epoll + pipeline + mapdns, MTU=$effectiveMtu) -> SOCKS5 :$currentSocks"
                        },
                    )
                } else {
                    usingHevTunnel = false
                    if (wantsHevNative) {
                        TunnelStateHolder.addLog("HEV", "Native C core unavailable — falling back to Kotlin TUN bridge")
                    }
                    TunnelStateHolder.updateTunCoreLabel("Kotlin")
                    val poolConfig = LoadBalancePolicy.computeImadPoolConfig(activeSettings)
                    val isGamingTun = activeSettings.activeGameName.isNotBlank() ||
                        activeSettings.speedProfile == SpeedProfile.LOW_LATENCY ||
                        activeSettings.protocolMode == ProtocolMode.IMAD_SINGLE
                    val packetBridge = TunToSocksBridge(
                        tunFd = pfd,
                        socksHost = "127.0.0.1",
                        socksPort = currentSocks,
                        dnsFallbackIp = activeSettings.dnsProvider.primaryIp,
                        mtu = effectiveMtu,
                        enableDnsCache = activeSettings.enableDnsCache,
                        enableHedgedDns = activeSettings.hedgedConnectEnabled && !activeSettings.dataSaverEnabled,
                        gameUdpDirectRelay = effectiveGameUdp,
                        stealthAdBlockerEnabled = activeSettings.stealthAdBlockerEnabled,
                        simShieldEnabled = activeSettings.simShieldEnabled,
                        gamingModeActive = isGamingTun,
                        enableTcpQuickAck = activeSettings.tcpQuickAckEnabled,
                        maxConnectRetries = poolConfig.maxConnectRetries,
                        allowDirectUdpDnsFallback = isByeDpiMode && !strictZeroLeak,
                        protectUdpSocket = { sock -> protect(sock) },
                        onTcpFlowRetry = { TunnelStateHolder.recordTcpFlowRetry() },
                        onTcpFlowSuccess = { TunnelStateHolder.recordTcpFlowSuccess() },
                        onTcpFlowFailure = {
                            val streak = TunnelStateHolder.recordTcpFlowFailure()
                            maybeTriggerPoolFailover(streak)
                        },
                    )
                    bridge = packetBridge
                    packetBridge.start()
                    TunnelStateHolder.addLog(
                        "TUN",
                        "TUN active (${poolConfig.tunnelPoolSize}x Imadlibrary pool, adBlock=${activeSettings.stealthAdBlockerEnabled}, simShield=${activeSettings.simShieldEnabled}, strictLock=$strictZeroLeak, MTU=$effectiveMtu) -> SOCKS5 :$currentSocks",
                    )
                }
            } catch (e: Exception) {
                TunnelStateHolder.addLog("TUN", "TUN setup error: ${e.message}", isError = true)
            }
        }
    }

    private fun maybeTriggerPoolFailover(consecutiveFailures: Int) {
        if (!isRunning.get()) return
        val now = System.currentTimeMillis()
        val elapsed = if (lastAutoReconnectMs == 0L) Long.MAX_VALUE else now - lastAutoReconnectMs
        if (LoadBalancePolicy.shouldTriggerPoolReconnect(activeSettings.loadBalanceFailover, consecutiveFailures, elapsed)) {
            lastAutoReconnectMs = now
            TunnelStateHolder.addLog("LB", "Pool degraded ($consecutiveFailures failed flows) — Imadlibrary failing over to next nodes...")
            serviceScope.launch {
                runCatching { imadEngine?.triggerPoolFailover() }
            }
        }
    }

    private fun stopTunnelAndSelf() {
        TunnelStateHolder.setStatus(TunnelStatus.STOPPING)
        serviceScope.launch {
            lifecycleMutex.withLock {
                stopTunnelInternal(updateStatusToDisconnected = true)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun stopTunnelInternal(updateStatusToDisconnected: Boolean) {
        isRunning.set(false)
        bandwidthSamplerJob?.cancel()
        bandwidthSamplerJob = null
        cleanupResources()
        if (updateStatusToDisconnected) {
            TunnelStateHolder.setStatus(TunnelStatus.DISCONNECTED)
            TunnelStateHolder.addLog("VPN", "Disconnected cleanly")
        }
    }

    private fun cleanupResources() {
        if (usingHevTunnel) {
            HevTunnelBridge.stop()
            usingHevTunnel = false
        }
        runCatching { bridge?.stop() }
        bridge = null
        runCatching { tunInterface?.close() }
        tunInterface = null
        runCatching { imadEngine?.stop() }
        imadEngine = null
        runCatching { usqueBridge?.stop() }
        usqueBridge = null
        runCatching { byeDpiBridge?.stop() }
        byeDpiBridge = null
        runCatching { kcptunBridge?.stop() }
        kcptunBridge = null
        releaseWifiLowLatencyLock()
        TunnelStateHolder.updatePingProState(kcptunActive = false, wifiLockActive = false)
        socksPort = 0
        httpPort = 0
    }

    private fun acquireWifiLowLatencyLockIfEnabled(settings: VpnSettings): Boolean {
        if (!settings.lowLatencyWifiLockEnabled) return false
        return runCatching {
            val wm = applicationContext.getSystemService(WifiManager::class.java) ?: return false
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            val lock = wifiLock ?: wm.createWifiLock(mode, "NASME:LowLatencyWifiLock").apply {
                setReferenceCounted(false)
            }.also { wifiLock = it }
            if (!lock.isHeld) lock.acquire()
            lock.isHeld
        }.getOrDefault(false)
    }

    private fun releaseWifiLowLatencyLock() {
        runCatching {
            val lock = wifiLock ?: return
            if (lock.isHeld) lock.release()
        }
        wifiLock = null
    }

    private fun startBandwidthSampler() {
        bandwidthSamplerJob?.cancel()
        bandwidthSamplerJob = serviceScope.launch {
            var heavySeconds = 0
            var idleSeconds = 0
            while (isActive && isRunning.get()) {
                delay(1000L)
                if (!isRunning.get()) break
                TunnelStateHolder.sampleBandwidthWindow()
                refreshBandwidthNotification(force = false)

                val s = activeSettings
                val canDynamicScale = s.dynamicPoolScalingEnabled &&
                    s.pinnedServerId.isBlank() &&
                    s.protocolMode != ProtocolMode.IMAD_SINGLE &&
                    s.protocolMode != ProtocolMode.WARP_MASQUE &&
                    s.protocolMode != ProtocolMode.BYEDPI_DESYNC &&
                    s.activeGameName.isBlank() &&
                    baseConfiguredPoolSize in 2..4
                if (canDynamicScale) {
                    val m = TunnelStateHolder.metrics.value
                    val combinedBps = m.downBytesPerSec + m.upBytesPerSec
                    if (combinedBps >= 1_500_000L || m.activeTcpFlows >= 6) {
                        heavySeconds++
                        idleSeconds = 0
                        val burstTarget = minOf(6, baseConfiguredPoolSize + 2)
                        if (heavySeconds >= 2 && currentScaledPoolSize < burstTarget) {
                            currentScaledPoolSize = burstTarget
                            TunnelStateHolder.configureLoadBalanceTarget(burstTarget)
                            imadEngine?.scalePoolTo(burstTarget)
                        }
                    } else if (combinedBps < 150_000L && m.activeTcpFlows <= 2) {
                        heavySeconds = 0
                        idleSeconds++
                        if (idleSeconds >= 20 && currentScaledPoolSize > baseConfiguredPoolSize) {
                            currentScaledPoolSize = baseConfiguredPoolSize
                            TunnelStateHolder.configureLoadBalanceTarget(baseConfiguredPoolSize)
                            imadEngine?.scalePoolTo(baseConfiguredPoolSize)
                        }
                    } else {
                        heavySeconds = 0
                        idleSeconds = 0
                    }
                }
            }
        }
    }

    private fun refreshBandwidthNotification(force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastNotificationUpdateMs < 1500L) return
        val m = TunnelStateHolder.metrics.value
        if (m.status != TunnelStatus.CONNECTED) return
        lastNotificationUpdateMs = now
        val region = m.activeRegion.ifBlank { "AUTO" }
        val downStr = formatRate(m.downBytesPerSec)
        val upStr = formatRate(m.upBytesPerSec)
        val poolLabel = if (m.activeTunnelCount > 0) " • ${m.activeTunnelCount}/${m.targetTunnelCount}T" else ""
        updateNotification(
            title = "NASME • ${ImadRegions.regionFlag(region)} ${ImadRegions.regionName(region)}",
            text = "↓ $downStr  •  ↑ $upStr$poolLabel",
        )
    }

    // ── Notification Helpers ───────────────────────────────────────────────────

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                NOTIFICATION_CHANNEL_ID,
                getString(R.string.vpn_notification_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.vpn_notification_channel_desc)
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(title: String, text: String): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val disconnectIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, PulseVpnService::class.java).apply { action = ACTION_DISCONNECT },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_widget_lock_closed)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(0, getString(R.string.vpn_action_disconnect), disconnectIntent)
            .build()
    }

    private fun startForegroundSafe(title: String, text: String) {
        val notification = buildNotification(title, text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(title: String, text: String) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(NOTIFICATION_ID, buildNotification(title, text))
    }

    private fun formatRate(bytesPerSec: Long): String {
        val mbps = (bytesPerSec * 8.0) / 1_000_000.0
        return when {
            mbps >= 1.0 -> String.format(Locale.US, "%.1f Mbps", mbps)
            bytesPerSec >= 1024L -> String.format(Locale.US, "%.0f KB/s", bytesPerSec / 1024.0)
            else -> "$bytesPerSec B/s"
        }
    }
}
