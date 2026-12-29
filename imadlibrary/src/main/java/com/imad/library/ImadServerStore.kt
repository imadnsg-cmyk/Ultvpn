package com.imad.library

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket

object ImadProtocolConfig {
    const val CLIENT_VERSION = "453"
    const val SPONSOR_ID = "1BC527D3D09985CF"
    const val PROPAGATION_CHANNEL_ID = "92AACC5BABE0944C"
    const val ASSET_SERVERS_FILE = "imad_servers.json"
}

data class ImadServerEntry(
    val id: String,
    val ip: String,
    val region: String,
    val sshPort: Int,
    val sshUsername: String,
    val sshPassword: String,
    val sshHostKey: String,
    val sshOpen: Boolean = true,
    val online: Boolean = true,
    val latencyMs: Int = -1,
    val sshBanner: String = "",
    val entryIndex: Int = 0,
    val probed: Boolean = false,
)

/**
 * Standalone loader and latency prober for Imadlibrary's bundled servers (`imad_servers.json`).
 * Uses a zero-dependency pure-Kotlin JSON reader so it works identically on Android and JVM tests.
 */
object ImadServerStore {

    fun loadFromAssets(context: Context): List<ImadServerEntry> {
        val jsonText = context.assets.open(ImadProtocolConfig.ASSET_SERVERS_FILE)
            .bufferedReader()
            .use { it.readText() }
        return parseServersJson(jsonText)
    }

    fun parseServersJson(jsonText: String): List<ImadServerEntry> {
        val arr = PureJsonParser(jsonText).parseArray() ?: return emptyList()
        val result = ArrayList<ImadServerEntry>(arr.size)
        for (i in arr.indices) {
            @Suppress("UNCHECKED_CAST")
            val obj = arr[i] as? Map<String, Any?> ?: continue
            val ip = obj["ip"] as? String ?: continue
            val port = (obj["sshPort"] as? Number)?.toInt() ?: 22
            val user = obj["sshUsername"] as? String ?: ""
            val pass = obj["sshPassword"] as? String ?: ""
            if (ip.isBlank() || port <= 0 || user.isBlank() || pass.isBlank() || user.contains("b'")) {
                continue
            }
            result.add(
                ImadServerEntry(
                    id = (obj["id"] as? String).orEmpty().ifBlank { "imad_${i + 1}" },
                    ip = ip,
                    region = (obj["region"] as? String).orEmpty().ifBlank { "UN" },
                    sshPort = port,
                    sshUsername = user,
                    sshPassword = pass,
                    sshHostKey = obj["sshHostKey"] as? String ?: "",
                    sshOpen = obj["sshOpen"] as? Boolean ?: true,
                    online = obj["initialOnline"] as? Boolean ?: true,
                    latencyMs = (obj["initialLatencyMs"] as? Number)?.toInt() ?: -1,
                    sshBanner = obj["sshBanner"] as? String ?: "",
                    entryIndex = (obj["entryIndex"] as? Number)?.toInt() ?: i,
                    probed = false,
                ),
            )
        }
        return result
    }

    /**
     * Standalone 2-sample jitter-aware TCP:22 race across regional scouts and lowest-RTT nodes.
     */
    suspend fun probeFastestServers(
        servers: List<ImadServerEntry>,
        regionFilter: String = "",
        maxCandidates: Int = 72,
        timeoutMs: Int = 450,
    ): List<ImadServerEntry> = withContext(Dispatchers.IO) {
        val filtered = servers.filter { node ->
            node.sshPort > 0 &&
                (regionFilter.isBlank() || node.region.equals(regionFilter, ignoreCase = true))
        }.ifEmpty { servers }

        val candidates: List<ImadServerEntry> = if (regionFilter.isBlank()) {
            val picked = LinkedHashSet<ImadServerEntry>()
            for ((_, group) in filtered.groupBy { it.region }) {
                val best = group.sortedWith(
                    compareByDescending<ImadServerEntry> { it.online }
                        .thenBy { if (it.latencyMs > 0) it.latencyMs else Int.MAX_VALUE },
                ).firstOrNull()
                if (best != null && picked.add(best) && picked.size >= maxCandidates) break
            }
            if (picked.size < maxCandidates) {
                val rest = filtered.sortedWith(
                    compareByDescending<ImadServerEntry> { it.online }
                        .thenBy { if (it.latencyMs > 0) it.latencyMs else Int.MAX_VALUE },
                )
                for (n in rest) {
                    if (picked.add(n) && picked.size >= maxCandidates) break
                }
            }
            picked.toList()
        } else {
            filtered.sortedWith(
                compareByDescending<ImadServerEntry> { it.online }
                    .thenBy { if (it.latencyMs > 0) it.latencyMs else Int.MAX_VALUE },
            ).take(maxCandidates)
        }

        if (candidates.isEmpty()) return@withContext emptyList()

        val sem = Semaphore(20)
        val firstPass = coroutineScope {
            candidates.map { node ->
                async(Dispatchers.IO) {
                    sem.withPermit {
                        val ms = tcpPing(node.ip, node.sshPort, timeoutMs)
                        if (ms > 0) {
                            node.copy(sshOpen = true, online = true, latencyMs = ms, probed = true)
                        } else {
                            node.copy(online = false, latencyMs = -1, probed = true)
                        }
                    }
                }
            }.awaitAll()
        }

        val finalists = firstPass.filter { it.online && it.latencyMs > 0 }.sortedBy { it.latencyMs }.take(16)
        val map = HashMap<String, ImadServerEntry>(firstPass.size)
        firstPass.forEach { map[it.ip] = it }

        if (finalists.isNotEmpty()) {
            val stabilized = coroutineScope {
                finalists.map { node ->
                    async(Dispatchers.IO) {
                        val samples = mutableListOf(node.latencyMs)
                        repeat(2) {
                            val msNext = tcpPing(node.ip, node.sshPort, timeoutMs)
                            if (msNext > 0) samples.add(msNext)
                        }
                        if (samples.size >= 2) {
                            val sorted = samples.sorted()
                            val median = sorted[sorted.size / 2]
                            val spreadPenalty = (sorted.last() - sorted.first()) / 2
                            val missPenalty = (3 - samples.size) * 40
                            node.copy(online = true, latencyMs = median + spreadPenalty + missPenalty, probed = true)
                        } else {
                            node.copy(online = true, latencyMs = node.latencyMs + 120, probed = true)
                        }
                    }
                }.awaitAll()
            }
            stabilized.forEach { map[it.ip] = it }
        }

        servers.map { map[it.ip] ?: it }.sortedWith(
            compareBy<ImadServerEntry>(
                { if (it.probed && it.online) 0 else 1 },
                { if (it.online) 0 else 1 },
                { if (it.latencyMs > 0) it.latencyMs else Int.MAX_VALUE },
            ),
        )
    }

    fun tcpPing(ip: String, port: Int, timeoutMs: Int, readBanner: Boolean = false): Pair<Int, String> {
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
                ms to banner
            }
        } catch (_: Exception) {
            -1 to ""
        }
    }

    private fun tcpPing(ip: String, port: Int, timeoutMs: Int): Int = tcpPing(ip, port, timeoutMs, false).first

    private class PureJsonParser(private val src: String) {
        private var pos = 0

        fun parseArray(): List<Any?>? {
            skipWs()
            if (pos >= src.length || src[pos] != '[') return null
            pos++
            val list = ArrayList<Any?>()
            skipWs()
            if (pos < src.length && src[pos] == ']') {
                pos++
                return list
            }
            while (pos < src.length) {
                list.add(parseValue())
                skipWs()
                if (pos < src.length && src[pos] == ',') {
                    pos++
                } else {
                    break
                }
            }
            skipWs()
            if (pos < src.length && src[pos] == ']') pos++
            return list
        }

        private fun parseObject(): Map<String, Any?> {
            pos++ // skip '{'
            val map = LinkedHashMap<String, Any?>()
            skipWs()
            if (pos < src.length && src[pos] == '}') {
                pos++
                return map
            }
            while (pos < src.length) {
                skipWs()
                val key = parseString()
                skipWs()
                if (pos < src.length && src[pos] == ':') pos++
                skipWs()
                val value = parseValue()
                map[key] = value
                skipWs()
                if (pos < src.length && src[pos] == ',') {
                    pos++
                } else {
                    break
                }
            }
            skipWs()
            if (pos < src.length && src[pos] == '}') pos++
            return map
        }

        private fun parseValue(): Any? {
            skipWs()
            if (pos >= src.length) return null
            return when (val ch = src[pos]) {
                '"' -> parseString()
                '{' -> parseObject()
                '[' -> parseArray()
                't' -> { pos += 4; true }
                'f' -> { pos += 5; false }
                'n' -> { pos += 4; null }
                else -> if (ch == '-' || ch in '0'..'9') parseNumber() else null
            }
        }

        private fun parseString(): String {
            if (pos < src.length && src[pos] == '"') pos++
            val sb = StringBuilder()
            while (pos < src.length) {
                val c = src[pos++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> if (pos < src.length) {
                        val esc = src[pos++]
                        when (esc) {
                            '"', '\\', '/' -> sb.append(esc)
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> if (pos + 4 <= src.length) {
                                val hex = src.substring(pos, pos + 4)
                                sb.append(hex.toInt(16).toChar())
                                pos += 4
                            }
                            else -> sb.append(esc)
                        }
                    }
                    else -> sb.append(c)
                }
            }
            return sb.toString()
        }

        private fun parseNumber(): Number {
            val start = pos
            if (pos < src.length && src[pos] == '-') pos++
            while (pos < src.length && src[pos] in '0'..'9') pos++
            var isFloat = false
            if (pos < src.length && src[pos] == '.') {
                isFloat = true
                pos++
                while (pos < src.length && src[pos] in '0'..'9') pos++
            }
            val token = src.substring(start, pos)
            return if (isFloat) token.toDoubleOrNull() ?: 0.0 else token.toLongOrNull() ?: 0L
        }

        private fun skipWs() {
            while (pos < src.length && src[pos].isWhitespace()) pos++
        }
    }
}
