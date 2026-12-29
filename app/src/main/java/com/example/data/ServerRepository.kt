package com.example.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger

class ServerRepository(private val context: Context) {

    private val _servers = MutableStateFlow<List<ServerNode>>(emptyList())
    val servers: StateFlow<List<ServerNode>> = _servers.asStateFlow()

    private val _probeProgress = MutableStateFlow(ProbeProgress())
    val probeProgress: StateFlow<ProbeProgress> = _probeProgress.asStateFlow()

    @Volatile
    private var rawEntries: List<String> = emptyList()

    @Volatile
    private var loaded = false

    suspend fun ensureLoaded() {
        if (loaded) return
        withContext(Dispatchers.IO) {
            if (loaded) return@withContext
            val raw = context.assets.open("psiphon_servers.txt")
                .bufferedReader()
                .useLines { seq -> seq.map { it.trim() }.filter { it.isNotEmpty() }.toList() }
            rawEntries = raw

            val metaJson = context.assets.open("servers_meta.json")
                .bufferedReader()
                .use { it.readText() }
            val arr = JSONArray(metaJson)
            val list = ArrayList<ServerNode>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val capsArr = obj.optJSONArray("capabilities")
                val caps = buildList {
                    if (capsArr != null) {
                        for (j in 0 until capsArr.length()) {
                            add(capsArr.optString(j))
                        }
                    }
                }
                list.add(
                    ServerNode(
                        id = obj.getString("id"),
                        ip = obj.getString("ip"),
                        region = obj.optString("region", "UN"),
                        sshPort = obj.optInt("sshPort", 22),
                        osshPort = obj.optInt("osshPort", 0),
                        tlsPort = obj.optInt("tlsPort", 0),
                        quicPort = obj.optInt("quicPort", 0),
                        meekPort = obj.optInt("meekPort", 0),
                        shadowsocksPort = obj.optInt("shadowsocksPort", 0),
                        capabilities = caps,
                        sshOpen = obj.optBoolean("sshOpen", false),
                        osshOpen = obj.optBoolean("osshOpen", false),
                        tlsOpen = obj.optBoolean("tlsOpen", false),
                        meekOpen = obj.optBoolean("meekOpen", false),
                        online = obj.optBoolean("initialOnline", false),
                        latencyMs = obj.optInt("initialLatencyMs", -1),
                        sshBanner = obj.optString("sshBanner", ""),
                        hasUsernameBug = obj.optBoolean("hasUsernameBug", false),
                        entryIndex = obj.optInt("entryIndex", i),
                        probed = false,
                    ),
                )
            }
            _servers.value = list
            loaded = true
        }
    }

    fun getRegionSummaries(list: List<ServerNode> = _servers.value): List<RegionSummary> {
        return list.groupBy { it.region }
            .map { (code, nodes) ->
                val onlineNodes = nodes.filter { it.online }
                val cleanOnline = onlineNodes.filter { !it.hasUsernameBug }
                val bestMs = onlineNodes.mapNotNull { it.latencyMs.takeIf { ms -> ms > 0 } }.minOrNull() ?: -1
                RegionSummary(
                    code = code,
                    name = PsiphonConstants.regionName(code),
                    flag = PsiphonConstants.regionFlag(code),
                    totalCount = nodes.size,
                    onlineCount = onlineNodes.size,
                    cleanOnlineCount = cleanOnline.size,
                    bestLatencyMs = bestMs,
                )
            }
            .sortedWith(compareByDescending<RegionSummary> { it.onlineCount }.thenBy { if (it.bestLatencyMs > 0) it.bestLatencyMs else Int.MAX_VALUE })
    }

    @Volatile
    private var lastFastProbeMs: Long = 0L

    @Volatile
    private var lastFastProbeRegion: String = "__NONE__"

    /**
     * Ultra-fast pre-connect RTT race (~450ms) across diverse regional candidates (or the
     * user's chosen region) so Auto/Region mode ALWAYS ranks real lowest-ping servers from
     * the current device's network first (e.g., 2-14ms EU/UK nodes in Europe, ~70ms hubs in Syria).
     */
    suspend fun fastPreProbeForConnect(
        settings: VpnSettings,
        maxCandidates: Int = 72,
        preferSshPort: Boolean = false,
    ): Int = withContext(Dispatchers.IO) {
        ensureLoaded()
        if (settings.pinnedServerId.isNotBlank()) return@withContext 0
        val current = _servers.value
        if (current.isEmpty()) return@withContext 0

        val now = System.currentTimeMillis()
        val regionKey = "${settings.selectedRegion.uppercase()}:${if (preferSshPort) "SSH" else "AUTO"}"
        if (now - lastFastProbeMs < 60_000L && lastFastProbeRegion == regionKey && current.any { it.probed && it.online }) {
            return@withContext current.count { it.probed && it.online }
        }

        val filtered = current.filter { node ->
            val regionOk = settings.selectedRegion.isBlank() ||
                node.region.equals(settings.selectedRegion, ignoreCase = true)
            val cleanOk = !settings.onlyCleanEntries || !node.hasUsernameBug
            val sshOk = !preferSshPort || (node.sshOpen && node.sshPort > 0)
            regionOk && cleanOk && sshOk
        }.ifEmpty { current }

        // Auto mode: first send 1 scout per region to discover the nearest country on ANY ISP,
        // then fill remaining slots with the lowest known-RTT clean online nodes so we deeply
        // probe the fastest cluster (e.g. multiple GB/NL/DE/FR nodes instead of just 1-2).
        val candidates: List<ServerNode> = if (settings.selectedRegion.isBlank()) {
            val byRegion = filtered.groupBy { it.region }
            val picked = LinkedHashSet<ServerNode>()
            for ((_, nodes) in byRegion) {
                val bestInRegion = nodes.sortedWith(
                    compareByDescending<ServerNode> { it.online }
                        .thenBy { if (it.latencyMs > 0) it.latencyMs else Int.MAX_VALUE },
                ).firstOrNull()
                if (bestInRegion != null) {
                    picked.add(bestInRegion)
                    if (picked.size >= maxCandidates) break
                }
            }
            if (picked.size < maxCandidates) {
                val fastestRest = filtered.sortedWith(
                    compareByDescending<ServerNode> { it.online }
                        .thenBy { if (it.latencyMs > 0) it.latencyMs else Int.MAX_VALUE },
                )
                for (node in fastestRest) {
                    if (picked.add(node) && picked.size >= maxCandidates) break
                }
            }
            picked.toList()
        } else {
            filtered.sortedWith(
                compareByDescending<ServerNode> { it.online }
                    .thenBy { if (it.latencyMs > 0) it.latencyMs else Int.MAX_VALUE },
            ).take(maxCandidates)
        }

        if (candidates.isEmpty()) return@withContext 0

        val sem = Semaphore(32)
        val probeMap = HashMap<String, ServerNode>(candidates.size)
        val results = coroutineScope {
            candidates.map { node ->
                async(Dispatchers.IO) {
                    sem.withPermit {
                        val port = if (preferSshPort) {
                            when {
                                node.sshOpen && node.sshPort > 0 -> node.sshPort
                                node.sshPort > 0 -> node.sshPort
                                node.osshOpen && node.osshPort > 0 -> node.osshPort
                                else -> 22
                            }
                        } else {
                            when {
                                node.osshOpen && node.osshPort > 0 -> node.osshPort
                                node.sshOpen && node.sshPort > 0 -> node.sshPort
                                node.tlsPort > 0 -> node.tlsPort
                                node.sshPort > 0 -> node.sshPort
                                else -> 443
                            }
                        }
                        val ping = tcpPing(node.ip, port, timeoutMs = 450, readBanner = false)
                        if (ping.open && ping.latencyMs > 0) {
                            node.copy(online = true, latencyMs = ping.latencyMs, probed = true)
                        } else {
                            node.copy(online = false, latencyMs = -1, probed = true)
                        }
                    }
                }
            }.awaitAll()
        }

        results.forEach { probeMap[it.id] = it }

        // 2-sample stability re-probe on the top 12 fastest nodes so spiky/jittery servers
        // (e.g. 31ms on first SYN, 90ms on second) rank below rock-steady low-ping servers.
        val finalists = results
            .filter { it.online && it.latencyMs > 0 }
            .sortedBy { it.latencyMs }
            .take(12)
        if (finalists.isNotEmpty()) {
            val stabilized = coroutineScope {
                finalists.map { node ->
                    async(Dispatchers.IO) {
                        val port = when {
                            node.sshOpen && node.sshPort > 0 -> node.sshPort
                            node.osshOpen && node.osshPort > 0 -> node.osshPort
                            node.tlsPort > 0 -> node.tlsPort
                            node.sshPort > 0 -> node.sshPort
                            else -> 443
                        }
                        val ping2 = tcpPing(node.ip, port, timeoutMs = 450, readBanner = false)
                        if (ping2.open && ping2.latencyMs > 0) {
                            val r1 = node.latencyMs
                            val r2 = ping2.latencyMs
                            val avg = (r1 + r2) / 2
                            val jitter = kotlin.math.abs(r1 - r2)
                            node.copy(online = true, latencyMs = avg + jitter, probed = true)
                        } else {
                            // Penalize nodes that dropped the second probe
                            node.copy(online = true, latencyMs = node.latencyMs + 80, probed = true)
                        }
                    }
                }.awaitAll()
            }
            stabilized.forEach { probeMap[it.id] = it }
        }

        val onlineCount = probeMap.values.count { it.online }
        if (onlineCount > 0) {
            _servers.value = current.map { probeMap[it.id] ?: it }
            lastFastProbeMs = System.currentTimeMillis()
            lastFastProbeRegion = regionKey
        }
        onlineCount
    }

    /**
     * Builds the newline-delimited hex-encoded Psiphon server list with verbatim signatures intact,
     * sorted by live measured latency (when probed) so Psiphon establishes tunnels on the fastest
     * healthy servers first while keeping fallback entries intact.
     */
    suspend fun buildEncodedServerPayload(settings: VpnSettings): String {
        ensureLoaded()
        val current = _servers.value
        val entries = rawEntries
        if (entries.isEmpty() || current.isEmpty()) return ""

        val selectedNodes: List<ServerNode> = when {
            settings.pinnedServerId.isNotBlank() -> {
                val pinned = current.firstOrNull { it.id == settings.pinnedServerId }
                if (pinned != null) listOf(pinned) else current
            }
            else -> {
                val base = current.filter { node ->
                    val regionOk = settings.selectedRegion.isBlank() ||
                        node.region.equals(settings.selectedRegion, ignoreCase = true)
                    val cleanOk = !settings.onlyCleanEntries || !node.hasUsernameBug
                    regionOk && cleanOk
                }
                val hasLiveProbe = base.any { it.probed && it.online && it.latencyMs > 0 }
                val onlineFirst = base.filter { it.online }
                    .sortedWith(
                        if (hasLiveProbe) {
                            compareBy<ServerNode>(
                                { if (it.probed) 0 else 1 },
                                { if (it.latencyMs > 0) it.latencyMs else Int.MAX_VALUE },
                            )
                        } else {
                            compareBy<ServerNode>(
                                { regionDistanceTierForSyria(it.region) },
                                { if (it.latencyMs > 0) it.latencyMs else Int.MAX_VALUE },
                            )
                        },
                    )
                when {
                    // When live-probed in Auto mode, prefer the fast steady cluster while keeping
                    // enough fallback nodes (12-24) so a single reset never drops the tunnel.
                    hasLiveProbe && settings.selectedRegion.isBlank() -> {
                        val probedOnline = onlineFirst.filter { it.probed && it.online && it.latencyMs > 0 }
                        val bestMs = probedOnline.firstOrNull()?.latencyMs ?: 100
                        val ultraBand = probedOnline.filter { it.latencyMs <= bestMs + 15 }
                        val tightBand = probedOnline.filter { it.latencyMs <= maxOf(bestMs * 2, bestMs + 30) }
                        when {
                            ultraBand.size >= 6 -> ultraBand.take(16)
                            tightBand.size >= 6 -> tightBand.take(24)
                            else -> (probedOnline + onlineFirst).distinctBy { it.id }.take(32)
                        }
                    }
                    // When live-probed in a specific region, keep fast siblings with safe failover.
                    hasLiveProbe && settings.selectedRegion.isNotBlank() -> {
                        val probedOnline = onlineFirst.filter { it.probed && it.online && it.latencyMs > 0 }
                        val bestMs = probedOnline.firstOrNull()?.latencyMs ?: 100
                        val regionalFast = probedOnline.filter { it.latencyMs <= bestMs + 25 }
                        when {
                            regionalFast.size >= 3 -> regionalFast.take(12)
                            probedOnline.isNotEmpty() -> (probedOnline + onlineFirst).distinctBy { it.id }.take(12)
                            else -> onlineFirst.take(12)
                        }
                    }
                    onlineFirst.isNotEmpty() -> onlineFirst
                    base.isNotEmpty() -> base
                    else -> current.filter { it.online }
                        .sortedWith(
                            compareBy<ServerNode>(
                                { if (it.probed) 0 else regionDistanceTierForSyria(it.region) },
                                { if (it.latencyMs > 0) it.latencyMs else Int.MAX_VALUE },
                            ),
                        )
                        .ifEmpty { current }
                }
            }
        }

        val sb = StringBuilder(selectedNodes.size * 2800)
        for (node in selectedNodes) {
            val idx = node.entryIndex
            if (idx in entries.indices) {
                sb.append(entries[idx]).append('\n')
            }
        }
        return sb.toString()
    }

    suspend fun probeAllServers(timeoutMs: Int = 1200) {
        ensureLoaded()
        val current = _servers.value
        if (current.isEmpty() || _probeProgress.value.isProbing) return

        val total = current.size
        val completed = AtomicInteger(0)
        val onlineCount = AtomicInteger(0)
        _probeProgress.value = ProbeProgress(isProbing = true, completed = 0, total = total, onlineFound = 0)

        val semaphore = Semaphore(48)
        val updated = coroutineScope {
            current.map { node ->
                async(Dispatchers.IO) {
                    val result = semaphore.withPermit { probeSingle(node, timeoutMs) }
                    val done = completed.incrementAndGet()
                    if (result.online) onlineCount.incrementAndGet()
                    if (done % 8 == 0 || done == total) {
                        _probeProgress.value = ProbeProgress(
                            isProbing = done < total,
                            completed = done,
                            total = total,
                            onlineFound = onlineCount.get(),
                        )
                    }
                    result
                }
            }.awaitAll()
        }

        _servers.value = updated
        _probeProgress.value = ProbeProgress(
            isProbing = false,
            completed = total,
            total = total,
            onlineFound = updated.count { it.online },
        )
    }

    private fun probeSingle(node: ServerNode, timeoutMs: Int): ServerNode {
        val sshRes = if (node.sshPort > 0) tcpPing(node.ip, node.sshPort, timeoutMs, readBanner = true) else ProbePortResult(false, -1, "")
        val osshRes = if (node.osshPort > 0) tcpPing(node.ip, node.osshPort, timeoutMs, readBanner = false) else ProbePortResult(false, -1, "")
        val tlsRes = if (node.tlsPort > 0) tcpPing(node.ip, node.tlsPort, timeoutMs, readBanner = false) else ProbePortResult(false, -1, "")
        val meekRes = if (node.meekPort > 0) tcpPing(node.ip, node.meekPort, timeoutMs, readBanner = false) else ProbePortResult(false, -1, "")

        val bestMs = listOf(sshRes, osshRes, tlsRes, meekRes)
            .filter { it.open && it.latencyMs >= 0 }
            .minOfOrNull { it.latencyMs } ?: -1

        val isOnline = sshRes.open || osshRes.open || tlsRes.open || meekRes.open
        return node.copy(
            sshOpen = sshRes.open,
            osshOpen = osshRes.open,
            tlsOpen = tlsRes.open,
            meekOpen = meekRes.open,
            online = isOnline,
            latencyMs = bestMs,
            sshBanner = if (sshRes.banner.isNotBlank()) sshRes.banner else node.sshBanner,
            probed = true,
        )
    }

    /**
     * AIR (Adaptive Intelligent Routing) 5-sample gaming probe measuring average RTT,
     * jitter, and packet loss rate to rank the smoothest low-lag server nodes.
     */
    suspend fun runAirGamingProbe(
        preferredRegion: String = "",
        maxCandidates: Int = 20,
    ): List<AirNodeResult> = withContext(Dispatchers.IO) {
        ensureLoaded()
        val pool = _servers.value.filter { node ->
            node.online && !node.hasUsernameBug &&
                (preferredRegion.isBlank() || node.region.equals(preferredRegion, ignoreCase = true))
        }.sortedBy { if (it.latencyMs > 0) it.latencyMs else Int.MAX_VALUE }
            .take(maxCandidates)
            .ifEmpty {
                _servers.value.filter { it.online && !it.hasUsernameBug }
                    .sortedBy { if (it.latencyMs > 0) it.latencyMs else Int.MAX_VALUE }
                    .take(maxCandidates)
            }

        val sem = Semaphore(10)
        coroutineScope {
            pool.map { node ->
                async(Dispatchers.IO) {
                    sem.withPermit {
                        val port = when {
                            node.sshPort > 0 -> node.sshPort
                            node.osshPort > 0 -> node.osshPort
                            else -> 443
                        }
                        val samples = mutableListOf<Double>()
                        var loss = 0
                        repeat(5) {
                            val r = tcpPing(node.ip, port, timeoutMs = 1000, readBanner = false)
                            if (r.open && r.latencyMs >= 0) {
                                samples.add(r.latencyMs.toDouble())
                            } else {
                                loss++
                            }
                            kotlinx.coroutines.delay(25L)
                        }
                        if (samples.isEmpty()) return@withPermit null
                        val avg = samples.average()
                        val jitter = if (samples.size > 1) {
                            samples.zipWithNext { a, b -> kotlin.math.abs(b - a) }.average()
                        } else 0.0
                        AirNodeResult(
                            serverId = node.id,
                            ip = node.ip,
                            region = node.region,
                            avgMs = avg,
                            jitterMs = jitter,
                            lossCount = loss,
                            airScore = AirNodeResult.computeScore(avg, jitter, loss),
                        )
                    }
                }
            }.awaitAll().filterNotNull().sortedBy { it.airScore }
        }
    }

    private data class ProbePortResult(val open: Boolean, val latencyMs: Int, val banner: String)

    private fun tcpPing(ip: String, port: Int, timeoutMs: Int, readBanner: Boolean): ProbePortResult {
        val start = System.nanoTime()
        return try {
            Socket().use { socket ->
                socket.tcpNoDelay = true
                socket.connect(InetSocketAddress(ip, port), timeoutMs)
                val ms = ((System.nanoTime() - start) / 1_000_000L).toInt().coerceAtLeast(1)
                var banner = ""
                if (readBanner) {
                    socket.soTimeout = 600
                    val buf = ByteArray(64)
                    val n = runCatching { socket.getInputStream().read(buf) }.getOrDefault(0)
                    if (n > 0) {
                        banner = String(buf, 0, n, Charsets.UTF_8).trim().lineSequence().firstOrNull().orEmpty()
                    }
                }
                ProbePortResult(true, ms, banner)
            }
        } catch (_: Exception) {
            ProbePortResult(false, -1, "")
        }
    }

    companion object {
        /**
         * Geographic/routing tier from Damascus/Syria so unprobed connections prefer
         * Mediterranean & Central EU hubs (75-105ms) over London (134ms+) or US/Asia (180-300ms).
         */
        internal fun regionDistanceTierForSyria(region: String): Int = when (region.uppercase()) {
            "IT", "RS", "RO", "AT" -> 0
            "DE", "CZ", "CH", "FR", "NL" -> 1
            "ES", "PL", "BE", "DK" -> 2
            "GB", "NO", "SE", "FI", "IE", "LT" -> 3
            else -> 4 // US, CA, IN, SG, JP, AU, ID
        }
    }
}
