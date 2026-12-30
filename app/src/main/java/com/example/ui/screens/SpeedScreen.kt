package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.NetworkPing
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.data.SpeedTestDataMode
import com.example.data.SpeedTestPhase
import com.example.data.TunnelMetrics
import com.example.data.TunnelStatus
import com.example.ui.DashboardUiState
import com.example.ui.components.Formatters
import com.example.ui.components.SpeedGaugeArc
import com.example.ui.theme.ElectricSky
import com.example.ui.theme.PulseCyan
import com.example.ui.theme.SignalAmber
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.SignalRed
import java.util.Locale

@Composable
fun SpeedScreen(
    state: DashboardUiState,
    onSelectDataMode: (SpeedTestDataMode) -> Unit = {},
    onRunSpeedTest: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val speed = state.speedTest
    val isTesting = speed.phase == SpeedTestPhase.PING ||
        speed.phase == SpeedTestPhase.DOWNLOAD ||
        speed.phase == SpeedTestPhase.UPLOAD
    val isVpnConnected = state.metrics.status == TunnelStatus.CONNECTED

    val gaugeAccent = when (speed.phase) {
        SpeedTestPhase.UPLOAD -> ElectricSky
        SpeedTestPhase.PING -> SignalAmber
        SpeedTestPhase.FAILED -> SignalRed
        else -> PulseCyan
    }

    Box(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 620.dp)
                .align(Alignment.TopCenter)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(
                        text = "Speed & Latency",
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    Text(
                        text = if (isVpnConnected) "Testing through active VPN tunnel" else "Testing direct network (connect VPN to compare)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Surface(
                    shape = RoundedCornerShape(50.dp),
                    color = if (isVpnConnected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, if (isVpnConnected) PulseCyan else MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Text(
                        text = if (isVpnConnected) "VPN ON" else "DIRECT",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (isVpnConnected) PulseCyan else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            SpeedGaugeArc(
                mbps = if (speed.phase == SpeedTestPhase.DONE) speed.downloadMbps else speed.liveMbps,
                maxScaleMbps = maxOf(50.0, speed.downloadMbps * 1.25, speed.uploadMbps * 1.25, speed.liveMbps * 1.25),
                accent = gaugeAccent,
                modifier = Modifier.size(216.dp),
            )

            Text(
                text = when (speed.phase) {
                    SpeedTestPhase.IDLE -> "Ready to benchmark"
                    SpeedTestPhase.PING -> "Measuring ping & jitter..."
                    SpeedTestPhase.DOWNLOAD -> "Testing download speed..."
                    SpeedTestPhase.UPLOAD -> "Testing upload speed..."
                    SpeedTestPhase.DONE -> "Complete • ${if (speed.viaVpn) "Via VPN Tunnel" else "Direct Network"}"
                    SpeedTestPhase.FAILED -> speed.error.ifBlank { "Test failed" }
                },
                style = MaterialTheme.typography.titleSmall,
                color = if (speed.phase == SpeedTestPhase.FAILED) SignalRed else gaugeAccent,
            )

            Spacer(modifier = Modifier.height(12.dp))

            AnimatedVisibility(visible = isTesting) {
                LinearProgressIndicator(
                    progress = { speed.progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp)),
                    color = gaugeAccent,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Eco (~4 MB) vs Full (~22 MB) bundle budget selector
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SpeedTestDataMode.entries.forEach { mode ->
                    val selected = state.settings.speedTestDataMode == mode
                    val modeColor = if (mode == SpeedTestDataMode.ECO) SignalEmerald else SignalAmber
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 52.dp)
                            .clickable(enabled = !isTesting) { onSelectDataMode(mode) }
                            .testTag("speed_mode_${mode.name.lowercase()}"),
                        shape = MaterialTheme.shapes.small,
                        color = if (selected) modeColor.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceContainer,
                        border = BorderStroke(
                            1.dp,
                            if (selected) modeColor else MaterialTheme.colorScheme.outlineVariant,
                        ),
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = mode.label,
                                style = MaterialTheme.typography.labelLarge,
                                color = if (selected) modeColor else MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = if (mode == SpeedTestDataMode.ECO) "Saves ~80% bundle" else "Wi-Fi max benchmark",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            if (speed.bytesUsed > 0L || speed.sessionBytesUsed > 0L) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "This test: ${Formatters.formatBytes(speed.bytesUsed)} • Total tests session: ${Formatters.formatBytes(speed.sessionBytesUsed)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (state.settings.speedTestDataMode == SpeedTestDataMode.ECO) SignalEmerald else SignalAmber,
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Primary Run Button
            Button(
                onClick = onRunSpeedTest,
                enabled = !isTesting,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .testTag("run_speed_test_button"),
                shape = MaterialTheme.shapes.small,
                colors = ButtonDefaults.buttonColors(
                    containerColor = PulseCyan,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Speed,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (isTesting) {
                        "Testing (${Formatters.formatBytes(speed.bytesUsed)})..."
                    } else {
                        "Run Speed Test (${state.settings.speedTestDataMode.badge})"
                    },
                    style = MaterialTheme.typography.titleSmall,
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            // 2x2 Metrics Grid
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SpeedMetricCard(
                    icon = Icons.Rounded.ArrowDownward,
                    label = "Download",
                    value = "${Formatters.formatMbps(speed.downloadMbps)} Mbps",
                    accent = PulseCyan,
                    modifier = Modifier.weight(1f),
                )
                SpeedMetricCard(
                    icon = Icons.Rounded.ArrowUpward,
                    label = "Upload",
                    value = "${Formatters.formatMbps(speed.uploadMbps)} Mbps",
                    accent = ElectricSky,
                    modifier = Modifier.weight(1f),
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SpeedMetricCard(
                    icon = Icons.Rounded.NetworkPing,
                    label = "Ping",
                    value = if (speed.pingMs > 0) String.format(Locale.US, "%.0f ms", speed.pingMs) else "—",
                    accent = SignalEmerald,
                    modifier = Modifier.weight(1f),
                )
                SpeedMetricCard(
                    icon = Icons.Rounded.GraphicEq,
                    label = "Jitter",
                    value = if (speed.jitterMs > 0) String.format(Locale.US, "%.1f ms", speed.jitterMs) else "—",
                    accent = SignalAmber,
                    modifier = Modifier.weight(1f),
                )
            }

            if (speed.exitIp.isNotBlank()) {
                Spacer(modifier = Modifier.height(10.dp))
                val lastDirect = speed.history.firstOrNull { !it.viaVpn }
                val pingDeltaMs = if (speed.viaVpn && lastDirect != null && speed.pingMs > 0 && lastDirect.pingMs > 0) {
                    speed.pingMs - lastDirect.pingMs
                } else null
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Rounded.Public,
                                    contentDescription = null,
                                    tint = PulseCyan,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Exit IP: ${speed.exitIp}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                            if (speed.colo.isNotBlank()) {
                                Text(
                                    text = "POP ${speed.colo}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ElectricSky,
                                )
                            }
                        }
                        if (isVpnConnected && (state.metrics.activeProtocolLabel.isNotBlank() || pingDeltaMs != null)) {
                            Spacer(modifier = Modifier.height(6.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                val protoText = buildString {
                                    if (state.metrics.activeProtocolLabel.isNotBlank()) append(state.metrics.activeProtocolLabel)
                                    if (state.metrics.localHttpPort > 0 && state.settings.httpProxyAssist) {
                                        if (isNotEmpty()) append(" • ")
                                        append("HTTP Fast-Path")
                                    }
                                    if (state.metrics.targetTunnelCount > 0) {
                                        if (isNotEmpty()) append(" • ")
                                        append("${state.metrics.activeTunnelCount}/${state.metrics.targetTunnelCount}T")
                                    }
                                }
                                Text(
                                    text = protoText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (pingDeltaMs != null) {
                                    val deltaStr = if (pingDeltaMs >= 0) "+${String.format(Locale.US, "%.0f", pingDeltaMs)}ms vs Direct"
                                    else "${String.format(Locale.US, "%.0f", pingDeltaMs)}ms vs Direct"
                                    Text(
                                        text = deltaStr,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (pingDeltaMs <= 35.0) SignalEmerald else SignalAmber,
                                    )
                                }
                            }
                        }
                        if (isVpnConnected) {
                            Spacer(modifier = Modifier.height(6.dp))
                            ServerRateLimitRow(state.metrics)
                        }
                    }
                }
            } else if (isVpnConnected) {
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Box(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                        ServerRateLimitRow(state.metrics)
                    }
                }
            }

            // Live Curve Chart
            if (speed.curvePoints.size >= 2) {
                Spacer(modifier = Modifier.height(14.dp))
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(
                            text = "THROUGHPUT CURVE",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        SpeedCurveChart(
                            points = speed.curvePoints,
                            accent = gaugeAccent,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(88.dp),
                        )
                    }
                }
            }

            // History
            if (speed.history.isNotEmpty()) {
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = "Recent Benchmarks",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.align(Alignment.Start),
                )
                Spacer(modifier = Modifier.height(8.dp))
                speed.history.forEach { rec ->
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp),
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column {
                                Text(
                                    text = "${if (rec.viaVpn) "VPN • ${rec.regionLabel}" else "Direct"} (${rec.dataModeLabel})  ${Formatters.formatTime(rec.timestampMs)}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (rec.viaVpn) PulseCyan else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = "${rec.exitIp}  •  Ping ${String.format(Locale.US, "%.0f", rec.pingMs)}ms  •  ${Formatters.formatBytes(rec.bytesUsed)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Text(
                                    text = "↓ ${Formatters.formatMbps(rec.downloadMbps)}",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = PulseCyan,
                                )
                                Text(
                                    text = "↑ ${Formatters.formatMbps(rec.uploadMbps)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ElectricSky,
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(18.dp))
        }
    }
}

@Composable
private fun SpeedMetricCard(
    icon: ImageVector,
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@Composable
private fun SpeedCurveChart(
    points: List<Float>,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val maxVal = points.maxOrNull()?.coerceAtLeast(1f) ?: 1f
        val stepX = w / (points.size - 1).coerceAtLeast(1)

        val line = Path()
        val fill = Path()
        points.forEachIndexed { i, v ->
            val x = i * stepX
            val y = h - ((v / maxVal).coerceIn(0f, 1f) * h * 0.88f) - 2.dp.toPx()
            if (i == 0) {
                line.moveTo(x, y)
                fill.moveTo(x, h)
                fill.lineTo(x, y)
            } else {
                line.lineTo(x, y)
                fill.lineTo(x, y)
            }
        }
        fill.lineTo(w, h)
        fill.close()

        drawPath(
            path = fill,
            brush = Brush.verticalGradient(listOf(accent.copy(alpha = 0.25f), Color.Transparent)),
        )
        drawPath(line, color = accent, style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round))
    }
}

@Composable
private fun ServerRateLimitRow(metrics: TunnelMetrics) {
    val winMb = (metrics.sshChannelWindowPackets * 32) / 1024
    val (label, color) = when {
        !metrics.serverRateLimitKnown -> "Server cap: Checking..." to MaterialTheme.colorScheme.onSurfaceVariant
        metrics.serverDownstreamLimitBps == 0L && metrics.serverUpstreamLimitBps == 0L ->
            "Server cap: Unlimited" to SignalEmerald
        else -> {
            val downStr = if (metrics.serverDownstreamLimitBps == 0L) "∞"
            else String.format(Locale.US, "%.1f", (metrics.serverDownstreamLimitBps * 8.0) / 1_000_000.0)
            val upStr = if (metrics.serverUpstreamLimitBps == 0L) "∞"
            else String.format(Locale.US, "%.1f", (metrics.serverUpstreamLimitBps * 8.0) / 1_000_000.0)
            "Server cap: ↓$downStr / ↑$upStr Mbps" to SignalAmber
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = color,
        )
        Text(
            text = "SSH win ${winMb}MB",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

