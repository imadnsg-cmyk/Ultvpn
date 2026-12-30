package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.GameProfile
import com.example.data.GameTargetRegion
import com.example.data.SplitTunnelMode
import com.imad.library.ImadRegions
import com.example.ui.DashboardUiState
import com.example.ui.theme.ElectricSky
import com.example.ui.theme.PulseCyan
import com.example.ui.theme.SignalAmber
import com.example.ui.theme.SignalEmerald
import com.example.vpn.KcptunBridge
import java.util.Locale

@Composable
fun GamesScreen(
    state: DashboardUiState,
    onGameConnect: (GameTargetRegion) -> Unit = {},
    onDisconnect: () -> Unit = {},
    onRunAirProbe: (String) -> Unit,
    onToggleUdpRelay: (Boolean) -> Unit,
    onSelectSplitMode: (SplitTunnelMode) -> Unit,
    onToggleGamePackage: (String) -> Unit,
    onBoostGame: (GameProfile, String?) -> Unit,
    onToggleTcpQuickAck: (Boolean) -> Unit = {},
    onToggleWifiLock: (Boolean) -> Unit = {},
    onToggleParallelRace: (Boolean) -> Unit = {},
    onToggleKcptun: (Boolean) -> Unit = {},
    onSaveKcptunConfig: (String, Int, String, String, String, Int, Int) -> Unit = { _, _, _, _, _, _, _ -> },
    modifier: Modifier = Modifier,
) {
    val bestAir = state.airResults.firstOrNull()
    val installedCount = state.games.count { it.isInstalled }
    val priorityGames = remember(state.games) { state.games.filter { it.isFavorite } }
    val otherGames = remember(state.games) { state.games.filter { !it.isFavorite } }
    val chosenRegions = remember { mutableStateMapOf<String, String>() }
    var selectedTarget by remember { mutableStateOf(GameTargetRegion.EU_FRANKFURT) }
    var kcpExpanded by remember { mutableStateOf(state.settings.kcptunEnabled) }
    var kcpHost by remember(state.settings.kcptunServerHost) { mutableStateOf(state.settings.kcptunServerHost) }
    var kcpPortText by remember(state.settings.kcptunServerPort) { mutableStateOf(state.settings.kcptunServerPort.toString()) }
    var kcpKey by remember(state.settings.kcptunKey) { mutableStateOf(state.settings.kcptunKey) }
    var kcpMode by remember(state.settings.kcptunMode) { mutableStateOf(state.settings.kcptunMode) }
    var kcpCrypt by remember(state.settings.kcptunCrypt) { mutableStateOf(state.settings.kcptunCrypt) }
    var kcpDataShards by remember(state.settings.kcptunDataShards) { mutableIntStateOf(state.settings.kcptunDataShards) }
    var kcpParityShards by remember(state.settings.kcptunParityShards) { mutableIntStateOf(state.settings.kcptunParityShards) }

    Box(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 680.dp)
                .align(Alignment.TopCenter),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Column {
                    Text(
                        text = "Games",
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    Text(
                        text = "Dedicated low-jitter connect • 10-probe AIR stability • $installedCount installed",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // Dedicated One-Tap Game Connect Hero Card
            item {
                val isConnected = state.metrics.status == com.example.data.TunnelStatus.CONNECTED
                val isGameMode = state.settings.activeGameName.isNotBlank() && isConnected
                val isScanning = state.isRunningAir
                val accent = if (isGameMode) SignalEmerald else PulseCyan
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.2.dp, accent.copy(alpha = if (isGameMode) 0.7f else 0.45f)),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        accent.copy(alpha = 0.12f),
                                        Color.Transparent,
                                    ),
                                ),
                            )
                            .padding(16.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.SportsEsports,
                                    contentDescription = null,
                                    tint = accent,
                                    modifier = Modifier.size(26.dp),
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column {
                                    Text(
                                        text = if (isGameMode) "Game Mode Active" else "Game Connect",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = when {
                                            isScanning -> "Racing DNS & scanning ${selectedTarget.flag} ${selectedTarget.label}..."
                                            isGameMode -> "${ImadRegions.regionFlag(state.metrics.activeRegion)} ${state.metrics.activeServerLabel.ifBlank { "Locked lowest-jitter node" }} • DNS ${state.settings.dnsProvider.displayName}"
                                            bestAir != null -> "Target: ${selectedTarget.flag} ${selectedTarget.label} • Best: ${ImadRegions.regionFlag(bestAir.region)} ${bestAir.region} ${String.format(Locale.US, "%.1f", bestAir.avgMs)}ms (jitter ${String.format(Locale.US, "%.2f", bestAir.jitterMs)}ms)"
                                            else -> "Target: ${selectedTarget.flag} ${selectedTarget.label} • auto-races DNS & 10 probes"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            GameTargetRegion.entries.forEach { target ->
                                val isSelected = selectedTarget == target
                                Surface(
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .clickable { selectedTarget = target }
                                        .testTag("game_target_${target.name.lowercase(Locale.ROOT)}"),
                                    shape = RoundedCornerShape(12.dp),
                                    color = if (isSelected) accent.copy(alpha = 0.22f)
                                    else MaterialTheme.colorScheme.surfaceContainerHigh,
                                    border = BorderStroke(
                                        1.dp,
                                        if (isSelected) accent else MaterialTheme.colorScheme.outlineVariant,
                                    ),
                                ) {
                                    Box(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = "${target.flag} ${target.label}",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = if (isSelected) accent else MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Button(
                                onClick = { onGameConnect(selectedTarget) },
                                enabled = !isScanning,
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = accent,
                                    contentColor = MaterialTheme.colorScheme.onPrimary,
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 50.dp)
                                    .testTag("game_connect_button"),
                            ) {
                                if (isScanning) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onPrimary,
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Scanning...", style = MaterialTheme.typography.labelLarge)
                                } else {
                                    Icon(
                                        imageVector = Icons.Rounded.Bolt,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = if (isGameMode) "Re-Scan & Optimize" else "Game Connect",
                                        style = MaterialTheme.typography.labelLarge,
                                    )
                                }
                            }
                            if (isConnected) {
                                OutlinedButton(
                                    onClick = onDisconnect,
                                    shape = RoundedCornerShape(14.dp),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                    modifier = Modifier
                                        .heightIn(min = 50.dp)
                                        .testTag("game_disconnect_button"),
                                ) {
                                    Text("Stop", style = MaterialTheme.typography.labelLarge)
                                }
                            }
                        }
                    }
                }
            }

            // Gaming Ping Pro (Immediate zero-VPS latency boosters)
            item {
                val s = state.settings
                val m = state.metrics
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, SignalEmerald.copy(alpha = 0.45f)),
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Rounded.Speed,
                                    contentDescription = null,
                                    tint = SignalEmerald,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Gaming Ping Pro (Immediate)",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = SignalEmerald.copy(alpha = 0.14f),
                            ) {
                                Text(
                                    text = if (m.wifiLockActive) "WIFI LOCK" else "DSCP EF",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = SignalEmerald,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        GamePingToggleRow(
                            title = "TCP_QUICKACK + 8s Timeout + DSCP EF",
                            subtitle = "Eliminates 40ms delayed ACKs, cuts dead-socket stalls to 8s, marks game priority (0xB8)",
                            checked = s.tcpQuickAckEnabled,
                            onCheckedChange = onToggleTcpQuickAck,
                            testTag = "toggle_tcp_quickack",
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        GamePingToggleRow(
                            title = "Wi-Fi Low-Latency Chipset Lock",
                            subtitle = "Acquires WIFI_MODE_FULL_LOW_LATENCY to stop Wi-Fi sleep ping spikes every 200ms",
                            checked = s.lowLatencyWifiLockEnabled,
                            onCheckedChange = onToggleWifiLock,
                            testTag = "toggle_wifi_lock",
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        GamePingToggleRow(
                            title = "Happy Eyeballs Parallel Connect Race",
                            subtitle = "Races top 2 EU nodes concurrently on dial + locks 120s game DNS cache floor",
                            checked = s.parallelStartRaceEnabled,
                            onCheckedChange = onToggleParallelRace,
                            testTag = "toggle_parallel_race",
                        )
                    }
                }
            }

            // Priority Hero Cards: PUBG Mobile & Wild Rift
            if (priorityGames.isNotEmpty()) {
                item {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(top = 2.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Star,
                            contentDescription = null,
                            tint = SignalAmber,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Priority Competitive Profiles",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                    }
                }

                items(priorityGames, key = { "priority_${it.id}" }) { game ->
                    val chosenRegion = chosenRegions[game.id] ?: game.recommendedRegion
                    val accent = if (game.id == "pubgm") SignalAmber else ElectricSky
                    val regionCleanCount = state.regions
                        .firstOrNull { it.code.equals(chosenRegion, true) }
                        ?.cleanOnlineCount ?: 0
                    val regionBestMs = state.regions
                        .firstOrNull { it.code.equals(chosenRegion, true) }
                        ?.bestLatencyMs ?: -1
                    val isBoostedActive = state.settings.activeGameName == game.name

                    PriorityGameCard(
                        game = game,
                        accent = accent,
                        selectedRegion = chosenRegion,
                        regionCleanCount = regionCleanCount,
                        regionBestMs = regionBestMs,
                        isBoostedActive = isBoostedActive,
                        isScanningAir = state.isRunningAir,
                        onSelectRegion = { chosenRegions[game.id] = it },
                        onScanRegion = { onRunAirProbe(chosenRegion) },
                        onBoost = { onBoostGame(game, chosenRegion) },
                    )
                }
            }

            // Native UDP-over-UDP Fast-Path Card
            item {
                val udpOn = state.settings.gameUdpDirectRelay
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(
                        1.dp,
                        if (udpOn) SignalAmber.copy(alpha = 0.7f)
                        else SignalEmerald.copy(alpha = 0.45f),
                    ),
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Rounded.Bolt,
                                        contentDescription = null,
                                        tint = if (udpOn) SignalAmber else SignalEmerald,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "Direct Gaming UDP (Optional)",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = if (udpOn) {
                                        "WARNING: Game UDP bypasses VPN and exposes your real IP (causes Wild Rift 100013!). Active flows: ${state.metrics.activeUdpFlows}"
                                    } else {
                                        "OFF (Zero-Leak): 100% hidden IP for Wild Rift & ChatGPT • Boost locks Single-IP 1x tunnel"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (udpOn) SignalAmber else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = udpOn,
                                onCheckedChange = onToggleUdpRelay,
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                                    checkedTrackColor = SignalAmber,
                                ),
                                modifier = Modifier.testTag("toggle_game_udp"),
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Note: Imadlibrary SOCKS5 is TCP-only. If Wild Rift still shows 100013 after Single-IP Boost + UDP OFF, try another region (DE/NL/FR) or Airplane Mode + Wi-Fi; live in-match UDP requires a UDP-capable VPN (WireGuard/WARP).",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            // AIR (Adaptive Intelligent Routing) Multi-Sample Jitter Card
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, ElectricSky.copy(alpha = 0.4f)),
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Rounded.AutoAwesome,
                                    contentDescription = null,
                                    tint = ElectricSky,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "AIR Jitter & Loss Router",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                            Button(
                                onClick = { onRunAirProbe(state.settings.selectedRegion) },
                                enabled = !state.isRunningAir,
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = ElectricSky,
                                    contentColor = MaterialTheme.colorScheme.onSecondary,
                                ),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("air_scan_button"),
                            ) {
                                if (state.isRunningAir) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onSecondary,
                                    )
                                } else {
                                    Text("Scan", style = MaterialTheme.typography.labelLarge)
                                }
                            }
                        }

                        AnimatedVisibility(visible = bestAir != null) {
                            if (bestAir != null) {
                                Spacer(modifier = Modifier.height(10.dp))
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                        .padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column {
                                        Text(
                                            text = "#1 ${ImadRegions.regionFlag(bestAir.region)} ${ImadRegions.regionName(bestAir.region)} (${bestAir.ip})",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = SignalEmerald,
                                        )
                                        Text(
                                            text = String.format(
                                                Locale.US,
                                                "Avg %.1fms • Jitter %.2fms • Loss %d/10",
                                                bestAir.avgMs,
                                                bestAir.jitterMs,
                                                bestAir.lossCount,
                                            ),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Text(
                                        text = String.format(Locale.US, "Score %.1f", bestAir.airScore),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = PulseCyan,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // xtaci/kcptun (KCP over UDP + Reed-Solomon FEC) Bridge Card
            item {
                val s = state.settings
                val kcpOn = s.kcptunEnabled
                val fecOverheadPct = KcptunBridge.estimateFecOverheadPercent(kcpDataShards, kcpParityShards)
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(
                        1.dp,
                        if (kcpOn) SignalAmber.copy(alpha = 0.7f) else ElectricSky.copy(alpha = 0.4f),
                    ),
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f).padding(end = 8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.NetworkCheck,
                                    contentDescription = null,
                                    tint = if (kcpOn) SignalAmber else ElectricSky,
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Column {
                                    Text(
                                        text = "KCP + FEC (xtaci/kcptun)",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = when {
                                            state.metrics.kcptunActive -> "ACTIVE via KCP/UDP (+${KcptunBridge.estimateFecOverheadPercent(s.kcptunDataShards, s.kcptunParityShards)}% FEC)"
                                            kcpOn && s.kcptunServerHost.isBlank() -> "Armed — enter a KCP server host below"
                                            kcpOn -> "Armed -> ${s.kcptunServerHost}:${s.kcptunServerPort}"
                                            else -> "TCP-over-KCP/UDP + FEC • Requires KCP VPS"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (state.metrics.kcptunActive) SignalEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            Switch(
                                checked = kcpOn,
                                onCheckedChange = { enabled ->
                                    onToggleKcptun(enabled)
                                    if (enabled) kcpExpanded = true
                                },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                                    checkedTrackColor = SignalAmber,
                                ),
                                modifier = Modifier.testTag("toggle_kcptun"),
                            )
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        // Honest Bundle Warning
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                            color = SignalAmber.copy(alpha = 0.12f),
                            border = BorderStroke(1.dp, SignalAmber.copy(alpha = 0.35f)),
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.Top,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.WarningAmber,
                                    contentDescription = null,
                                    tint = SignalAmber,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Bundle Warning (+20% to +40% extra MB): KCP+FEC resends lost packets aggressively to flatten ping spikes on unstable links, so avoid on limited mobile bundles. Requires your own server/VPS running kcpserver fronting SSH:22.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = SignalAmber,
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { kcpExpanded = !kcpExpanded }
                                .padding(horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = if (kcpExpanded) "Hide KCP Server Parameters" else "Configure KCP Server & FEC ($kcpDataShards:$kcpParityShards)",
                                style = MaterialTheme.typography.labelLarge,
                                color = ElectricSky,
                            )
                            Icon(
                                imageVector = if (kcpExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = if (kcpExpanded) "Collapse KCP settings" else "Expand KCP settings",
                                tint = ElectricSky,
                            )
                        }

                        AnimatedVisibility(visible = kcpExpanded) {
                            Column(modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    OutlinedTextField(
                                        value = kcpHost,
                                        onValueChange = { kcpHost = it },
                                        label = { Text("KCP Server IP / Host") },
                                        singleLine = true,
                                        modifier = Modifier
                                            .weight(2f)
                                            .testTag("kcptun_host_input"),
                                    )
                                    OutlinedTextField(
                                        value = kcpPortText,
                                        onValueChange = { kcpPortText = it.filter { ch -> ch.isDigit() }.take(5) },
                                        label = { Text("UDP Port") },
                                        singleLine = true,
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("kcptun_port_input"),
                                    )
                                }
                                Spacer(modifier = Modifier.height(8.dp))
                                OutlinedTextField(
                                    value = kcpKey,
                                    onValueChange = { kcpKey = it },
                                    label = { Text("Pre-Shared Key (-key)") },
                                    singleLine = true,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("kcptun_key_input"),
                                )
                                Spacer(modifier = Modifier.height(10.dp))

                                Text(
                                    text = "Mode (-mode)",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    KcptunBridge.MODES.forEach { mode ->
                                        val selected = kcpMode == mode
                                        Surface(
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 48.dp)
                                                .clickable { kcpMode = mode },
                                            shape = RoundedCornerShape(10.dp),
                                            color = if (selected) ElectricSky.copy(alpha = 0.22f) else MaterialTheme.colorScheme.surfaceContainerHigh,
                                            border = BorderStroke(1.dp, if (selected) ElectricSky else MaterialTheme.colorScheme.outlineVariant),
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Text(
                                                    text = mode,
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = if (selected) ElectricSky else MaterialTheme.colorScheme.onSurface,
                                                )
                                            }
                                        }
                                    }
                                }

                                Spacer(modifier = Modifier.height(10.dp))
                                Text(
                                    text = "Encryption (-crypt)",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    KcptunBridge.CRYPTS.forEach { crypt ->
                                        val selected = kcpCrypt == crypt
                                        Surface(
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 48.dp)
                                                .clickable { kcpCrypt = crypt },
                                            shape = RoundedCornerShape(10.dp),
                                            color = if (selected) PulseCyan.copy(alpha = 0.22f) else MaterialTheme.colorScheme.surfaceContainerHigh,
                                            border = BorderStroke(1.dp, if (selected) PulseCyan else MaterialTheme.colorScheme.outlineVariant),
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Text(
                                                    text = crypt,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = if (selected) PulseCyan else MaterialTheme.colorScheme.onSurface,
                                                )
                                            }
                                        }
                                    }
                                }

                                Spacer(modifier = Modifier.height(10.dp))
                                Text(
                                    text = "FEC Recovery Shards (+$fecOverheadPct% Data Overhead)",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = SignalAmber,
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    val fecPresets = listOf(
                                        Triple("10:2", 10, 2),
                                        Triple("10:3", 10, 3),
                                        Triple("10:4", 10, 4),
                                        Triple("Off", 0, 0),
                                    )
                                    fecPresets.forEach { (label, ds, ps) ->
                                        val selected = kcpDataShards == ds && kcpParityShards == ps
                                        Surface(
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 48.dp)
                                                .clickable {
                                                    kcpDataShards = ds
                                                    kcpParityShards = ps
                                                },
                                            shape = RoundedCornerShape(10.dp),
                                            color = if (selected) SignalAmber.copy(alpha = 0.22f) else MaterialTheme.colorScheme.surfaceContainerHigh,
                                            border = BorderStroke(1.dp, if (selected) SignalAmber else MaterialTheme.colorScheme.outlineVariant),
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Text(
                                                    text = label,
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = if (selected) SignalAmber else MaterialTheme.colorScheme.onSurface,
                                                )
                                            }
                                        }
                                    }
                                }

                                Spacer(modifier = Modifier.height(12.dp))
                                Button(
                                    onClick = {
                                        val port = kcpPortText.toIntOrNull()?.coerceIn(1, 65535) ?: 29900
                                        onSaveKcptunConfig(kcpHost, port, kcpKey, kcpMode, kcpCrypt, kcpDataShards, kcpParityShards)
                                    },
                                    shape = RoundedCornerShape(12.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = ElectricSky,
                                        contentColor = MaterialTheme.colorScheme.onSecondary,
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .testTag("save_kcptun_button"),
                                ) {
                                    Text("Save & Apply KCP Config", style = MaterialTheme.typography.labelLarge)
                                }
                            }
                        }
                    }
                }
            }

            // Per-App Split Tunneling Mode (GearUP TProxy-style)
            item {
                Text(
                    text = "Routing Scope (Split Tunnel)",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.padding(top = 4.dp),
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SplitTunnelMode.entries.forEach { mode ->
                        val selected = state.settings.splitTunnelMode == mode
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 52.dp)
                                .clickable { onSelectSplitMode(mode) }
                                .testTag("split_${mode.name.lowercase()}"),
                            shape = RoundedCornerShape(12.dp),
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceContainer,
                            border = BorderStroke(
                                1.dp,
                                if (selected) PulseCyan else MaterialTheme.colorScheme.outlineVariant,
                            ),
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(
                                    text = mode.displayName,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (selected) PulseCyan else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = when (mode) {
                                        SplitTunnelMode.FULL_DEVICE -> "All apps"
                                        SplitTunnelMode.SELECTED_GAMES_ONLY -> "TProxy-style"
                                        SplitTunnelMode.BYPASS_SELECTED -> "Direct ISP"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }

            item {
                Text(
                    text = "More Supported Games (${otherGames.size})",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }

            items(otherGames, key = { it.id }) { game ->
                val isSelected = game.installedPackage != null && game.installedPackage in state.settings.selectedGamePackages
                val isBoostedActive = state.settings.activeGameName == game.name
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            game.installedPackage?.let { onToggleGamePackage(it) }
                        }
                        .testTag("game_card_${game.id}"),
                    shape = MaterialTheme.shapes.small,
                    color = if (isBoostedActive) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                    else MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(
                        1.dp,
                        if (isBoostedActive) PulseCyan else MaterialTheme.colorScheme.outlineVariant,
                    ),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f).padding(end = 8.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(42.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = if (isSelected) Icons.Rounded.CheckCircle else Icons.Rounded.SportsEsports,
                                    contentDescription = null,
                                    tint = if (game.isInstalled) PulseCyan else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = game.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (game.isInstalled) {
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = "INSTALLED",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = SignalEmerald,
                                        )
                                    }
                                }
                                Text(
                                    text = "${game.category} • UDP ${game.udpPorts}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "Best: ${ImadRegions.regionFlag(game.recommendedRegion)} ${game.recommendedRegion} • MTU ${game.recommendedMtu}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = SignalAmber,
                                )
                            }
                        }

                        Button(
                            onClick = { onBoostGame(game, null) },
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isBoostedActive) SignalEmerald else PulseCyan,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                            ),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("boost_${game.id}"),
                        ) {
                            Text(
                                text = if (isBoostedActive) "Active" else "Boost",
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(14.dp)) }
        }
    }
}

@Composable
private fun PriorityGameCard(
    game: GameProfile,
    accent: Color,
    selectedRegion: String,
    regionCleanCount: Int,
    regionBestMs: Int,
    isBoostedActive: Boolean,
    isScanningAir: Boolean,
    onSelectRegion: (String) -> Unit,
    onScanRegion: () -> Unit,
    onBoost: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("priority_card_${game.id}"),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(
            width = if (isBoostedActive) 1.5.dp else 1.dp,
            color = if (isBoostedActive) SignalEmerald else accent.copy(alpha = 0.55f),
        ),
    ) {
        Column(
            modifier = Modifier
                .background(
                    Brush.horizontalGradient(
                        colors = listOf(
                            accent.copy(alpha = 0.14f),
                            Color.Transparent,
                        ),
                    ),
                )
                .padding(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f),
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(accent.copy(alpha = 0.18f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SportsEsports,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = game.name,
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = accent.copy(alpha = 0.2f),
                            ) {
                                Text(
                                    text = if (isBoostedActive) "ACTIVE" else "PRIORITY",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isBoostedActive) SignalEmerald else accent,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                        }
                        Text(
                            text = "UDP ${game.udpPorts}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            if (game.tuningNote.isNotBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = game.tuningNote,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Game server region selector chips
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                game.serverRegions.forEach { code ->
                    val isSelected = selectedRegion.equals(code, true)
                    Surface(
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .clickable { onSelectRegion(code) }
                            .testTag("priority_region_${game.id}_$code"),
                        shape = RoundedCornerShape(10.dp),
                        color = if (isSelected) accent.copy(alpha = 0.22f)
                        else MaterialTheme.colorScheme.surfaceContainerHigh,
                        border = BorderStroke(
                            1.dp,
                            if (isSelected) accent else MaterialTheme.colorScheme.outlineVariant,
                        ),
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "${ImadRegions.regionFlag(code)} $code",
                                style = MaterialTheme.typography.labelLarge,
                                color = if (isSelected) accent else MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        text = buildString {
                            append("$regionCleanCount clean nodes • MTU ${game.recommendedMtu}")
                            if (regionBestMs > 0) append(" • ~${regionBestMs}ms")
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (game.isInstalled) {
                        Text(
                            text = "Installed & ready for TProxy-style split tunnel",
                            style = MaterialTheme.typography.labelSmall,
                            color = SignalEmerald,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = onScanRegion,
                        enabled = !isScanningAir,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, accent.copy(alpha = 0.6f)),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("priority_scan_${game.id}"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Radar,
                            contentDescription = "Scan $selectedRegion",
                            tint = accent,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("AIR", style = MaterialTheme.typography.labelLarge, color = accent)
                    }
                    Button(
                        onClick = onBoost,
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isBoostedActive) SignalEmerald else accent,
                            contentColor = Color(0xFF061018),
                        ),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("priority_boost_${game.id}"),
                    ) {
                        Text(
                            text = if (isBoostedActive) "Active" else "Boost",
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GamePingToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                checkedTrackColor = SignalEmerald,
            ),
            modifier = Modifier.testTag(testTag),
        )
    }
}
