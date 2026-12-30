package com.imad.library

import android.content.Context
import android.util.Base64
import com.jcraft.jsch.ChannelDirectTCPIP
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.ImadJschHandshake
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import com.jcraft.jsch.SocketFactory
import com.jcraft.jsch.UserInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Full-featured standalone Imadlibrary SSH tunnel engine providing:
 *  - Multi-tunnel load balancing (1x..8x parallel SSH sessions + round-robin channel spread)
 *  - Automatic channel & pool failover + dead/auth-fail node quarantine
 *  - ByeDPI-style 4-byte SSH-2.0- banner split for DPI resilience
 *  - Dynamic load-based pool scaling (2x idle -> up to 4x..6x under load)
 *  - 2 MB SSH channel window + 2 MB socket buffers + TCP_NODELAY
 *  - Localhost HTTP/HTTPS CONNECT Fast-Path Proxy (for Chrome & OkHttp)
 *  - Localhost SOCKS5 fallback (for TUN TCP/UDP/DNS traffic)
 */
class ImadSshTunnelEngine(
    private val context: Context,
    private val protectSocket: (Socket) -> Boolean = { true },
    private val enableHttpProxy: Boolean = true,
    private val enableBufferbloatGuard: Boolean = true,
    private val enableHedgedConnect: Boolean = true,
    private val enableSshBannerSplit: Boolean = true,
    private val enableTcpQuickAck: Boolean = true,
    private val enableParallelStartRace: Boolean = true,
    private val dscpTos: Int = ImadSocketTuner.DSCP_CS0,
    private val overrideDialHost: String = "",
    private val overrideDialPort: Int = 0,
    private val enableSmartMultiHop: Boolean = false,
    private val relayExitRegion: String = "",
    private val onRouteLabelChanged: (String) -> Unit = {},
    private val onSocksPortReady: (Int) -> Unit = {},
    private val onHttpPortReady: (Int) -> Unit = {},
    private val onConnectedNode: (ImadServerEntry, Long) -> Unit = { _, _ -> },
    private val onActiveTunnelCountChanged: (Int) -> Unit = {},
    private val onFailoverEvent: () -> Unit = {},
    private val onBytesTransferred: (sent: Long, received: Long) -> Unit = { _, _ -> },
    private val onLog: (tag: String, message: String, isError: Boolean) -> Unit = { _, _, _ -> },
    private val onDisconnected: (reason: String) -> Unit = {},
) {
    private data class PoolSlot(
        val node: ImadServerEntry,
        val session: Session,
        val smoothedRttMs: AtomicLong,
        val sshSocket: Socket? = null,
        val relaySession: Session? = null,
        val relayLocalPort: Int = 0,
        val entryRegion: String = "",
        val entryIp: String = "",
        val lastQuickAckPulseMs: AtomicLong = AtomicLong(0L),
        val baselineRttMs: AtomicLong = AtomicLong(smoothedRttMs.get()),
        val activeSlotChannels: AtomicInteger = AtomicInteger(0),
        val consecutiveFailures: AtomicInteger = AtomicInteger(0),
        val lastActivityMs: AtomicLong = AtomicLong(System.currentTimeMillis()),
        val bloated: AtomicBoolean = AtomicBoolean(false),
        val bloatUntilMs: AtomicLong = AtomicLong(0L),
        val lastBloatLogMs: AtomicLong = AtomicLong(0L),
    )

    private val running = AtomicBoolean(false)
    private val failoverRunning = AtomicBoolean(false)
    private val activeChannels = AtomicInteger(0)
    private val activeHedges = AtomicInteger(0)
    private val firstChannelLogged = AtomicBoolean(false)
    private val pendingSentBytes = AtomicLong(0L)
    private val pendingRecvBytes = AtomicLong(0L)
    private val activePool = CopyOnWriteArrayList<PoolSlot>()
    private val inFlightDialIps = ConcurrentHashMap.newKeySet<String>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val relayExecutor = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "ImadRelay").apply { isDaemon = true }
    }

    private var socksServerSocket: ServerSocket? = null
    private var httpServerSocket: ServerSocket? = null

    @Volatile
    private var candidatePool: List<ImadServerEntry> = emptyList()

    @Volatile
    private var desiredPoolSize: Int = 1

    @Volatile
    var listeningSocksPort: Int = 0
        private set

    @Volatile
    var listeningHttpPort: Int = 0
        private set

    fun start(
        preRankedCandidates: List<ImadServerEntry> = emptyList(),
        regionFilter: String = "",
        pinnedIp: String = "",
        tunnelPoolSize: Int = 1,
    ) {
        if (!running.compareAndSet(false, true)) return
        val useAirMultiHop = enableSmartMultiHop && pinnedIp.isBlank() && overrideDialPort <= 0
        val effectivePoolSize = if (pinnedIp.isNotBlank() || useAirMultiHop) 1 else tunnelPoolSize.coerceIn(1, 8)
        desiredPoolSize = effectivePoolSize

        scope.launch {
            try {
                val baseEntries = ImadServerStore.loadFromAssets(context)
                val byIp = baseEntries.associateBy { it.ip }

                val ordered: List<ImadServerEntry> = if (preRankedCandidates.isNotEmpty()) {
                    preRankedCandidates.mapNotNull { cand ->
                        val cred = byIp[cand.ip] ?: return@mapNotNull null
                        cred.copy(
                            sshOpen = cand.sshOpen,
                            online = cand.online,
                            latencyMs = cand.latencyMs,
                            probed = cand.probed,
                        )
                    }.ifEmpty {
                        ImadServerStore.probeFastestServers(baseEntries, regionFilter = regionFilter)
                    }
                } else if (pinnedIp.isNotBlank()) {
                    listOfNotNull(byIp[pinnedIp])
                } else {
                    ImadServerStore.probeFastestServers(baseEntries, regionFilter = regionFilter)
                }

                val filteredAll = ordered.filter { entry ->
                    val pinOk = pinnedIp.isBlank() || entry.ip == pinnedIp
                    val regOk = regionFilter.isBlank() || pinnedIp.isNotBlank() ||
                        entry.region.equals(regionFilter, ignoreCase = true)
                    pinOk && regOk && entry.sshOpen && entry.sshPort > 0
                }.sortedWith(
                    compareBy<ImadServerEntry>(
                        { if (it.probed && it.online) 0 else 1 },
                        { if (it.online) 0 else 1 },
                        { if (it.latencyMs > 0) it.latencyMs else Int.MAX_VALUE },
                    ),
                )

                val nonQuarantined = if (pinnedIp.isBlank()) {
                    filteredAll.filterNot { isIpQuarantined(it.ip) }
                } else {
                    filteredAll
                }
                val filtered = if (nonQuarantined.isNotEmpty()) nonQuarantined else filteredAll
                if (nonQuarantined.size < filteredAll.size && nonQuarantined.isNotEmpty()) {
                    onLog("IMAD", "Skipped ${filteredAll.size - nonQuarantined.size} quarantined dead/auth-fail node(s)", false)
                }

                if (filtered.isEmpty()) {
                    throw IllegalStateException("No clean Imadlibrary server entries available")
                }
                candidatePool = filtered

                var primarySlot: PoolSlot? = null
                var primaryHandshakeMs = 0L
                val errors = mutableListOf<String>()
                val triedIps = HashSet<String>()

                if (useAirMultiHop) {
                    val targetExit = relayExitRegion.ifBlank { "DE" }.uppercase()
                    val allOpenClean = ordered.filter {
                        it.sshOpen && it.sshPort > 0 && !isIpQuarantined(it.ip)
                    }.ifEmpty {
                        ordered.filter { it.sshOpen && it.sshPort > 0 }
                    }.sortedWith(
                        compareBy<ImadServerEntry>(
                            { if (it.probed && it.online) 0 else 1 },
                            { if (it.online) 0 else 1 },
                            { if (it.latencyMs > 0) it.latencyMs else Int.MAX_VALUE },
                        ),
                    )
                    val hopRes = connectAirSmartMultiHop(
                        allOpenClean = allOpenClean,
                        targetExitRegion = targetExit,
                        errors = errors,
                    )
                    if (hopRes != null) {
                        primarySlot = hopRes.first
                        primaryHandshakeMs = hopRes.second
                        triedIps.add(hopRes.first.node.ip)
                        if (hopRes.first.entryIp.isNotBlank()) triedIps.add(hopRes.first.entryIp)
                    }
                }

                val useHappyEyeballs = primarySlot == null &&
                    enableParallelStartRace &&
                    pinnedIp.isBlank() &&
                    overrideDialPort <= 0 &&
                    filtered.size >= 2

                val remainingCandidates = if (useHappyEyeballs) {
                    val raced = dialTopTwoHappyEyeballs(
                        first = filtered[0],
                        second = filtered[1],
                        keepRunnerUp = effectivePoolSize > 1,
                        errors = errors,
                    )
                    if (raced != null) {
                        primarySlot = raced.first
                        primaryHandshakeMs = raced.second
                        triedIps.add(raced.first.node.ip)
                    } else {
                        triedIps.add(filtered[0].ip)
                        triedIps.add(filtered[1].ip)
                    }
                    filtered.drop(2)
                } else {
                    filtered
                }

                if (primarySlot == null) {
                    for (node in remainingCandidates.take(12)) {
                        if (!running.get()) return@launch
                        triedIps.add(node.ip)
                        val t0 = System.nanoTime()
                        try {
                            val viaKcp = overrideDialHost.isNotBlank() && overrideDialPort > 0
                            onLog(
                                "IMAD",
                                if (viaKcp) {
                                    "Dialing ${node.region} via KCP 127.0.0.1:$overrideDialPort..."
                                } else {
                                    "Dialing ${node.region} ${node.ip}:${node.sshPort} (probe=${node.latencyMs}ms)..."
                                },
                                false,
                            )
                            val (s, sock, dialTcpRttMs) = openAndHandshake(node)
                            primaryHandshakeMs = (System.nanoTime() - t0) / 1_000_000L
                            val seedRtt = computeSeedRtt(node, dialTcpRttMs)
                            primarySlot = PoolSlot(node, s, AtomicLong(seedRtt), sshSocket = sock)
                            break
                        } catch (e: Exception) {
                            val msg = e.message ?: e.javaClass.simpleName
                            quarantineIfBadNode(node.ip, msg)
                            errors.add("${node.region}/${node.ip}: $msg")
                            onLog("IMAD", "Skip ${node.region} ${node.ip}: $msg", false)
                        }
                    }
                }

                val firstSlot = primarySlot
                    ?: throw IllegalStateException("Imadlibrary failed on candidates: ${errors.take(3).joinToString("; ")}")

                if (activePool.none { it.node.ip == firstSlot.node.ip }) {
                    activePool.add(firstSlot)
                }
                firstChannelLogged.set(false)

                val socksSs = ServerSocket(0, 128, InetAddress.getByName("127.0.0.1"))
                socksServerSocket = socksSs
                listeningSocksPort = socksSs.localPort

                val httpSs = if (enableHttpProxy) {
                    ServerSocket(0, 128, InetAddress.getByName("127.0.0.1")).also {
                        httpServerSocket = it
                        listeningHttpPort = it.localPort
                    }
                } else null

                val banner = runCatching { firstSlot.session.serverVersion }.getOrDefault("SSH-2.0")
                val fastPathLabel = if (httpSs != null) "HTTP :${httpSs.localPort}" else "SOCKS-only"
                onLog(
                    "IMAD",
                    "Connected ${firstSlot.node.region} ${firstSlot.node.ip}:${firstSlot.node.sshPort} in ${primaryHandshakeMs}ms (rtt=${firstSlot.smoothedRttMs.get()}ms) • $banner • 2MB win • ${effectivePoolSize}x pool • $fastPathLabel",
                    false,
                )
                onConnectedNode(firstSlot.node, primaryHandshakeMs)
                onActiveTunnelCountChanged(activePool.size)
                if (httpSs != null) {
                    onHttpPortReady(httpSs.localPort)
                }
                onSocksPortReady(listeningSocksPort)

                startMetricsFlusher()
                startPoolWatchdog()
                if (httpSs != null) {
                    relayExecutor.execute { acceptLoop(httpSs, isHttp = true) }
                }
                relayExecutor.execute { acceptLoop(socksSs, isHttp = false) }

                // Expand multi-tunnel pool concurrently in background so user gets instant connect
                if (effectivePoolSize > 1) {
                    launchPoolWorkers(excludeIps = triedIps)
                }
            } catch (e: Exception) {
                if (running.getAndSet(false)) {
                    onDisconnected(e.message ?: "Imadlibrary start failed")
                }
            }
        }
    }

    /**
     * Called when the device switches networks (e.g. Wi-Fi <-> 4G+):
     * proactively checks active SSH sessions, evicts stale sockets, and refills the pool.
     */
    fun notifyNetworkChanged() {
        if (!running.get()) return
        scope.launch {
            if (!running.get()) return@launch
            onLog("IMAD", "Network change detected — verifying SSH tunnel health...", false)
            val stale = ArrayList<PoolSlot>()
            for (slot in activePool) {
                val alive = runCatching {
                    if (!slot.session.isConnected) false
                    else {
                        slot.session.sendKeepAliveMsg()
                        true
                    }
                }.getOrDefault(false)
                if (!alive) {
                    stale.add(slot)
                } else {
                    slot.lastActivityMs.set(System.currentTimeMillis())
                }
            }
            if (stale.isNotEmpty()) {
                evictSlots(stale, reason = "network switch")
            }
            if (activePool.size < desiredPoolSize) {
                triggerPoolFailover()
            }
        }
    }

    /**
     * Rotates degraded pool slots cleanly in background without tearing down local TUN/proxies.
     */
    fun triggerPoolFailover() {
        if (!running.get()) return
        if (!failoverRunning.compareAndSet(false, true)) return
        scope.launch {
            try {
                onFailoverEvent()
                val dead = activePool.filter {
                    !it.session.isConnected || it.consecutiveFailures.get() >= MAX_SLOT_FAILURES
                }
                if (dead.isNotEmpty()) {
                    evictSlots(dead, reason = "degraded/dead")
                }
                val currentIps = activePool.map { it.node.ip }.toHashSet()
                val backups = candidatePool.filter { it.ip !in currentIps && !isIpQuarantined(it.ip) }
                var tried = 0
                for (node in backups) {
                    if (!running.get() || activePool.size >= desiredPoolSize || tried >= MAX_FAILOVER_ATTEMPTS) break
                    tried++
                    try {
                        val (s, sock, dialTcpRttMs) = openAndHandshake(node)
                        if (!running.get()) {
                            s.disconnect()
                            break
                        }
                        val seedRtt = computeSeedRtt(node, dialTcpRttMs)
                        activePool.add(PoolSlot(node, s, AtomicLong(seedRtt), sshSocket = sock))
                        onActiveTunnelCountChanged(activePool.size)
                        onLog("IMAD", "Failover added ${node.region} ${node.ip} (pool ${activePool.size}/$desiredPoolSize, rtt=${seedRtt}ms)", false)
                    } catch (e: Exception) {
                        quarantineIfBadNode(node.ip, e.message.orEmpty())
                    }
                }
                if (activePool.isEmpty() && running.getAndSet(false)) {
                    onDisconnected("All Imadlibrary pool tunnels dropped")
                }
            } finally {
                failoverRunning.set(false)
            }
        }
    }

    /**
     * Dynamically adjusts target tunnel pool size based on live traffic load:
     * expands under heavy downloads/concurrent flows and trims idle surplus slots gracefully.
     */
    fun scalePoolTo(newTarget: Int) {
        if (!running.get()) return
        val clamped = newTarget.coerceIn(1, 6)
        val prev = desiredPoolSize
        if (clamped == prev) return
        desiredPoolSize = clamped
        if (clamped > prev && activePool.size < clamped) {
            val existingIps = activePool.map { it.node.ip }.toHashSet()
            onLog("SCALE", "Load spike detected — scaling pool ${prev}x -> ${clamped}x", false)
            launchPoolWorkers(excludeIps = existingIps)
        } else if (clamped < prev && activePool.size > clamped) {
            scope.launch {
                val excess = activePool.size - clamped
                if (excess <= 0) return@launch
                val idleSurplus = activePool
                    .drop(clamped)
                    .filter { it.activeSlotChannels.get() == 0 }
                    .take(excess)
                if (idleSurplus.isNotEmpty()) {
                    evictSlots(idleSurplus, reason = "idle scale-down ${prev}x->${clamped}x")
                }
            }
        }
    }

    private fun disconnectSlot(slot: PoolSlot) {
        runCatching { slot.session.disconnect() }
        val rs = slot.relaySession
        if (rs != null) {
            if (slot.relayLocalPort > 0) {
                runCatching { rs.delPortForwardingL("127.0.0.1", slot.relayLocalPort) }
            }
            runCatching { rs.disconnect() }
        }
    }

    private fun evictSlots(slots: List<PoolSlot>, reason: String) {
        if (slots.isEmpty()) return
        val removedAny = activePool.removeAll(slots.toSet())
        if (removedAny) {
            onActiveTunnelCountChanged(activePool.size)
            slots.forEach { slot ->
                onLog("IMAD", "Evicted ${slot.node.region} ${slot.node.ip} ($reason)", false)
                disconnectSlot(slot)
            }
        }
    }

    private fun startPoolWatchdog() {
        scope.launch {
            while (isActive && running.get()) {
                delay(WATCHDOG_INTERVAL_MS)
                if (!running.get()) break
                val now = System.currentTimeMillis()
                val bad = ArrayList<PoolSlot>()
                for (slot in activePool) {
                    val relayDead = slot.relaySession != null && !slot.relaySession.isConnected
                    if (!slot.session.isConnected || relayDead || slot.consecutiveFailures.get() >= MAX_SLOT_FAILURES) {
                        bad.add(slot)
                        continue
                    }
                    if (now - slot.lastActivityMs.get() >= IDLE_KEEPALIVE_MS) {
                        val ok = runCatching {
                            slot.relaySession?.sendKeepAliveMsg()
                            slot.session.sendKeepAliveMsg()
                            true
                        }.getOrDefault(false)
                        if (ok) {
                            slot.lastActivityMs.set(now)
                        } else {
                            bad.add(slot)
                        }
                    }
                }
                if (bad.isNotEmpty()) {
                    evictSlots(bad, reason = "keepalive timeout")
                }
                if (activePool.size < desiredPoolSize) {
                    triggerPoolFailover()
                }
            }
        }
    }

    private fun launchPoolWorkers(excludeIps: Set<String>) {
        if (desiredPoolSize - activePool.size <= 0) return

        scope.launch {
            // Wait briefly if Happy Eyeballs #2 fastest server handshake is already in flight
            // so we keep the actual #1 and #2 fastest nodes instead of dialing #3+.
            var waitedMs = 0L
            while (running.get() && activePool.size < desiredPoolSize && inFlightDialIps.isNotEmpty() && waitedMs < 2500L) {
                delay(50L)
                waitedMs += 50L
            }
            if (!running.get() || activePool.size >= desiredPoolSize) return@launch

            val activeIps = activePool.map { it.node.ip }.toHashSet()
            val backups = candidatePool.filter {
                it.ip !in excludeIps &&
                    it.ip !in activeIps &&
                    it.ip !in inFlightDialIps &&
                    !isIpQuarantined(it.ip)
            }
            if (backups.isEmpty()) return@launch

            var idx = 0
            while (running.get() && activePool.size < desiredPoolSize && idx < backups.size && idx < desiredPoolSize * 3) {
                val node = backups[idx++]
                if (activePool.any { it.node.ip == node.ip } || !inFlightDialIps.add(node.ip)) continue
                try {
                    val (s, sock, dialTcpRttMs) = openAndHandshake(node)
                    if (!running.get() || activePool.size >= desiredPoolSize || activePool.any { it.node.ip == node.ip }) {
                        runCatching { s.disconnect() }
                        if (!running.get()) break
                        continue
                    }
                    val seedRtt = computeSeedRtt(node, dialTcpRttMs)
                    activePool.add(PoolSlot(node, s, AtomicLong(seedRtt), sshSocket = sock))
                    onActiveTunnelCountChanged(activePool.size)
                    onLog("IMAD", "Pool expanded: ${node.region} ${node.ip} (${activePool.size}/$desiredPoolSize active, rtt=${seedRtt}ms)", false)
                } catch (e: Exception) {
                    quarantineIfBadNode(node.ip, e.message.orEmpty())
                } finally {
                    inFlightDialIps.remove(node.ip)
                }
            }
        }
    }

    fun stop() {
        running.set(false)
        flushPendingBytes()
        runCatching { socksServerSocket?.close() }
        socksServerSocket = null
        listeningSocksPort = 0
        runCatching { httpServerSocket?.close() }
        httpServerSocket = null
        listeningHttpPort = 0
        activePool.forEach { slot -> disconnectSlot(slot) }
        activePool.clear()
        relayExecutor.shutdownNow()
        scope.cancel()
    }

    private fun startMetricsFlusher() {
        scope.launch {
            while (isActive && running.get()) {
                delay(METRICS_FLUSH_INTERVAL_MS)
                flushPendingBytes()
            }
        }
    }

    private fun flushPendingBytes() {
        val sent = pendingSentBytes.getAndSet(0L)
        val recv = pendingRecvBytes.getAndSet(0L)
        if (sent > 0L || recv > 0L) {
            onBytesTransferred(sent, recv)
        }
    }

    private fun computeSeedRtt(node: ImadServerEntry, dialTcpRttMs: Long): Long {
        val probed = node.latencyMs.takeIf { it > 0 }?.toLong() ?: 0L
        return when {
            probed > 0L && dialTcpRttMs > 0L -> (probed + dialTcpRttMs) / 2L
            dialTcpRttMs > 0L -> dialTcpRttMs
            probed > 0L -> probed
            else -> 50L
        }
    }

    private fun dialTopTwoHappyEyeballs(
        first: ImadServerEntry,
        second: ImadServerEntry,
        keepRunnerUp: Boolean,
        errors: MutableList<String>,
    ): Pair<PoolSlot, Long>? {
        val winner = java.util.concurrent.atomic.AtomicReference<Pair<PoolSlot, Long>?>(null)
        val firstWon = java.util.concurrent.CountDownLatch(1)
        val allDone = java.util.concurrent.CountDownLatch(2)

        fun attempt(node: ImadServerEntry) {
            if (!inFlightDialIps.add(node.ip)) {
                allDone.countDown()
                return
            }
            val t0 = System.nanoTime()
            try {
                if (!running.get()) return
                if (!keepRunnerUp && winner.get() != null) return
                val (s, sock, dialTcpRttMs) = openAndHandshake(node)
                val ms = (System.nanoTime() - t0) / 1_000_000L
                val seedRtt = computeSeedRtt(node, dialTcpRttMs)
                val slot = PoolSlot(node, s, AtomicLong(seedRtt), sshSocket = sock)
                if (running.get() && winner.compareAndSet(null, slot to ms)) {
                    firstWon.countDown()
                    onLog("RACE", "Happy Eyeballs won by ${node.region} ${node.ip} in ${ms}ms (rtt=${seedRtt}ms)", false)
                } else if (keepRunnerUp && running.get() && activePool.size < desiredPoolSize && activePool.none { it.node.ip == node.ip }) {
                    activePool.add(slot)
                    onActiveTunnelCountChanged(activePool.size)
                    onLog("IMAD", "Pool runner-up kept: ${node.region} ${node.ip} (${activePool.size}/$desiredPoolSize active, rtt=${seedRtt}ms)", false)
                } else {
                    runCatching { s.disconnect() }
                }
            } catch (e: Exception) {
                val msg = e.message ?: e.javaClass.simpleName
                quarantineIfBadNode(node.ip, msg)
                synchronized(errors) { errors.add("${node.region}/${node.ip}: $msg") }
            } finally {
                inFlightDialIps.remove(node.ip)
                allDone.countDown()
            }
        }

        onLog("IMAD", "Happy Eyeballs racing ${first.region} ${first.ip} vs ${second.region} ${second.ip}...", false)
        relayExecutor.execute { attempt(first) }
        val wonEarly = firstWon.await(HAPPY_EYEBALLS_STAGGER_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
        if (!wonEarly && winner.get() == null && running.get()) {
            relayExecutor.execute { attempt(second) }
        } else {
            allDone.countDown()
        }
        val deadline = System.currentTimeMillis() + CONNECT_TIMEOUT_MS + 500L
        while (winner.get() == null && running.get() && allDone.count > 0L) {
            val rem = deadline - System.currentTimeMillis()
            if (rem <= 0L) break
            firstWon.await(minOf(rem, 100L), java.util.concurrent.TimeUnit.MILLISECONDS)
        }
        return winner.get()
    }

    /**
     * GearUP AIR-inspired real 1-Hop vs 2-Hop SSH relay race:
     *   1) Connects Entry Node A (lowest RTT from user's ISP, any region).
     *   2) Connects Exit Node B directly (1-Hop to target game region) and measures warm RTT.
     *   3) Chains Session B2 through Entry A (`direct-tcpip` -> B:22) and measures 2-Hop warm RTT.
     *   4) Honestly keeps whichever path measured LOWER real RTT — never forces a slower detour.
     */
    private fun connectAirSmartMultiHop(
        allOpenClean: List<ImadServerEntry>,
        targetExitRegion: String,
        errors: MutableList<String>,
    ): Pair<PoolSlot, Long>? {
        val t0 = System.nanoTime()
        val exitCandidates = allOpenClean.filter {
            it.region.equals(targetExitRegion, ignoreCase = true)
        }.take(6)
        if (exitCandidates.isEmpty()) {
            onLog("AIR", "No online exit nodes found for region $targetExitRegion — using direct auto node", false)
            return null
        }

        // Prefer an Entry A in a DIFFERENT region from Exit B so we genuinely test a distinct ISP peering path.
        val entryPool = allOpenClean.filter {
            !it.region.equals(targetExitRegion, ignoreCase = true)
        }.ifEmpty { allOpenClean }.take(6)

        var entryNode: ImadServerEntry? = null
        var entrySession: Session? = null
        for (cand in entryPool) {
            if (!running.get()) return null
            try {
                val (s, _, _) = openAndHandshake(cand)
                entryNode = cand
                entrySession = s
                onLog("AIR", "Entry Relay A ready: ${cand.region} ${cand.ip}", false)
                break
            } catch (e: Exception) {
                quarantineIfBadNode(cand.ip, e.message.orEmpty())
                errors.add("A/${cand.region}/${cand.ip}: ${e.message}")
            }
        }

        var exitNode: ImadServerEntry? = null
        var oneHopSession: Session? = null
        var oneHopSock: Socket? = null
        var oneHopDialRtt = 0L
        for (cand in exitCandidates) {
            if (!running.get()) {
                runCatching { entrySession?.disconnect() }
                return null
            }
            if (cand.ip == entryNode?.ip) continue
            try {
                val (s, sock, dialRtt) = openAndHandshake(cand)
                exitNode = cand
                oneHopSession = s
                oneHopSock = sock
                oneHopDialRtt = dialRtt
                break
            } catch (e: Exception) {
                quarantineIfBadNode(cand.ip, e.message.orEmpty())
                errors.add("B/${cand.region}/${cand.ip}: ${e.message}")
            }
        }

        if (exitNode == null || oneHopSession == null) {
            // Exit region unreachable directly — try falling back via Entry A alone
            val eNode = entryNode
            val eSess = entrySession
            if (eNode != null && eSess != null) {
                onRouteLabelChanged("${eNode.region} (1-Hop)")
                val elapsed = (System.nanoTime() - t0) / 1_000_000L
                return PoolSlot(eNode, eSess, AtomicLong(eNode.latencyMs.toLong().coerceAtLeast(15L))) to elapsed
            }
            return null
        }

        val oneHopRttMs = probeSessionWarmRttMs(oneHopSession)
        if (entryNode == null || entrySession == null) {
            val elapsed = (System.nanoTime() - t0) / 1_000_000L
            val rtt = if (oneHopRttMs > 0L) oneHopRttMs else computeSeedRtt(exitNode, oneHopDialRtt)
            onRouteLabelChanged("${exitNode.region} (1-Hop)")
            onLog("AIR", "Entry relay unavailable — using 1-Hop ${exitNode.region} (${rtt}ms)", false)
            return PoolSlot(exitNode, oneHopSession, AtomicLong(rtt), sshSocket = oneHopSock) to elapsed
        }

        // Now chain 2-Hop: Entry A -> direct-tcpip -> Exit B:sshPort
        onLog("AIR", "Racing 1-Hop ${exitNode.region} (${if (oneHopRttMs > 0) "${oneHopRttMs}ms" else "n/a"}) vs 2-Hop ${entryNode.region} → ${exitNode.region}...", false)
        var relayLocalPort = 0
        var twoHopSession: Session? = null
        var twoHopSock: Socket? = null
        var twoHopRttMs = -1L
        try {
            relayLocalPort = entrySession.setPortForwardingL("127.0.0.1", 0, exitNode.ip, exitNode.sshPort)
            val (sB2, sockB2, _) = openAndHandshake(
                node = exitNode,
                customDialHost = "127.0.0.1",
                customDialPort = relayLocalPort,
            )
            twoHopSession = sB2
            twoHopSock = sockB2
            twoHopRttMs = probeSessionWarmRttMs(sB2)
        } catch (e: Exception) {
            onLog("AIR", "2-Hop ${entryNode.region} → ${exitNode.region} unavailable: ${e.message}", false)
            runCatching { twoHopSession?.disconnect() }
            twoHopSession = null
            if (relayLocalPort > 0) {
                runCatching { entrySession.delPortForwardingL("127.0.0.1", relayLocalPort) }
                relayLocalPort = 0
            }
        }

        val elapsed = (System.nanoTime() - t0) / 1_000_000L
        val pickTwoHop = decideMultiHopWinner(oneHopRttMs, twoHopRttMs) && twoHopSession != null
        return if (pickTwoHop) {
            runCatching { oneHopSession.disconnect() }
            val diff = if (oneHopRttMs > 0L && twoHopRttMs > 0L) oneHopRttMs - twoHopRttMs else 0L
            onRouteLabelChanged("${entryNode.region} → ${exitNode.region}")
            onLog(
                "AIR",
                "2-Hop WON: ${twoHopRttMs}ms vs 1-Hop ${oneHopRttMs}ms (${if (diff > 0) "-${diff}ms faster!" else "primary"}) via ${entryNode.region} → ${exitNode.region}",
                false,
            )
            PoolSlot(
                node = exitNode,
                session = twoHopSession,
                smoothedRttMs = AtomicLong(twoHopRttMs.coerceAtLeast(15L)),
                sshSocket = twoHopSock,
                relaySession = entrySession,
                relayLocalPort = relayLocalPort,
                entryRegion = entryNode.region,
                entryIp = entryNode.ip,
            ) to elapsed
        } else {
            runCatching { twoHopSession?.disconnect() }
            if (relayLocalPort > 0) {
                runCatching { entrySession.delPortForwardingL("127.0.0.1", relayLocalPort) }
            }
            runCatching { entrySession.disconnect() }
            val bestOneRtt = if (oneHopRttMs > 0L) oneHopRttMs else computeSeedRtt(exitNode, oneHopDialRtt)
            onRouteLabelChanged("${exitNode.region} (1-Hop)")
            onLog(
                "AIR",
                "AIR kept 1-Hop ${exitNode.region}: ${bestOneRtt}ms vs 2-Hop ${if (twoHopRttMs > 0) "${twoHopRttMs}ms" else "failed"} (direct route faster)",
                false,
            )
            PoolSlot(exitNode, oneHopSession, AtomicLong(bestOneRtt), sshSocket = oneHopSock) to elapsed
        }
    }

    private fun probeSessionWarmRttMs(session: Session): Long {
        val samples = mutableListOf<Long>()
        val probeReq = "HEAD /cdn-cgi/trace HTTP/1.1\r\nHost: 1.1.1.1\r\nConnection: close\r\n\r\n"
            .toByteArray(StandardCharsets.US_ASCII)
        repeat(2) {
            var ch: ChannelDirectTCPIP? = null
            try {
                val opened = session.openChannel("direct-tcpip") as ChannelDirectTCPIP
                ch = opened
                opened.setHost("1.1.1.1")
                opened.setPort(80)
                opened.setOrgIPAddress("127.0.0.1")
                opened.setOrgPort(12345)
                val ins = opened.inputStream
                val outs = opened.outputStream
                val t0 = System.nanoTime()
                opened.connect(3_500)
                outs.write(probeReq)
                outs.flush()
                val buf = ByteArray(128)
                val n = ins.read(buf)
                val ms = (System.nanoTime() - t0) / 1_000_000L
                if (n > 0 && ms > 0L) samples.add(ms)
            } catch (_: Exception) {
                // Ignore failed RTT probe sample
            } finally {
                runCatching { ch?.disconnect() }
            }
        }
        return samples.minOrNull() ?: -1L
    }

    private fun openAndHandshake(
        node: ImadServerEntry,
        customDialHost: String? = null,
        customDialPort: Int = 0,
    ): Triple<Session, Socket?, Long> {
        val jsch = JSch()
        val s = jsch.getSession(node.sshUsername, node.ip, node.sshPort)
        val createdSockRef = java.util.concurrent.atomic.AtomicReference<Socket?>(null)
        val tcpRttRef = AtomicLong(0L)

        val expectedHostKeyBytes = runCatching {
            if (node.sshHostKey.isNotBlank()) Base64.decode(node.sshHostKey, Base64.DEFAULT) else null
        }.getOrNull()

        if (expectedHostKeyBytes != null && expectedHostKeyBytes.isNotEmpty()) {
            s.setConfig("StrictHostKeyChecking", "yes")
            s.hostKeyRepository = PinnedHostKeyRepository(expectedHostKeyBytes)
        } else {
            s.setConfig("StrictHostKeyChecking", "no")
        }

        s.setConfig("PreferredAuthentications", "password")
        s.setConfig("cipher.s2c", "aes128-gcm@openssh.com,chacha20-poly1305@openssh.com,aes256-gcm@openssh.com,aes128-ctr,aes256-ctr")
        s.setConfig("cipher.c2s", "aes128-gcm@openssh.com,chacha20-poly1305@openssh.com,aes256-gcm@openssh.com,aes128-ctr,aes256-ctr")
        s.setConfig("compression.s2c", "none")
        s.setConfig("compression.c2s", "none")
        s.setDaemonThread(true)

        val customDialHostValid = customDialHost?.takeIf { it.isNotBlank() && customDialPort > 0 }
        val useCustomDial = customDialHostValid != null
        val useKcpOverride = !useCustomDial && overrideDialHost.isNotBlank() && overrideDialPort > 0
        val useLoopbackDial = useCustomDial || useKcpOverride
        s.setSocketFactory(object : SocketFactory {
            override fun createSocket(host: String, port: Int): Socket {
                val dialHost = when {
                    customDialHostValid != null -> customDialHostValid
                    useKcpOverride -> overrideDialHost
                    else -> host
                }
                val dialPort = when {
                    useCustomDial -> customDialPort
                    useKcpOverride -> overrideDialPort
                    else -> port
                }
                val sock = Socket()
                sock.tcpNoDelay = true
                sock.keepAlive = true
                if (dscpTos != 0 && !useLoopbackDial) {
                    runCatching { sock.trafficClass = dscpTos }
                }
                sock.receiveBufferSize = SSH_RECV_BUF_BYTES
                sock.sendBufferSize = SSH_SEND_BUF_BYTES
                if (!useLoopbackDial) {
                    protectSocket(sock)
                }
                val connectT0 = System.nanoTime()
                sock.connect(InetSocketAddress(dialHost, dialPort), CONNECT_TIMEOUT_MS)
                tcpRttRef.set(((System.nanoTime() - connectT0) / 1_000_000L).coerceAtLeast(1L))
                if (!useLoopbackDial) {
                    ImadSocketTuner.applyLowLatencyOptions(
                        socket = sock,
                        enableQuickAck = enableTcpQuickAck,
                        userTimeoutMs = ImadSocketTuner.DEFAULT_USER_TIMEOUT_MS,
                        dscpTos = dscpTos,
                    )
                }
                createdSockRef.set(sock)
                return sock
            }

            override fun getInputStream(socket: Socket): InputStream = socket.getInputStream()
            override fun getOutputStream(socket: Socket): OutputStream {
                val raw = socket.getOutputStream()
                return if (enableSshBannerSplit && !useLoopbackDial) SplitBannerOutputStream(raw) else raw
            }
        })

        val sessionId = randomHex(16)
        val pwJson = JSONObject().apply {
            put("SessionId", sessionId)
            put("SshPassword", node.sshPassword)
            put("SponsorID", ImadProtocolConfig.SPONSOR_ID)
        }.toString()
        s.setPassword(pwJson)

        s.connect(CONNECT_TIMEOUT_MS)

        val hsJson = JSONObject().apply {
            put("propagation_channel_id", ImadProtocolConfig.PROPAGATION_CHANNEL_ID)
            put("sponsor_id", ImadProtocolConfig.SPONSOR_ID)
            put("client_version", ImadProtocolConfig.CLIENT_VERSION)
            put("client_platform", "Android")
            put("relay_protocol", "SSH")
            put("server_entry_region", node.region)
            put("dial_port_number", node.sshPort.toString())
        }.toString()

        ImadJschHandshake.sendHandshake(s, hsJson)
        Thread.sleep(150L)

        if (!s.isConnected) {
            s.disconnect()
            throw IllegalStateException("Session closed after handshake")
        }
        // Enable SSH keep-alive so mobile CGNAT/firewalls don't drop idle tunnels
        // and dead half-open sockets get detected automatically.
        runCatching {
            s.setServerAliveCountMax(SERVER_ALIVE_COUNT_MAX)
            s.setServerAliveInterval(SERVER_ALIVE_INTERVAL_MS)
        }
        return Triple(s, createdSockRef.get(), tcpRttRef.get())
    }

    private fun acceptLoop(ss: ServerSocket, isHttp: Boolean) {
        while (running.get()) {
            val client = try {
                ss.accept()
            } catch (_: Exception) {
                break
            }
            relayExecutor.execute {
                if (isHttp) handleHttpClient(client) else handleSocksClient(client)
            }
        }
        if (!isHttp && running.getAndSet(false)) {
            onDisconnected("Imadlibrary local SOCKS5 listener stopped")
        }
    }

    private fun handleHttpClient(client: Socket) {
        var opened: OpenedChannel? = null
        try {
            configureLocalSocket(client)
            val cin = BufferedInputStream(client.getInputStream(), 8192)
            val cout = client.getOutputStream()

            val req = ImadLocalHttpProxy.readRequest(cin) ?: run {
                ImadLocalHttpProxy.writeError(client, 400, "Bad Request")
                return
            }

            val oc = openDirectChannel(req.host, req.port, viaLabel = "HTTP") ?: run {
                ImadLocalHttpProxy.writeError(client, 502, "Bad Gateway")
                return
            }
            opened = oc
            val ch = oc.channel
            val sshIn = ch.inputStream
            val sshOut = ch.outputStream

            client.soTimeout = 0
            when (req) {
                is ImadLocalHttpProxy.Request.Connect -> {
                    ImadLocalHttpProxy.writeConnectEstablished(cout)
                }
                is ImadLocalHttpProxy.Request.PlainHttp -> {
                    sshOut.write(req.rewrittenHeaderBytes)
                    sshOut.flush()
                    pendingSentBytes.addAndGet(req.rewrittenHeaderBytes.size.toLong())
                }
            }

            relayBidirectional(cin, cout, sshIn, sshOut, ch, oc.slot)
        } catch (_: Exception) {
        } finally {
            closeChannelAndSocket(opened, client)
        }
    }

    private fun handleSocksClient(client: Socket) {
        var opened: OpenedChannel? = null
        try {
            configureLocalSocket(client)
            val cin = BufferedInputStream(client.getInputStream(), 4096)
            val cout = client.getOutputStream()

            val ver = cin.read()
            if (ver != 0x05) return
            val nMethods = cin.read()
            if (nMethods < 0) return
            if (nMethods > 0) readFully(cin, ByteArray(nMethods))
            cout.write(byteArrayOf(0x05, 0x00))
            cout.flush()

            val hdr = ByteArray(4)
            readFully(cin, hdr)
            if (hdr[0] != 0x05.toByte() || hdr[1] != 0x01.toByte()) {
                cout.write(byteArrayOf(0x05, 0x07, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
                cout.flush()
                return
            }

            val dstHost = when (hdr[3].toInt() and 0xFF) {
                0x01 -> {
                    val b = ByteArray(4)
                    readFully(cin, b)
                    InetAddress.getByAddress(b).hostAddress ?: return
                }
                0x03 -> {
                    val len = cin.read()
                    if (len <= 0) return
                    val b = ByteArray(len)
                    readFully(cin, b)
                    String(b, StandardCharsets.US_ASCII)
                }
                0x04 -> {
                    val b = ByteArray(16)
                    readFully(cin, b)
                    InetAddress.getByAddress(b).hostAddress ?: return
                }
                else -> return
            }
            val portBuf = ByteArray(2)
            readFully(cin, portBuf)
            val dstPort = ((portBuf[0].toInt() and 0xFF) shl 8) or (portBuf[1].toInt() and 0xFF)

            val oc = openDirectChannel(dstHost, dstPort, viaLabel = "SOCKS5") ?: run {
                cout.write(byteArrayOf(0x05, 0x05, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
                cout.flush()
                return
            }
            opened = oc
            val ch = oc.channel
            val sshIn = ch.inputStream
            val sshOut = ch.outputStream

            client.soTimeout = 0
            cout.write(byteArrayOf(0x05, 0x00, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
            cout.flush()

            relayBidirectional(cin, cout, sshIn, sshOut, ch, oc.slot)
        } catch (_: Exception) {
        } finally {
            closeChannelAndSocket(opened, client)
        }
    }

    private data class OpenedChannel(
        val slot: PoolSlot,
        val channel: ChannelDirectTCPIP,
    )

    private fun openDirectChannel(dstHost: String, dstPort: Int, viaLabel: String): OpenedChannel? {
        val alive = activePool.filter {
            it.session.isConnected && it.consecutiveFailures.get() < MAX_SLOT_FAILURES
        }
        if (alive.isEmpty()) {
            // Attempt background failover instead of tearing down the entire VPN immediately.
            triggerPoolFailover()
            return null
        }

        val now = System.currentTimeMillis()
        // Route new flows to the lowest-latency + least-loaded + non-bloated slot (R-TCP-inspired steering).
        val ranked = alive.sortedBy { slot ->
            val bloatPenalty = if (enableBufferbloatGuard && slot.isCurrentlyBloated(now)) BLOAT_PENALTY_MS else 0L
            slot.smoothedRttMs.get() + (slot.activeSlotChannels.get() * CONCURRENCY_PENALTY_MS) +
                (slot.consecutiveFailures.get() * FAILURE_PENALTY_MS) + bloatPenalty
        }

        // OpenFlux/DarkTunnel-inspired Hedged Dual-Path Connect:
        // If primary slot stalls > 150ms, race the runner-up slot in parallel and close the loser.
        if (enableHedgedConnect && ranked.size >= 2 && activeHedges.get() < MAX_CONCURRENT_HEDGES) {
            val hedged = tryOpenHedged(ranked[0], ranked[1], dstHost, dstPort, viaLabel)
            if (hedged != null) return hedged
            // Fall through to any 3rd ranked slot if both top slots failed.
            if (ranked.size >= 3) {
                return tryOpenOnSlot(ranked[2], dstHost, dstPort, viaLabel)
            }
            return null
        }

        val attempts = minOf(ranked.size, 3)
        for (idx in 0 until attempts) {
            val opened = tryOpenOnSlot(ranked[idx], dstHost, dstPort, viaLabel)
            if (opened != null) return opened
        }
        return null
    }

    private fun tryOpenHedged(
        primary: PoolSlot,
        backup: PoolSlot,
        dstHost: String,
        dstPort: Int,
        viaLabel: String,
    ): OpenedChannel? {
        val winner = java.util.concurrent.atomic.AtomicReference<OpenedChannel?>(null)
        val firstDone = java.util.concurrent.CountDownLatch(1)
        val primaryDone = java.util.concurrent.CountDownLatch(1)
        val hedgeStarted = AtomicBoolean(false)
        val hedgeDone = java.util.concurrent.CountDownLatch(1)

        fun runAttempt(slot: PoolSlot, doneLatch: java.util.concurrent.CountDownLatch, isHedge: Boolean) {
            try {
                if (winner.get() != null || !running.get()) return
                val opened = tryOpenOnSlot(slot, dstHost, dstPort, if (isHedge) "$viaLabel-HEDGE" else viaLabel)
                if (opened != null) {
                    if (winner.compareAndSet(null, opened)) {
                        firstDone.countDown()
                    } else {
                        // Lost the race — close extra channel immediately to prevent leaks.
                        opened.slot.activeSlotChannels.updateAndGet { (it - 1).coerceAtLeast(0) }
                        runCatching { opened.channel.disconnect() }
                    }
                }
            } finally {
                doneLatch.countDown()
            }
        }

        relayExecutor.execute { runAttempt(primary, primaryDone, isHedge = false) }
        val fastWin = primaryDone.await(HEDGE_DELAY_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
        if (fastWin) {
            winner.get()?.let { return it }
            // Primary failed fast — immediately try backup without waiting.
            runAttempt(backup, hedgeDone, isHedge = false)
            return winner.get()
        }

        // Primary stalled past HEDGE_DELAY_MS — start hedged race on backup slot.
        if (winner.get() == null && running.get()) {
            if (activeHedges.incrementAndGet() <= MAX_CONCURRENT_HEDGES) {
                hedgeStarted.set(true)
                relayExecutor.execute {
                    try {
                        runAttempt(backup, hedgeDone, isHedge = true)
                    } finally {
                        activeHedges.decrementAndGet()
                    }
                }
            } else {
                activeHedges.decrementAndGet()
            }
        }

        val deadlineMs = System.currentTimeMillis() + CHANNEL_CONNECT_TIMEOUT_MS + 250L
        while (winner.get() == null && running.get()) {
            val remaining = deadlineMs - System.currentTimeMillis()
            if (remaining <= 0L) break
            if (primaryDone.count == 0L && (!hedgeStarted.get() || hedgeDone.count == 0L)) break
            firstDone.await(minOf(remaining, 100L), java.util.concurrent.TimeUnit.MILLISECONDS)
        }
        return winner.get()
    }

    private fun tryOpenOnSlot(slot: PoolSlot, dstHost: String, dstPort: Int, viaLabel: String): OpenedChannel? {
        try {
            val t0 = System.nanoTime()
            val ch = slot.session.openChannel("direct-tcpip") as ChannelDirectTCPIP
            ImadJschHandshake.tuneChannelWindow(ch)
            ch.setHost(dstHost)
            ch.setPort(dstPort)
            ch.connect(CHANNEL_CONNECT_TIMEOUT_MS)
            val openMs = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L)
            val now = System.currentTimeMillis()
            slot.consecutiveFailures.set(0)
            slot.lastActivityMs.set(now)
            updateSlotLatencyAndBloat(slot, openMs, now)
            slot.activeSlotChannels.incrementAndGet()
            if (firstChannelLogged.compareAndSet(false, true)) {
                onLog("IMAD", "First channel open ($viaLabel -> $dstHost:$dstPort via ${slot.node.ip}) in ${openMs}ms", false)
            }
            return OpenedChannel(slot, ch)
        } catch (_: Exception) {
            // Do not inflate smoothedRttMs on remote destination errors (e.g. closed port / blocked host):
            // only track consecutive failures and verify SSH session health if repeated.
            val fails = slot.consecutiveFailures.incrementAndGet()
            val shouldEvict = if (!slot.session.isConnected) {
                true
            } else if (fails >= MAX_SLOT_FAILURES_EVICT) {
                val aliveCheck = runCatching {
                    slot.session.sendKeepAliveMsg()
                    true
                }.getOrDefault(false)
                if (aliveCheck) {
                    slot.consecutiveFailures.set(0)
                    slot.lastActivityMs.set(System.currentTimeMillis())
                    false
                } else {
                    true
                }
            } else {
                false
            }
            if (shouldEvict) {
                evictSlots(listOf(slot), reason = if (!slot.session.isConnected) "disconnected" else "zombie/failures=$fails")
                triggerPoolFailover()
            }
            return null
        }
    }

    private fun updateSlotLatencyAndBloat(slot: PoolSlot, openMs: Long, now: Long) {
        // openMs includes remote target TCP handshake, so cap upward inflation relative to the node's baseline tunnel RTT
        val clampedSample = openMs.coerceAtMost(800L)
        val prevBase = slot.baselineRttMs.get().coerceAtLeast(15L)
        val base = slot.baselineRttMs.updateAndGet { prev ->
            when {
                prev <= 0L || clampedSample < prev -> clampedSample
                !slot.isCurrentlyBloated(now) && clampedSample <= prev + 40L -> ((prev * 15L) + clampedSample) / 16L
                else -> prev
            }
        }
        val cappedTunnelSample = minOf(clampedSample, base + 35L)
        slot.smoothedRttMs.updateAndGet { prev ->
            ((prev * 3L) + cappedTunnelSample) / 4L
        }
        if (enableBufferbloatGuard) {
            val bloatThreshold = maxOf(prevBase * 4L, prevBase + BLOAT_DELTA_MS)
            if (clampedSample > bloatThreshold) {
                slot.bloated.set(true)
                slot.bloatUntilMs.set(now + BLOAT_COOLDOWN_MS)
                val lastLog = slot.lastBloatLogMs.get()
                if (now - lastLog >= BLOAT_LOG_COOLDOWN_MS && slot.lastBloatLogMs.compareAndSet(lastLog, now)) {
                    onLog(
                        "RTCP",
                        "Bloat guard pacing ${slot.node.ip} (open=${openMs}ms vs base=${base}ms)",
                        false,
                    )
                }
            } else if (now >= slot.bloatUntilMs.get()) {
                slot.bloated.set(false)
            }
        }
    }

    private fun PoolSlot.isCurrentlyBloated(now: Long): Boolean {
        if (!bloated.get()) return false
        if (now >= bloatUntilMs.get()) {
            bloated.set(false)
            return false
        }
        return true
    }

    private fun relayBidirectional(
        cin: InputStream,
        cout: OutputStream,
        sshIn: InputStream,
        sshOut: OutputStream,
        ch: ChannelDirectTCPIP,
        slot: PoolSlot,
    ) {
        activeChannels.incrementAndGet()
        val upFuture = relayExecutor.submit {
            val buf = ByteArray(RELAY_CHUNK_BYTES)
            try {
                while (running.get() && !ch.isClosed) {
                    val n = cin.read(buf)
                    if (n <= 0) break
                    if (enableBufferbloatGuard && slot.isCurrentlyBloated(System.currentTimeMillis()) && n > BLOAT_PACED_CHUNK_BYTES) {
                        var offset = 0
                        while (offset < n && running.get() && !ch.isClosed) {
                            val chunk = minOf(BLOAT_PACED_CHUNK_BYTES, n - offset)
                            sshOut.write(buf, offset, chunk)
                            sshOut.flush()
                            offset += chunk
                            if (offset < n) Thread.sleep(BLOAT_PACE_DELAY_MS)
                        }
                    } else {
                        sshOut.write(buf, 0, n)
                        sshOut.flush()
                        if (enableTcpQuickAck && n <= INTERACTIVE_PACKET_BYTES) {
                            slot.sshSocket?.let { ImadSocketTuner.pulseQuickAckIfDue(it, slot.lastQuickAckPulseMs) }
                        }
                    }
                    pendingSentBytes.addAndGet(n.toLong())
                }
            } catch (_: Exception) {
            } finally {
                runCatching { sshOut.close() }
            }
        }

        val downBuf = ByteArray(RELAY_CHUNK_BYTES)
        try {
            while (running.get()) {
                val n = sshIn.read(downBuf)
                if (n < 0) break
                if (n > 0) {
                    cout.write(downBuf, 0, n)
                    cout.flush()
                    if (enableTcpQuickAck && n <= INTERACTIVE_PACKET_BYTES) {
                        slot.sshSocket?.let { ImadSocketTuner.pulseQuickAckIfDue(it, slot.lastQuickAckPulseMs) }
                    }
                    pendingRecvBytes.addAndGet(n.toLong())
                }
            }
        } catch (_: Exception) {
        } finally {
            upFuture.cancel(true)
        }
    }

    private fun configureLocalSocket(client: Socket) {
        ImadSocketTuner.applyLowLatencyOptions(
            socket = client,
            enableQuickAck = enableTcpQuickAck,
            userTimeoutMs = 0,
            dscpTos = dscpTos,
        )
        client.receiveBufferSize = LOCAL_SOCKET_BUF_BYTES
        client.sendBufferSize = LOCAL_SOCKET_BUF_BYTES
        client.soTimeout = 10_000
    }

    private fun closeChannelAndSocket(opened: OpenedChannel?, client: Socket) {
        if (opened != null) {
            opened.slot.activeSlotChannels.updateAndGet { (it - 1).coerceAtLeast(0) }
            activeChannels.updateAndGet { (it - 1).coerceAtLeast(0) }
            runCatching { opened.channel.disconnect() }
        }
        runCatching { client.close() }
    }

    private fun readFully(input: InputStream, buf: ByteArray) {
        var offset = 0
        while (offset < buf.size) {
            val n = input.read(buf, offset, buf.size - offset)
            if (n <= 0) throw EOFException("Unexpected EOF in local SOCKS5")
            offset += n
        }
    }

    private fun randomHex(byteCount: Int): String {
        val b = ByteArray(byteCount)
        rng.nextBytes(b)
        val sb = StringBuilder(byteCount * 2)
        for (x in b) {
            val v = x.toInt() and 0xFF
            sb.append(HEX_CHARS[v ushr 4]).append(HEX_CHARS[v and 0x0F])
        }
        return sb.toString()
    }

    private class PinnedHostKeyRepository(
        private val expectedKeyBytes: ByteArray,
    ) : HostKeyRepository {
        override fun check(host: String?, key: ByteArray?): Int {
            if (key == null) return HostKeyRepository.NOT_INCLUDED
            return if (expectedKeyBytes.contentEquals(key)) {
                HostKeyRepository.OK
            } else {
                HostKeyRepository.CHANGED
            }
        }

        override fun add(hostkey: HostKey?, ui: UserInfo?) {}
        override fun remove(host: String?, type: String?) {}
        override fun remove(host: String?, type: String?, key: ByteArray?) {}
        override fun getKnownHostsRepositoryID(): String = "imadlibrary-pinned"
        override fun getHostKey(): Array<HostKey> = emptyArray()
        override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
    }

    /**
     * ByeDPI-style 4-byte SSH-2.0- banner split: sends "SSH-" in the first TCP segment
     * followed immediately by the rest of the identification string so DPI classifiers don't
     * match the full banner in segment 1.
     */
    private class SplitBannerOutputStream(
        private val out: OutputStream,
    ) : OutputStream() {
        @Volatile
        private var firstWriteDone = false

        override fun write(b: Int) {
            firstWriteDone = true
            out.write(b)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (!firstWriteDone) {
                firstWriteDone = true
                if (len > 6 &&
                    b[off] == 'S'.code.toByte() &&
                    b[off + 1] == 'S'.code.toByte() &&
                    b[off + 2] == 'H'.code.toByte() &&
                    b[off + 3] == '-'.code.toByte()
                ) {
                    out.write(b, off, 4)
                    out.flush()
                    out.write(b, off + 4, len - 4)
                    out.flush()
                    return
                }
            }
            out.write(b, off, len)
        }

        override fun flush() = out.flush()
        override fun close() = out.close()
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 5500
        private const val CHANNEL_CONNECT_TIMEOUT_MS = 4500
        private const val SERVER_ALIVE_INTERVAL_MS = 15_000
        private const val SERVER_ALIVE_COUNT_MAX = 3
        private const val WATCHDOG_INTERVAL_MS = 15_000L
        private const val IDLE_KEEPALIVE_MS = 25_000L
        private const val MAX_SLOT_FAILURES_EVICT = 2
        private const val MAX_SLOT_FAILURES = 3
        private const val MAX_FAILOVER_ATTEMPTS = 12
        private const val QUARANTINE_TTL_MS = 10 * 60_000L
        private const val FAILURE_PENALTY_MS = 150L
        private const val BLOAT_PENALTY_MS = 80L
        private const val BLOAT_DELTA_MS = 350L
        private const val BLOAT_COOLDOWN_MS = 3_000L
        private const val BLOAT_LOG_COOLDOWN_MS = 10_000L
        private const val BLOAT_PACED_CHUNK_BYTES = 16 * 1024
        private const val BLOAT_PACE_DELAY_MS = 1L
        private const val HEDGE_DELAY_MS = 450L
        private const val HAPPY_EYEBALLS_STAGGER_MS = 75L
        private const val INTERACTIVE_PACKET_BYTES = 512
        private const val MAX_CONCURRENT_HEDGES = 6
        private const val RELAY_CHUNK_BYTES = 32 * 1024 // Exact match to SSH max packet size (32768)
        private const val SSH_RECV_BUF_BYTES = 2 * 1024 * 1024 // Keep full 2MB DL window
        private const val SSH_SEND_BUF_BYTES = 256 * 1024 // Anti-bufferbloat cap to avoid 100ms UL spikes
        private const val LOCAL_SOCKET_BUF_BYTES = 256 * 1024
        private const val CONCURRENCY_PENALTY_MS = 2L
        private const val METRICS_FLUSH_INTERVAL_MS = 400L
        private val HEX_CHARS = "0123456789abcdef".toCharArray()
        private val rng = SecureRandom()
        private val quarantinedIps = ConcurrentHashMap<String, Long>()

        fun quarantineIfBadNode(ip: String, reason: String, nowMs: Long = System.currentTimeMillis()): Boolean {
            if (ip.isBlank()) return false
            val shouldQuarantine = reason.contains("Auth fail", ignoreCase = true) ||
                reason.contains("closed", ignoreCase = true) ||
                reason.contains("timeout", ignoreCase = true) ||
                reason.contains("refused", ignoreCase = true) ||
                reason.contains("EOF", ignoreCase = true)
            if (shouldQuarantine) {
                quarantinedIps[ip] = nowMs + QUARANTINE_TTL_MS
            }
            return shouldQuarantine
        }

        fun isIpQuarantined(ip: String, nowMs: Long = System.currentTimeMillis()): Boolean {
            val until = quarantinedIps[ip] ?: return false
            if (nowMs >= until) {
                quarantinedIps.remove(ip, until)
                return false
            }
            return true
        }

        fun clearQuarantine() {
            quarantinedIps.clear()
        }

        /**
         * Honest AIR path selector: chooses 2-Hop ONLY when it actually measures lower RTT than 1-Hop.
         */
        fun decideMultiHopWinner(oneHopRttMs: Long, twoHopRttMs: Long): Boolean {
            if (twoHopRttMs <= 0L) return false
            if (oneHopRttMs <= 0L) return true
            return twoHopRttMs < oneHopRttMs
        }
    }
}
