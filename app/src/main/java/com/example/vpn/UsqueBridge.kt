package com.example.vpn

import android.content.Context
import com.example.data.WarpTransport
import com.imad.library.ImadSocketTuner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import android.util.Base64
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Cloudflare WARP MASQUE engine backed by bundled `Diniboy1123/usque` v5.0.0 (`libusque.so`).
 *
 * Zero-routing-loop architecture on non-rooted Android VPN:
 *   - Rewrites runtime copy of `endpoint_v4` / `endpoint_h2_v4` to `127.0.0.1` while keeping
 *     original Cloudflare SNI (`consumer-masque.cloudflareclient.com`) and certificate pinning.
 *   - Runs either a `VpnService.protect()`ed UDP relay (HTTP/3 QUIC) or TCP relay (HTTP/2)
 *     between `127.0.0.1:<relayPort>` and Cloudflare's real endpoint IP:443.
 *   - In `WarpTransport.AUTO`, tries HTTP/3 QUIC first and automatically falls back to HTTP/2
 *     over TCP+TLS if UDP:443 is blocked by the carrier/firewall.
 */
class UsqueBridge(
    private val context: Context,
    private val protectUdpSocket: (DatagramSocket) -> Boolean,
    private val protectTcpSocket: (Socket) -> Boolean,
    private val onBytesTransferred: (sent: Long, recv: Long) -> Unit = { _, _ -> },
    private val onLog: (tag: String, message: String, isError: Boolean) -> Unit = { _, _, _ -> },
    private val onDisconnected: (reason: String) -> Unit = {},
) {
    enum class TransportUsed(val label: String) {
        HTTP3_QUIC("H3/QUIC"),
        HTTP2_TCP("H2/TCP"),
    }

    data class StartResult(
        val socksPort: Int,
        val transportUsed: TransportUsed,
        val endpointIp: String,
    )

    private val running = AtomicBoolean(false)
    private val intentionalStop = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var process: Process? = null
    @Volatile private var loopUdpSocket: DatagramSocket? = null
    @Volatile private var remoteUdpSocket: DatagramSocket? = null
    @Volatile private var relayServerSocket: ServerSocket? = null
    private val activeRelaySockets = CopyOnWriteArrayList<Socket>()
    private var flushJob: Job? = null

    private val pendingTxBytes = AtomicLong(0L)
    private val pendingRxBytes = AtomicLong(0L)

    @Volatile private var lastClientLoopAddr: SocketAddress? = null
    @Volatile var localSocksPort: Int = 0
        private set

    fun start(transport: WarpTransport, mtu: Int): StartResult? {
        if (!running.compareAndSet(false, true)) return null
        intentionalStop.set(false)

        val binary = findBinary(context)
        if (binary == null) {
            onLog("WARP", "usque native binary (libusque.so) is only bundled for arm64-v8a devices", true)
            stop()
            return null
        }

        val configDir = File(context.filesDir, CONFIG_DIR_NAME).apply { mkdirs() }
        val configFile = File(configDir, CONFIG_FILE_NAME)
        val runtimeFile = File(configDir, RUNTIME_CONFIG_FILE_NAME)

        if (!ensureRegistered(binary, configFile)) {
            stop()
            return null
        }

        val parsed = runCatching { JSONObject(configFile.readText()) }.getOrNull()
        if (parsed == null) {
            onLog("WARP", "Invalid WARP configuration file — clearing for re-registration", true)
            runCatching { configFile.delete() }
            stop()
            return null
        }

        val origV4 = stripEndpointPort(parsed.optString("endpoint_v4")).ifBlank { DEFAULT_WARP_ENDPOINT }
        val origH2V4 = stripEndpointPort(parsed.optString("endpoint_h2_v4")).ifBlank { origV4 }

        // Keep original SNI + endpoint_pub_key pinning intact; only redirect transport socket to loopback relay.
        val runtimeJson = JSONObject(parsed.toString()).apply {
            put("endpoint_v4", "127.0.0.1")
            put("endpoint_h2_v4", "127.0.0.1")
            put("endpoint_v6", "")
            put("endpoint_h2_v6", "")
        }
        runtimeFile.writeText(runtimeJson.toString())

        val safeMtu = mtu.coerceIn(1280, 1400)
        val attempts = when (transport) {
            WarpTransport.AUTO -> listOf(false, true)
            WarpTransport.HTTP3 -> listOf(false)
            WarpTransport.HTTP2 -> listOf(true)
        }

        for ((idx, useHttp2) in attempts.withIndex()) {
            if (!running.get() || intentionalStop.get()) break
            val modeLabel = if (useHttp2) "HTTP/2 TCP+TLS" else "HTTP/3 QUIC/UDP"
            val targetIp = if (useHttp2) origH2V4 else origV4
            onLog("WARP", "Dialing Cloudflare WARP MASQUE via $modeLabel ($targetIp:443)...", false)

            val ok = tryStartAttempt(
                binary = binary,
                runtimeFile = runtimeFile,
                targetEndpointIp = targetIp,
                useHttp2 = useHttp2,
                mtu = safeMtu,
                connectTimeoutMs = if (useHttp2) H2_CONNECT_TIMEOUT_MS else H3_CONNECT_TIMEOUT_MS,
            )
            if (ok) {
                startMetricsFlushLoop()
                val used = if (useHttp2) TransportUsed.HTTP2_TCP else TransportUsed.HTTP3_QUIC
                onLog("WARP", "Connected MASQUE (${used.label}) — SOCKS5 on 127.0.0.1:$localSocksPort", false)
                return StartResult(
                    socksPort = localSocksPort,
                    transportUsed = used,
                    endpointIp = targetIp,
                )
            }
            cleanupAttemptSocketsAndProcess()
            if (idx < attempts.lastIndex && running.get() && !intentionalStop.get()) {
                onLog("WARP", "HTTP/3 QUIC unavailable on this network — falling back to HTTP/2 TCP+TLS...", false)
            }
        }

        stop()
        return null
    }

    private fun ensureRegistered(binary: File, configFile: File): Boolean {
        if (isValidConfig(configFile)) return true
        onLog("WARP", "Registering Cloudflare WARP device key (one-time setup)...", false)
        // libusque.so is CGO_ENABLED=0 (no libc/getaddrinfo) and Android has no /etc/resolv.conf.
        // Route register HTTPS traffic through a temporary local CONNECT proxy backed by Android's real DNS.
        val regProxy = startRegistrationConnectProxy()
        return try {
            val pb = ProcessBuilder(
                binary.absolutePath,
                "register",
                "-a",
                "-c",
                configFile.absolutePath,
            ).redirectErrorStream(true)
            configureGoAndroidEnvironment(pb, configFile.parentFile)
            if (regProxy != null) {
                val proxyUrl = "http://127.0.0.1:${regProxy.localPort}"
                pb.environment()["HTTPS_PROXY"] = proxyUrl
                pb.environment()["https_proxy"] = proxyUrl
                pb.environment()["HTTP_PROXY"] = proxyUrl
                pb.environment()["http_proxy"] = proxyUrl
                pb.environment()["NO_PROXY"] = "127.0.0.1,localhost"
            }
            val proc = pb.start()
            val outLines = StringBuilder()
            val readerJob = scope.launch {
                runCatching {
                    BufferedReader(InputStreamReader(proc.inputStream)).useLines { lines ->
                        lines.forEach { line ->
                            if (outLines.length < 1500) outLines.appendLine(line)
                            if (line.contains("error", ignoreCase = true) || line.contains("fail", ignoreCase = true)) {
                                onLog("WARP", line.take(180), true)
                            }
                        }
                    }
                }
            }
            val deadline = System.currentTimeMillis() + REGISTER_TIMEOUT_MS
            while (System.currentTimeMillis() < deadline && ByeDpiBridge.isProcessAlive(proc)) {
                if (intentionalStop.get()) {
                    ByeDpiBridge.destroyProcessForcibly(proc)
                    readerJob.cancel()
                    return false
                }
                Thread.sleep(100L)
            }
            if (ByeDpiBridge.isProcessAlive(proc)) {
                ByeDpiBridge.destroyProcessForcibly(proc)
                readerJob.cancel()
                onLog("WARP", "WARP registration timed out", true)
                return false
            }
            runCatching { readerJob.cancel() }
            val valid = proc.exitValue() == 0 && isValidConfig(configFile)
            if (valid) {
                onLog("WARP", "WARP device registered and saved locally", false)
            } else {
                val tail = outLines.toString().trim().takeLast(220)
                onLog("WARP", "WARP registration failed (exit=${proc.exitValue()}): $tail", true)
            }
            valid
        } catch (e: Exception) {
            onLog("WARP", "WARP registration error: ${e.message}", true)
            false
        } finally {
            runCatching { regProxy?.close() }
        }
    }

    private fun configureGoAndroidEnvironment(pb: ProcessBuilder, configDir: File?) {
        val env = pb.environment()
        env["TMPDIR"] = context.cacheDir.absolutePath
        // Android 14+ moved system root CAs to /apex/com.android.conscrypt/cacerts;
        // export AndroidCAStore PEM once so Go crypto/x509 verifies Cloudflare TLS on all API 24-37 devices.
        val pemFile = if (configDir != null) ensureAndroidCaBundlePem(configDir) else null
        if (pemFile != null && pemFile.length() > 100L) {
            env["SSL_CERT_FILE"] = pemFile.absolutePath
        } else {
            val apexDir = File("/apex/com.android.conscrypt/cacerts")
            val legacyDir = File("/system/etc/security/cacerts")
            when {
                apexDir.isDirectory && (apexDir.list()?.isNotEmpty() == true) -> {
                    env["SSL_CERT_DIR"] = apexDir.absolutePath
                }
                legacyDir.isDirectory && (legacyDir.list()?.isNotEmpty() == true) -> {
                    env["SSL_CERT_DIR"] = legacyDir.absolutePath
                }
            }
        }
    }

    private fun ensureAndroidCaBundlePem(configDir: File): File? {
        return runCatching {
            val pemFile = File(configDir, CA_BUNDLE_FILE_NAME)
            val stampFile = File(configDir, CA_BUNDLE_STAMP_NAME)
            val stamp = "${android.os.Build.FINGERPRINT}|${android.os.Build.VERSION.SDK_INT}"
            if (pemFile.exists() && pemFile.length() > 1000L && stampFile.exists() && stampFile.readText() == stamp) {
                return@runCatching pemFile
            }
            val ks = KeyStore.getInstance("AndroidCAStore").apply { load(null, null) }
            val sb = StringBuilder(256 * 1024)
            var count = 0
            val aliases = ks.aliases()
            while (aliases.hasMoreElements()) {
                val alias = aliases.nextElement()
                if (!alias.startsWith("system:")) continue
                val cert = ks.getCertificate(alias) as? X509Certificate ?: continue
                sb.append("-----BEGIN CERTIFICATE-----\n")
                val b64 = Base64.encodeToString(cert.encoded, Base64.NO_WRAP)
                var pos = 0
                while (pos < b64.length) {
                    val end = minOf(pos + 64, b64.length)
                    sb.append(b64, pos, end).append('\n')
                    pos = end
                }
                sb.append("-----END CERTIFICATE-----\n")
                count++
            }
            if (count == 0) return@runCatching null
            pemFile.writeText(sb.toString())
            stampFile.writeText(stamp)
            pemFile
        }.getOrNull()
    }

    /**
     * Minimal loopback HTTP CONNECT proxy used only during one-time `usque register`
     * so Go's pure-Go resolver never touches the missing `/etc/resolv.conf` on Android.
     */
    private fun startRegistrationConnectProxy(): ServerSocket? {
        return runCatching {
            val srv = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
            scope.launch {
                while (isActive && !srv.isClosed) {
                    val client = try {
                        srv.accept()
                    } catch (_: Exception) {
                        break
                    }
                    scope.launch {
                        var remote: Socket? = null
                        try {
                            client.soTimeout = 10_000
                            val ins = client.getInputStream()
                            val headerBuf = StringBuilder()
                            var prev = 0
                            while (headerBuf.length < 4096) {
                                val ch = ins.read()
                                if (ch < 0) return@launch
                                headerBuf.append(ch.toChar())
                                if (headerBuf.endsWith("\r\n\r\n") || (prev == '\n'.code && ch == '\n'.code)) break
                                prev = ch
                            }
                            val firstLine = headerBuf.lineSequence().firstOrNull().orEmpty()
                            val parts = firstLine.split(" ")
                            if (parts.size < 2 || !parts[0].equals("CONNECT", ignoreCase = true)) {
                                client.getOutputStream().write("HTTP/1.1 405 Method Not Allowed\r\n\r\n".toByteArray())
                                return@launch
                            }
                            val hostPort = parts[1].trim()
                            val colonIdx = hostPort.lastIndexOf(':')
                            val host = if (colonIdx > 0) hostPort.substring(0, colonIdx) else hostPort
                            val port = if (colonIdx > 0) hostPort.substring(colonIdx + 1).toIntOrNull() ?: 443 else 443
                            if (!host.equals("api.cloudflareclient.com", ignoreCase = true) &&
                                !host.endsWith(".cloudflareclient.com", ignoreCase = true) &&
                                !host.endsWith(".cloudflare.com", ignoreCase = true)
                            ) {
                                client.getOutputStream().write("HTTP/1.1 403 Forbidden\r\n\r\n".toByteArray())
                                return@launch
                            }
                            val targetAddr = runCatching { InetAddress.getByName(host) }.getOrNull()
                                ?: InetAddress.getByName(DEFAULT_REG_API_IP)
                            val out = Socket()
                            protectTcpSocket(out)
                            out.tcpNoDelay = true
                            out.connect(InetSocketAddress(targetAddr, port), 10_000)
                            remote = out
                            client.soTimeout = 0
                            out.soTimeout = 0
                            val outs = client.getOutputStream()
                            outs.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
                            outs.flush()
                            val upJob = launch { pipeBytes(client, out, AtomicLong(0L)) }
                            pipeBytes(out, client, AtomicLong(0L))
                            upJob.join()
                        } catch (_: Exception) {
                            runCatching {
                                client.getOutputStream().write("HTTP/1.1 502 Bad Gateway\r\n\r\n".toByteArray())
                            }
                        } finally {
                            runCatching { client.close() }
                            runCatching { remote?.close() }
                        }
                    }
                }
            }
            srv
        }.getOrNull()
    }

    private fun tryStartAttempt(
        binary: File,
        runtimeFile: File,
        targetEndpointIp: String,
        useHttp2: Boolean,
        mtu: Int,
        connectTimeoutMs: Long,
    ): Boolean {
        return try {
            val socksPort = allocateFreeLoopbackTcpPort()
            val relayPort = if (useHttp2) {
                startProtectedTcpRelay(targetEndpointIp, WARP_PORT)
            } else {
                startProtectedUdpRelay(targetEndpointIp, WARP_PORT)
            }
            localSocksPort = socksPort

            val args = buildSocksCommandArgs(
                binaryPath = binary.absolutePath,
                runtimeConfigPath = runtimeFile.absolutePath,
                socksPort = socksPort,
                relayPort = relayPort,
                useHttp2 = useHttp2,
                mtu = mtu,
            )
            val pb = ProcessBuilder(args).redirectErrorStream(true)
            configureGoAndroidEnvironment(pb, runtimeFile.parentFile)
            val proc = pb.start()
            process = proc

            val connected = AtomicBoolean(false)
            val socksReady = AtomicBoolean(false)
            val pqLogged = AtomicBoolean(false)
            val recentLines = ArrayDeque<String>()

            scope.launch {
                runCatching {
                    BufferedReader(InputStreamReader(proc.inputStream)).useLines { lines ->
                        lines.forEach { line ->
                            synchronized(recentLines) {
                                if (recentLines.size >= 6) recentLines.removeFirst()
                                recentLines.addLast(line.take(180))
                            }
                            if (line.contains("SOCKS proxy listening", ignoreCase = true)) {
                                socksReady.set(true)
                            }
                            if (line.contains("Connected to MASQUE server", ignoreCase = true)) {
                                connected.set(true)
                            }
                            if (line.contains("X25519MLKEM768", ignoreCase = true) && pqLogged.compareAndSet(false, true)) {
                                onLog("WARP", "Post-quantum hybrid TLS active (X25519MLKEM768)", false)
                            }
                            if (line.contains("Failed", ignoreCase = true) || line.contains("error", ignoreCase = true)) {
                                if (!line.contains("no recent network activity", ignoreCase = true)) {
                                    onLog("WARP", line.take(180), !connected.get())
                                }
                            }
                        }
                    }
                }
                if (running.get() && !intentionalStop.get() && connected.get() && process === proc) {
                    val code = runCatching { proc.exitValue() }.getOrDefault(-1)
                    val lastErr = synchronized(recentLines) { recentLines.lastOrNull().orEmpty() }
                    val detail = if (lastErr.isNotBlank()) " — $lastErr" else ""
                    onDisconnected("usque exited unexpectedly (code=$code)$detail")
                }
            }

            val deadline = System.currentTimeMillis() + connectTimeoutMs
            while (System.currentTimeMillis() < deadline && running.get() && !intentionalStop.get()) {
                if (!ByeDpiBridge.isProcessAlive(proc)) {
                    val tail = synchronized(recentLines) { recentLines.joinToString(" | ") }
                    val code = runCatching { proc.exitValue() }.getOrDefault(-1)
                    onLog("WARP", "usque exited early (code=$code)${if (tail.isNotBlank()) ": $tail" else ""}", true)
                    return false
                }
                if (connected.get() && socksReady.get()) {
                    return true
                }
                Thread.sleep(60L)
            }
            if (running.get() && !intentionalStop.get()) {
                val tail = synchronized(recentLines) { recentLines.lastOrNull().orEmpty() }
                if (tail.isNotBlank()) {
                    onLog("WARP", "Attempt timed out — last log: $tail", false)
                }
            }
            false
        } catch (e: Exception) {
            onLog("WARP", "Attempt start error: ${e.message}", true)
            false
        }
    }

    private fun startProtectedUdpRelay(targetIp: String, targetPort: Int): Int {
        val remoteAddr = InetAddress.getByName(targetIp)
        val loopSock = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply {
            receiveBufferSize = UDP_BUF_BYTES
            sendBufferSize = UDP_BUF_BYTES
        }
        loopUdpSocket = loopSock

        val outSock = DatagramSocket().apply {
            receiveBufferSize = UDP_BUF_BYTES
            sendBufferSize = UDP_BUF_BYTES
            runCatching { trafficClass = ImadSocketTuner.DSCP_CS0 }
        }
        if (!protectUdpSocket(outSock)) {
            outSock.close()
            loopSock.close()
            throw IllegalStateException("Failed to protect WARP UDP socket from VPN loop")
        }
        outSock.connect(remoteAddr, targetPort)
        remoteUdpSocket = outSock

        // Local usque -> Protected UDP -> Cloudflare WARP endpoint
        scope.launch {
            val buf = ByteArray(2048)
            val pkt = DatagramPacket(buf, buf.size)
            while (running.get() && isActive && loopUdpSocket === loopSock) {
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
        // Cloudflare WARP endpoint -> Protected UDP -> Local usque
        scope.launch {
            val buf = ByteArray(2048)
            val pkt = DatagramPacket(buf, buf.size)
            while (running.get() && isActive && remoteUdpSocket === outSock) {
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
        return loopSock.localPort
    }

    private fun startProtectedTcpRelay(targetIp: String, targetPort: Int): Int {
        val srv = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        relayServerSocket = srv
        val relayPort = srv.localPort

        scope.launch {
            while (running.get() && isActive && relayServerSocket === srv) {
                val client = try {
                    srv.accept()
                } catch (_: Exception) {
                    break
                }
                scope.launch {
                    var remote: Socket? = null
                    try {
                        client.tcpNoDelay = true
                        val out = Socket()
                        if (!protectTcpSocket(out)) {
                            out.close()
                            client.close()
                            return@launch
                        }
                        out.tcpNoDelay = true
                        out.keepAlive = true
                        out.receiveBufferSize = TCP_BUF_BYTES
                        out.sendBufferSize = TCP_BUF_BYTES
                        runCatching { out.trafficClass = ImadSocketTuner.DSCP_CS0 }
                        out.connect(InetSocketAddress(targetIp, targetPort), 10_000)
                        remote = out
                        activeRelaySockets.add(client)
                        activeRelaySockets.add(out)

                        val upJob = launch { pipeBytes(client, out, pendingTxBytes) }
                        pipeBytes(out, client, pendingRxBytes)
                        upJob.join()
                    } catch (_: Exception) {
                        // Closed or timed out
                    } finally {
                        activeRelaySockets.remove(client)
                        runCatching { client.close() }
                        if (remote != null) {
                            activeRelaySockets.remove(remote)
                            runCatching { remote.close() }
                        }
                    }
                }
            }
        }
        return relayPort
    }

    private fun pipeBytes(src: Socket, dst: Socket, counter: AtomicLong) {
        val buf = ByteArray(32 * 1024)
        try {
            val ins = src.getInputStream()
            val outs = dst.getOutputStream()
            while (running.get()) {
                val n = ins.read(buf)
                if (n <= 0) break
                outs.write(buf, 0, n)
                outs.flush()
                counter.addAndGet(n.toLong())
            }
        } catch (_: Exception) {
            // Stream ended
        } finally {
            runCatching { dst.shutdownOutput() }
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

    private fun cleanupAttemptSocketsAndProcess() {
        localSocksPort = 0
        lastClientLoopAddr = null
        val p = process
        process = null
        runCatching { p?.destroy() }
        runCatching { if (p != null) ByeDpiBridge.destroyProcessForcibly(p) }
        val lu = loopUdpSocket
        loopUdpSocket = null
        runCatching { lu?.close() }
        val ru = remoteUdpSocket
        remoteUdpSocket = null
        runCatching { ru?.close() }
        val rs = relayServerSocket
        relayServerSocket = null
        runCatching { rs?.close() }
        activeRelaySockets.forEach { runCatching { it.close() } }
        activeRelaySockets.clear()
    }

    fun stop() {
        intentionalStop.set(true)
        if (!running.compareAndSet(true, false)) {
            cleanupAttemptSocketsAndProcess()
            return
        }
        flushJob?.cancel()
        flushJob = null
        val tx = pendingTxBytes.getAndSet(0L)
        val rx = pendingRxBytes.getAndSet(0L)
        if (tx > 0L || rx > 0L) {
            onBytesTransferred(tx, rx)
        }
        cleanupAttemptSocketsAndProcess()
        scope.cancel()
    }

    companion object {
        private const val CONFIG_DIR_NAME = "usque"
        private const val CONFIG_FILE_NAME = "usque_config.json"
        private const val RUNTIME_CONFIG_FILE_NAME = "usque_runtime.json"
        private const val CA_BUNDLE_FILE_NAME = "android_cacerts.pem"
        private const val CA_BUNDLE_STAMP_NAME = "android_cacerts.stamp"
        private const val DEFAULT_WARP_ENDPOINT = "162.159.198.2"
        private const val DEFAULT_REG_API_IP = "162.159.192.1"
        private const val WARP_PORT = 443
        private const val UDP_BUF_BYTES = 2 * 1024 * 1024
        private const val TCP_BUF_BYTES = 512 * 1024
        private const val REGISTER_TIMEOUT_MS = 25_000L
        private const val H3_CONNECT_TIMEOUT_MS = 9_000L
        private const val H2_CONNECT_TIMEOUT_MS = 14_000L

        fun stripEndpointPort(raw: String): String {
            val s = raw.trim()
            if (s.isEmpty() || s.startsWith("[")) return s
            val colon = s.indexOf(':')
            return if (colon > 0 && s.indexOf(':', colon + 1) == -1) s.substring(0, colon) else s
        }

        fun findBinary(context: Context): File? {
            val nativeDir = context.applicationInfo.nativeLibraryDir ?: return null
            val bin = File(nativeDir, "libusque.so")
            return if (bin.exists() && bin.canExecute()) bin else null
        }

        fun isAvailable(context: Context): Boolean = findBinary(context) != null

        fun isValidConfig(file: File): Boolean {
            if (!file.exists() || file.length() < 100L) return false
            return runCatching {
                val json = JSONObject(file.readText())
                json.optString("private_key").isNotBlank() &&
                    json.optString("access_token").isNotBlank() &&
                    json.optString("endpoint_pub_key").isNotBlank()
            }.getOrDefault(false)
        }

        fun clearSavedConfig(context: Context) {
            runCatching {
                val dir = File(context.filesDir, CONFIG_DIR_NAME)
                File(dir, CONFIG_FILE_NAME).delete()
                File(dir, RUNTIME_CONFIG_FILE_NAME).delete()
            }
        }

        fun allocateFreeLoopbackTcpPort(): Int =
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }

        fun buildSocksCommandArgs(
            binaryPath: String,
            runtimeConfigPath: String,
            socksPort: Int,
            relayPort: Int,
            useHttp2: Boolean,
            mtu: Int,
        ): List<String> = buildList {
            add(binaryPath)
            add("socks")
            if (useHttp2) add("--http2")
            add("-c"); add(runtimeConfigPath)
            add("-b"); add("127.0.0.1")
            add("-p"); add(socksPort.toString())
            add("-P"); add(relayPort.toString())
            add("--no-tunnel-ipv6")
            add("-m"); add(mtu.coerceIn(1280, 1400).toString())
            add("-d"); add("1.1.1.1")
            add("-d"); add("1.0.0.1")
            add("--always-reconnect")
        }
    }
}
