package com.example.data

import android.content.Context
import com.imad.library.ImadRegions
import com.imad.library.ImadServerEntry
import com.imad.library.ImadServerStore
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
import java.util.concurrent.atomic.AtomicInteger

class ServerRepository(private val context: Context) {

    private val _servers = MutableStateFlow<List<ServerNode>>(emptyList())
    val servers: StateFlow<List<ServerNode>> = _servers.asStateFlow()

    private val _probeProgress = MutableStateFlow(ProbeProgress())
    val probeProgress: StateFlow<ProbeProgress> = _probeProgress.asStateFlow()

    @Volatile
    private var loaded = false

    @Volatile
    private var lastFastProbeMs: Long = 0L

    @Volatile
    private var lastFastProbeRegion: String = "__NONE__"

    suspend fun ensureLoaded() {
        if (loaded) return
        withContext(Dispatchers.IO) {
            if (loaded) return@withContext
            val entries = ImadServerStore.loadFromAssets(context)
            _servers.value = entries.map { it.toServerNode() }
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
                    name = ImadRegions.regionName(code),
                    flag = ImadRegions.regionFlag(code),
                    totalCount = nodes.size,
                    onlineCount = onlineNodes.size,
                    cleanOnlineCount = cleanOnline.size,
                    bestLatencyMs = bestMs,
                )
            }
            .sortedWith(compareByDescending<RegionSummary> { it.onlineCount }.thenBy { if (it.bestLatencyMs > 0) it.bestLatencyMs else Int.MAX_VALUE })
    }

    fun invalidateProbeCache() {
        lastFastProbeMs = 0L
        lastFastProbeRegion = "__NONE__"
    }

    suspend fun fastPreProbeForConnect(
        settings: VpnSettings,
        maxCandidates: Int = 128,
    ): Int = withContext(Dispatchers.IO) {
        ensureLoaded()
        if (settings.pinnedServerId.isNotBlank()) return@withContext 0
        val current = _servers.value
        if (current.isEmpty()) return@withContext 0

        val now = System.currentTimeMillis()
        val regionKey = settings.selectedRegion.uppercase()
        if (now - lastFastProbeMs < 20_000L && lastFastProbeRegion == regionKey && current.any { it.probed && it.online }) {
            return@withContext current.count { it.probed && it.online }
        }

        val imadEntries = current.map {
            ImadServerEntry(
                id = it.id,
                ip = it.ip,
                region = it.region,
                sshPort = it.sshPort,
                sshUsername = "imad",
                sshPassword = "imad",
                sshHostKey = "",
                sshOpen = it.sshOpen,
                online = it.online,
                latencyMs = it.latencyMs,
                sshBanner = it.sshBanner,
                entryIndex = it.entryIndex,
                probed = it.probed,
            )
        }
        val probedEntries = ImadServerStore.probeFastestServers(
            servers = imadEntries,
            regionFilter = settings.selectedRegion,
            maxCandidates = maxCandidates,
            timeoutMs = 550,
        )
        val byId = probedEntries.associateBy { it.id }
        val merged = current.map { old ->
            val upd = byId[old.id] ?: return@map old
            old.copy(
                sshOpen = upd.sshOpen,
                online = upd.online,
                latencyMs = upd.latencyMs,
                probed = upd.probed,
            )
        }
        val onlineCount = merged.count { it.probed && it.online }
        if (onlineCount > 0) {
            _servers.value = merged
            lastFastProbeMs = System.currentTimeMillis()
            lastFastProbeRegion = regionKey
        }
        onlineCount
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
        val port = if (node.sshPort > 0) node.sshPort else 22
        val (ms, banner) = ImadServerStore.tcpPing(node.ip, port, timeoutMs, readBanner = true)
        val isOpen = ms > 0
        return node.copy(
            sshOpen = isOpen,
            online = isOpen,
            latencyMs = ms,
            sshBanner = if (banner.isNotBlank()) banner else node.sshBanner,
            probed = true,
        )
    }

    suspend fun runAirGamingProbe(
        preferredRegion: String = "",
        maxCandidates: Int = 20,
        samplesPerNode: Int = 10,
        targetRegions: List<String> = emptyList(),
    ): List<AirNodeResult> = withContext(Dispatchers.IO) {
        ensureLoaded()
        val allowed = if (targetRegions.isNotEmpty()) {
            targetRegions.map { it.uppercase(java.util.Locale.ROOT) }.toSet()
        } else if (preferredRegion.isNotBlank()) {
            setOf(preferredRegion.uppercase(java.util.Locale.ROOT))
        } else {
            emptySet()
        }
        val primaryRegion = targetRegions.firstOrNull()?.uppercase(java.util.Locale.ROOT)
            ?: preferredRegion.uppercase(java.util.Locale.ROOT)

        val pool = _servers.value.filter { node ->
            node.online && !node.hasUsernameBug &&
                (allowed.isEmpty() || node.region.uppercase(java.util.Locale.ROOT) in allowed)
        }.sortedWith(
            compareBy<ServerNode> {
                // Prioritize nodes co-located in the exact target game server city
                if (primaryRegion.isNotBlank() && it.region.equals(primaryRegion, ignoreCase = true)) 0 else 1
            }.thenBy { if (it.latencyMs > 0) it.latencyMs else Int.MAX_VALUE },
        )
            .take(maxCandidates)
            .ifEmpty {
                _servers.value.filter { it.online && !it.hasUsernameBug }
                    .sortedBy { if (it.latencyMs > 0) it.latencyMs else Int.MAX_VALUE }
                    .take(maxCandidates)
            }

        val sem = Semaphore(10)
        val probes = samplesPerNode.coerceIn(3, 12)
        coroutineScope {
            pool.map { node ->
                async(Dispatchers.IO) {
                    sem.withPermit {
                        val port = if (node.sshPort > 0) node.sshPort else 22
                        val samples = mutableListOf<Double>()
                        var loss = 0
                        repeat(probes) {
                            val (ms, _) = ImadServerStore.tcpPing(node.ip, port, timeoutMs = 1000, readBanner = false)
                            if (ms > 0) {
                                samples.add(ms.toDouble())
                            } else {
                                loss++
                            }
                            kotlinx.coroutines.delay(20L)
                        }
                        if (samples.size < 3) return@withPermit null
                        val sorted = samples.sorted()
                        val avg = sorted.average()
                        val p95 = sorted[((sorted.size - 1) * 0.95).toInt()]
                        val spread = (p95 - sorted.first()).coerceAtLeast(0.0)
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
                            airScore = AirNodeResult.computeGameScore(avg, jitter, spread, loss),
                        )
                    }
                }
            }.awaitAll().filterNotNull().sortedBy { it.airScore }
        }
    }

    /**
     * Races Cloudflare (1.1.1.1), Google (8.8.8.8), and Quad9 (9.9.9.9) over TCP:53
     * to avoid ISPs with slow Anycast routing (measured up to 57x gap in testing).
     */
    suspend fun raceFastestDns(): Pair<DnsProvider, Int> = withContext(Dispatchers.IO) {
        coroutineScope {
            val results = DnsProvider.entries.map { provider ->
                async(Dispatchers.IO) {
                    val (ms, _) = ImadServerStore.tcpPing(provider.primaryIp, 53, timeoutMs = 900, readBanner = false)
                    provider to (if (ms > 0) ms else Int.MAX_VALUE)
                }
            }.awaitAll()
            val best = results.minByOrNull { it.second }
            if (best != null && best.second < Int.MAX_VALUE) {
                best
            } else {
                DnsProvider.CLOUDFLARE to -1
            }
        }
    }

    private fun ImadServerEntry.toServerNode() = ServerNode(
        id = id,
        ip = ip,
        region = region,
        sshPort = sshPort,
        osshPort = 0,
        tlsPort = 0,
        quicPort = 0,
        meekPort = 0,
        shadowsocksPort = 0,
        capabilities = listOf("IMAD-SSH"),
        sshOpen = sshOpen,
        osshOpen = false,
        tlsOpen = false,
        meekOpen = false,
        online = online,
        latencyMs = latencyMs,
        sshBanner = sshBanner,
        hasUsernameBug = false,
        entryIndex = entryIndex,
        probed = probed,
    )

    companion object {
        internal fun regionDistanceTierForSyria(region: String): Int =
            ImadRegions.regionDistanceTierForSyria(region)
    }
}
