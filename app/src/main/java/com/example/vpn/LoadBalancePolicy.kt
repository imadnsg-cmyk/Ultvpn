package com.example.vpn

import com.example.data.LoadBalanceMode
import com.example.data.PoolHealth
import com.example.data.VpnSettings

/**
 * Policy engine governing Imadlibrary multi-connection tunnel pooling,
 * health grading, and automatic failover backoff.
 */
object LoadBalancePolicy {

    const val MIN_TUNNELS = 1
    const val MAX_TUNNELS = 8
    const val MIN_WORKERS = 4
    const val MAX_WORKERS = 16
    const val FAILURE_RECONNECT_THRESHOLD = 6
    const val RECONNECT_COOLDOWN_MS = 25_000L

    data class ImadPoolConfig(
        val tunnelPoolSize: Int,
        val workerPoolSize: Int,
        val workerPoolMaxSize: Int,
        val serverAffinityGraceMs: Int,
        val maxConnectRetries: Int,
        val staggerMs: Int,
    )

    fun computeImadPoolConfig(settings: VpnSettings): ImadPoolConfig {
        val tunnels = settings.tunnelPoolSize.coerceIn(MIN_TUNNELS, MAX_TUNNELS)
        val workers = settings.workerPoolSize
            .coerceAtLeast(tunnels * 2)
            .coerceIn(MIN_WORKERS, MAX_WORKERS)
        val maxWorkers = maxOf(workers, 16)
        val affinityGraceMs = when {
            tunnels >= 4 -> 500
            tunnels >= 2 -> 1500
            else -> 3000
        }
        val maxRetries = when {
            !settings.loadBalanceFailover -> 0
            tunnels >= 4 -> 2
            tunnels >= 2 -> 1
            else -> 1
        }
        return ImadPoolConfig(
            tunnelPoolSize = tunnels,
            workerPoolSize = workers,
            workerPoolMaxSize = maxWorkers,
            serverAffinityGraceMs = affinityGraceMs,
            maxConnectRetries = maxRetries,
            staggerMs = 0,
        )
    }

    fun computePoolHealth(
        isConnected: Boolean,
        targetTunnels: Int,
        activeTunnels: Int,
        consecutiveFailures: Int,
    ): PoolHealth {
        if (!isConnected) return PoolHealth.OFFLINE
        val target = targetTunnels.coerceIn(MIN_TUNNELS, MAX_TUNNELS)
        if (consecutiveFailures >= 3) return PoolHealth.DEGRADED
        if (target <= 1) return PoolHealth.SINGLE
        return when {
            activeTunnels >= target -> PoolHealth.HEALTHY
            activeTunnels > 0 -> PoolHealth.WARMING
            else -> PoolHealth.WARMING
        }
    }

    fun shouldTriggerPoolReconnect(
        autoFailover: Boolean,
        consecutiveFailures: Int,
        elapsedSinceLastReconnectMs: Long,
    ): Boolean {
        if (!autoFailover) return false
        if (consecutiveFailures < FAILURE_RECONNECT_THRESHOLD) return false
        return elapsedSinceLastReconnectMs >= RECONNECT_COOLDOWN_MS
    }

    fun modeForPoolSize(poolSize: Int): LoadBalanceMode = LoadBalanceMode.fromPoolSize(poolSize)
}
