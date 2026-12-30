package com.example.vpn

import com.example.data.SpeedTestDataMode
import com.example.data.SpeedTestPhase
import com.example.data.SpeedTestRecord
import com.example.data.SpeedTestState
import com.example.data.TunnelStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/**
 * Adaptive benchmark engine:
 * - Eco (~4 MB default): 2 parallel DL streams (3 MB max, 3.5s cap) + 2 UL streams (1 MB max, 3.5s cap)
 * - Full (~22 MB optional): 4 parallel DL streams (16 MB max) + 4 UL streams (6 MB max)
 * Tracks exact MB consumed per test and cumulatively per session.
 */
class SpeedTestEngine {
    private val _state = MutableStateFlow(SpeedTestState())
    val state: StateFlow<SpeedTestState> = _state.asStateFlow()

    fun setDataMode(mode: SpeedTestDataMode) {
        _state.update { current ->
            if (current.dataMode == mode) current else current.copy(dataMode = mode)
        }
    }

    suspend fun runSpeedTest(mode: SpeedTestDataMode = _state.value.dataMode) = withContext(Dispatchers.IO) {
        if (_state.value.phase == SpeedTestPhase.PING ||
            _state.value.phase == SpeedTestPhase.DOWNLOAD ||
            _state.value.phase == SpeedTestPhase.UPLOAD
        ) return@withContext

        val metrics = TunnelStateHolder.metrics.value
        val viaVpn = metrics.status == TunnelStatus.CONNECTED || metrics.status == TunnelStatus.RECONNECTING
        val isHevCore = metrics.tunCoreLabel == "C Core"
        val useHttpFastPath = viaVpn && metrics.localHttpPort > 0
        // When native C Core (hev + mapdns Fake-IP) is active without an HTTP proxy (e.g. WARP MASQUE),
        // route normally through tun0 instead of raw SOCKS5 so Fake-IPs (100.64.x.x) are mapped back cleanly.
        val useSocksProxy = viaVpn && !useHttpFastPath && !isHevCore && metrics.localSocksPort > 0
        val isWarpMode = metrics.activeProtocolLabel == "WARP"
        val client = OkHttpClient.Builder()
            .connectionPool(ConnectionPool(8, 30, TimeUnit.SECONDS))
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .writeTimeout(12, TimeUnit.SECONDS)
            .callTimeout((mode.maxPhaseSeconds.toLong() + 10L), TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .apply {
                if (useHttpFastPath) {
                    proxy(
                        java.net.Proxy(
                            java.net.Proxy.Type.HTTP,
                            java.net.InetSocketAddress("127.0.0.1", metrics.localHttpPort),
                        ),
                    )
                } else if (useSocksProxy) {
                    proxy(
                        java.net.Proxy(
                            java.net.Proxy.Type.SOCKS,
                            java.net.InetSocketAddress("127.0.0.1", metrics.localSocksPort),
                        ),
                    )
                }
            }
            .build()

        val testBytes = AtomicLong(0L)
        val baseSessionBytes = _state.value.sessionBytesUsed

        _state.update {
            it.copy(
                phase = SpeedTestPhase.PING,
                progress = 0.05f,
                liveMbps = 0.0,
                pingMs = 0.0,
                jitterMs = 0.0,
                downloadMbps = 0.0,
                uploadMbps = 0.0,
                exitIp = "",
                colo = "",
                viaVpn = viaVpn,
                error = "",
                dataMode = mode,
                bytesUsed = 0L,
                curvePoints = emptyList(),
            )
        }

        try {
            // 1. Ping + Jitter + Exit IP
            val rtts = mutableListOf<Double>()
            var ip = ""
            var colo = ""
            val pingCount = mode.pingProbes
            repeat(pingCount) { attempt ->
                var body = ""
                var ms = 0.0
                var lastErr: java.io.IOException? = null
                for (tryIdx in 0..1) {
                    try {
                        val startNs = System.nanoTime()
                        val req = Request.Builder()
                            .url("https://1.1.1.1/cdn-cgi/trace")
                            .apply { if (tryIdx > 0) header("Connection", "close") }
                            .get()
                            .build()
                        client.newCall(req).execute().use { resp ->
                            if (!resp.isSuccessful) throw IllegalStateException("Trace HTTP ${resp.code}")
                            body = resp.body?.string().orEmpty()
                            ms = (System.nanoTime() - startNs) / 1_000_000.0
                            testBytes.addAndGet((body.length + 512).toLong())
                        }
                        lastErr = null
                        break
                    } catch (e: java.io.IOException) {
                        lastErr = e
                        if (tryIdx == 0) client.connectionPool.evictAll()
                    }
                }
                if (lastErr != null) throw lastErr
                rtts.add(ms)
                if (ip.isBlank() || colo.isBlank()) {
                    body.lineSequence().forEach { line ->
                        if (ip.isBlank() && line.startsWith("ip=")) ip = line.removePrefix("ip=").trim()
                        if (colo.isBlank() && line.startsWith("colo=")) colo = line.removePrefix("colo=").trim()
                    }
                }
                val usedNow = testBytes.get()
                _state.update {
                    it.copy(
                        progress = 0.05f + ((attempt + 1).toFloat() / pingCount) * 0.20f,
                        exitIp = ip,
                        colo = colo,
                        bytesUsed = usedNow,
                        sessionBytesUsed = baseSessionBytes + usedNow,
                    )
                }
            }
            val warmRtts = if (rtts.size > 2) rtts.drop(1) else rtts
            val sortedRtts = warmRtts.sorted()
            val avgPing = if (sortedRtts.isNotEmpty()) sortedRtts[sortedRtts.size / 2] else rtts.average()
            val jitter = if (warmRtts.size > 1) {
                warmRtts.zipWithNext { a, b -> abs(b - a) }.average()
            } else 0.0

            if (viaVpn && ip.isNotBlank()) {
                TunnelStateHolder.updateServerInfo(exitIp = ip)
            }

            _state.update {
                it.copy(
                    phase = SpeedTestPhase.DOWNLOAD,
                    pingMs = avgPing,
                    jitterMs = jitter,
                    progress = 0.25f,
                    exitIp = ip,
                    colo = colo,
                )
            }

            // 2. Parallel download throughput (capped cleanly by byte target & phase duration)
            val dlStreams = mode.dlStreams
            val dlBytesPerStream = mode.dlBytesPerStream
            val dlTotalTarget = dlStreams * dlBytesPerStream
            val dlTotal = AtomicLong(0L)
            val dlStartNs = System.nanoTime()
            val dlLastTickNs = AtomicLong(dlStartNs)

            val dlUrls = if (isWarpMode) {
                listOf(
                    "https://proof.ovh.net/files/10Mb.dat",
                    "https://cachefly.cachefly.net/10mb.test",
                    "https://fsn1-speed.hetzner.com/100MB.bin",
                )
            } else {
                listOf(
                    "https://speed.cloudflare.com/__down?bytes=$dlBytesPerStream",
                    "https://proof.ovh.net/files/10Mb.dat",
                    "https://cachefly.cachefly.net/10mb.test",
                    "https://fsn1-speed.hetzner.com/100MB.bin",
                )
            }
            val lastDlError = java.util.concurrent.atomic.AtomicReference<String>("")

            coroutineScope {
                (0 until dlStreams).map { streamIdx ->
                    async(Dispatchers.IO) {
                        var streamGotBytes = false
                        for (dlUrl in dlUrls) {
                            if (streamGotBytes) break
                            val req = Request.Builder()
                                .url(dlUrl)
                                .header("Cache-Control", "no-cache")
                                .header("Accept-Encoding", "identity")
                                .get()
                                .build()
                            try {
                                client.newCall(req).execute().use { resp ->
                                    if (!resp.isSuccessful) {
                                        lastDlError.compareAndSet("", "HTTP ${resp.code} ($dlUrl)")
                                        return@use
                                    }
                                    val stream = resp.body?.byteStream() ?: return@use
                                    val buf = ByteArray(64 * 1024)
                                    var readForStream = 0L
                                    while (readForStream < dlBytesPerStream) {
                                        val n = stream.read(buf)
                                        if (n < 0) break
                                        streamGotBytes = true
                                        readForStream += n.toLong()
                                        val current = dlTotal.addAndGet(n.toLong())
                                        val usedNow = testBytes.addAndGet(n.toLong())
                                        val nowNs = System.nanoTime()
                                        val totalSec = ((nowNs - dlStartNs) / 1_000_000_000.0).coerceAtLeast(0.05)
                                        if (totalSec > mode.maxPhaseSeconds) break
                                        val prev = dlLastTickNs.get()
                                        if ((nowNs - prev) >= 120_000_000L && dlLastTickNs.compareAndSet(prev, nowNs)) {
                                            val mbps = (current * 8.0) / (totalSec * 1_000_000.0)
                                            val frac = maxOf(
                                                (current.toFloat() / dlTotalTarget.toFloat()),
                                                (totalSec / mode.maxPhaseSeconds).toFloat(),
                                            ).coerceIn(0f, 1f)
                                            _state.update { st ->
                                                st.copy(
                                                    liveMbps = mbps,
                                                    downloadMbps = mbps,
                                                    progress = 0.25f + frac * 0.40f,
                                                    bytesUsed = usedNow,
                                                    sessionBytesUsed = baseSessionBytes + usedNow,
                                                    curvePoints = (st.curvePoints + mbps.toFloat()).takeLast(36),
                                                )
                                            }
                                        }
                                    }
                                }
                            } catch (e: Exception) {
                                lastDlError.compareAndSet("", e.message ?: e.javaClass.simpleName)
                            }
                        }
                    }
                }.awaitAll()
            }
            val finalDlSec = ((System.nanoTime() - dlStartNs) / 1_000_000_000.0).coerceAtLeast(0.05)
            val finalDlBytes = dlTotal.get()
            if (finalDlBytes == 0L) {
                val detail = lastDlError.get().takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
                throw IllegalStateException("Download stream received 0 bytes$detail")
            }
            val finalDlMbps = (finalDlBytes * 8.0) / (finalDlSec * 1_000_000.0)

            _state.update {
                it.copy(
                    phase = SpeedTestPhase.UPLOAD,
                    downloadMbps = finalDlMbps,
                    liveMbps = 0.0,
                    progress = 0.65f,
                    bytesUsed = testBytes.get(),
                    sessionBytesUsed = baseSessionBytes + testBytes.get(),
                )
            }

            // 3. Parallel upload throughput (capped cleanly by byte target & phase duration)
            val upStreams = mode.upStreams
            val upBytesPerStream = mode.upBytesPerStream
            val upTotalTarget = upStreams * upBytesPerStream
            val upTotal = AtomicLong(0L)
            val upStartNs = System.nanoTime()
            val upLastTickNs = AtomicLong(upStartNs)

            coroutineScope {
                (0 until upStreams).map {
                    async(Dispatchers.IO) {
                        val streamWritten = AtomicLong(0L)
                        val body = object : RequestBody() {
                            override fun contentType() = "application/octet-stream".toMediaType()
                            override fun contentLength(): Long = upBytesPerStream
                            override fun writeTo(sink: BufferedSink) {
                                streamWritten.set(0L)
                                val chunk = ByteArray(32 * 1024)
                                var remaining = upBytesPerStream
                                while (remaining > 0L) {
                                    val toWrite = minOf(chunk.size.toLong(), remaining).toInt()
                                    sink.write(chunk, 0, toWrite)
                                    remaining -= toWrite
                                    streamWritten.addAndGet(toWrite.toLong())
                                    val current = upTotal.addAndGet(toWrite.toLong())
                                    val usedNow = testBytes.addAndGet(toWrite.toLong())
                                    val nowNs = System.nanoTime()
                                    val prev = upLastTickNs.get()
                                    if ((nowNs - prev) >= 120_000_000L && upLastTickNs.compareAndSet(prev, nowNs)) {
                                        val sec = ((nowNs - upStartNs) / 1_000_000_000.0).coerceAtLeast(0.05)
                                        val mbps = (current * 8.0) / (sec * 1_000_000.0)
                                        val frac = maxOf(
                                            (current.toFloat() / upTotalTarget.toFloat()),
                                            (sec / mode.maxPhaseSeconds).toFloat(),
                                        ).coerceIn(0f, 1f)
                                        _state.update { st ->
                                            st.copy(
                                                liveMbps = mbps,
                                                uploadMbps = mbps,
                                                progress = 0.65f + frac * 0.30f,
                                                bytesUsed = usedNow,
                                                sessionBytesUsed = baseSessionBytes + usedNow,
                                                curvePoints = (st.curvePoints + mbps.toFloat()).takeLast(36),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        val req = Request.Builder()
                            .url("https://speed.cloudflare.com/__up")
                            .post(body)
                            .build()
                        val ok = runCatching {
                            client.newCall(req).execute().use { resp -> resp.isSuccessful }
                        }.getOrDefault(false)
                        if (!ok) {
                            upTotal.addAndGet(-streamWritten.get())
                        }
                    }
                }.awaitAll()
            }
            val finalUpSec = ((System.nanoTime() - upStartNs) / 1_000_000_000.0).coerceAtLeast(0.05)
            val verifiedUpBytes = upTotal.get().coerceAtLeast(0L)
            val finalUpMbps = (verifiedUpBytes * 8.0) / (finalUpSec * 1_000_000.0)
            val totalUsedBytes = testBytes.get()

            val latestMetrics = TunnelStateHolder.metrics.value
            val record = SpeedTestRecord(
                timestampMs = System.currentTimeMillis(),
                viaVpn = viaVpn,
                regionLabel = if (viaVpn) latestMetrics.activeRegion.ifBlank { "AUTO" } else "DIRECT",
                pingMs = avgPing,
                jitterMs = jitter,
                downloadMbps = finalDlMbps,
                uploadMbps = finalUpMbps,
                exitIp = ip,
                colo = colo,
                bytesUsed = totalUsedBytes,
                dataModeLabel = mode.name.lowercase().replaceFirstChar { it.uppercase() },
            )

            _state.update {
                it.copy(
                    phase = SpeedTestPhase.DONE,
                    progress = 1f,
                    liveMbps = finalDlMbps,
                    pingMs = avgPing,
                    jitterMs = jitter,
                    downloadMbps = finalDlMbps,
                    uploadMbps = finalUpMbps,
                    exitIp = ip,
                    colo = colo,
                    viaVpn = viaVpn,
                    bytesUsed = totalUsedBytes,
                    sessionBytesUsed = baseSessionBytes + totalUsedBytes,
                    history = (listOf(record) + it.history).take(8),
                )
            }
        } catch (e: Exception) {
            val totalUsedBytes = testBytes.get()
            _state.update {
                it.copy(
                    phase = SpeedTestPhase.FAILED,
                    progress = 0f,
                    bytesUsed = totalUsedBytes,
                    sessionBytesUsed = baseSessionBytes + totalUsedBytes,
                    error = e.message ?: "Speed test failed",
                )
            }
        } finally {
            runCatching { client.dispatcher.executorService.shutdown() }
            runCatching { client.connectionPool.evictAll() }
        }
    }
}
