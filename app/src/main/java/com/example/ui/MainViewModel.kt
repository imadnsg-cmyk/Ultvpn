package com.example.ui

import android.app.Application
import android.net.VpnService
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.PulseVpnApp
import com.example.data.AirNodeResult
import com.example.data.ByeDpiStrategy
import com.example.data.DnsProvider
import com.example.data.GameCatalog
import com.example.data.GameProfile
import com.example.data.GameTargetRegion
import com.example.data.LoadBalanceMode
import com.example.data.ProbeProgress
import com.example.data.ProtocolMode
import com.example.data.RegionSummary
import com.example.data.ServerNode
import com.example.data.SpeedProfile
import com.example.data.SpeedTestDataMode
import com.example.data.SpeedTestState
import com.example.data.SplitTunnelMode
import com.example.data.TunnelLogEntry
import com.example.data.TunnelMetrics
import com.example.data.TunnelStatus
import com.example.data.VpnSettings
import com.example.data.WarpTransport
import com.example.vpn.PulseVpnService
import com.example.vpn.RootTunnelTools
import com.example.vpn.TunnelStateHolder
import com.example.vpn.UsqueBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

enum class ServerFilter(val label: String) {
    ALL("All"),
    ONLINE("Online"),
    CLEAN("Clean"),
    FAST("<100ms"),
    NEAR_EU("Near EU"),
}

data class DashboardUiState(
    val settings: VpnSettings = VpnSettings(),
    val metrics: TunnelMetrics = TunnelMetrics(),
    val servers: List<ServerNode> = emptyList(),
    val regions: List<RegionSummary> = emptyList(),
    val games: List<GameProfile> = emptyList(),
    val airResults: List<AirNodeResult> = emptyList(),
    val isRunningAir: Boolean = false,
    val probeProgress: ProbeProgress = ProbeProgress(),
    val speedTest: SpeedTestState = SpeedTestState(),
    val logs: List<TunnelLogEntry> = emptyList(),
    val searchQuery: String = "",
    val activeFilter: ServerFilter = ServerFilter.ONLINE,
    val regionFilter: String = "",
    val rootCheck: RootTunnelTools.RootCheckResult = RootTunnelTools.RootCheckResult(
        suBinaryFound = false,
        rootVerified = false,
        detail = "Not checked yet",
    ),
    val isCheckingRoot: Boolean = false,
) {
    val totalServers: Int get() = servers.size
    val onlineServers: Int get() = servers.count { it.online }
    val cleanOnlineServers: Int get() = servers.count { it.online && !it.hasUsernameBug }
    val usernameBugCount: Int get() = servers.count { it.hasUsernameBug }
    val offlineServers: Int get() = servers.count { !it.online }
}

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val container = (application as PulseVpnApp).container
    private val serverRepo = container.serverRepository
    private val settingsRepo = container.settingsRepository
    private val speedTestEngine = container.speedTestEngine

    private val searchQuery = MutableStateFlow("")
    private val activeFilter = MutableStateFlow(ServerFilter.ONLINE)
    private val regionFilter = MutableStateFlow("")
    private val gamesList = MutableStateFlow<List<GameProfile>>(emptyList())
    private val isRunningAir = MutableStateFlow(false)
    private val rootCheckState = MutableStateFlow(
        RootTunnelTools.RootCheckResult(
            suBinaryFound = false,
            rootVerified = false,
            detail = "Not checked yet",
        ),
    )
    private val isCheckingRoot = MutableStateFlow(false)

    val uiState: StateFlow<DashboardUiState> = combine(
        combine(
            settingsRepo.settingsFlow,
            TunnelStateHolder.metrics,
            serverRepo.servers,
            serverRepo.probeProgress,
        ) { settings, metrics, servers, probe ->
            Quad(settings, metrics, servers, probe)
        },
        combine(
            speedTestEngine.state,
            TunnelStateHolder.logs,
            searchQuery,
            activeFilter,
            regionFilter,
        ) { speed, logs, query, filter, reg ->
            Quint(speed, logs, query, filter, reg)
        },
        combine(
            gamesList,
            TunnelStateHolder.airResults,
            isRunningAir,
            rootCheckState,
            isCheckingRoot,
        ) { games, air, runningAir, rootCheck, checkingRoot ->
            Quint(games, air, runningAir, rootCheck, checkingRoot)
        },
    ) { q1, q2, g ->
        DashboardUiState(
            settings = q1.a,
            metrics = q1.b,
            servers = q1.c,
            regions = serverRepo.getRegionSummaries(q1.c),
            probeProgress = q1.d,
            speedTest = q2.a,
            logs = q2.b,
            searchQuery = q2.c,
            activeFilter = q2.d,
            regionFilter = q2.e,
            games = g.a,
            airResults = g.b,
            isRunningAir = g.c,
            rootCheck = g.d,
            isCheckingRoot = g.e,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = DashboardUiState(),
    )

    init {
        viewModelScope.launch {
            settingsRepo.ensureBestDefaultsOnce()
            val current = settingsRepo.currentSettings()
            speedTestEngine.setDataMode(current.speedTestDataMode)
            serverRepo.ensureLoaded()
            gamesList.value = GameCatalog.detectInstalled(getApplication())
            rootCheckState.value = withContext(Dispatchers.IO) {
                RootTunnelTools.checkRoot(verifyWithSu = false)
            }
        }
    }

    fun prepareVpnIntent() = VpnService.prepare(getApplication())

    fun startVpn() {
        PulseVpnService.startConnect(getApplication())
    }

    fun stopVpn() {
        PulseVpnService.sendDisconnect(getApplication())
    }

    fun probeAllServers() {
        viewModelScope.launch {
            serverRepo.probeAllServers(timeoutMs = 1200)
        }
    }

    fun runAirProbe(preferredRegion: String = "") {
        if (isRunningAir.value) return
        viewModelScope.launch {
            isRunningAir.value = true
            try {
                val results = serverRepo.runAirGamingProbe(preferredRegion = preferredRegion, maxCandidates = 20)
                TunnelStateHolder.setAirResults(results)
                if (results.isNotEmpty()) {
                    val top = results.first()
                    TunnelStateHolder.addLog(
                        "AIR",
                        "Best gaming node: ${top.region} ${top.ip} (avg=${String.format(Locale.US, "%.1f", top.avgMs)}ms, jitter=${String.format(Locale.US, "%.1f", top.jitterMs)}ms, loss=${top.lossCount}/10)",
                    )
                }
            } finally {
                isRunningAir.value = false
            }
        }
    }

    /**
     * One-tap Target-Aware Game Connect: races Anycast DNS (1.1.1.1 / 8.8.8.8 / 9.9.9.9)
     * in parallel with a 10-probe AIR scan prioritized on the target game server city,
     * pins the most stable node (zero mid-match IP switching, zero leak), and connects immediately.
     */
    fun gameConnect(
        target: GameTargetRegion = GameTargetRegion.EU_FRANKFURT,
        onReadyToStart: () -> Unit,
    ) {
        if (isRunningAir.value) return
        viewModelScope.launch {
            isRunningAir.value = true
            try {
                val (results, dnsWinner) = coroutineScope {
                    val probeDeferred = async {
                        serverRepo.runAirGamingProbe(
                            preferredRegion = target.primaryRegion,
                            maxCandidates = 20,
                            samplesPerNode = 10,
                            targetRegions = target.fallbackRegions,
                        )
                    }
                    val dnsDeferred = async {
                        serverRepo.raceFastestDns()
                    }
                    probeDeferred.await() to dnsDeferred.await()
                }
                val (bestDns, dnsMs) = dnsWinner
                val dnsNote = if (dnsMs > 0) "${bestDns.displayName} ${dnsMs}ms" else bestDns.displayName
                TunnelStateHolder.setAirResults(results)
                val top = results.firstOrNull()
                if (top != null) {
                    settingsRepo.applyGameConnectPreset(
                        bestServerId = top.serverId,
                        bestRegion = top.region,
                        dnsProvider = bestDns,
                        label = "Game • ${target.label}",
                    )
                    TunnelStateHolder.addLog(
                        "GAME",
                        "Game Connect (${target.label}) locked ${top.region} ${top.ip} (avg=${String.format(Locale.US, "%.1f", top.avgMs)}ms, jitter=${String.format(Locale.US, "%.2f", top.jitterMs)}ms, loss=${top.lossCount}/10) • DNS $dnsNote",
                    )
                } else {
                    settingsRepo.applyGameConnectPreset(
                        bestServerId = null,
                        bestRegion = target.primaryRegion,
                        dnsProvider = bestDns,
                        label = "Game • ${target.label}",
                    )
                    TunnelStateHolder.addLog(
                        "GAME",
                        "Game Connect (${target.label}) using ${target.primaryRegion} • DNS $dnsNote",
                    )
                }
            } finally {
                isRunningAir.value = false
            }
            val status = TunnelStateHolder.metrics.value.status
            if (status == TunnelStatus.CONNECTED ||
                status == TunnelStatus.CONNECTING ||
                status == TunnelStatus.RECONNECTING
            ) {
                PulseVpnService.sendRestart(getApplication())
            } else {
                onReadyToStart()
            }
        }
    }

    private fun restartVpnIfActive() {
        val status = TunnelStateHolder.metrics.value.status
        if (status == TunnelStatus.CONNECTED ||
            status == TunnelStatus.CONNECTING ||
            status == TunnelStatus.RECONNECTING
        ) {
            PulseVpnService.sendRestart(getApplication())
        }
    }

    fun onTunnelConfigFinished() {
        restartVpnIfActive()
    }

    fun boostGame(game: GameProfile, regionOverride: String? = null) {
        viewModelScope.launch {
            val targetRegion = regionOverride?.takeIf { it.isNotBlank() } ?: game.recommendedRegion
            // Keep pinnedServerId null so Imadlibrary can rotate freely if Riot WAF blocks one exit IP
            settingsRepo.applyGameBoostPreset(game, bestServerId = null, bestRegion = targetRegion)
            TunnelStateHolder.addLog(
                "GAME",
                "Boost preset applied for ${game.name}: Single-IP 1x + Zero-Leak UDP OFF + MTU ${game.recommendedMtu} + Region $targetRegion",
            )
            restartVpnIfActive()
        }
    }

    fun setSpeedTestDataMode(mode: SpeedTestDataMode) {
        speedTestEngine.setDataMode(mode)
        viewModelScope.launch {
            settingsRepo.setSpeedTestDataMode(mode)
        }
    }

    fun runSpeedTest() {
        viewModelScope.launch {
            val mode = settingsRepo.currentSettings().speedTestDataMode
            speedTestEngine.setDataMode(mode)
            speedTestEngine.runSpeedTest(mode)
        }
    }

    fun selectRegion(regionCode: String) {
        viewModelScope.launch {
            settingsRepo.setSelectedRegion(regionCode)
            settingsRepo.clearActiveGame()
            restartVpnIfActive()
        }
    }

    fun selectServerNode(node: ServerNode) {
        viewModelScope.launch {
            settingsRepo.setPinnedServer(node.id, node.region)
            restartVpnIfActive()
        }
    }

    fun setProtocolMode(mode: ProtocolMode) {
        viewModelScope.launch {
            settingsRepo.setProtocolMode(mode)
            restartVpnIfActive()
        }
    }

    fun setWarpTransport(transport: WarpTransport) {
        viewModelScope.launch {
            settingsRepo.setWarpTransport(transport)
            if (settingsRepo.currentSettings().protocolMode == ProtocolMode.WARP_MASQUE) {
                restartVpnIfActive()
            }
        }
    }

    fun setByeDpiStrategy(strategy: ByeDpiStrategy) {
        viewModelScope.launch {
            settingsRepo.setByeDpiStrategy(strategy)
            if (settingsRepo.currentSettings().protocolMode == ProtocolMode.BYEDPI_DESYNC) {
                restartVpnIfActive()
            }
        }
    }

    fun setSmartMultiHopEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepo.setSmartMultiHopEnabled(enabled)
            restartVpnIfActive()
        }
    }

    fun setRelayExitRegion(region: String) {
        viewModelScope.launch {
            settingsRepo.setRelayExitRegion(region)
            if (settingsRepo.currentSettings().smartMultiHopEnabled) {
                restartVpnIfActive()
            }
        }
    }

    fun resetWarpRegistration() {
        viewModelScope.launch(Dispatchers.IO) {
            UsqueBridge.clearSavedConfig(getApplication())
            TunnelStateHolder.addLog("WARP", "Cleared saved WARP key — will re-register on next connect")
        }
    }

    fun setSpeedProfile(profile: SpeedProfile) {
        viewModelScope.launch {
            settingsRepo.setSpeedProfile(profile)
            restartVpnIfActive()
        }
    }

    fun setDnsProvider(provider: DnsProvider) {
        viewModelScope.launch {
            settingsRepo.setDnsProvider(provider)
            restartVpnIfActive()
        }
    }

    fun setWorkerPoolSize(size: Int) {
        viewModelScope.launch { settingsRepo.setWorkerPoolSize(size) }
    }

    fun setTunnelPoolSize(size: Int) {
        val clamped = size.coerceIn(1, 8)
        TunnelStateHolder.configureLoadBalanceTarget(clamped)
        viewModelScope.launch { settingsRepo.setTunnelPoolSize(clamped) }
    }

    fun setLoadBalanceMode(mode: LoadBalanceMode) {
        TunnelStateHolder.configureLoadBalanceTarget(mode.tunnelCount)
        viewModelScope.launch {
            settingsRepo.setLoadBalanceMode(mode)
            TunnelStateHolder.addLog(
                "LB",
                "Load Balance mode set to ${mode.displayName} (${mode.tunnelCount}x tunnels, ${mode.recommendedWorkers}x workers)",
            )
            restartVpnIfActive()
        }
    }

    fun setLoadBalanceFailover(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepo.setLoadBalanceFailover(enabled)
            restartVpnIfActive()
        }
    }

    fun setMtu(mtu: Int) {
        viewModelScope.launch {
            settingsRepo.setMtu(mtu)
            restartVpnIfActive()
        }
    }

    fun setEnableDnsCache(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepo.setEnableDnsCache(enabled)
            restartVpnIfActive()
        }
    }

    fun setGameUdpDirectRelay(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepo.setGameUdpDirectRelay(enabled)
            restartVpnIfActive()
        }
    }

    fun setSplitTunnelMode(mode: SplitTunnelMode) {
        viewModelScope.launch {
            settingsRepo.setSplitTunnelMode(mode)
            restartVpnIfActive()
        }
    }

    fun toggleGamePackage(pkg: String) {
        viewModelScope.launch {
            val prevMode = settingsRepo.currentSettings().splitTunnelMode
            settingsRepo.toggleGamePackage(pkg)
            if (prevMode != SplitTunnelMode.FULL_DEVICE) {
                restartVpnIfActive()
            }
        }
    }

    fun setOnlyCleanEntries(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepo.setOnlyCleanEntries(enabled)
            restartVpnIfActive()
        }
    }

    fun setHttpProxyAssist(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepo.setHttpProxyAssist(enabled)
            restartVpnIfActive()
        }
    }

    fun setAutoReconnect(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepo.setAutoReconnect(enabled)
            restartVpnIfActive()
        }
    }

    fun setBufferbloatGuardEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepo.setBufferbloatGuardEnabled(enabled)
            TunnelStateHolder.addLog(
                "RTCP",
                if (enabled) "R-TCP Bloat Guard ON (dynamic upload pacing on RTT spikes)" else "R-TCP Bloat Guard OFF",
            )
            restartVpnIfActive()
        }
    }

    fun setHedgedConnectEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepo.setHedgedConnectEnabled(enabled)
            TunnelStateHolder.addLog(
                "HEDGE",
                if (enabled) "Hedged Dual-Path Connect & DNS Race ON (>150ms)" else "Hedged Connect & DNS Race OFF",
            )
            restartVpnIfActive()
        }
    }

    fun setSshBannerSplitEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepo.setSshBannerSplitEnabled(enabled)
            TunnelStateHolder.addLog(
                "DPI",
                if (enabled) "ByeDPI 4-byte SSH Banner Split ON" else "SSH Banner Split OFF",
            )
            restartVpnIfActive()
        }
    }

    fun setNativeCTunnelEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepo.setNativeCTunnelEnabled(enabled)
            TunnelStateHolder.addLog(
                "HEV",
                if (enabled) "Native C TUN Core (hev-socks5-tunnel v2.21) ON" else "Kotlin Userspace TUN Bridge selected",
            )
            restartVpnIfActive()
        }
    }

    fun setDynamicPoolScalingEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepo.setDynamicPoolScalingEnabled(enabled)
            TunnelStateHolder.addLog(
                "SCALE",
                if (enabled) "Dynamic Load Pool Scaling ON (2x <-> 4x)" else "Dynamic Load Pool Scaling OFF",
            )
            restartVpnIfActive()
        }
    }

    fun setDataSaverEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepo.setDataSaverEnabled(enabled)
            val nextSpeedMode = if (enabled) SpeedTestDataMode.ECO else SpeedTestDataMode.FULL
            if (enabled) {
                settingsRepo.setSpeedTestDataMode(SpeedTestDataMode.ECO)
                speedTestEngine.setDataMode(SpeedTestDataMode.ECO)
            }
            TunnelStateHolder.addLog(
                "DATA",
                if (enabled) "Bundle Data Saver ON (VPN marked metered, Eco ~4 MB SpeedTest)" else "Bundle Data Saver OFF (${nextSpeedMode.name})",
            )
            restartVpnIfActive()
        }
    }

    fun setRootOptimizationEnabled(enabled: Boolean, onNotice: (String) -> Unit = {}) {
        viewModelScope.launch {
            settingsRepo.setRootOptimizationEnabled(enabled)
            if (enabled) {
                val res = withContext(Dispatchers.IO) {
                    val check = RootTunnelTools.checkRoot(verifyWithSu = true)
                    rootCheckState.value = check
                    if (check.rootVerified) RootTunnelTools.applyKernelTcpOptimizations() else null
                }
                if (res != null) {
                    TunnelStateHolder.addLog("ROOT", res.summary)
                    onNotice(res.summary)
                } else {
                    val detail = rootCheckState.value.detail
                    TunnelStateHolder.addLog("ROOT", "Root Mode armed — $detail")
                    onNotice("Saved for later: $detail")
                }
            } else {
                val restored = withContext(Dispatchers.IO) {
                    if (rootCheckState.value.rootVerified) RootTunnelTools.restoreDefaultTcpSettings() else null
                }
                if (restored != null) {
                    TunnelStateHolder.addLog("ROOT", restored.summary)
                    onNotice(restored.summary)
                } else {
                    TunnelStateHolder.addLog("ROOT", "Root Kernel TCP Mode OFF")
                }
            }
        }
    }

    fun setTcpQuickAckEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepo.setTcpQuickAckEnabled(enabled)
            TunnelStateHolder.addLog(
                "PING",
                if (enabled) "TCP_QUICKACK + 8s UserTimeout + DSCP EF ON" else "TCP_QUICKACK Tuning OFF",
            )
            restartVpnIfActive()
        }
    }

    fun setLowLatencyWifiLockEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepo.setLowLatencyWifiLockEnabled(enabled)
            TunnelStateHolder.addLog(
                "WIFI",
                if (enabled) "Wi-Fi Low-Latency Lock ON (stops DTIM sleep ping spikes)" else "Wi-Fi Low-Latency Lock OFF",
            )
            restartVpnIfActive()
        }
    }

    fun setParallelStartRaceEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepo.setParallelStartRaceEnabled(enabled)
            TunnelStateHolder.addLog(
                "RACE",
                if (enabled) "Happy Eyeballs 2-Node Parallel Connect Race ON" else "Parallel Connect Race OFF",
            )
            restartVpnIfActive()
        }
    }

    fun setKcptunEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepo.setKcptunEnabled(enabled)
            val s = settingsRepo.currentSettings()
            val extraPct = com.example.vpn.KcptunBridge.estimateFecOverheadPercent(s.kcptunDataShards, s.kcptunParityShards)
            TunnelStateHolder.addLog(
                "KCP",
                if (enabled) "xtaci/kcptun Bridge ON (+$extraPct% FEC data cost, server=${s.kcptunServerHost.ifBlank { "not set" }})" else "xtaci/kcptun Bridge OFF",
            )
            restartVpnIfActive()
        }
    }

    fun saveKcptunConfig(
        serverHost: String,
        serverPort: Int,
        key: String,
        mode: String,
        crypt: String,
        dataShards: Int,
        parityShards: Int,
    ) {
        viewModelScope.launch {
            settingsRepo.updateKcptunConfig(serverHost, serverPort, key, mode, crypt, dataShards, parityShards)
            val extraPct = com.example.vpn.KcptunBridge.estimateFecOverheadPercent(dataShards, parityShards)
            TunnelStateHolder.addLog(
                "KCP",
                "Saved KCP config: ${serverHost.trim().ifBlank { "<empty>" }}:$serverPort mode=$mode crypt=$crypt FEC=$dataShards:$parityShards (+$extraPct%)",
            )
            restartVpnIfActive()
        }
    }

    fun checkRootAccess(onResult: (String) -> Unit = {}) {
        if (isCheckingRoot.value) return
        viewModelScope.launch {
            isCheckingRoot.value = true
            try {
                val result = withContext(Dispatchers.IO) {
                    RootTunnelTools.checkRoot(verifyWithSu = true)
                }
                rootCheckState.value = result
                TunnelStateHolder.addLog("ROOT", result.detail)
                onResult(result.detail)
            } finally {
                isCheckingRoot.value = false
            }
        }
    }

    fun setFullProtectionEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepo.setFullProtectionEnabled(enabled)
            TunnelStateHolder.addLog(
                "SHIELD",
                if (enabled) "Full Protection ON (FLAG_SECURE + hardware watchdog + zero-leak lock)" else "Full Protection OFF",
            )
            restartVpnIfActive()
        }
    }

    fun setStealthAdBlockerEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepo.setStealthAdBlockerEnabled(enabled)
            TunnelStateHolder.addLog(
                "ADBLOCK",
                if (enabled) "Stealth Ad Blocker ON (low-detection DNS filter)" else "Stealth Ad Blocker OFF",
            )
            restartVpnIfActive()
        }
    }

    fun setSimShieldEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepo.setSimShieldEnabled(enabled)
            TunnelStateHolder.addLog(
                "SIM",
                if (enabled) "SIM & Carrier Shield ON (carrier-tracker DNS filter + cellular bypass lock)" else "SIM & Carrier Shield OFF",
            )
            restartVpnIfActive()
        }
    }

    fun applySyriaSmartAuto() {
        viewModelScope.launch {
            settingsRepo.applySyriaSmartAuto()
            TunnelStateHolder.addLog(
                "AUTO",
                "Smart Auto enabled: Nearest EU + Imadlibrary Turbo + 2x pool + MTU 1320 + 2MB Window",
            )
            restartVpnIfActive()
        }
    }

    fun requestPinWidget(): Boolean {
        val ctx = getApplication<Application>()
        return if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            val mgr = android.appwidget.AppWidgetManager.getInstance(ctx)
            if (mgr.isRequestPinAppWidgetSupported) {
                val provider = android.content.ComponentName(ctx, com.example.widget.PulseVpnWidgetProvider::class.java)
                mgr.requestPinAppWidget(provider, null, null)
            } else {
                false
            }
        } else {
            false
        }
    }

    fun requestAddQuickSettingsTile(onResult: (String) -> Unit) {
        val ctx = getApplication<Application>()
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            val sbm = ctx.getSystemService(android.app.StatusBarManager::class.java)
            if (sbm == null) {
                onResult("Pull down Quick Settings → Edit (pencil) → add NASME")
                return
            }
            val component = android.content.ComponentName(ctx, com.example.vpn.PulseVpnTileService::class.java)
            val icon = android.graphics.drawable.Icon.createWithResource(ctx, com.example.R.drawable.ic_qs_vpn_on)
            runCatching {
                sbm.requestAddTileService(
                    component,
                    ctx.getString(com.example.R.string.qs_tile_label),
                    icon,
                    ctx.mainExecutor,
                ) { resultCode ->
                    val msg = when (resultCode) {
                        android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED ->
                            "NASME added to Quick Settings panel!"
                        android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED ->
                            "NASME tile is already in your panel"
                        else ->
                            "Pull down Quick Settings → Edit (pencil) → add NASME"
                    }
                    onResult(msg)
                }
            }.onFailure {
                onResult("Pull down Quick Settings → Edit (pencil) → add NASME")
            }
        } else {
            onResult("Pull down Quick Settings → Edit (pencil) → add NASME")
        }
    }

    fun updateSearchQuery(query: String) {
        searchQuery.value = query
    }

    fun updateServerFilter(filter: ServerFilter) {
        activeFilter.value = filter
    }

    fun updateRegionFilter(region: String) {
        regionFilter.value = if (regionFilter.value == region) "" else region
    }

    fun clearLogs() {
        TunnelStateHolder.clearLogs()
    }

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)
    private data class Quint<A, B, C, D, E>(val a: A, val b: B, val c: C, val d: D, val e: E)
}
