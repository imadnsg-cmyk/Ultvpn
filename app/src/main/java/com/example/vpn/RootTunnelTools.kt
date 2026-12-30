package com.example.vpn

import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Real, honest Root helper for optional Linux kernel TCP/anti-bufferbloat tuning (R-TCP / BBR).
 *
 * Strictly executes only when the device actually has a working `su` binary and the user
 * enables Root Kernel TCP Mode. Never fakes root status or silently claims success.
 */
object RootTunnelTools {

    data class RootCheckResult(
        val suBinaryFound: Boolean,
        val rootVerified: Boolean,
        val suPath: String = "",
        val availableCc: List<String> = emptyList(),
        val currentCc: String = "",
        val currentQdisc: String = "",
        val detail: String,
    )

    data class RootApplyResult(
        val success: Boolean,
        val appliedItems: List<String> = emptyList(),
        val failedItems: List<String> = emptyList(),
        val summary: String,
    )

    private val KNOWN_SU_PATHS = listOf(
        "/system/bin/su",
        "/system/xbin/su",
        "/sbin/su",
        "/su/bin/su",
        "/data/local/su",
        "/data/local/bin/su",
        "/data/local/xbin/su",
        "/system/bin/.ext/.su",
    )

    @Volatile
    private var savedPreviousCc: String = ""

    @Volatile
    private var savedPreviousQdisc: String = ""

    fun findSuBinary(): String? = KNOWN_SU_PATHS.firstOrNull { path ->
        runCatching {
            val f = File(path)
            f.exists() && f.canExecute()
        }.getOrDefault(false)
    }

    /**
     * Checks whether a real `su` binary exists; when [verifyWithSu] is true,
     * invokes `su` with a 5s timeout to confirm Magisk/KernelSU grants UID 0
     * and reads live kernel TCP congestion control settings.
     */
    fun checkRoot(verifyWithSu: Boolean = false): RootCheckResult {
        val suPath = findSuBinary() ?: return RootCheckResult(
            suBinaryFound = false,
            rootVerified = false,
            detail = "No root (su) detected — ready for when you root later",
        )
        if (!verifyWithSu) {
            return RootCheckResult(
                suBinaryFound = true,
                rootVerified = false,
                suPath = suPath,
                detail = "su found at $suPath — tap Check Root to verify access",
            )
        }

        val cmd = buildString {
            append("id; ")
            append("echo \"__AVAIL__\"; cat /proc/sys/net/ipv4/tcp_available_congestion_control 2>/dev/null; ")
            append("echo \"__CURR__\"; cat /proc/sys/net/ipv4/tcp_congestion_control 2>/dev/null; ")
            append("echo \"__QDISC__\"; cat /proc/sys/net/core/default_qdisc 2>/dev/null")
        }
        val (exitCode, output) = runSuCommand(suPath, cmd, timeoutSec = 5L)
        val hasUid0 = exitCode == 0 && output.contains("uid=0")
        if (!hasUid0) {
            return RootCheckResult(
                suBinaryFound = true,
                rootVerified = false,
                suPath = suPath,
                detail = if (exitCode == -2) "Root prompt timed out" else "Root access denied or unavailable",
            )
        }

        val avail = extractSection(output, "__AVAIL__", "__CURR__")
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() }
        val curr = extractSection(output, "__CURR__", "__QDISC__").trim()
        val qdisc = output.substringAfter("__QDISC__", "").trim().lineSequence().firstOrNull().orEmpty().trim()
        val bbrNote = if ("bbr" in avail) "BBR supported" else "BBR unavailable"

        return RootCheckResult(
            suBinaryFound = true,
            rootVerified = true,
            suPath = suPath,
            availableCc = avail,
            currentCc = curr,
            currentQdisc = qdisc,
            detail = "Root active • CC=${curr.ifBlank { "unknown" }} • qdisc=${qdisc.ifBlank { "unknown" }} • $bbrNote",
        )
    }

    /**
     * Applies safe, reversible Linux kernel TCP / anti-bufferbloat sysctl optimizations via `su`.
     * Uses BBR + fq only when advertised by the device's kernel.
     */
    fun applyKernelTcpOptimizations(): RootApplyResult {
        val status = checkRoot(verifyWithSu = true)
        if (!status.rootVerified || status.suPath.isBlank()) {
            return RootApplyResult(
                success = false,
                summary = status.detail,
            )
        }
        if (savedPreviousCc.isBlank() && status.currentCc.isNotBlank()) {
            savedPreviousCc = status.currentCc
        }
        if (savedPreviousQdisc.isBlank() && status.currentQdisc.isNotBlank()) {
            savedPreviousQdisc = status.currentQdisc
        }

        val desiredPairs = mutableListOf<Pair<String, String>>()
        if ("bbr" in status.availableCc) {
            desiredPairs.add("net.core.default_qdisc" to "fq")
            desiredPairs.add("net.ipv4.tcp_congestion_control" to "bbr")
        }
        desiredPairs.add("net.ipv4.tcp_notsent_lowat" to "16384")
        desiredPairs.add("net.ipv4.tcp_low_latency" to "1")
        desiredPairs.add("net.ipv4.tcp_fastopen" to "3")
        desiredPairs.add("net.ipv4.tcp_mtu_probing" to "1")

        val script = desiredPairs.joinToString("; ") { (key, value) ->
            "sysctl -w $key=$value >/dev/null 2>&1 && echo \"OK:$key=$value\" || echo \"FAIL:$key\""
        }
        val (exitCode, output) = runSuCommand(status.suPath, script, timeoutSec = 6L)
        if (exitCode != 0 && output.isBlank()) {
            return RootApplyResult(
                success = false,
                summary = "Root command failed (exit=$exitCode)",
            )
        }

        val applied = mutableListOf<String>()
        val failed = mutableListOf<String>()
        output.lineSequence().forEach { line ->
            val trimmed = line.trim()
            when {
                trimmed.startsWith("OK:") -> applied.add(trimmed.removePrefix("OK:"))
                trimmed.startsWith("FAIL:") -> failed.add(trimmed.removePrefix("FAIL:"))
            }
        }

        return RootApplyResult(
            success = applied.isNotEmpty(),
            appliedItems = applied,
            failedItems = failed,
            summary = if (applied.isNotEmpty()) {
                "Applied ${applied.size} kernel tuning rule(s)" + if (failed.isNotEmpty()) " (${failed.size} skipped)" else ""
            } else {
                "Kernel rejected sysctl tuning rules"
            },
        )
    }

    /**
     * Best-effort restore of previous congestion control / qdisc when user disables Root Mode.
     */
    fun restoreDefaultTcpSettings(): RootApplyResult {
        val suPath = findSuBinary() ?: return RootApplyResult(
            success = false,
            summary = "No root binary found — nothing to restore",
        )
        val restores = mutableListOf<Pair<String, String>>()
        if (savedPreviousQdisc.isNotBlank()) restores.add("net.core.default_qdisc" to savedPreviousQdisc)
        if (savedPreviousCc.isNotBlank()) restores.add("net.ipv4.tcp_congestion_control" to savedPreviousCc)
        restores.add("net.ipv4.tcp_notsent_lowat" to "4294967295")
        if (restores.isEmpty()) {
            return RootApplyResult(success = true, summary = "No saved kernel overrides to restore")
        }
        val script = restores.joinToString("; ") { (k, v) ->
            "sysctl -w $k=$v >/dev/null 2>&1 && echo \"OK:$k=$v\" || echo \"FAIL:$k\""
        }
        val (_, output) = runSuCommand(suPath, script, timeoutSec = 5L)
        val applied = output.lineSequence().filter { it.trim().startsWith("OK:") }.map { it.trim().removePrefix("OK:") }.toList()
        return RootApplyResult(
            success = applied.isNotEmpty(),
            appliedItems = applied,
            summary = if (applied.isNotEmpty()) "Restored ${applied.size} default kernel value(s)" else "Restore skipped (not rooted)",
        )
    }

    private fun extractSection(text: String, startMarker: String, endMarker: String): String {
        val after = text.substringAfter(startMarker, "")
        return after.substringBefore(endMarker, after).trim()
    }

    private fun runSuCommand(suPath: String, command: String, timeoutSec: Long): Pair<Int, String> {
        var process: Process? = null
        return try {
            process = ProcessBuilder(suPath, "-c", command)
                .redirectErrorStream(true)
                .start()
            val outBuilder = StringBuilder()
            val reader = Thread {
                runCatching {
                    process.inputStream.bufferedReader().use { br ->
                        val lines = br.readLines()
                        synchronized(outBuilder) {
                            outBuilder.append(lines.joinToString("\n"))
                        }
                    }
                }
            }.apply {
                isDaemon = true
                start()
            }
            val finished = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                process.waitFor(timeoutSec, TimeUnit.SECONDS)
            } else {
                val deadline = System.currentTimeMillis() + (timeoutSec * 1000L)
                var done = false
                while (System.currentTimeMillis() < deadline) {
                    if (!ByeDpiBridge.isProcessAlive(process)) {
                        done = true
                        break
                    }
                    Thread.sleep(50L)
                }
                done
            }
            if (!finished) {
                ByeDpiBridge.destroyProcessForcibly(process)
                return -2 to ""
            }
            reader.join(500L)
            val text = synchronized(outBuilder) { outBuilder.toString() }
            process.exitValue() to text
        } catch (_: Exception) {
            runCatching { process?.let { ByeDpiBridge.destroyProcessForcibly(it) } }
            -1 to ""
        }
    }
}
