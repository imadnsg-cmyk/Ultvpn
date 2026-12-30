package com.example.ui.screens

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.automirrored.rounded.AddToHomeScreen
import androidx.compose.material.icons.rounded.DashboardCustomize
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.RocketLaunch
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.data.ByeDpiStrategy
import com.example.data.DnsProvider
import com.example.data.LoadBalanceMode
import com.example.data.PoolHealth
import com.example.data.ProtocolMode
import com.example.data.TunnelStatus
import com.example.data.WarpTransport
import com.example.ui.DashboardUiState
import com.example.ui.components.Formatters
import com.example.ui.theme.ElectricSky
import com.example.ui.theme.PulseCyan
import com.example.vpn.ByeDpiBridge
import com.example.vpn.UsqueBridge
import com.example.ui.theme.SignalAmber
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.SignalRed
import kotlin.math.roundToInt

private val MTU_OPTIONS = listOf(
    1280 to "4G Min",
    1320 to "Syria",
    1360 to "Optimal",
    1420 to "WG",
)

@Composable
fun SettingsScreen(
    state: DashboardUiState,
    onSelectProtocol: (ProtocolMode) -> Unit,
    onSelectWarpTransport: (WarpTransport) -> Unit = {},
    onSelectByeDpiStrategy: (ByeDpiStrategy) -> Unit = {},
    onResetWarpKey: () -> Unit = {},
    onToggleSmartMultiHop: (Boolean) -> Unit = {},
    onSelectRelayExitRegion: (String) -> Unit = {},
    onSelectDns: (DnsProvider) -> Unit,
    onWorkerPoolChange: (Int) -> Unit,
    onWorkerPoolChangeFinished: () -> Unit = {},
    onTunnelPoolChange: (Int) -> Unit,
    onTunnelPoolChangeFinished: () -> Unit = {},
    onSelectLoadBalanceMode: (LoadBalanceMode) -> Unit = {},
    onToggleLoadBalanceFailover: (Boolean) -> Unit = {},
    onSelectMtu: (Int) -> Unit,
    onToggleDnsCache: (Boolean) -> Unit,
    onToggleCleanOnly: (Boolean) -> Unit,
    onToggleHttpAssist: (Boolean) -> Unit,
    onToggleAutoReconnect: (Boolean) -> Unit,
    onToggleBufferbloatGuard: (Boolean) -> Unit = {},
    onToggleHedgedConnect: (Boolean) -> Unit = {},
    onToggleSshBannerSplit: (Boolean) -> Unit = {},
    onToggleNativeCTunnel: (Boolean) -> Unit = {},
    onToggleDynamicPoolScaling: (Boolean) -> Unit = {},
    onToggleDataSaver: (Boolean) -> Unit = {},
    onToggleTcpQuickAck: (Boolean) -> Unit = {},
    onToggleWifiLock: (Boolean) -> Unit = {},
    onToggleParallelRace: (Boolean) -> Unit = {},
    onToggleRootOptimization: (Boolean, (String) -> Unit) -> Unit = { _, _ -> },
    onCheckRoot: ((String) -> Unit) -> Unit = {},
    onToggleFullProtection: (Boolean) -> Unit = {},
    onToggleStealthAdBlocker: (Boolean) -> Unit = {},
    onToggleSimShield: (Boolean) -> Unit = {},
    onApplySmartAuto: () -> Unit = {},
    onPinWidget: () -> Boolean,
    onAddQuickTile: ((String) -> Unit) -> Unit = {},
    onClearLogs: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val s = state.settings
    val context = LocalContext.current
    var showAdvanced by remember { mutableStateOf(false) }

    Box(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 620.dp)
                .align(Alignment.TopCenter)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 14.dp),
        ) {
            Text(
                text = "Settings",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                text = "Everything is already tuned to Best Auto — just tap Connect",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(modifier = Modifier.height(14.dp))

            // One-Tap Best Auto Preset
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(
                    1.dp,
                    if (s.isSmartAuto) SignalEmerald.copy(alpha = 0.5f)
                    else SignalAmber.copy(alpha = 0.45f),
                ),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                        Text(
                            text = if (s.isSmartAuto) "Best Auto Mode (Active)" else "Restore Best Auto Mode",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "Lowest ping & jitter, fastest auto server, zero-leak protection",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Button(
                        onClick = {
                            onApplySmartAuto()
                            Toast.makeText(context, "Best Auto applied — tap Connect!", Toast.LENGTH_SHORT).show()
                        },
                        enabled = !s.isSmartAuto,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = SignalEmerald,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("apply_smart_auto_button"),
                    ) {
                        Text(if (s.isSmartAuto) "On" else "Reset", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Fast Engine Mode Switcher (Imadlibrary SSH vs WARP MASQUE vs ByeDPI)
            val warpSupported = remember { UsqueBridge.isAvailable(context) }
            val byeDpiSupported = remember { ByeDpiBridge.isAvailable(context) }
            val isWarpSelected = s.protocolMode == ProtocolMode.WARP_MASQUE
            val isByeDpiSelected = s.protocolMode == ProtocolMode.BYEDPI_DESYNC
            val isSshSelected = !isWarpSelected && !isByeDpiSelected

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, PulseCyan.copy(alpha = 0.4f)),
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Rounded.RocketLaunch,
                                contentDescription = null,
                                tint = PulseCyan,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Tunnel Engine",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = PulseCyan.copy(alpha = 0.16f),
                        ) {
                            Text(
                                text = s.protocolMode.badge,
                                style = MaterialTheme.typography.labelSmall,
                                color = PulseCyan,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf(
                            Triple("SSH", "EU Speed", isSshSelected to ProtocolMode.IMAD_TURBO),
                            Triple("WARP", if (warpSupported) "Low Ping" else "ARM64", isWarpSelected to ProtocolMode.WARP_MASQUE),
                            Triple("ByeDPI", "0ms DPI", isByeDpiSelected to ProtocolMode.BYEDPI_DESYNC),
                        ).forEach { (title, sub, pair) ->
                            val (active, targetMode) = pair
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 56.dp)
                                    .clickable {
                                        if (targetMode == ProtocolMode.WARP_MASQUE && !warpSupported) {
                                            Toast.makeText(
                                                context,
                                                "WARP MASQUE requires ARM64 (use SSH or ByeDPI)",
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                        } else {
                                            onSelectProtocol(targetMode)
                                        }
                                    }
                                    .testTag("engine_chip_${targetMode.name.lowercase()}"),
                                shape = MaterialTheme.shapes.small,
                                color = if (active) MaterialTheme.colorScheme.primaryContainer
                                else MaterialTheme.colorScheme.surfaceContainerHigh,
                                border = BorderStroke(
                                    1.dp,
                                    if (active) PulseCyan else MaterialTheme.colorScheme.outlineVariant,
                                ),
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center,
                                ) {
                                    Text(
                                        text = title,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = if (active) PulseCyan else MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = sub,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }

                    AnimatedVisibility(visible = isSshSelected) {
                        Column(modifier = Modifier.padding(top = 10.dp)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clickable { onToggleSmartMultiHop(!s.smartMultiHopEnabled) }
                                    .testTag("air_multihop_row"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                    Text(
                                        text = "AIR 2-Hop Relay (GearUP-style)",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = if (s.smartMultiHopEnabled) PulseCyan else MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = "Races 1-Hop vs Entry A → Exit B; keeps whichever has lower real ping",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Switch(
                                    checked = s.smartMultiHopEnabled,
                                    onCheckedChange = onToggleSmartMultiHop,
                                    modifier = Modifier.testTag("air_multihop_switch"),
                                )
                            }
                            AnimatedVisibility(visible = s.smartMultiHopEnabled) {
                                Column(modifier = Modifier.padding(top = 8.dp)) {
                                    Text(
                                        text = "Target Exit Hub (Game Server Region)",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
                                    val hubs = listOf("DE" to "🇩🇪 DE", "FR" to "🇫🇷 FR", "GB" to "🇬🇧 GB", "IT" to "🇮🇹 IT", "US" to "🇺🇸 US", "SG" to "🇸🇬 SG")
                                    hubs.chunked(3).forEach { rowItems ->
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(bottom = 6.dp),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            rowItems.forEach { (code, label) ->
                                                val sel = s.relayExitRegion.equals(code, ignoreCase = true)
                                                Surface(
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .heightIn(min = 48.dp)
                                                        .clickable { onSelectRelayExitRegion(code) }
                                                        .testTag("air_exit_${code.lowercase()}"),
                                                    shape = RoundedCornerShape(10.dp),
                                                    color = if (sel) PulseCyan else MaterialTheme.colorScheme.surfaceContainerHigh,
                                                ) {
                                                    Box(contentAlignment = Alignment.Center) {
                                                        Text(
                                                            text = label,
                                                            style = MaterialTheme.typography.labelMedium,
                                                            color = if (sel) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    AnimatedVisibility(visible = isWarpSelected) {
                        Column(modifier = Modifier.padding(top = 10.dp)) {
                            Text(
                                text = "Cloudflare MASQUE (usque v5.0) — ~1ms added ping, H3 QUIC with auto H2 TCP fallback. Note: Cloudflare exits near you (some games block WARP IPs).",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                WarpTransport.entries.forEach { t ->
                                    val sel = s.warpTransport == t
                                    Surface(
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp)
                                            .clickable { onSelectWarpTransport(t) }
                                            .testTag("warp_transport_${t.name.lowercase()}"),
                                        shape = RoundedCornerShape(10.dp),
                                        color = if (sel) PulseCyan else MaterialTheme.colorScheme.surfaceContainerHigh,
                                    ) {
                                        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 6.dp)) {
                                            Text(
                                                text = t.badge,
                                                style = MaterialTheme.typography.labelMedium,
                                                color = if (sel) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            OutlinedButton(
                                onClick = {
                                    onResetWarpKey()
                                    Toast.makeText(context, "WARP key reset — will re-register on connect", Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("warp_reset_key_button"),
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Text("Reset WARP Registration", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }

                    AnimatedVisibility(visible = isByeDpiSelected) {
                        Column(modifier = Modifier.padding(top = 10.dp)) {
                            Text(
                                text = if (byeDpiSupported) {
                                    "ByeDPI (ciadpi v0.17.3) splits TLS/HTTP packets locally to bypass ISP DPI — 0ms added ping, keeps your real IP."
                                } else {
                                    "ByeDPI binary not found for this device ABI."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            ByeDpiStrategy.entries.chunked(2).forEach { pair ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = 6.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    pair.forEach { st ->
                                        val sel = s.byeDpiStrategy == st
                                        Surface(
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 48.dp)
                                                .clickable { onSelectByeDpiStrategy(st) }
                                                .testTag("byedpi_strategy_${st.name.lowercase()}"),
                                            shape = RoundedCornerShape(10.dp),
                                            color = if (sel) PulseCyan else MaterialTheme.colorScheme.surfaceContainerHigh,
                                        ) {
                                            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 6.dp)) {
                                                Text(
                                                    text = st.displayName,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = if (sel) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Home Screen Widget Quick-Add Card
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, PulseCyan.copy(alpha = 0.4f)),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f).padding(end = 10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.AddToHomeScreen,
                            contentDescription = null,
                            tint = PulseCyan,
                            modifier = Modifier.size(24.dp),
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(
                                text = "Home Screen Widget",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "One-tap Connect / Disconnect with live lock glow & flag",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    Button(
                        onClick = {
                            val ok = onPinWidget()
                            val msg = if (ok) {
                                "Widget pin request sent"
                            } else {
                                "Long-press home screen → Widgets → NASME"
                            }
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        },
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = PulseCyan,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("pin_widget_button"),
                    ) {
                        Text("Add", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Quick Settings Shade Panel Tile Card
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, ElectricSky.copy(alpha = 0.45f)),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f).padding(end = 10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DashboardCustomize,
                            contentDescription = null,
                            tint = ElectricSky,
                            modifier = Modifier.size(24.dp),
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(
                                text = "Quick Settings Panel Tile",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "One-tap ON/OFF button right inside your notification shade",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    Button(
                        onClick = {
                            onAddQuickTile { msg ->
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ElectricSky,
                            contentColor = MaterialTheme.colorScheme.onSecondary,
                        ),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("add_qs_tile_button"),
                    ) {
                        Text("Add", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Collapsible Advanced Settings toggle (collapsed by default for simplicity)
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 58.dp)
                    .clickable { showAdvanced = !showAdvanced }
                    .testTag("toggle_advanced_settings"),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Tune,
                            contentDescription = null,
                            tint = PulseCyan,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(
                                text = "Advanced Settings (Optional)",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = if (showAdvanced) "Tap to hide manual controls" else "Already optimized — only open if you want manual tuning",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Icon(
                        imageVector = if (showAdvanced) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = if (showAdvanced) "Hide advanced settings" else "Show advanced settings",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            AnimatedVisibility(visible = showAdvanced) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Spacer(modifier = Modifier.height(14.dp))

                    com.example.ui.components.PrivacyShieldCard(
                        state = state,
                        onToggleFullProtection = onToggleFullProtection,
                        onToggleStealthAdBlocker = onToggleStealthAdBlocker,
                        onToggleSimShield = onToggleSimShield,
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    // Protocol Mode Section
                    SectionHeader(icon = Icons.Rounded.RocketLaunch, title = "Tunnel Protocol")
                    Spacer(modifier = Modifier.height(8.dp))
            ProtocolMode.entries.forEach { mode ->
                val selected = s.protocolMode == mode
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp)
                        .heightIn(min = 58.dp)
                        .clickable { onSelectProtocol(mode) }
                        .testTag("proto_${mode.name.lowercase()}"),
                    shape = MaterialTheme.shapes.small,
                    color = if (selected) MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(
                        1.dp,
                        if (selected) PulseCyan else MaterialTheme.colorScheme.outlineVariant,
                    ),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = mode.displayName,
                                style = MaterialTheme.typography.titleSmall,
                                color = if (selected) PulseCyan else MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = mode.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (selected) PulseCyan else MaterialTheme.colorScheme.surfaceContainerHigh,
                        ) {
                            Text(
                                text = mode.badge,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // DNS Resolver Section
            SectionHeader(icon = Icons.Rounded.Dns, title = "Encrypted DNS Resolver")
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DnsProvider.entries.forEach { provider ->
                    val selected = s.dnsProvider == provider
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 56.dp)
                            .clickable { onSelectDns(provider) }
                            .testTag("dns_${provider.name.lowercase()}"),
                        shape = MaterialTheme.shapes.small,
                        color = if (selected) MaterialTheme.colorScheme.secondaryContainer
                        else MaterialTheme.colorScheme.surfaceContainer,
                        border = BorderStroke(
                            1.dp,
                            if (selected) ElectricSky else MaterialTheme.colorScheme.outlineVariant,
                        ),
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = provider.displayName,
                                style = MaterialTheme.typography.titleSmall,
                                color = if (selected) ElectricSky else MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = provider.primaryIp,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Multi-Connection Load Balancer Card
            SectionHeader(icon = Icons.Rounded.Hub, title = "Multi-Connection Load Balancer")
            Spacer(modifier = Modifier.height(8.dp))
            val m = state.metrics
            val healthColor = when (m.poolHealth) {
                PoolHealth.HEALTHY -> SignalEmerald
                PoolHealth.DEGRADED -> SignalAmber
                PoolHealth.WARMING -> ElectricSky
                PoolHealth.SINGLE -> PulseCyan
                PoolHealth.OFFLINE -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, if (m.status == TunnelStatus.CONNECTED) healthColor.copy(alpha = 0.4f) else MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Tunnel Pool Strategy",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = healthColor.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, healthColor.copy(alpha = 0.4f)),
                        ) {
                            Text(
                                text = if (m.status == TunnelStatus.CONNECTED) {
                                    "${m.poolHealth.label} • ${m.activeTunnelCount}/${m.targetTunnelCount}"
                                } else {
                                    "${s.tunnelPoolSize}x configured"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = healthColor,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        LoadBalanceMode.entries.forEach { mode ->
                            val selected = s.loadBalanceMode == mode
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 52.dp)
                                    .clickable { onSelectLoadBalanceMode(mode) }
                                    .testTag("lb_mode_${mode.name.lowercase()}"),
                                shape = RoundedCornerShape(10.dp),
                                color = if (selected) MaterialTheme.colorScheme.primaryContainer
                                else MaterialTheme.colorScheme.surfaceContainerHigh,
                                border = BorderStroke(
                                    1.dp,
                                    if (selected) PulseCyan else MaterialTheme.colorScheme.outlineVariant,
                                ),
                            ) {
                                Column(
                                    modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    Text(
                                        text = mode.badge,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = if (selected) PulseCyan else MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = mode.displayName.substringBefore(" "),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = s.loadBalanceMode.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = PulseCyan,
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    // Live Pool Telemetry Strip
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PoolStatChip(
                            label = "Tunnels",
                            value = "${m.activeTunnelCount}/${if (m.status == TunnelStatus.CONNECTED) m.targetTunnelCount else s.tunnelPoolSize}",
                            modifier = Modifier.weight(1f),
                        )
                        PoolStatChip(
                            label = "TCP Flows",
                            value = "${m.activeTcpFlows} (pk ${m.peakTcpFlows})",
                            modifier = Modifier.weight(1f),
                        )
                        PoolStatChip(
                            label = "Retries",
                            value = "${m.retriedTcpFlows} / FO ${m.failoverCount}",
                            modifier = Modifier.weight(1f),
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    // Fine-tune Tunnel Pool Slider (1..8)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Parallel Tunnel Count",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "${s.tunnelPoolSize}x tunnels",
                            style = MaterialTheme.typography.labelLarge,
                            color = PulseCyan,
                        )
                    }
                    Slider(
                        value = s.tunnelPoolSize.toFloat(),
                        onValueChange = { onTunnelPoolChange(it.roundToInt()) },
                        onValueChangeFinished = onTunnelPoolChangeFinished,
                        valueRange = 1f..8f,
                        steps = 6,
                        colors = SliderDefaults.colors(
                            thumbColor = PulseCyan,
                            activeTrackColor = PulseCyan,
                        ),
                        modifier = Modifier.testTag("tunnel_pool_slider"),
                    )

                    SettingToggleRow(
                        title = "Auto-Retry & Pool Failover",
                        subtitle = "Retries stalled streams across healthy tunnels and rotates pool on repeated failures",
                        checked = s.loadBalanceFailover,
                        onCheckedChange = onToggleLoadBalanceFailover,
                        testTag = "toggle_lb_failover",
                    )

                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Distributes concurrent connections across multiple servers to reduce per-flow throttling and recover from drops. Cannot exceed your physical ISP line speed.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Turbo Speed & Filtering Card
            SectionHeader(icon = Icons.Rounded.Security, title = "Turbo Speed & Filtering")
            Spacer(modifier = Modifier.height(8.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {

                    // Adaptive MTU selector
                    Text(
                        text = "Adaptive MTU (Anti-Fragmentation)",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        MTU_OPTIONS.forEach { (value, label) ->
                            val selected = s.mtu == value
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .clickable { onSelectMtu(value) }
                                    .testTag("mtu_$value"),
                                shape = RoundedCornerShape(10.dp),
                                color = if (selected) MaterialTheme.colorScheme.primaryContainer
                                else MaterialTheme.colorScheme.surfaceContainerHigh,
                                border = BorderStroke(
                                    1.dp,
                                    if (selected) PulseCyan else MaterialTheme.colorScheme.outlineVariant,
                                ),
                            ) {
                                Column(
                                    modifier = Modifier.padding(vertical = 7.dp, horizontal = 4.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    Text(
                                        text = "$value",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = if (selected) PulseCyan else MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    // Parallel Connection Workers
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Parallel Connection Workers",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "${s.workerPoolSize}x",
                            style = MaterialTheme.typography.labelLarge,
                            color = PulseCyan,
                        )
                    }
                    Slider(
                        value = s.workerPoolSize.toFloat(),
                        onValueChange = { onWorkerPoolChange(it.roundToInt()) },
                        onValueChangeFinished = onWorkerPoolChangeFinished,
                        valueRange = 4f..16f,
                        steps = 11,
                        colors = SliderDefaults.colors(
                            thumbColor = PulseCyan,
                            activeTrackColor = PulseCyan,
                        ),
                        modifier = Modifier.testTag("worker_pool_slider"),
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    SettingToggleRow(
                        title = "In-Memory DNS Cache (256 entries)",
                        subtitle = "Instant <0.1ms replies for repeat domains (${state.metrics.dnsCacheHits} hits this session)",
                        checked = s.enableDnsCache,
                        onCheckedChange = onToggleDnsCache,
                        testTag = "toggle_dns_cache",
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    SettingToggleRow(
                        title = "Clean Verified Entries Only",
                        subtitle = "Skip ${state.usernameBugCount} repo entries containing b'...' username format bug",
                        checked = s.onlyCleanEntries,
                        onCheckedChange = onToggleCleanOnly,
                        testTag = "toggle_clean_only",
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    SettingToggleRow(
                        title = "HTTP Proxy Turbo Assist",
                        subtitle = "Routes browser/HTTP directly into Imadlibrary engine for maximum Mbps (Android 10+)",
                        checked = s.httpProxyAssist,
                        onCheckedChange = onToggleHttpAssist,
                        testTag = "toggle_http_assist",
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    SettingToggleRow(
                        title = "Fast Auto-Reconnect",
                        subtitle = "1-second retry pause when network switches or drops",
                        checked = s.autoReconnect,
                        onCheckedChange = onToggleAutoReconnect,
                        testTag = "toggle_auto_reconnect",
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    SettingToggleRow(
                        title = "R-TCP Bloat Guard",
                        subtitle = "Detects carrier RTT spikes during uploads and paces bulk bursts to keep ping flat",
                        checked = s.bufferbloatGuardEnabled,
                        onCheckedChange = onToggleBufferbloatGuard,
                        testTag = "toggle_bufferbloat_guard",
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    SettingToggleRow(
                        title = "Hedged Connect & DNS Race",
                        subtitle = "Races stalled opens (>450ms) & DNS across 2 tunnels to cut 4G+ timeouts",
                        checked = s.hedgedConnectEnabled,
                        onCheckedChange = onToggleHedgedConnect,
                        testTag = "toggle_hedged_connect",
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    SettingToggleRow(
                        title = "Bundle Data Saver (Eco)",
                        subtitle = "Marks VPN metered on Android 10+ (blocks Play Store & background HD preloads), stops duplicate DNS, & defaults SpeedTest to ~4 MB",
                        checked = s.dataSaverEnabled,
                        onCheckedChange = onToggleDataSaver,
                        testTag = "toggle_data_saver",
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    SettingToggleRow(
                        title = "C Native TUN Core (hev-socks5)",
                        subtitle = "Uses compiled C lwIP + epoll + pipeline engine (625 KB) for max speed & low battery when shields are off",
                        checked = s.nativeCTunnelEnabled,
                        onCheckedChange = onToggleNativeCTunnel,
                        testTag = "toggle_native_c_tunnel",
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    SettingToggleRow(
                        title = "SSH DPI Split (ByeDPI)",
                        subtitle = "Splits initial SSH-2.0- banner segment cleanly & quarantines dead/auth-fail nodes automatically",
                        checked = s.sshBannerSplitEnabled,
                        onCheckedChange = onToggleSshBannerSplit,
                        testTag = "toggle_ssh_banner_split",
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    SettingToggleRow(
                        title = "Dynamic Pool Auto-Scaling",
                        subtitle = "Auto-scales 2x -> 4x during heavy downloads and trims back down when idle",
                        checked = s.dynamicPoolScalingEnabled,
                        onCheckedChange = onToggleDynamicPoolScaling,
                        testTag = "toggle_dynamic_pool_scaling",
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    SettingToggleRow(
                        title = "TCP_QUICKACK & 8s Timeout",
                        subtitle = "Disables 40ms kernel Delayed ACK & cuts dead half-open mobile stalls to 8 seconds",
                        checked = s.tcpQuickAckEnabled,
                        onCheckedChange = onToggleTcpQuickAck,
                        testTag = "settings_toggle_tcp_quickack",
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    SettingToggleRow(
                        title = "Wi-Fi Low-Latency Lock",
                        subtitle = "Prevents Wi-Fi power-save sleep ping spikes during calls and gaming",
                        checked = s.lowLatencyWifiLockEnabled,
                        onCheckedChange = onToggleWifiLock,
                        testTag = "settings_toggle_wifi_lock",
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    SettingToggleRow(
                        title = "Happy Eyeballs Connect Race",
                        subtitle = "Races top 2 fastest EU nodes in parallel for instant lowest-ping connect",
                        checked = s.parallelStartRaceEnabled,
                        onCheckedChange = onToggleParallelRace,
                        testTag = "settings_toggle_parallel_race",
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Optional Root Kernel TCP Mode Card (honest real su detection)
            SectionHeader(icon = Icons.Rounded.Terminal, title = "Root Kernel TCP Mode (Optional)")
            Spacer(modifier = Modifier.height(8.dp))
            val rootCheck = state.rootCheck
            val rootBadgeColor = when {
                rootCheck.rootVerified -> SignalEmerald
                rootCheck.suBinaryFound -> SignalAmber
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            val rootBadgeText = when {
                rootCheck.rootVerified -> "Root Active"
                rootCheck.suBinaryFound -> "su Found"
                s.rootOptimizationEnabled -> "Waiting for Root"
                else -> "Not Rooted"
            }
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, if (rootCheck.rootVerified) SignalEmerald.copy(alpha = 0.45f) else MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Kernel BBR & Low-Latency Sysctl",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f).padding(end = 8.dp),
                        )
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = rootBadgeColor.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, rootBadgeColor.copy(alpha = 0.4f)),
                        ) {
                            Text(
                                text = rootBadgeText,
                                style = MaterialTheme.typography.labelSmall,
                                color = rootBadgeColor,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = rootCheck.detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    SettingToggleRow(
                        title = "Enable Root TCP Tuning",
                        subtitle = "Applies BBR + fq + tcp_notsent_lowat=16384 + FastOpen when rooted. Safe no-op without root.",
                        checked = s.rootOptimizationEnabled,
                        onCheckedChange = { enabled ->
                            onToggleRootOptimization(enabled) { msg ->
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            }
                        },
                        testTag = "toggle_root_mode",
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Button(
                        onClick = {
                            onCheckRoot { msg ->
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            }
                        },
                        enabled = !state.isCheckingRoot,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = PulseCyan,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("check_root_button"),
                    ) {
                        Text(
                            text = if (state.isCheckingRoot) "Checking Root..." else "Check Root & Kernel TCP",
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            // Live Tunnel Diagnostics Log
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SectionHeader(icon = Icons.Rounded.Terminal, title = "Tunnel Logs (${state.logs.size})")
                IconButton(
                    onClick = onClearLogs,
                    modifier = Modifier.testTag("clear_logs_button"),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = "Clear logs",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(modifier = Modifier.height(6.dp))

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 120.dp, max = 260.dp),
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                if (state.logs.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "Connect VPN to view live Imadlibrary tunnel notices.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .verticalScroll(rememberScrollState())
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        state.logs.asReversed().forEach { log ->
                            Text(
                                text = "[${Formatters.formatTime(log.timestampMs)}] ${log.tag}: ${log.message}",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (log.isError) SignalRed else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Developer Attribution Card
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, PulseCyan.copy(alpha = 0.35f)),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = "NASME",
                        style = MaterialTheme.typography.titleMedium,
                        color = PulseCyan,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "تطوير المهندس عماد الدين النسمة",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Imadlibrary 2MB Window • Multipath • AIR Router • DNS Cache",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(modifier = Modifier.height(20.dp))
        }
    }
}

@Composable
private fun SectionHeader(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = PulseCyan,
            modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
        )
    }
}

@Composable
private fun SettingToggleRow(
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
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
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
                checkedTrackColor = PulseCyan,
            ),
            modifier = Modifier.testTag(testTag),
        )
    }
}

@Composable
private fun PoolStatChip(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 7.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
            )
        }
    }
}
