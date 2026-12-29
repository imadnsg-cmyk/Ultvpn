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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Full-featured standalone Imadlibrary SSH tunnel engine providing:
 *  - Multi-tunnel load balancing (1x..8x parallel SSH sessions + round-robin channel spread)
 *  - Automatic channel & pool failover across clean SSH:22 nodes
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
        val effectivePoolSize = if (pinnedIp.isNotBlank()) 1 else tunnelPoolSize.coerceIn(1, 8)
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

                val filtered = ordered.filter { entry ->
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

                if (filtered.isEmpty()) {
                    throw IllegalStateException("No clean Imadlibrary server entries available")
                }
                candidatePool = filtered

                var primarySlot: PoolSlot? = null
                var primaryHandshakeMs = 0L
                val errors = mutableListOf<String>()
                val triedIps = HashSet<String>()

                for (node in filtered.take(12)) {
                    if (!running.get()) return@launch
                    triedIps.add(node.ip)
                    val t0 = System.nanoTime()
                    try {
                        onLog("IMAD", "Dialing ${node.region} ${node.ip}:${node.sshPort} (probe=${node.latencyMs}ms)...", false)
                        val s = openAndHandshake(node)
                        primaryHandshakeMs = (System.nanoTime() - t0) / 1_000_000L
                        val seedRtt = node.latencyMs.takeIf { it > 0 }?.toLong() ?: 50L
                        primarySlot = PoolSlot(node, s, AtomicLong(seedRtt))
                        break
                    } catch (e: Exception) {
                        val msg = e.message ?: e.javaClass.simpleName
                        errors.add("${node.region}/${node.ip}: $msg")
                        onLog("IMAD", "Skip ${node.region} ${node.ip}: $msg", false)
                    }
                }

                val firstSlot = primarySlot
                    ?: throw IllegalStateException("Imadlibrary failed on candidates: ${errors.take(3).joinToString("; ")}")

                activePool.add(firstSlot)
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
                    "Connected ${firstSlot.node.region} ${firstSlot.node.ip}:${firstSlot.node.sshPort} in ${primaryHandshakeMs}ms • $banner • 2MB win • ${effectivePoolSize}x pool • $fastPathLabel",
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
                val backups = candidatePool.filter { it.ip !in currentIps }
                var tried = 0
                for (node in backups) {
                    if (!running.get() || activePool.size >= desiredPoolSize || tried >= MAX_FAILOVER_ATTEMPTS) break
                    tried++
                    try {
                        val s = openAndHandshake(node)
                        if (!running.get()) {
                            s.disconnect()
                            break
                        }
                        val seedRtt = node.latencyMs.takeIf { it > 0 }?.toLong() ?: 50L
                        activePool.add(PoolSlot(node, s, AtomicLong(seedRtt)))
                        onActiveTunnelCountChanged(activePool.size)
                        onLog("IMAD", "Failover added ${node.region} ${node.ip} (pool ${activePool.size}/$desiredPoolSize)", false)
                    } catch (_: Exception) {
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

    private fun evictSlots(slots: List<PoolSlot>, reason: String) {
        if (slots.isEmpty()) return
        val removedAny = activePool.removeAll(slots.toSet())
        if (removedAny) {
            onActiveTunnelCountChanged(activePool.size)
            slots.forEach { slot ->
                onLog("IMAD", "Evicted ${slot.node.region} ${slot.node.ip} ($reason)", false)
                runCatching { slot.session.disconnect() }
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
                    if (!slot.session.isConnected || slot.consecutiveFailures.get() >= MAX_SLOT_FAILURES) {
                        bad.add(slot)
                        continue
                    }
                    if (now - slot.lastActivityMs.get() >= IDLE_KEEPALIVE_MS) {
                        val ok = runCatching {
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
        val extrasNeeded = desiredPoolSize - activePool.size
        if (extrasNeeded <= 0) return
        val backups = candidatePool.filter { it.ip !in excludeIps }
        if (backups.isEmpty()) return

        scope.launch {
            var idx = 0
            while (running.get() && activePool.size < desiredPoolSize && idx < backups.size && idx < desiredPoolSize * 3) {
                val node = backups[idx++]
                try {
                    val s = openAndHandshake(node)
                    if (!running.get()) {
                        s.disconnect()
                        break
                    }
                    val seedRtt = node.latencyMs.takeIf { it > 0 }?.toLong() ?: 50L
                    activePool.add(PoolSlot(node, s, AtomicLong(seedRtt)))
                    onActiveTunnelCountChanged(activePool.size)
                    onLog("IMAD", "Pool expanded: ${node.region} ${node.ip} (${activePool.size}/$desiredPoolSize active, probe=${seedRtt}ms)", false)
                } catch (_: Exception) {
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
        activePool.forEach { slot -> runCatching { slot.session.disconnect() } }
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

    private fun openAndHandshake(node: ImadServerEntry): Session {
        val jsch = JSch()
        val s = jsch.getSession(node.sshUsername, node.ip, node.sshPort)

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

        s.setSocketFactory(object : SocketFactory {
            override fun createSocket(host: String, port: Int): Socket {
                val sock = Socket()
                sock.tcpNoDelay = true
                sock.keepAlive = true
                runCatching { sock.trafficClass = IP_TOS_LOWDELAY }
                sock.receiveBufferSize = SSH_RECV_BUF_BYTES
                sock.sendBufferSize = SSH_SEND_BUF_BYTES
                protectSocket(sock)
                sock.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
                return sock
            }

            override fun getInputStream(socket: Socket): InputStream = socket.getInputStream()
            override fun getOutputStream(socket: Socket): OutputStream = socket.getOutputStream()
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
        return s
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
            val fails = slot.consecutiveFailures.incrementAndGet()
            slot.smoothedRttMs.updateAndGet { (it + 120L).coerceAtMost(2000L) }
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
        val clampedSample = openMs.coerceAtMost(800L)
        slot.smoothedRttMs.updateAndGet { prev ->
            ((prev * 3L) + clampedSample) / 4L
        }
        val base = slot.baselineRttMs.updateAndGet { prev ->
            when {
                prev <= 0L || clampedSample < prev -> clampedSample
                !slot.isCurrentlyBloated(now) -> ((prev * 15L) + clampedSample) / 16L
                else -> prev
            }
        }
        if (enableBufferbloatGuard) {
            val bloatThreshold = maxOf((base * 22L) / 10L, base + BLOAT_DELTA_MS)
            if (clampedSample > bloatThreshold) {
                slot.bloated.set(true)
                slot.bloatUntilMs.set(now + BLOAT_COOLDOWN_MS)
                val lastLog = slot.lastBloatLogMs.get()
                if (now - lastLog >= BLOAT_LOG_COOLDOWN_MS && slot.lastBloatLogMs.compareAndSet(lastLog, now)) {
                    onLog(
                        "RTCP",
                        "Bloat guard pacing ${slot.node.ip} (rtt=${openMs}ms vs base=${base}ms)",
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
                    pendingRecvBytes.addAndGet(n.toLong())
                }
            }
        } catch (_: Exception) {
        } finally {
            upFuture.cancel(true)
        }
    }

    private fun configureLocalSocket(client: Socket) {
        client.tcpNoDelay = true
        runCatching { client.trafficClass = IP_TOS_LOWDELAY }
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
        private const val FAILURE_PENALTY_MS = 150L
        private const val BLOAT_PENALTY_MS = 220L
        private const val BLOAT_DELTA_MS = 120L
        private const val BLOAT_COOLDOWN_MS = 4_000L
        private const val BLOAT_LOG_COOLDOWN_MS = 10_000L
        private const val BLOAT_PACED_CHUNK_BYTES = 8 * 1024
        private const val BLOAT_PACE_DELAY_MS = 2L
        private const val HEDGE_DELAY_MS = 150L
        private const val MAX_CONCURRENT_HEDGES = 6
        private const val RELAY_CHUNK_BYTES = 32 * 1024 // Exact match to SSH max packet size (32768)
        private const val SSH_RECV_BUF_BYTES = 2 * 1024 * 1024 // Keep full 2MB DL window
        private const val SSH_SEND_BUF_BYTES = 256 * 1024 // Anti-bufferbloat cap to avoid 100ms UL spikes
        private const val LOCAL_SOCKET_BUF_BYTES = 256 * 1024
        private const val IP_TOS_LOWDELAY = 0x10
        private const val CONCURRENCY_PENALTY_MS = 6L
        private const val METRICS_FLUSH_INTERVAL_MS = 400L
        private val HEX_CHARS = "0123456789abcdef".toCharArray()
        private val rng = SecureRandom()
    }
}
