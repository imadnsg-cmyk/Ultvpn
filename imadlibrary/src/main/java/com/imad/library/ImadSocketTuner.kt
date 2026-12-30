package com.imad.library

import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import java.net.Socket
import java.util.concurrent.atomic.AtomicLong

/**
 * Client-side Linux/Android kernel TCP latency tuning utilities.
 * Note: ParcelFileDescriptor.fromSocket() only dup()s the underlying FD starting on Android 10 (API 29),
 * so Os.setsockoptInt calls via PFD are strictly gated on API 29+ to never close live FDs on API 24-28.
 */
object ImadSocketTuner {
    const val DSCP_CS0 = 0x00
    const val DSCP_EF_GAMING = 0xB8 // Expedited Forwarding (DSCP 46 -> TOS 0xB8) for UDP game packets
    const val IP_TOS_LOWDELAY = 0x10
    const val DEFAULT_USER_TIMEOUT_MS = 8_000
    private const val LINUX_TCP_QUICKACK = 12
    private const val LINUX_TCP_USER_TIMEOUT = 18
    private const val QUICKACK_PULSE_INTERVAL_MS = 350L

    /**
     * Configures immediate packet dispatch and fast dead-socket detection on an already-connected Socket.
     */
    fun applyLowLatencyOptions(
        socket: Socket,
        enableQuickAck: Boolean = true,
        userTimeoutMs: Int = DEFAULT_USER_TIMEOUT_MS,
        dscpTos: Int = DSCP_CS0,
    ) {
        runCatching { socket.tcpNoDelay = true }
        if (dscpTos != 0) {
            runCatching { socket.trafficClass = dscpTos }
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        if (!enableQuickAck && userTimeoutMs <= 0) return

        runCatching {
            ParcelFileDescriptor.fromSocket(socket).use { pfd ->
                val fd = pfd.fileDescriptor
                if (enableQuickAck) {
                    Os.setsockoptInt(fd, OsConstants.IPPROTO_TCP, LINUX_TCP_QUICKACK, 1)
                }
                if (userTimeoutMs > 0) {
                    Os.setsockoptInt(fd, OsConstants.IPPROTO_TCP, LINUX_TCP_USER_TIMEOUT, userTimeoutMs)
                }
            }
        }
    }

    /**
     * Linux automatically clears TCP_QUICKACK after incoming segments.
     * Call this throttled on small interactive/gaming packets (<= 512 bytes) to suppress 40ms Delayed ACKs.
     */
    fun pulseQuickAckIfDue(
        socket: Socket,
        lastPulseMs: AtomicLong,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val prev = lastPulseMs.get()
        if (nowMs - prev < QUICKACK_PULSE_INTERVAL_MS) return
        if (!lastPulseMs.compareAndSet(prev, nowMs)) return
        runCatching {
            ParcelFileDescriptor.fromSocket(socket).use { pfd ->
                Os.setsockoptInt(pfd.fileDescriptor, OsConstants.IPPROTO_TCP, LINUX_TCP_QUICKACK, 1)
            }
        }
    }
}
