package com.example.vpn

import android.content.Context
import com.example.data.ByeDpiStrategy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Local DPI-desynchronization SOCKS5 proxy backed by bundled `hufrea/byedpi` v0.17.3 (`libciadpi.so`).
 *
 * Splits/disorders outbound TLS ClientHello and HTTP Host packets locally so ISP Deep Packet
 * Inspection (DPI) cannot match blocked SNI/domains — 0ms added tunnel latency, preserves direct IP.
 * Works on both `arm64-v8a` and `armeabi-v7a` via static-pie ELF binaries.
 *
 * Routing-loop isolation: when ByeDPI mode is active, `PulseVpnService` calls
 * `builder.addDisallowedApplication(packageName)` so `ciadpi`'s direct outbound sockets go straight
 * to the carrier/Wi-Fi without looping back into `tun0`.
 */
class ByeDpiBridge(
    private val context: Context,
    private val onLog: (tag: String, message: String, isError: Boolean) -> Unit = { _, _, _ -> },
    private val onDisconnected: (reason: String) -> Unit = {},
) {
    private val running = AtomicBoolean(false)
    private val intentionalStop = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var process: Process? = null
    @Volatile var localSocksPort: Int = 0
        private set

    fun start(strategy: ByeDpiStrategy): Int? {
        if (!running.compareAndSet(false, true)) return localSocksPort.takeIf { it > 0 }
        intentionalStop.set(false)

        val binary = findBinary(context)
        if (binary == null) {
            onLog("DPI", "Native libciadpi.so missing for device ABI", true)
            stop()
            return null
        }

        return try {
            val port = allocateFreeLoopbackTcpPort()
            localSocksPort = port
            val args = buildCommandArgs(
                binaryPath = binary.absolutePath,
                listenPort = port,
                strategy = strategy,
            )
            val proc = ProcessBuilder(args).redirectErrorStream(true).start()
            process = proc
            val recentLines = ArrayDeque<String>()

            scope.launch {
                runCatching {
                    BufferedReader(InputStreamReader(proc.inputStream)).useLines { lines ->
                        lines.forEach { line ->
                            synchronized(recentLines) {
                                if (recentLines.size >= 6) recentLines.removeFirst()
                                recentLines.addLast(line.take(180))
                            }
                            if (line.contains("error", ignoreCase = true) || line.contains("fail", ignoreCase = true) || line.contains("invalid", ignoreCase = true)) {
                                onLog("DPI", line.take(180), true)
                            }
                        }
                    }
                }
                if (running.get() && !intentionalStop.get() && process === proc) {
                    val code = runCatching { proc.exitValue() }.getOrDefault(-1)
                    val tail = synchronized(recentLines) { recentLines.lastOrNull().orEmpty() }
                    val detail = if (tail.isNotBlank()) " — $tail" else ""
                    onDisconnected("ciadpi exited unexpectedly (code=$code)$detail")
                }
            }

            // Wait up to 2.0s for ciadpi to bind 127.0.0.1:<port>
            val deadline = System.currentTimeMillis() + 2_000L
            var listening = false
            while (System.currentTimeMillis() < deadline && running.get()) {
                if (!isProcessAlive(proc)) {
                    val tail = synchronized(recentLines) { recentLines.joinToString(" | ") }
                    val code = runCatching { proc.exitValue() }.getOrDefault(-1)
                    throw IllegalStateException("libciadpi.so exited early (code=$code)${if (tail.isNotBlank()) ": $tail" else ""}")
                }
                listening = runCatching {
                    Socket().use { s ->
                        s.connect(InetSocketAddress("127.0.0.1", port), 150)
                        true
                    }
                }.getOrDefault(false)
                if (listening) break
                Thread.sleep(40L)
            }
            if (!listening || !isProcessAlive(proc)) {
                val tail = synchronized(recentLines) { recentLines.joinToString(" | ") }
                throw IllegalStateException("libciadpi.so failed to listen on 127.0.0.1:$port${if (tail.isNotBlank()) ": $tail" else ""}")
            }

            onLog(
                "DPI",
                "ByeDPI active on 127.0.0.1:$port (${strategy.displayName}: ${strategy.flags.joinToString(" ")}) • 0ms direct path",
                false,
            )
            port
        } catch (e: Exception) {
            onLog("DPI", "ByeDPI start failed: ${e.message}", true)
            stop()
            null
        }
    }

    fun stop() {
        intentionalStop.set(true)
        if (!running.compareAndSet(true, false)) return
        localSocksPort = 0
        val p = process
        process = null
        runCatching { p?.destroy() }
        runCatching { if (p != null) destroyProcessForcibly(p) }
        scope.cancel()
    }

    companion object {
        internal fun isProcessAlive(proc: Process): Boolean = try {
            proc.exitValue()
            false
        } catch (_: IllegalThreadStateException) {
            true
        }

        internal fun destroyProcessForcibly(proc: Process) {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                proc.destroyForcibly()
            } else {
                proc.destroy()
            }
        }
        fun findBinary(context: Context): File? {
            val nativeDir = context.applicationInfo.nativeLibraryDir ?: return null
            val bin = File(nativeDir, "libciadpi.so")
            return if (bin.exists() && bin.canExecute()) bin else null
        }

        fun isAvailable(context: Context): Boolean = findBinary(context) != null

        fun allocateFreeLoopbackTcpPort(): Int =
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }

        fun buildCommandArgs(
            binaryPath: String,
            listenPort: Int,
            strategy: ByeDpiStrategy,
        ): List<String> = buildList {
            add(binaryPath)
            add("-i"); add("127.0.0.1")
            add("-p"); add(listenPort.toString())
            add("-c"); add("512")
            add("-b"); add("32768")
            add("-U")
            addAll(strategy.flags)
        }
    }
}
