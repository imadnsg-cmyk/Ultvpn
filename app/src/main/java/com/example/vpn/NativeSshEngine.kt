package com.example.vpn

import android.content.Context
import android.util.Base64
import com.example.data.PsiphonConstants
import com.example.data.ServerNode
import com.example.data.VpnSettings
import com.jcraft.jsch.ChannelDirectTCPIP
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.PsiphonJschHandshake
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
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Pure-Java JSch SSH engine that connects directly to clean server entries on TCP port 22
 * using the Psiphon SSH password JSON + RFC 4254 "psiphon-handshake" global request,
 * completely bypassing ca.psiphon:psiphontunnel and libgojni.so.
 *
 * Exposes both:
 *  - a localhost HTTP/HTTPS CONNECT proxy (fast-path: bypasses TUN TCP/IP + SOCKS5 loopback), and
 *  - a localhost SOCKS5 proxy (fallback for TunToSocksBridge non-HTTP / DNS traffic).
 */
class NativeSshEngine(
    private val context: Context,
    private val protectSocket: (Socket) -> Boolean,
    private val enableHttpProxy: Boolean,
    private val onSocksPortReady: (Int) -> Unit,
    private val onHttpPortReady: (Int) -> Unit,
    private val onConnectedNode: (ServerNode, Long) -> Unit,
    private val onBytesTransferred: (sent: Long, received: Long) -> Unit,
    private val onLog: (tag: String, message: String, isError: Boolean) -> Unit,
    private val onDisconnected: (reason: String) -> Unit,
) {
    data class SshServerCreds(
        val ip: String,
        val port: Int,
        val region: String,
        val username: String,
        val password: String,
        val hostKeyBase64: String,
    )

    private val running = AtomicBoolean(false)
    private val activeChannels = AtomicInteger(0)
    private val firstChannelLogged = AtomicBoolean(false)
    private val pendingSentBytes = AtomicLong(0L)
    private val pendingRecvBytes = AtomicLong(0L)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val relayExecutor = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "PulseJschRelay").apply { isDaemon = true }
    }

    private var socksServerSocket: ServerSocket? = null
    private var httpServerSocket: ServerSocket? = null

    @Volatile
    private var session: Session? = null

    @Volatile
    var listeningPort: Int = 0
        private set

    @Volatile
    var listeningHttpPort: Int = 0
        private set

    fun start(candidates: List<ServerNode>, settings: VpnSettings) {
        if (!running.compareAndSet(false, true)) return
        scope.launch {
            try {
                val credsMap = loadCleanCredsByIp()
                val orderedCreds = buildOrderedCreds(candidates, credsMap, settings)
                if (orderedCreds.isEmpty()) {
                    throw IllegalStateException("No clean SSH port-22 server entries available for JSch")
                }

                var connectedSession: Session? = null
                var connectedNode: ServerNode? = null
                var connectedCreds: SshServerCreds? = null
                var handshakeMs = 0L
                val errors = mutableListOf<String>()

                for ((node, creds) in orderedCreds.take(8)) {
                    if (!running.get()) return@launch
                    val t0 = System.nanoTime()
                    try {
                        onLog("JSCH", "Dialing ${creds.region} ${creds.ip}:${creds.port} (probe=${node.latencyMs}ms)...", false)
                        val s = openAndHandshake(creds)
                        handshakeMs = (System.nanoTime() - t0) / 1_000_000L
                        connectedSession = s
                        connectedNode = node
                        connectedCreds = creds
                        break
                    } catch (e: Exception) {
                        val msg = e.message ?: e.javaClass.simpleName
                        errors.add("${creds.region}/${creds.ip}: $msg")
                        onLog("JSCH", "Skip ${creds.region} ${creds.ip}: $msg", false)
                    }
                }

                val liveSession = connectedSession
                    ?: throw IllegalStateException("JSch failed on all candidates: ${errors.take(3).joinToString("; ")}")
                val liveNode = connectedNode ?: return@launch
                val liveCreds = connectedCreds ?: return@launch

                session = liveSession
                firstChannelLogged.set(false)

                val socksSs = ServerSocket(0, 128, InetAddress.getByName("127.0.0.1"))
                socksServerSocket = socksSs
                listeningPort = socksSs.localPort

                val httpSs = if (enableHttpProxy) {
                    ServerSocket(0, 128, InetAddress.getByName("127.0.0.1")).also {
                        httpServerSocket = it
                        listeningHttpPort = it.localPort
                    }
                } else null

                val banner = runCatching { liveSession.serverVersion }.getOrDefault("SSH-2.0")
                val fastPathLabel = if (httpSs != null) "HTTP :${httpSs.localPort}" else "SOCKS-only"
                onLog(
                    "JSCH",
                    "Connected ${liveCreds.region} ${liveCreds.ip}:${liveCreds.port} in ${handshakeMs}ms • $banner • 2MB win • $fastPathLabel",
                    false,
                )
                onConnectedNode(liveNode, handshakeMs)
                // Publish HTTP port BEFORE SOCKS port so establishVpnInterfaceIfReady sees it immediately
                if (httpSs != null) {
                    onHttpPortReady(httpSs.localPort)
                }
                onSocksPortReady(listeningPort)

                startMetricsFlusher()
                if (httpSs != null) {
                    relayExecutor.execute { acceptLoop(httpSs, isHttp = true) }
                }
                relayExecutor.execute { acceptLoop(socksSs, isHttp = false) }
            } catch (e: Exception) {
                if (running.getAndSet(false)) {
                    onDisconnected(e.message ?: "JSch start failed")
                }
            }
        }
    }

    fun stop() {
        running.set(false)
        flushPendingBytes()
        runCatching { socksServerSocket?.close() }
        socksServerSocket = null
        listeningPort = 0
        runCatching { httpServerSocket?.close() }
        httpServerSocket = null
        listeningHttpPort = 0
        runCatching { session?.disconnect() }
        session = null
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

    private fun openAndHandshake(creds: SshServerCreds): Session {
        val jsch = JSch()
        val s = jsch.getSession(creds.username, creds.ip, creds.port)

        val expectedHostKeyBytes = runCatching {
            if (creds.hostKeyBase64.isNotBlank()) Base64.decode(creds.hostKeyBase64, Base64.DEFAULT) else null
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
                sock.receiveBufferSize = SSH_SOCKET_BUF_BYTES
                sock.sendBufferSize = SSH_SOCKET_BUF_BYTES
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
            put("SshPassword", creds.password)
            put("SponsorID", PsiphonConstants.SPONSOR_ID)
        }.toString()
        s.setPassword(pwJson)

        s.connect(CONNECT_TIMEOUT_MS)

        val hsJson = JSONObject().apply {
            put("propagation_channel_id", PsiphonConstants.PROPAGATION_CHANNEL_ID)
            put("sponsor_id", PsiphonConstants.SPONSOR_ID)
            put("client_version", PsiphonConstants.CLIENT_VERSION)
            put("client_platform", "Android")
            put("relay_protocol", "SSH")
            put("server_entry_region", creds.region)
            put("dial_port_number", creds.port.toString())
        }.toString()

        PsiphonJschHandshake.sendHandshake(s, hsJson)
        // Brief pause for server-side handshake processing before accepting direct-tcpip opens
        Thread.sleep(150L)

        if (!s.isConnected) {
            s.disconnect()
            throw IllegalStateException("Session closed after psiphon-handshake")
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
            onDisconnected("JSch local SOCKS5 listener stopped")
        }
    }

    private fun handleHttpClient(client: Socket) {
        var channel: ChannelDirectTCPIP? = null
        try {
            configureLocalSocket(client)
            val cin = BufferedInputStream(client.getInputStream(), 8192)
            val cout = client.getOutputStream()

            val req = LocalHttpProxyHandler.readRequest(cin) ?: run {
                LocalHttpProxyHandler.writeError(client, 400, "Bad Request")
                return
            }

            val ch = openDirectChannel(req.host, req.port, viaLabel = "HTTP") ?: run {
                LocalHttpProxyHandler.writeError(client, 502, "Bad Gateway")
                return
            }
            channel = ch
            val sshIn = ch.inputStream
            val sshOut = ch.outputStream

            client.soTimeout = 0
            when (req) {
                is LocalHttpProxyHandler.Request.Connect -> {
                    LocalHttpProxyHandler.writeConnectEstablished(cout)
                }
                is LocalHttpProxyHandler.Request.PlainHttp -> {
                    sshOut.write(req.rewrittenHeaderBytes)
                    sshOut.flush()
                    pendingSentBytes.addAndGet(req.rewrittenHeaderBytes.size.toLong())
                }
            }

            relayBidirectional(cin, cout, sshIn, sshOut, ch)
        } catch (_: Exception) {
        } finally {
            closeChannelAndSocket(channel, client)
        }
    }

    private fun handleSocksClient(client: Socket) {
        var channel: ChannelDirectTCPIP? = null
        try {
            configureLocalSocket(client)
            val cin = BufferedInputStream(client.getInputStream(), 4096)
            val cout = client.getOutputStream()

            // SOCKS5 greeting
            val ver = cin.read()
            if (ver != 0x05) return
            val nMethods = cin.read()
            if (nMethods < 0) return
            if (nMethods > 0) readFully(cin, ByteArray(nMethods))
            cout.write(byteArrayOf(0x05, 0x00))
            cout.flush()

            // SOCKS5 request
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

            val ch = openDirectChannel(dstHost, dstPort, viaLabel = "SOCKS5") ?: run {
                cout.write(byteArrayOf(0x05, 0x05, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
                cout.flush()
                return
            }
            channel = ch
            val sshIn = ch.inputStream
            val sshOut = ch.outputStream

            client.soTimeout = 0
            cout.write(byteArrayOf(0x05, 0x00, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
            cout.flush()

            relayBidirectional(cin, cout, sshIn, sshOut, ch)
        } catch (_: Exception) {
        } finally {
            closeChannelAndSocket(channel, client)
        }
    }

    private fun openDirectChannel(dstHost: String, dstPort: Int, viaLabel: String): ChannelDirectTCPIP? {
        val liveSession = session
        if (liveSession == null || !liveSession.isConnected) {
            if (running.getAndSet(false)) {
                onDisconnected("JSch SSH session disconnected")
            }
            return null
        }
        val t0 = System.nanoTime()
        val ch = liveSession.openChannel("direct-tcpip") as ChannelDirectTCPIP
        PsiphonJschHandshake.tuneChannelWindow(ch)
        ch.setHost(dstHost)
        ch.setPort(dstPort)
        ch.connect(CHANNEL_CONNECT_TIMEOUT_MS)
        if (firstChannelLogged.compareAndSet(false, true)) {
            val openMs = (System.nanoTime() - t0) / 1_000_000L
            onLog("JSCH", "First channel open ($viaLabel -> $dstHost:$dstPort) in ${openMs}ms", false)
        }
        return ch
    }

    private fun relayBidirectional(
        cin: InputStream,
        cout: OutputStream,
        sshIn: InputStream,
        sshOut: OutputStream,
        ch: ChannelDirectTCPIP,
    ) {
        activeChannels.incrementAndGet()
        val upFuture = relayExecutor.submit {
            val buf = ByteArray(RELAY_CHUNK_BYTES)
            try {
                while (running.get() && !ch.isClosed) {
                    val n = cin.read(buf)
                    if (n <= 0) break
                    sshOut.write(buf, 0, n)
                    sshOut.flush()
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
        client.receiveBufferSize = LOCAL_SOCKET_BUF_BYTES
        client.sendBufferSize = LOCAL_SOCKET_BUF_BYTES
        client.soTimeout = 10_000
    }

    private fun closeChannelAndSocket(channel: ChannelDirectTCPIP?, client: Socket) {
        if (channel != null) {
            activeChannels.updateAndGet { (it - 1).coerceAtLeast(0) }
            runCatching { channel.disconnect() }
        }
        runCatching { client.close() }
    }

    private fun buildOrderedCreds(
        candidates: List<ServerNode>,
        credsMap: Map<String, SshServerCreds>,
        settings: VpnSettings,
    ): List<Pair<ServerNode, SshServerCreds>> {
        val eligible = candidates.mapNotNull { node ->
            val creds = credsMap[node.ip] ?: return@mapNotNull null
            if (!node.sshOpen || creds.port <= 0) return@mapNotNull null
            if (settings.selectedRegion.isNotBlank() && settings.pinnedServerId.isBlank() &&
                !node.region.equals(settings.selectedRegion, ignoreCase = true)
            ) {
                return@mapNotNull null
            }
            node to creds
        }
        return eligible.sortedWith(
            compareBy<Pair<ServerNode, SshServerCreds>>(
                { if (it.first.probed && it.first.online) 0 else 1 },
                { if (it.first.online) 0 else 1 },
                { if (it.first.latencyMs > 0) it.first.latencyMs else Int.MAX_VALUE },
            ),
        )
    }

    private fun loadCleanCredsByIp(): Map<String, SshServerCreds> {
        val map = HashMap<String, SshServerCreds>(320)
        context.assets.open("psiphon_servers.txt").bufferedReader().useLines { lines ->
            for (rawLine in lines) {
                val trimmed = rawLine.trim()
                if (trimmed.isEmpty()) continue
                val hexPart = trimmed.substringAfterLast(' ')
                if (hexPart.length < 20 || hexPart.length % 2 != 0) continue
                val jsonText = runCatching {
                    val bytes = hexToBytes(hexPart)
                    val s = String(bytes, StandardCharsets.UTF_8)
                    val idx = s.indexOf('{')
                    if (idx >= 0) s.substring(idx) else null
                }.getOrNull() ?: continue

                runCatching {
                    val obj = JSONObject(jsonText)
                    val ip = obj.optString("ipAddress")
                    val port = obj.optInt("sshPort", 0)
                    val user = obj.optString("sshUsername")
                    val pass = obj.optString("sshPassword")
                    val region = obj.optString("region")
                    val hostKey = obj.optString("sshHostKey")
                    if (ip.isNotBlank() && port > 0 && user.isNotBlank() && pass.isNotBlank() && !user.contains("b'")) {
                        map[ip] = SshServerCreds(
                            ip = ip,
                            port = port,
                            region = region,
                            username = user,
                            password = pass,
                            hostKeyBase64 = hostKey,
                        )
                    }
                }
            }
        }
        return map
    }

    private fun readFully(input: InputStream, buf: ByteArray) {
        var offset = 0
        while (offset < buf.size) {
            val n = input.read(buf, offset, buf.size - offset)
            if (n <= 0) throw EOFException("Unexpected EOF in local SOCKS5")
            offset += n
        }
    }

    private fun hexToBytes(hex: String): ByteArray {
        val out = ByteArray(hex.length / 2)
        var i = 0
        while (i < out.size) {
            out[i] = ((hexDigit(hex[i * 2]) shl 4) or hexDigit(hex[i * 2 + 1])).toByte()
            i++
        }
        return out
    }

    private fun hexDigit(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> 0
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
        override fun getKnownHostsRepositoryID(): String = "pulsevpn-pinned"
        override fun getHostKey(): Array<HostKey> = emptyArray()
        override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 5500
        private const val CHANNEL_CONNECT_TIMEOUT_MS = 4500
        private const val RELAY_CHUNK_BYTES = 64 * 1024
        private const val SSH_SOCKET_BUF_BYTES = 2 * 1024 * 1024
        private const val LOCAL_SOCKET_BUF_BYTES = 1024 * 1024
        private const val METRICS_FLUSH_INTERVAL_MS = 400L
        private val HEX_CHARS = "0123456789abcdef".toCharArray()
        private val rng = SecureRandom()
    }
}
