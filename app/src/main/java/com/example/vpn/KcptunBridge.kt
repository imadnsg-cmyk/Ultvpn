package com.example.vpn

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.SocketAddress
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Real xtaci/kcptun (KCP over UDP + Reed-Solomon FEC) native client bridge.
 *
 * Architecture on non-rooted Android VPN:
 *   ImadSshTunnelEngine -> 127.0.0.1:<localTcpPort> (libkcptun.so)
 *       -> KCP + FEC over UDP -> 127.0.0.1:<loopUdpPort>
 *       -> Kotlin ProtectedUdpRelay (VpnService.protect + DSCP EF 0xB8)
 *       -> Remote VPS kcpserver (<serverHost>:<serverPort>) -> Target SSH node
 */
class KcptunBridge(
    private val context: Context,
    private val protectUdpSocket: (DatagramSocket) -> Boolean,
    private val onBytesTransferred: (sent: Long, recv: Long) -> Unit = { _, _ -> },
    private val onLog: (tag: String, message: String, isError: Boolean) -> Unit = { _, _, _ -> },
) {
    data class Config(
        val serverHost: String,
        val serverPort: Int = 29900,
        val key: String = "nasme",
        val crypt: String = "aes-128",
        val mode: String = "fast3",
        val mtu: Int = 1350,
        val dataShards: Int = 10,
        val parityShards: Int = 3,
    )

    private val running = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var process: Process? = null
    private var loopUdpSocket: DatagramSocket? = null
    private var remoteUdpSocket: DatagramSocket? = null
    private var flushJob: Job? = null

    private val pendingTxBytes = AtomicLong(0L)
    private val pendingRxBytes = AtomicLong(0L)

    @Volatile
    private var lastClientLoopAddr: SocketAddress? = null

    @Volatile
    var localTcpPort: Int = 0
        private set

    fun start(config: Config): Int? {
        if (!running.compareAndSet(false, true)) return localTcpPort.takeIf { it > 0 }
        val host = config.serverHost.trim()
        if (host.isBlank() || config.serverPort !in 1..65535) {
            onLog("KCP", "KCP server host/port not configured", true)
            stop()
            return null
        }
        val binary = findBinary(context)
        if (binary == null) {
            onLog("KCP", "Native libkcptun.so missing for device ABI", true)
            stop()
            return null
        }

        return try {
            val remoteAddr = InetAddress.getByName(host)
            val loopSock = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply {
                receiveBufferSize = UDP_BUF_BYTES
                sendBufferSize = UDP_BUF_BYTES
            }
            loopUdpSocket = loopSock
            val loopPort = loopSock.localPort

            val outSock = DatagramSocket().apply {
                receiveBufferSize = UDP_BUF_BYTES
                sendBufferSize = UDP_BUF_BYTES
                runCatching { trafficClass = DSCP_EF_GAMING }
            }
            if (!protectUdpSocket(outSock)) {
                outSock.close()
                throw IllegalStateException("Failed to protect KCP UDP socket from VPN loop")
            }
            outSock.connect(remoteAddr, config.serverPort)
            remoteUdpSocket = outSock

            val listenPort = allocateFreeLoopbackTcpPort()
            localTcpPort = listenPort

            startProtectedUdpRelay(loopSock, outSock)

            val args = buildCommandArgs(
                binaryPath = binary.absolutePath,
                localTcpPort = listenPort,
                localUdpRelayPort = loopPort,
                config = config,
            )
            val pb = ProcessBuilder(args).redirectErrorStream(true)
            val proc = pb.start()
            process = proc

            val listeningReady = AtomicBoolean(false)
            scope.launch {
                runCatching {
                    BufferedReader(InputStreamReader(proc.inputStream)).useLines { lines ->
                        lines.forEach { line ->
                            if (line.contains("listening on", ignoreCase = true)) {
                                listeningReady.set(true)
                            }
                            if (line.contains("err", ignoreCase = true) || line.contains("fail", ignoreCase = true)) {
                                onLog("KCP", line.take(180), true)
                            }
                        }
                    }
                }
            }

            // Wait up to 2.5s for libkcptun.so to bind local TCP listener
            val deadline = System.currentTimeMillis() + 2500L
            while (System.currentTimeMillis() < deadline) {
                if (!ByeDpiBridge.isProcessAlive(proc)) {
                    throw IllegalStateException("libkcptun.so exited early (code=${runCatching { proc.exitValue() }.getOrDefault(-1)})")
                }
                if (listeningReady.get()) break
                Thread.sleep(50L)
            }
            if (!ByeDpiBridge.isProcessAlive(proc)) {
                throw IllegalStateException("libkcptun.so failed to stay alive")
            }

            startMetricsFlushLoop()
            val overheadPct = estimateFecOverheadPercent(config.dataShards, config.parityShards)
            onLog(
                "KCP",
                "xtaci/kcptun active 127.0.0.1:$listenPort -> KCP/UDP $host:${config.serverPort} (mode=${config.mode}, FEC=${config.dataShards}:${config.parityShards} +$overheadPct% data, crypt=${config.crypt})",
                false,
            )
            listenPort
        } catch (e: Exception) {
            onLog("KCP", "KCP bridge start failed: ${e.message}", true)
            stop()
            null
        }
    }

    private fun startProtectedUdpRelay(loopSock: DatagramSocket, outSock: DatagramSocket) {
        // Local libkcptun -> Protected UDP -> Remote VPS kcpserver
        scope.launch {
            val buf = ByteArray(2048)
            val pkt = DatagramPacket(buf, buf.size)
            while (running.get() && isActive) {
                try {
                    pkt.length = buf.size
                    loopSock.receive(pkt)
                    lastClientLoopAddr = pkt.socketAddress
                    val len = pkt.length
                    if (len > 0) {
                        outSock.send(DatagramPacket(buf, len))
                        pendingTxBytes.addAndGet(len.toLong())
                    }
                } catch (_: Exception) {
                    break
                }
            }
        }
        // Remote VPS kcpserver -> Protected UDP -> Local libkcptun
        scope.launch {
            val buf = ByteArray(2048)
            val pkt = DatagramPacket(buf, buf.size)
            while (running.get() && isActive) {
                try {
                    pkt.length = buf.size
                    outSock.receive(pkt)
                    val target = lastClientLoopAddr ?: continue
                    val len = pkt.length
                    if (len > 0) {
                        loopSock.send(DatagramPacket(buf, len, target))
                        pendingRxBytes.addAndGet(len.toLong())
                    }
                } catch (_: Exception) {
                    break
                }
            }
        }
    }

    private fun startMetricsFlushLoop() {
        flushJob?.cancel()
        flushJob = scope.launch {
            while (running.get() && isActive) {
                delay(500L)
                val tx = pendingTxBytes.getAndSet(0L)
                val rx = pendingRxBytes.getAndSet(0L)
                if (tx > 0L || rx > 0L) {
                    onBytesTransferred(tx, rx)
                }
            }
        }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        flushJob?.cancel()
        flushJob = null
        val tx = pendingTxBytes.getAndSet(0L)
        val rx = pendingRxBytes.getAndSet(0L)
        if (tx > 0L || rx > 0L) {
            onBytesTransferred(tx, rx)
        }
        localTcpPort = 0
        lastClientLoopAddr = null
        runCatching { process?.destroy() }
        runCatching { process?.let { ByeDpiBridge.destroyProcessForcibly(it) } }
        process = null
        runCatching { loopUdpSocket?.close() }
        loopUdpSocket = null
        runCatching { remoteUdpSocket?.close() }
        remoteUdpSocket = null
        scope.cancel()
    }

    companion object {
        private const val DSCP_EF_GAMING = 0xB8
        private const val UDP_BUF_BYTES = 2 * 1024 * 1024
        val MODES = listOf("fast3", "fast2", "fast", "normal")
        val CRYPTS = listOf("aes-128", "salsa20", "xor", "none")

        fun findBinary(context: Context): File? {
            val nativeDir = context.applicationInfo.nativeLibraryDir ?: return null
            val bin = File(nativeDir, "libkcptun.so")
            return if (bin.exists() && bin.canExecute()) bin else null
        }

        fun allocateFreeLoopbackTcpPort(): Int =
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }

        fun estimateFecOverheadPercent(dataShards: Int, parityShards: Int): Int {
            if (dataShards <= 0 || parityShards <= 0) return 0
            return ((parityShards * 100.0) / dataShards).toInt().coerceIn(0, 200)
        }

        fun buildCommandArgs(
            binaryPath: String,
            localTcpPort: Int,
            localUdpRelayPort: Int,
            config: Config,
        ): List<String> = buildList {
            add(binaryPath)
            add("-l"); add("127.0.0.1:$localTcpPort")
            add("-r"); add("127.0.0.1:$localUdpRelayPort")
            if (config.key.isNotBlank()) {
                add("-key"); add(config.key)
            }
            add("-crypt"); add(config.crypt.ifBlank { "aes-128" })
            add("-mode"); add(config.mode.ifBlank { "fast3" })
            add("-mtu"); add(config.mtu.coerceIn(500, 1400).toString())
            add("-datashard"); add(config.dataShards.coerceIn(0, 64).toString())
            add("-parityshard"); add(config.parityShards.coerceIn(0, 64).toString())
            add("-dscp"); add("46")
            add("-nocomp")
            add("-acknodelay")
            add("-sockbuf"); add(UDP_BUF_BYTES.toString())
        }
    }
}
