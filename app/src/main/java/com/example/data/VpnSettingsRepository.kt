package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.vpnPrefsDataStore: DataStore<Preferences> by preferencesDataStore(name = "pulsevpn_settings")

class VpnSettingsRepository(private val context: Context) {

    private object Keys {
        val SELECTED_REGION = stringPreferencesKey("selected_region")
        val PINNED_SERVER_ID = stringPreferencesKey("pinned_server_id")
        val PROTOCOL_MODE = stringPreferencesKey("protocol_mode")
        val SPEED_PROFILE = stringPreferencesKey("speed_profile")
        val DNS_PROVIDER = stringPreferencesKey("dns_provider")
        val WORKER_POOL_SIZE = intPreferencesKey("worker_pool_size")
        val TUNNEL_POOL_SIZE = intPreferencesKey("tunnel_pool_size")
        val LOAD_BALANCE_MODE = stringPreferencesKey("load_balance_mode")
        val LOAD_BALANCE_FAILOVER = booleanPreferencesKey("load_balance_failover")
        val MTU = intPreferencesKey("mtu")
        val ENABLE_DNS_CACHE = booleanPreferencesKey("enable_dns_cache")
        val GAME_UDP_DIRECT_RELAY = booleanPreferencesKey("game_udp_direct_relay")
        val SPLIT_TUNNEL_MODE = stringPreferencesKey("split_tunnel_mode")
        val SELECTED_GAME_PACKAGES = stringSetPreferencesKey("selected_game_packages")
        val ACTIVE_GAME_NAME = stringPreferencesKey("active_game_name")
        val ONLY_CLEAN_ENTRIES = booleanPreferencesKey("only_clean_entries")
        val HTTP_PROXY_ASSIST = booleanPreferencesKey("http_proxy_assist")
        val AUTO_RECONNECT = booleanPreferencesKey("auto_reconnect")
        val BUFFERBLOAT_GUARD_ENABLED = booleanPreferencesKey("bufferbloat_guard_enabled")
        val HEDGED_CONNECT_ENABLED = booleanPreferencesKey("hedged_connect_enabled")
        val SSH_BANNER_SPLIT_ENABLED = booleanPreferencesKey("ssh_banner_split_enabled")
        val NATIVE_C_TUNNEL_ENABLED = booleanPreferencesKey("native_c_tunnel_enabled")
        val DYNAMIC_POOL_SCALING_ENABLED = booleanPreferencesKey("dynamic_pool_scaling_enabled")
        val DATA_SAVER_ENABLED = booleanPreferencesKey("data_saver_enabled")
        val SPEED_TEST_DATA_MODE = stringPreferencesKey("speed_test_data_mode")
        val ROOT_OPTIMIZATION_ENABLED = booleanPreferencesKey("root_optimization_enabled")
        val TCP_QUICKACK_ENABLED = booleanPreferencesKey("tcp_quickack_enabled")
        val LOW_LATENCY_WIFI_LOCK_ENABLED = booleanPreferencesKey("low_latency_wifi_lock_enabled")
        val PARALLEL_START_RACE_ENABLED = booleanPreferencesKey("parallel_start_race_enabled")
        val KCPTUN_ENABLED = booleanPreferencesKey("kcptun_enabled")
        val KCPTUN_SERVER_HOST = stringPreferencesKey("kcptun_server_host")
        val KCPTUN_SERVER_PORT = intPreferencesKey("kcptun_server_port")
        val KCPTUN_KEY = stringPreferencesKey("kcptun_key")
        val KCPTUN_MODE = stringPreferencesKey("kcptun_mode")
        val KCPTUN_CRYPT = stringPreferencesKey("kcptun_crypt")
        val KCPTUN_DATA_SHARDS = intPreferencesKey("kcptun_data_shards")
        val KCPTUN_PARITY_SHARDS = intPreferencesKey("kcptun_parity_shards")
        val WARP_TRANSPORT = stringPreferencesKey("warp_transport")
        val BYEDPI_STRATEGY = stringPreferencesKey("byedpi_strategy")
        val SMART_MULTI_HOP_ENABLED = booleanPreferencesKey("smart_multi_hop_enabled")
        val RELAY_EXIT_REGION = stringPreferencesKey("relay_exit_region")
        val FULL_PROTECTION_ENABLED = booleanPreferencesKey("full_protection_enabled")
        val STEALTH_AD_BLOCKER_ENABLED = booleanPreferencesKey("stealth_ad_blocker_enabled")
        val SIM_SHIELD_ENABLED = booleanPreferencesKey("sim_shield_enabled")
        val BEST_DEFAULTS_V2 = booleanPreferencesKey("best_defaults_v2_applied")
    }

    val settingsFlow: Flow<VpnSettings> = context.vpnPrefsDataStore.data.map { prefs ->
        val proto = prefs[Keys.PROTOCOL_MODE]?.let { name ->
            runCatching { ProtocolMode.valueOf(name) }.getOrNull()
        } ?: ProtocolMode.IMAD_TURBO

        val profile = prefs[Keys.SPEED_PROFILE]?.let { name ->
            runCatching { SpeedProfile.valueOf(name) }.getOrNull()
        } ?: SpeedProfile.BALANCED

        val dns = prefs[Keys.DNS_PROVIDER]?.let { name ->
            runCatching { DnsProvider.valueOf(name) }.getOrNull()
        } ?: DnsProvider.CLOUDFLARE

        val splitMode = prefs[Keys.SPLIT_TUNNEL_MODE]?.let { name ->
            runCatching { SplitTunnelMode.valueOf(name) }.getOrNull()
        } ?: SplitTunnelMode.FULL_DEVICE

        val speedDataMode = prefs[Keys.SPEED_TEST_DATA_MODE]?.let { name ->
            runCatching { SpeedTestDataMode.valueOf(name) }.getOrNull()
        } ?: SpeedTestDataMode.ECO

        val warpTransport = prefs[Keys.WARP_TRANSPORT]?.let { name ->
            runCatching { WarpTransport.valueOf(name) }.getOrNull()
        } ?: WarpTransport.AUTO

        val byeDpiStrategy = prefs[Keys.BYEDPI_STRATEGY]?.let { name ->
            runCatching { ByeDpiStrategy.valueOf(name) }.getOrNull()
        } ?: ByeDpiStrategy.BALANCED

        val defaultPool = when (profile) {
            SpeedProfile.MAX_THROUGHPUT -> 4
            SpeedProfile.BALANCED -> 2
            SpeedProfile.LOW_LATENCY -> 1
        }
        val poolSize = (prefs[Keys.TUNNEL_POOL_SIZE] ?: defaultPool).coerceIn(1, 8)
        val lbMode = prefs[Keys.LOAD_BALANCE_MODE]?.let { name ->
            runCatching { LoadBalanceMode.valueOf(name) }.getOrNull()
        } ?: LoadBalanceMode.fromPoolSize(poolSize)

        VpnSettings(
            selectedRegion = prefs[Keys.SELECTED_REGION] ?: "",
            pinnedServerId = prefs[Keys.PINNED_SERVER_ID] ?: "",
            protocolMode = proto,
            speedProfile = profile,
            dnsProvider = dns,
            workerPoolSize = (prefs[Keys.WORKER_POOL_SIZE] ?: 10).coerceIn(4, 16),
            tunnelPoolSize = poolSize,
            loadBalanceMode = lbMode,
            loadBalanceFailover = prefs[Keys.LOAD_BALANCE_FAILOVER] ?: true,
            mtu = (prefs[Keys.MTU] ?: 1320).coerceIn(1280, 1500),
            enableDnsCache = prefs[Keys.ENABLE_DNS_CACHE] ?: true,
            gameUdpDirectRelay = prefs[Keys.GAME_UDP_DIRECT_RELAY] ?: false,
            splitTunnelMode = splitMode,
            selectedGamePackages = prefs[Keys.SELECTED_GAME_PACKAGES] ?: emptySet(),
            activeGameName = prefs[Keys.ACTIVE_GAME_NAME] ?: "",
            onlyCleanEntries = prefs[Keys.ONLY_CLEAN_ENTRIES] ?: true,
            httpProxyAssist = prefs[Keys.HTTP_PROXY_ASSIST] ?: true,
            autoReconnect = prefs[Keys.AUTO_RECONNECT] ?: true,
            bufferbloatGuardEnabled = prefs[Keys.BUFFERBLOAT_GUARD_ENABLED] ?: true,
            hedgedConnectEnabled = prefs[Keys.HEDGED_CONNECT_ENABLED] ?: true,
            sshBannerSplitEnabled = prefs[Keys.SSH_BANNER_SPLIT_ENABLED] ?: true,
            nativeCTunnelEnabled = prefs[Keys.NATIVE_C_TUNNEL_ENABLED] ?: true,
            dynamicPoolScalingEnabled = prefs[Keys.DYNAMIC_POOL_SCALING_ENABLED] ?: true,
            dataSaverEnabled = prefs[Keys.DATA_SAVER_ENABLED] ?: true,
            speedTestDataMode = speedDataMode,
            rootOptimizationEnabled = prefs[Keys.ROOT_OPTIMIZATION_ENABLED] ?: false,
            tcpQuickAckEnabled = prefs[Keys.TCP_QUICKACK_ENABLED] ?: true,
            lowLatencyWifiLockEnabled = prefs[Keys.LOW_LATENCY_WIFI_LOCK_ENABLED] ?: true,
            parallelStartRaceEnabled = prefs[Keys.PARALLEL_START_RACE_ENABLED] ?: true,
            kcptunEnabled = prefs[Keys.KCPTUN_ENABLED] ?: false,
            kcptunServerHost = prefs[Keys.KCPTUN_SERVER_HOST] ?: "",
            kcptunServerPort = (prefs[Keys.KCPTUN_SERVER_PORT] ?: 29900).coerceIn(1, 65535),
            kcptunKey = prefs[Keys.KCPTUN_KEY] ?: "nasme",
            kcptunMode = prefs[Keys.KCPTUN_MODE] ?: "fast3",
            kcptunCrypt = prefs[Keys.KCPTUN_CRYPT] ?: "aes-128",
            kcptunDataShards = (prefs[Keys.KCPTUN_DATA_SHARDS] ?: 10).coerceIn(0, 64),
            kcptunParityShards = (prefs[Keys.KCPTUN_PARITY_SHARDS] ?: 3).coerceIn(0, 64),
            warpTransport = warpTransport,
            byeDpiStrategy = byeDpiStrategy,
            smartMultiHopEnabled = prefs[Keys.SMART_MULTI_HOP_ENABLED] ?: false,
            relayExitRegion = (prefs[Keys.RELAY_EXIT_REGION] ?: "DE").ifBlank { "DE" },
            fullProtectionEnabled = prefs[Keys.FULL_PROTECTION_ENABLED] ?: false,
            stealthAdBlockerEnabled = prefs[Keys.STEALTH_AD_BLOCKER_ENABLED] ?: false,
            simShieldEnabled = prefs[Keys.SIM_SHIELD_ENABLED] ?: false,
        )
    }

    suspend fun currentSettings(): VpnSettings = settingsFlow.first()

    suspend fun setSelectedRegion(code: String) {
        context.vpnPrefsDataStore.edit { prefs ->
            prefs[Keys.SELECTED_REGION] = code
            prefs[Keys.PINNED_SERVER_ID] = ""
        }
    }

    suspend fun setPinnedServer(serverId: String, region: String) {
        context.vpnPrefsDataStore.edit { prefs ->
            prefs[Keys.PINNED_SERVER_ID] = serverId
            prefs[Keys.SELECTED_REGION] = region
        }
    }

    suspend fun setProtocolMode(mode: ProtocolMode) {
        context.vpnPrefsDataStore.edit { it[Keys.PROTOCOL_MODE] = mode.name }
    }

    suspend fun setSpeedProfile(profile: SpeedProfile) {
        context.vpnPrefsDataStore.edit {
            val pool = when (profile) {
                SpeedProfile.MAX_THROUGHPUT -> 4
                SpeedProfile.BALANCED -> 2
                SpeedProfile.LOW_LATENCY -> 1
            }
            it[Keys.SPEED_PROFILE] = profile.name
            it[Keys.WORKER_POOL_SIZE] = profile.defaultWorkers
            it[Keys.TUNNEL_POOL_SIZE] = pool
            it[Keys.LOAD_BALANCE_MODE] = LoadBalanceMode.fromPoolSize(pool).name
        }
    }

    suspend fun setDnsProvider(provider: DnsProvider) {
        context.vpnPrefsDataStore.edit { it[Keys.DNS_PROVIDER] = provider.name }
    }

    suspend fun setWorkerPoolSize(size: Int) {
        context.vpnPrefsDataStore.edit { it[Keys.WORKER_POOL_SIZE] = size.coerceIn(4, 16) }
    }

    suspend fun setTunnelPoolSize(size: Int) {
        val clamped = size.coerceIn(1, 8)
        context.vpnPrefsDataStore.edit {
            it[Keys.TUNNEL_POOL_SIZE] = clamped
            it[Keys.LOAD_BALANCE_MODE] = LoadBalanceMode.fromPoolSize(clamped).name
        }
    }

    suspend fun setLoadBalanceMode(mode: LoadBalanceMode) {
        context.vpnPrefsDataStore.edit {
            it[Keys.LOAD_BALANCE_MODE] = mode.name
            it[Keys.TUNNEL_POOL_SIZE] = mode.tunnelCount
            it[Keys.WORKER_POOL_SIZE] = mode.recommendedWorkers
        }
    }

    suspend fun setLoadBalanceFailover(enabled: Boolean) {
        context.vpnPrefsDataStore.edit { it[Keys.LOAD_BALANCE_FAILOVER] = enabled }
    }

    suspend fun setMtu(mtu: Int) {
        context.vpnPrefsDataStore.edit { it[Keys.MTU] = mtu.coerceIn(1280, 1500) }
    }

    suspend fun setEnableDnsCache(enabled: Boolean) {
        context.vpnPrefsDataStore.edit { it[Keys.ENABLE_DNS_CACHE] = enabled }
    }

    suspend fun setGameUdpDirectRelay(enabled: Boolean) {
        context.vpnPrefsDataStore.edit { it[Keys.GAME_UDP_DIRECT_RELAY] = enabled }
    }

    suspend fun setSplitTunnelMode(mode: SplitTunnelMode) {
        context.vpnPrefsDataStore.edit { it[Keys.SPLIT_TUNNEL_MODE] = mode.name }
    }

    suspend fun toggleGamePackage(packageName: String) {
        context.vpnPrefsDataStore.edit { prefs ->
            val current = prefs[Keys.SELECTED_GAME_PACKAGES] ?: emptySet()
            prefs[Keys.SELECTED_GAME_PACKAGES] = if (packageName in current) current - packageName else current + packageName
        }
    }

    suspend fun applyGameBoostPreset(game: GameProfile, bestServerId: String?, bestRegion: String) {
        context.vpnPrefsDataStore.edit { prefs ->
            // IMAD_SINGLE guarantees Login + Lobby + Gateway share ONE identical EU exit IP
            // (prevents Riot Wild Rift Error 100013 caused by mid-session IP switching).
            prefs[Keys.PROTOCOL_MODE] = ProtocolMode.IMAD_SINGLE.name
            prefs[Keys.SPEED_PROFILE] = SpeedProfile.LOW_LATENCY.name
            prefs[Keys.WORKER_POOL_SIZE] = 10
            prefs[Keys.TUNNEL_POOL_SIZE] = 1
            prefs[Keys.LOAD_BALANCE_MODE] = LoadBalanceMode.SINGLE.name
            prefs[Keys.MTU] = game.recommendedMtu.coerceIn(1320, 1500)
            prefs[Keys.ENABLE_DNS_CACHE] = true
            prefs[Keys.GAME_UDP_DIRECT_RELAY] = false
            prefs[Keys.ACTIVE_GAME_NAME] = game.name
            prefs[Keys.SELECTED_REGION] = bestRegion
            prefs[Keys.PINNED_SERVER_ID] = bestServerId ?: ""
            prefs[Keys.SPLIT_TUNNEL_MODE] = SplitTunnelMode.FULL_DEVICE.name
            if (game.installedPackage != null) {
                val current = prefs[Keys.SELECTED_GAME_PACKAGES] ?: emptySet()
                prefs[Keys.SELECTED_GAME_PACKAGES] = current + game.installedPackage
            }
        }
    }

    suspend fun clearActiveGame() {
        context.vpnPrefsDataStore.edit { it[Keys.ACTIVE_GAME_NAME] = "" }
    }

    /**
     * Dedicated one-tap Game Connect preset: locks the AIR-selected lowest-jitter node
     * with fixed Single-IP (zero mid-match IP switching), Zero-Leak UDP OFF, and MTU 1320.
     */
    suspend fun applyGameConnectPreset(
        bestServerId: String?,
        bestRegion: String,
        dnsProvider: DnsProvider = DnsProvider.CLOUDFLARE,
        label: String = "Game Connect",
    ) {
        context.vpnPrefsDataStore.edit { prefs ->
            prefs[Keys.PROTOCOL_MODE] = ProtocolMode.IMAD_SINGLE.name
            prefs[Keys.SPEED_PROFILE] = SpeedProfile.LOW_LATENCY.name
            prefs[Keys.DNS_PROVIDER] = dnsProvider.name
            prefs[Keys.WORKER_POOL_SIZE] = 10
            prefs[Keys.TUNNEL_POOL_SIZE] = 1
            prefs[Keys.LOAD_BALANCE_MODE] = LoadBalanceMode.SINGLE.name
            prefs[Keys.LOAD_BALANCE_FAILOVER] = true
            prefs[Keys.MTU] = 1320
            prefs[Keys.ENABLE_DNS_CACHE] = true
            prefs[Keys.GAME_UDP_DIRECT_RELAY] = false
            prefs[Keys.SPLIT_TUNNEL_MODE] = SplitTunnelMode.FULL_DEVICE.name
            prefs[Keys.ONLY_CLEAN_ENTRIES] = true
            prefs[Keys.HTTP_PROXY_ASSIST] = true
            prefs[Keys.AUTO_RECONNECT] = true
            prefs[Keys.FULL_PROTECTION_ENABLED] = false
            prefs[Keys.STEALTH_AD_BLOCKER_ENABLED] = false
            prefs[Keys.SIM_SHIELD_ENABLED] = false
            prefs[Keys.ACTIVE_GAME_NAME] = label
            prefs[Keys.SELECTED_REGION] = bestRegion
            prefs[Keys.PINNED_SERVER_ID] = bestServerId ?: ""
            prefs[Keys.TCP_QUICKACK_ENABLED] = true
            prefs[Keys.LOW_LATENCY_WIFI_LOCK_ENABLED] = true
            prefs[Keys.PARALLEL_START_RACE_ENABLED] = true
        }
    }

    suspend fun setOnlyCleanEntries(enabled: Boolean) {
        context.vpnPrefsDataStore.edit { it[Keys.ONLY_CLEAN_ENTRIES] = enabled }
    }

    suspend fun setHttpProxyAssist(enabled: Boolean) {
        context.vpnPrefsDataStore.edit { it[Keys.HTTP_PROXY_ASSIST] = enabled }
    }

    suspend fun setAutoReconnect(enabled: Boolean) {
        context.vpnPrefsDataStore.edit { it[Keys.AUTO_RECONNECT] = enabled }
    }

    suspend fun setBufferbloatGuardEnabled(enabled: Boolean) {
        context.vpnPrefsDataStore.edit { it[Keys.BUFFERBLOAT_GUARD_ENABLED] = enabled }
    }

    suspend fun setHedgedConnectEnabled(enabled: Boolean) {
        context.vpnPrefsDataStore.edit { it[Keys.HEDGED_CONNECT_ENABLED] = enabled }
    }

    suspend fun setSshBannerSplitEnabled(enabled: Boolean) {
        context.vpnPrefsDataStore.edit { it[Keys.SSH_BANNER_SPLIT_ENABLED] = enabled }
    }

    suspend fun setNativeCTunnelEnabled(enabled: Boolean) {
        context.vpnPrefsDataStore.edit { it[Keys.NATIVE_C_TUNNEL_ENABLED] = enabled }
    }

    suspend fun setDynamicPoolScalingEnabled(enabled: Boolean) {
        context.vpnPrefsDataStore.edit { it[Keys.DYNAMIC_POOL_SCALING_ENABLED] = enabled }
    }

    suspend fun setDataSaverEnabled(enabled: Boolean) {
        context.vpnPrefsDataStore.edit { it[Keys.DATA_SAVER_ENABLED] = enabled }
    }

    suspend fun setSpeedTestDataMode(mode: SpeedTestDataMode) {
        context.vpnPrefsDataStore.edit { it[Keys.SPEED_TEST_DATA_MODE] = mode.name }
    }

    suspend fun setRootOptimizationEnabled(enabled: Boolean) {
        context.vpnPrefsDataStore.edit { it[Keys.ROOT_OPTIMIZATION_ENABLED] = enabled }
    }

    suspend fun setTcpQuickAckEnabled(enabled: Boolean) {
        context.vpnPrefsDataStore.edit { it[Keys.TCP_QUICKACK_ENABLED] = enabled }
    }

    suspend fun setLowLatencyWifiLockEnabled(enabled: Boolean) {
        context.vpnPrefsDataStore.edit { it[Keys.LOW_LATENCY_WIFI_LOCK_ENABLED] = enabled }
    }

    suspend fun setParallelStartRaceEnabled(enabled: Boolean) {
        context.vpnPrefsDataStore.edit { it[Keys.PARALLEL_START_RACE_ENABLED] = enabled }
    }

    suspend fun setKcptunEnabled(enabled: Boolean) {
        context.vpnPrefsDataStore.edit { it[Keys.KCPTUN_ENABLED] = enabled }
    }

    suspend fun updateKcptunConfig(
        serverHost: String,
        serverPort: Int,
        key: String,
        mode: String,
        crypt: String,
        dataShards: Int,
        parityShards: Int,
    ) {
        context.vpnPrefsDataStore.edit { prefs ->
            prefs[Keys.KCPTUN_SERVER_HOST] = serverHost.trim()
            prefs[Keys.KCPTUN_SERVER_PORT] = serverPort.coerceIn(1, 65535)
            prefs[Keys.KCPTUN_KEY] = key
            prefs[Keys.KCPTUN_MODE] = mode
            prefs[Keys.KCPTUN_CRYPT] = crypt
            prefs[Keys.KCPTUN_DATA_SHARDS] = dataShards.coerceIn(0, 64)
            prefs[Keys.KCPTUN_PARITY_SHARDS] = parityShards.coerceIn(0, 64)
        }
    }

    suspend fun setWarpTransport(transport: WarpTransport) {
        context.vpnPrefsDataStore.edit { it[Keys.WARP_TRANSPORT] = transport.name }
    }

    suspend fun setByeDpiStrategy(strategy: ByeDpiStrategy) {
        context.vpnPrefsDataStore.edit { it[Keys.BYEDPI_STRATEGY] = strategy.name }
    }

    suspend fun setSmartMultiHopEnabled(enabled: Boolean) {
        context.vpnPrefsDataStore.edit { it[Keys.SMART_MULTI_HOP_ENABLED] = enabled }
    }

    suspend fun setRelayExitRegion(region: String) {
        context.vpnPrefsDataStore.edit { it[Keys.RELAY_EXIT_REGION] = region.ifBlank { "DE" }.uppercase() }
    }

    suspend fun setFullProtectionEnabled(enabled: Boolean) {
        context.vpnPrefsDataStore.edit { it[Keys.FULL_PROTECTION_ENABLED] = enabled }
    }

    suspend fun setStealthAdBlockerEnabled(enabled: Boolean) {
        context.vpnPrefsDataStore.edit { it[Keys.STEALTH_AD_BLOCKER_ENABLED] = enabled }
    }

    suspend fun setSimShieldEnabled(enabled: Boolean) {
        context.vpnPrefsDataStore.edit { it[Keys.SIM_SHIELD_ENABLED] = enabled }
    }

    /**
     * Applies optimal low-ping/high-speed defaults once for users upgrading from older versions.
     */
    suspend fun ensureBestDefaultsOnce() {
        val already = context.vpnPrefsDataStore.data.map { it[Keys.BEST_DEFAULTS_V2] == true }.first()
        if (!already) {
            applySyriaSmartAuto()
        }
    }

    /**
     * One-tap Best Auto preset powered by Imadlibrary (lowest jitter, HTTP Fast-Path, Zero-Leak).
     */
    suspend fun applySyriaSmartAuto() {
        context.vpnPrefsDataStore.edit { prefs ->
            prefs[Keys.SELECTED_REGION] = ""
            prefs[Keys.PINNED_SERVER_ID] = ""
            prefs[Keys.PROTOCOL_MODE] = ProtocolMode.IMAD_TURBO.name
            prefs[Keys.SPEED_PROFILE] = SpeedProfile.BALANCED.name
            prefs[Keys.DNS_PROVIDER] = DnsProvider.CLOUDFLARE.name
            prefs[Keys.WORKER_POOL_SIZE] = 10
            prefs[Keys.TUNNEL_POOL_SIZE] = 2
            prefs[Keys.LOAD_BALANCE_MODE] = LoadBalanceMode.BALANCED.name
            prefs[Keys.LOAD_BALANCE_FAILOVER] = true
            prefs[Keys.MTU] = 1320
            prefs[Keys.ENABLE_DNS_CACHE] = true
            prefs[Keys.GAME_UDP_DIRECT_RELAY] = false
            prefs[Keys.ACTIVE_GAME_NAME] = ""
            prefs[Keys.SPLIT_TUNNEL_MODE] = SplitTunnelMode.FULL_DEVICE.name
            prefs[Keys.ONLY_CLEAN_ENTRIES] = true
            prefs[Keys.HTTP_PROXY_ASSIST] = true
            prefs[Keys.AUTO_RECONNECT] = true
            prefs[Keys.BUFFERBLOAT_GUARD_ENABLED] = true
            prefs[Keys.HEDGED_CONNECT_ENABLED] = true
            prefs[Keys.SSH_BANNER_SPLIT_ENABLED] = true
            prefs[Keys.NATIVE_C_TUNNEL_ENABLED] = true
            prefs[Keys.DYNAMIC_POOL_SCALING_ENABLED] = true
            prefs[Keys.DATA_SAVER_ENABLED] = true
            prefs[Keys.TCP_QUICKACK_ENABLED] = true
            prefs[Keys.LOW_LATENCY_WIFI_LOCK_ENABLED] = true
            prefs[Keys.PARALLEL_START_RACE_ENABLED] = true
            prefs[Keys.KCPTUN_ENABLED] = false
            prefs[Keys.SMART_MULTI_HOP_ENABLED] = false
            prefs[Keys.FULL_PROTECTION_ENABLED] = false
            prefs[Keys.STEALTH_AD_BLOCKER_ENABLED] = false
            prefs[Keys.SIM_SHIELD_ENABLED] = false
            prefs[Keys.BEST_DEFAULTS_V2] = true
        }
    }
}
