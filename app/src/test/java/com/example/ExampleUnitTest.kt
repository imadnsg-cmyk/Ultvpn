package com.example

import com.example.data.AirNodeResult
import com.example.data.GameCatalog
import com.example.ui.components.Formatters
import com.imad.library.ImadRegions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExampleUnitTest {

    @Test
    fun airScore_penalizesJitterAndLoss() {
        val stable = AirNodeResult.computeScore(avgMs = 15.0, jitterMs = 0.5, lossCount = 0)
        val jittery = AirNodeResult.computeScore(avgMs = 12.0, jitterMs = 6.0, lossCount = 0)
        val lossy = AirNodeResult.computeScore(avgMs = 5.0, jitterMs = 0.2, lossCount = 1)

        assertEquals(16.0, stable, 0.0001)
        assertEquals(24.0, jittery, 0.0001)
        assertEquals(55.4, lossy, 0.0001)
        assertTrue("Stable node must outrank jittery node", stable < jittery)
        assertTrue("Jittery node must outrank lossy node", jittery < lossy)

        val gStable = AirNodeResult.computeGameScore(avgMs = 15.0, jitterMs = 0.4, p95SpreadMs = 1.0, lossCount = 0)
        val gSpiky = AirNodeResult.computeGameScore(avgMs = 13.0, jitterMs = 2.0, p95SpreadMs = 8.0, lossCount = 0)
        val gLossy = AirNodeResult.computeGameScore(avgMs = 10.0, jitterMs = 0.2, p95SpreadMs = 0.5, lossCount = 1)
        assertTrue("Low-jitter game node must beat spiky lower-avg node", gStable < gSpiky)
        assertTrue("Zero-loss game node must beat lossy node", gSpiky < gLossy)
    }

    @Test
    fun gameCatalog_profilesAreValidAndUnique() {
        val games = GameCatalog.ALL
        assertEquals(14, games.size)

        val ids = games.map { it.id }.toSet()
        assertEquals("Game profile IDs must be unique", games.size, ids.size)

        for (game in games) {
            assertTrue("Missing name for ${game.id}", game.name.isNotBlank())
            assertTrue("Missing packages for ${game.id}", game.packageNames.isNotEmpty())
            assertTrue("Blank package in ${game.id}", game.packageNames.all { it.isNotBlank() })
            assertTrue("Missing UDP ports for ${game.id}", game.udpPorts.isNotBlank())
            assertTrue(
                "MTU out of range for ${game.id}: ${game.recommendedMtu}",
                game.recommendedMtu in 1280..1500,
            )
            assertTrue(
                "Unknown region ${game.recommendedRegion} for ${game.id}",
                ImadRegions.REGIONS.containsKey(game.recommendedRegion),
            )
        }
    }

    @Test
    fun formatters_formatRatesBytesDurationAndMbps() {
        assertEquals("512 B/s", Formatters.formatRate(512L))
        assertEquals("50 KB/s", Formatters.formatRate(51_200L))
        assertEquals("2.00 Mbps", Formatters.formatRate(250_000L))
        assertEquals("25.0 Mbps", Formatters.formatRate(3_125_000L))

        assertEquals("500 B", Formatters.formatBytes(500L))
        assertEquals("2 KB", Formatters.formatBytes(2_048L))
        assertEquals("1.5 MB", Formatters.formatBytes(1_572_864L))
        assertEquals("2.00 GB", Formatters.formatBytes(2_147_483_648L))

        assertEquals("00:00:00", Formatters.formatDuration(-500L))
        assertEquals("01:02:03", Formatters.formatDuration(3_723_000L))

        assertEquals("125", Formatters.formatMbps(125.4))
        assertEquals("42.5", Formatters.formatMbps(42.54))
        assertEquals("3.14", Formatters.formatMbps(3.1415))
    }

    @Test
    fun priorityGames_includePubgAndWildRiftWithValidRegions() {
        val favorites = GameCatalog.ALL.filter { it.isFavorite }
        assertEquals(setOf("pubgm", "wildrift"), favorites.map { it.id }.toSet())

        for (game in favorites) {
            assertTrue("Missing server regions for ${game.id}", game.serverRegions.size >= 3)
            assertTrue("Missing tuning note for ${game.id}", game.tuningNote.isNotBlank())
            for (region in game.serverRegions) {
                assertTrue(
                    "Invalid server region $region for ${game.id}",
                    ImadRegions.REGIONS.containsKey(region),
                )
            }
        }

        val pubg = favorites.first { it.id == "pubgm" }
        val wildRift = favorites.first { it.id == "wildrift" }
        assertTrue(pubg.packageNames.contains("com.tencent.ig"))
        assertTrue(pubg.packageNames.contains("com.vng.pubgmobile"))
        assertTrue(wildRift.packageNames.contains("com.riotgames.league.wildrift"))
        assertTrue(wildRift.packageNames.contains("com.riotgames.league.wildriftvn"))
    }

    @Test
    fun udpBridge_classifiesPubgAndWildRiftPriorityPorts() {
        // PUBG Mobile
        assertTrue(com.example.vpn.TunToSocksBridge.isPriorityGamePort(7500))
        assertTrue(com.example.vpn.TunToSocksBridge.isPriorityGamePort(10012))
        assertTrue(com.example.vpn.TunToSocksBridge.isPriorityGamePort(17500))
        assertTrue(com.example.vpn.TunToSocksBridge.isPriorityGamePort(20001))

        // Wild Rift
        assertTrue(com.example.vpn.TunToSocksBridge.isPriorityGamePort(2099))
        assertTrue(com.example.vpn.TunToSocksBridge.isPriorityGamePort(5000))
        assertTrue(com.example.vpn.TunToSocksBridge.isPriorityGamePort(5222))
        assertTrue(com.example.vpn.TunToSocksBridge.isPriorityGamePort(8080))

        // Non-game traffic
        assertFalse(com.example.vpn.TunToSocksBridge.isPriorityGamePort(53))
        assertFalse(com.example.vpn.TunToSocksBridge.isPriorityGamePort(80))
        assertFalse(com.example.vpn.TunToSocksBridge.isPriorityGamePort(443))
        assertFalse(com.example.vpn.TunToSocksBridge.isPriorityGamePort(49152))
    }

    @Test
    fun smartAutoDefaults_tunedForSyriaAndGaming() {
        val defaults = com.example.data.VpnSettings()
        assertTrue(defaults.isSmartAuto)
        assertEquals("", defaults.selectedRegion)
        assertEquals(com.example.data.ProtocolMode.IMAD_TURBO, defaults.protocolMode)
        assertEquals(com.example.data.SpeedProfile.BALANCED, defaults.speedProfile)
        assertEquals(1320, defaults.mtu)
        assertEquals(2, defaults.tunnelPoolSize)
        assertEquals(10, defaults.workerPoolSize)
        assertEquals(com.example.data.LoadBalanceMode.BALANCED, defaults.loadBalanceMode)
        assertFalse(defaults.gameUdpDirectRelay)
        assertTrue(defaults.enableDnsCache)
        assertTrue(defaults.onlyCleanEntries)
        assertTrue(defaults.autoReconnect)

        val customized = defaults.copy(mtu = 1420)
        assertFalse(customized.isSmartAuto)
    }

    @Test
    fun imadProtocolModes_areDistinctAndUseTwoMegabyteWindow() {
        val badges = com.example.data.ProtocolMode.entries.map { it.badge }.toSet()
        assertEquals(com.example.data.ProtocolMode.entries.size, badges.size)
        assertEquals(64, com.example.vpn.PulseVpnService.SSH_CHANNEL_WINDOW_PACKETS)
        assertTrue(
            com.example.data.ProtocolMode.entries
                .filter { it.name.startsWith("IMAD_") }
                .all { it.displayName.contains("Imadlibrary") },
        )
        assertTrue(com.example.data.ProtocolMode.entries.contains(com.example.data.ProtocolMode.WARP_MASQUE))
        assertTrue(com.example.data.ProtocolMode.entries.contains(com.example.data.ProtocolMode.BYEDPI_DESYNC))
    }

    @Test
    fun zeroLeakUdpGuard_blocksQuicStunAndAllowsOnlyGamePorts() {
        // Must NEVER leak browsers, ChatGPT (QUIC/443), DNS, NTP, or WebRTC/STUN
        val blockedPorts = listOf(53, 80, 123, 443, 3478, 5349, 19302, 19305, 19309, 49152)
        for (port in blockedPorts) {
            assertFalse(
                "Port $port must NEVER bypass VPN tunnel",
                com.example.vpn.TunToSocksBridge.shouldBypassUdpForGame(port, allowGameUdpBypass = true),
            )
        }

        // Priority game ports bypass ONLY when toggle is ON
        assertTrue(com.example.vpn.TunToSocksBridge.shouldBypassUdpForGame(10012, allowGameUdpBypass = true))
        assertTrue(com.example.vpn.TunToSocksBridge.shouldBypassUdpForGame(5000, allowGameUdpBypass = true))
        assertFalse(com.example.vpn.TunToSocksBridge.shouldBypassUdpForGame(10012, allowGameUdpBypass = false))
        assertFalse(com.example.vpn.TunToSocksBridge.shouldBypassUdpForGame(5000, allowGameUdpBypass = false))
    }

    @Test
    fun loadBalancePolicy_computesConfigAcrossModesAndBounds() {
        val single = com.example.vpn.LoadBalancePolicy.computeImadPoolConfig(
            com.example.data.VpnSettings(tunnelPoolSize = 1, workerPoolSize = 4, loadBalanceFailover = true),
        )
        assertEquals(1, single.tunnelPoolSize)
        assertEquals(4, single.workerPoolSize)
        assertEquals(3000, single.serverAffinityGraceMs)
        assertEquals(1, single.maxConnectRetries)

        val spread = com.example.vpn.LoadBalancePolicy.computeImadPoolConfig(
            com.example.data.VpnSettings(tunnelPoolSize = 4, workerPoolSize = 6, loadBalanceFailover = true),
        )
        assertEquals(4, spread.tunnelPoolSize)
        assertEquals(8, spread.workerPoolSize) // raised to at least 2x tunnels
        assertEquals(16, spread.workerPoolMaxSize)
        assertEquals(500, spread.serverAffinityGraceMs)
        assertEquals(2, spread.maxConnectRetries)

        val clampedNoFailover = com.example.vpn.LoadBalancePolicy.computeImadPoolConfig(
            com.example.data.VpnSettings(tunnelPoolSize = 99, workerPoolSize = 1, loadBalanceFailover = false),
        )
        assertEquals(8, clampedNoFailover.tunnelPoolSize)
        assertEquals(16, clampedNoFailover.workerPoolSize)
        assertEquals(0, clampedNoFailover.maxConnectRetries)

        assertEquals(com.example.data.LoadBalanceMode.SINGLE, com.example.data.LoadBalanceMode.fromPoolSize(1))
        assertEquals(com.example.data.LoadBalanceMode.BALANCED, com.example.data.LoadBalanceMode.fromPoolSize(2))
        assertEquals(com.example.data.LoadBalanceMode.SPREAD, com.example.data.LoadBalanceMode.fromPoolSize(4))
        assertEquals(com.example.data.LoadBalanceMode.TURBO_POOL, com.example.data.LoadBalanceMode.fromPoolSize(6))
    }

    @Test
    fun loadBalancePolicy_gradesPoolHealthAndReconnectCooldown() {
        assertEquals(
            com.example.data.PoolHealth.OFFLINE,
            com.example.vpn.LoadBalancePolicy.computePoolHealth(false, 4, 4, 0),
        )
        assertEquals(
            com.example.data.PoolHealth.SINGLE,
            com.example.vpn.LoadBalancePolicy.computePoolHealth(true, 1, 1, 0),
        )
        assertEquals(
            com.example.data.PoolHealth.WARMING,
            com.example.vpn.LoadBalancePolicy.computePoolHealth(true, 4, 2, 0),
        )
        assertEquals(
            com.example.data.PoolHealth.HEALTHY,
            com.example.vpn.LoadBalancePolicy.computePoolHealth(true, 4, 4, 1),
        )
        assertEquals(
            com.example.data.PoolHealth.DEGRADED,
            com.example.vpn.LoadBalancePolicy.computePoolHealth(true, 4, 4, 3),
        )

        assertFalse(com.example.vpn.LoadBalancePolicy.shouldTriggerPoolReconnect(false, 10, 60_000L))
        assertFalse(com.example.vpn.LoadBalancePolicy.shouldTriggerPoolReconnect(true, 5, 60_000L))
        assertFalse(com.example.vpn.LoadBalancePolicy.shouldTriggerPoolReconnect(true, 6, 10_000L))
        assertTrue(com.example.vpn.LoadBalancePolicy.shouldTriggerPoolReconnect(true, 6, 25_000L))
    }

    @Test
    fun privacyShields_allThreeDefaultOff() {
        val defaults = com.example.data.VpnSettings()
        assertFalse(defaults.fullProtectionEnabled)
        assertFalse(defaults.stealthAdBlockerEnabled)
        assertFalse(defaults.simShieldEnabled)
        assertTrue(defaults.isSmartAuto)
    }

    @Test
    fun stealthAdBlocker_blocksAdsAndProtectsGamesChatGptAndAntiAdblock() {
        // Pure ads / popunders / trackers blocked
        assertTrue(com.example.vpn.StealthAdBlocker.shouldBlockAdDomain("ads.doubleclick.net"))
        assertTrue(com.example.vpn.StealthAdBlocker.shouldBlockAdDomain("popads.net"))
        assertTrue(com.example.vpn.StealthAdBlocker.shouldBlockAdDomain("sub.exoclick.com"))
        assertTrue(com.example.vpn.StealthAdBlocker.shouldBlockAdDomain("cdn.taboola.com"))

        // Essential apps, games, logins, videos & anti-adblock bait domains NEVER blocked
        assertFalse(com.example.vpn.StealthAdBlocker.shouldBlockAdDomain("chatgpt.com"))
        assertFalse(com.example.vpn.StealthAdBlocker.shouldBlockAdDomain("api.openai.com"))
        assertFalse(com.example.vpn.StealthAdBlocker.shouldBlockAdDomain("auth.riotgames.com"))
        assertFalse(com.example.vpn.StealthAdBlocker.shouldBlockAdDomain("edge.pvp.net"))
        assertFalse(com.example.vpn.StealthAdBlocker.shouldBlockAdDomain("client.rgpub.io"))
        assertFalse(com.example.vpn.StealthAdBlocker.shouldBlockAdDomain("pubgmobile.com"))
        assertFalse(com.example.vpn.StealthAdBlocker.shouldBlockAdDomain("rr1---sn.googlevideo.com"))
        assertFalse(com.example.vpn.StealthAdBlocker.shouldBlockAdDomain("googlesyndication.com"))
        assertFalse(com.example.vpn.StealthAdBlocker.shouldBlockAdDomain("fundingchoicesmessages.google.com"))
        assertFalse(com.example.vpn.StealthAdBlocker.shouldBlockAdDomain("example.com"))

        // Carrier/IP lookup trackers blocked only by carrier filter
        assertTrue(com.example.vpn.StealthAdBlocker.shouldBlockCarrierLeakDomain("api.ipify.org"))
        assertTrue(com.example.vpn.StealthAdBlocker.shouldBlockCarrierLeakDomain("opencellid.org"))
        assertFalse(com.example.vpn.StealthAdBlocker.shouldBlockCarrierLeakDomain("chatgpt.com"))
    }

    @Test
    fun stealthAdBlocker_parsesDnsQueryAndBuildsSyntheticReplies() {
        fun buildQuery(domain: String, qType: Int): ByteArray {
            val out = mutableListOf<Byte>()
            // TxID 0x1234, RD=1, QDCOUNT=1
            out.addAll(listOf(0x12, 0x34, 0x01, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00).map { it.toByte() })
            for (label in domain.split('.')) {
                out.add(label.length.toByte())
                out.addAll(label.toByteArray(Charsets.US_ASCII).toList())
            }
            out.add(0x00)
            out.add(((qType ushr 8) and 0xFF).toByte())
            out.add((qType and 0xFF).toByte())
            out.add(0x00)
            out.add(0x01) // IN
            return out.toByteArray()
        }

        val aQuery = buildQuery("ads.doubleclick.net", 1)
        assertEquals("ads.doubleclick.net", com.example.vpn.StealthAdBlocker.extractQueryDomain(aQuery))
        assertEquals(1, com.example.vpn.StealthAdBlocker.extractQueryType(aQuery))
        val aResp = com.example.vpn.StealthAdBlocker.buildBlockedDnsResponse(aQuery)!!
        assertEquals(0x12.toByte(), aResp[0])
        assertEquals(0x34.toByte(), aResp[1])
        assertEquals(1, aResp[7].toInt() and 0xFF) // ANCOUNT = 1
        assertEquals(0, aResp[aResp.size - 1].toInt() and 0xFF) // 0.0.0.0
        assertEquals(0, aResp[aResp.size - 4].toInt() and 0xFF)

        val aaaaQuery = buildQuery("ads.doubleclick.net", 28)
        val aaaaResp = com.example.vpn.StealthAdBlocker.buildBlockedDnsResponse(aaaaQuery)!!
        assertEquals(0, aaaaResp[7].toInt() and 0xFF) // NODATA (ANCOUNT = 0)
    }

    @Test
    fun simPrivacyInspector_computesHonestStealthScore() {
        val exposed = com.example.vpn.SimPrivacyInspector.computeStealthScore(
            simPresent = true,
            airplaneModeOn = false,
            vpnConnected = false,
            fullDeviceTunnel = false,
            udpBypassDisabled = false,
            simShieldEnabled = false,
        )
        val protectedWithSim = com.example.vpn.SimPrivacyInspector.computeStealthScore(
            simPresent = true,
            airplaneModeOn = false,
            vpnConnected = true,
            fullDeviceTunnel = true,
            udpBypassDisabled = true,
            simShieldEnabled = true,
        )
        val airplaneWifiNoSim = com.example.vpn.SimPrivacyInspector.computeStealthScore(
            simPresent = false,
            airplaneModeOn = true,
            vpnConnected = true,
            fullDeviceTunnel = true,
            udpBypassDisabled = true,
            simShieldEnabled = true,
        )
        assertEquals(0, exposed)
        assertEquals(70, protectedWithSim) // honest: never 100 while physical SIM is present
        assertEquals(100, airplaneWifiNoSim)
    }

    @Test
    fun quickSettingsTile_mapsStatesAndClickActionsWithoutUnavailableLock() {
        // Must remain clickable (STATE_ACTIVE) during CONNECTING/RECONNECTING so user can cancel
        assertEquals(
            android.service.quicksettings.Tile.STATE_ACTIVE,
            com.example.vpn.QuickTilePolicy.tileStateFor(com.example.data.TunnelStatus.CONNECTED),
        )
        assertEquals(
            android.service.quicksettings.Tile.STATE_ACTIVE,
            com.example.vpn.QuickTilePolicy.tileStateFor(com.example.data.TunnelStatus.CONNECTING),
        )
        assertEquals(
            android.service.quicksettings.Tile.STATE_ACTIVE,
            com.example.vpn.QuickTilePolicy.tileStateFor(com.example.data.TunnelStatus.RECONNECTING),
        )
        assertEquals(
            android.service.quicksettings.Tile.STATE_INACTIVE,
            com.example.vpn.QuickTilePolicy.tileStateFor(com.example.data.TunnelStatus.DISCONNECTED),
        )
        assertEquals(
            android.service.quicksettings.Tile.STATE_INACTIVE,
            com.example.vpn.QuickTilePolicy.tileStateFor(com.example.data.TunnelStatus.ERROR),
        )

        // Clicks toggle immediately
        assertEquals(
            com.example.vpn.QuickTileClickAction.CONNECT,
            com.example.vpn.QuickTilePolicy.actionForClick(com.example.data.TunnelStatus.DISCONNECTED),
        )
        assertEquals(
            com.example.vpn.QuickTileClickAction.CONNECT,
            com.example.vpn.QuickTilePolicy.actionForClick(com.example.data.TunnelStatus.ERROR),
        )
        assertEquals(
            com.example.vpn.QuickTileClickAction.DISCONNECT,
            com.example.vpn.QuickTilePolicy.actionForClick(com.example.data.TunnelStatus.CONNECTED),
        )
        assertEquals(
            com.example.vpn.QuickTileClickAction.DISCONNECT,
            com.example.vpn.QuickTilePolicy.actionForClick(com.example.data.TunnelStatus.CONNECTING),
        )
        assertEquals(
            com.example.vpn.QuickTileClickAction.DISCONNECT,
            com.example.vpn.QuickTilePolicy.actionForClick(com.example.data.TunnelStatus.RECONNECTING),
        )
        assertEquals(
            com.example.vpn.QuickTileClickAction.IGNORE,
            com.example.vpn.QuickTilePolicy.actionForClick(com.example.data.TunnelStatus.STOPPING),
        )
    }

    @Test
    fun tunBridge_handlesSeqWrapWindowScaleShiftAndTruncatedDns() {
        assertEquals(0, com.example.vpn.TunToSocksBridge.seqDiff(100L, 100L))
        assertEquals(32, com.example.vpn.TunToSocksBridge.seqDiff(0x00000010L, 0xFFFFFFF0L))
        assertEquals(-32, com.example.vpn.TunToSocksBridge.seqDiff(0xFFFFFFF0L, 0x00000010L))

        val synWithWs = byteArrayOf(
            0x02, 0x04, 0x05, 0xB4.toByte(), // MSS = 1460
            0x01,                             // NOP
            0x03, 0x03, 0x07,                 // Window Scale = 7
        )
        assertTrue(com.example.vpn.TunToSocksBridge.hasTcpWindowScaleOption(synWithWs, 0, synWithWs.size))
        assertEquals(7, com.example.vpn.TunToSocksBridge.parseTcpWindowScaleShift(synWithWs, 0, synWithWs.size))

        val synWithHighWs = byteArrayOf(0x03, 0x03, 0x12) // 18 clamped to RFC 1323 max 14
        assertEquals(14, com.example.vpn.TunToSocksBridge.parseTcpWindowScaleShift(synWithHighWs, 0, synWithHighWs.size))

        val synWithoutWs = byteArrayOf(
            0x02, 0x04, 0x05, 0xB4.toByte(), // MSS only
            0x00,                             // EOL
        )
        assertFalse(com.example.vpn.TunToSocksBridge.hasTcpWindowScaleOption(synWithoutWs, 0, synWithoutWs.size))
        assertEquals(null, com.example.vpn.TunToSocksBridge.parseTcpWindowScaleShift(synWithoutWs, 0, synWithoutWs.size))

        // Build DNS query for example.com type TXT (16) and verify TC=1 fallback response
        val query = byteArrayOf(
            0xAB.toByte(), 0xCD.toByte(), 0x01, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            0x07, 'e'.code.toByte(), 'x'.code.toByte(), 'a'.code.toByte(), 'm'.code.toByte(), 'p'.code.toByte(), 'l'.code.toByte(), 'e'.code.toByte(),
            0x03, 'c'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(), 0x00,
            0x00, 0x10, 0x00, 0x01,
        )
        val tcReply = com.example.vpn.TunToSocksBridge.buildTruncatedDnsResponse(query)!!
        assertEquals(query.size, tcReply.size)
        assertEquals(0xAB.toByte(), tcReply[0])
        assertEquals(0xCD.toByte(), tcReply[1])
        assertEquals(0x83.toByte(), tcReply[2]) // QR=1, TC=1, RD=1 preserved
        assertEquals(0, tcReply[7].toInt() and 0xFF) // ANCOUNT = 0
    }

    @Test
    fun tunnelStateHolder_accumulatesIncrementalDeltasAndDecaysIdleRates() {
        val holder = com.example.vpn.TunnelStateHolder
        holder.setStatus(com.example.data.TunnelStatus.DISCONNECTED)
        holder.setStatus(com.example.data.TunnelStatus.CONNECTING)
        holder.setStatus(com.example.data.TunnelStatus.CONNECTED)

        // Incremental deltas from multiple multipath tunnels must sum cleanly, never subtract or overwrite
        holder.recordBytesTransferred(sent = 1_000L, received = 4_000L, nowMs = 10_000L)
        assertEquals(1_000L, holder.metrics.value.bytesSent)
        assertEquals(4_000L, holder.metrics.value.bytesReceived)
        assertEquals(1_000L, holder.metrics.value.upBytesPerSec)
        assertEquals(4_000L, holder.metrics.value.downBytesPerSec)

        // Mid-window incremental report updates totals without losing earlier upload/download bytes
        holder.recordBytesTransferred(sent = 500L, received = 2_000L, nowMs = 10_500L)
        assertEquals(1_500L, holder.metrics.value.bytesSent)
        assertEquals(6_000L, holder.metrics.value.bytesReceived)

        // Smaller delta in second interval still adds to session totals (never becomes 0 B total)
        holder.recordBytesTransferred(sent = 250L, received = 1_000L, nowMs = 11_000L)
        assertEquals(1_750L, holder.metrics.value.bytesSent)
        assertEquals(7_000L, holder.metrics.value.bytesReceived)
        assertEquals(750L, holder.metrics.value.upBytesPerSec)
        assertEquals(3_000L, holder.metrics.value.downBytesPerSec)

        // Idle window tick decays live rate to 0 B/s while preserving session totals
        holder.sampleBandwidthWindow(nowMs = 12_000L)
        assertEquals(0L, holder.metrics.value.upBytesPerSec)
        assertEquals(0L, holder.metrics.value.downBytesPerSec)
        assertEquals(1_750L, holder.metrics.value.bytesSent)
        assertEquals(7_000L, holder.metrics.value.bytesReceived)
        assertEquals(4_000L, holder.metrics.value.peakDownBytesPerSec)

        // RECONNECTING preserves totals, DISCONNECTED resets cleanly
        holder.setStatus(com.example.data.TunnelStatus.RECONNECTING)
        assertEquals(1_750L, holder.metrics.value.bytesSent)
        assertEquals(7_000L, holder.metrics.value.bytesReceived)

        holder.setStatus(com.example.data.TunnelStatus.DISCONNECTED)
        assertEquals(0L, holder.metrics.value.bytesSent)
        assertEquals(0L, holder.metrics.value.bytesReceived)
        assertEquals(0L, holder.metrics.value.downBytesPerSec)
        assertEquals(0L, holder.metrics.value.upBytesPerSec)
    }

    @Test
    fun serverRepository_ranksSyriaNearestEuHubsBeforeUkAndUs() {
        val itTier = com.example.data.ServerRepository.regionDistanceTierForSyria("IT")
        val deTier = com.example.data.ServerRepository.regionDistanceTierForSyria("DE")
        val gbTier = com.example.data.ServerRepository.regionDistanceTierForSyria("GB")
        val usTier = com.example.data.ServerRepository.regionDistanceTierForSyria("US")

        assertTrue(itTier < deTier)
        assertTrue(deTier < gbTier)
        assertTrue(gbTier < usTier)
    }

    @Test
    fun localHttpProxyHandler_parsesConnectPlainHttpAndRejectsInvalid() {
        assertEquals("1.1.1.1" to 443, com.example.vpn.LocalHttpProxyHandler.parseHostPort("1.1.1.1:443", 443))
        assertEquals("example.com" to 80, com.example.vpn.LocalHttpProxyHandler.parseHostPort("example.com", 80))
        assertEquals("::1" to 8443, com.example.vpn.LocalHttpProxyHandler.parseHostPort("[::1]:8443", 443))
        assertEquals(null, com.example.vpn.LocalHttpProxyHandler.parseHostPort("bad host:443", 443))
        assertEquals(null, com.example.vpn.LocalHttpProxyHandler.parseHostPort("example.com:99999", 443))
        assertEquals(null, com.example.vpn.LocalHttpProxyHandler.parseHostPort("example.com:0", 443))

        val connectRaw = "CONNECT 1.1.1.1:443 HTTP/1.1\r\nHost: 1.1.1.1:443\r\nProxy-Connection: keep-alive\r\n\r\n"
        val connectReq = com.example.vpn.LocalHttpProxyHandler.readRequest(
            java.io.BufferedInputStream(connectRaw.byteInputStream(Charsets.US_ASCII)),
        ) as com.example.vpn.LocalHttpProxyHandler.Request.Connect
        assertEquals("1.1.1.1", connectReq.host)
        assertEquals(443, connectReq.port)

        val plainRaw = "GET http://example.com:8080/ping?x=1 HTTP/1.1\r\nHost: example.com:8080\r\nProxy-Connection: keep-alive\r\n\r\n"
        val plainReq = com.example.vpn.LocalHttpProxyHandler.readRequest(
            java.io.BufferedInputStream(plainRaw.byteInputStream(Charsets.US_ASCII)),
        ) as com.example.vpn.LocalHttpProxyHandler.Request.PlainHttp
        assertEquals("example.com", plainReq.host)
        assertEquals(8080, plainReq.port)
        val rewritten = String(plainReq.rewrittenHeaderBytes, Charsets.ISO_8859_1)
        assertTrue(rewritten.startsWith("GET /ping?x=1 HTTP/1.1\r\n"))
        assertFalse(rewritten.contains("Proxy-Connection", ignoreCase = true))
    }

    @Test
    fun gameTargetRegions_mapToValidImadRegions() {
        val targets = com.example.data.GameTargetRegion.entries
        assertTrue(targets.size >= 5)
        for (target in targets) {
            assertTrue(
                "Invalid primaryRegion ${target.primaryRegion} for ${target.name}",
                ImadRegions.REGIONS.containsKey(target.primaryRegion),
            )
            assertTrue("Empty fallbackRegions for ${target.name}", target.fallbackRegions.isNotEmpty())
            assertEquals(
                "First fallback should match primaryRegion for ${target.name}",
                target.primaryRegion,
                target.fallbackRegions.first(),
            )
            for (code in target.fallbackRegions) {
                assertTrue(
                    "Invalid fallback region $code for ${target.name}",
                    ImadRegions.REGIONS.containsKey(code),
                )
            }
        }
    }

    @Test
    fun speedTestDataMode_ecoSavesBundleOverFull() {
        val eco = com.example.data.SpeedTestDataMode.ECO
        val full = com.example.data.SpeedTestDataMode.FULL
        val ecoTotalMaxBytes = (eco.dlStreams * eco.dlBytesPerStream) + (eco.upStreams * eco.upBytesPerStream)
        val fullTotalMaxBytes = (full.dlStreams * full.dlBytesPerStream) + (full.upStreams * full.upBytesPerStream)

        assertEquals(4_000_000L, ecoTotalMaxBytes)
        assertEquals(22_000_000L, fullTotalMaxBytes)
        assertTrue("Eco mode must save >75% mobile data", ecoTotalMaxBytes * 4 < fullTotalMaxBytes)

        val defaults = com.example.data.VpnSettings()
        assertEquals(com.example.data.SpeedTestDataMode.ECO, defaults.speedTestDataMode)
        assertTrue(defaults.dataSaverEnabled)
        assertTrue(defaults.sshBannerSplitEnabled)
        assertTrue(defaults.nativeCTunnelEnabled)
        assertTrue(defaults.dynamicPoolScalingEnabled)
    }

    @Test
    fun sshQuarantine_quarantinesAuthFailAndClosedAndExpires() {
        com.imad.library.ImadSshTunnelEngine.clearQuarantine()
        val t0 = 1_000_000L
        assertTrue(com.imad.library.ImadSshTunnelEngine.quarantineIfBadNode("198.51.100.1", "Auth fail for methods 'password'", nowMs = t0))
        assertTrue(com.imad.library.ImadSshTunnelEngine.quarantineIfBadNode("198.51.100.2", "Session closed after handshake", nowMs = t0))
        assertFalse(com.imad.library.ImadSshTunnelEngine.quarantineIfBadNode("198.51.100.3", "Minor warning", nowMs = t0))

        assertTrue(com.imad.library.ImadSshTunnelEngine.isIpQuarantined("198.51.100.1", nowMs = t0 + 60_000L))
        assertTrue(com.imad.library.ImadSshTunnelEngine.isIpQuarantined("198.51.100.2", nowMs = t0 + 60_000L))
        assertFalse(com.imad.library.ImadSshTunnelEngine.isIpQuarantined("198.51.100.3", nowMs = t0 + 60_000L))
        assertFalse(com.imad.library.ImadSshTunnelEngine.isIpQuarantined("198.51.100.1", nowMs = t0 + 11 * 60_000L))
        com.imad.library.ImadSshTunnelEngine.clearQuarantine()
    }

    @Test
    fun hevTunnelBridge_generatesValidPipelineAndMapdnsYaml() {
        val yml = com.example.vpn.HevTunnelBridge.buildConfigYaml(socksPort = 41234, mtu = 1320)
        assertTrue(yml.contains("mtu: 1320"))
        assertTrue(yml.contains("port: 41234"))
        assertTrue(yml.contains("pipeline: true"))
        assertTrue(yml.contains("udp: 'tcp'"))
        assertTrue(yml.contains("address: ${com.example.vpn.HevTunnelBridge.MAPDNS_IPV4}"))
        assertTrue(yml.contains("network: 100.64.0.0"))
    }

    @Test
    fun kcptunBridge_estimatesFecOverheadAndBuildsValidArgs() {
        assertEquals(30, com.example.vpn.KcptunBridge.estimateFecOverheadPercent(10, 3))
        assertEquals(20, com.example.vpn.KcptunBridge.estimateFecOverheadPercent(10, 2))
        assertEquals(40, com.example.vpn.KcptunBridge.estimateFecOverheadPercent(10, 4))
        assertEquals(0, com.example.vpn.KcptunBridge.estimateFecOverheadPercent(0, 3))
        assertEquals(0, com.example.vpn.KcptunBridge.estimateFecOverheadPercent(10, 0))

        val cfg = com.example.vpn.KcptunBridge.Config(
            serverHost = "198.51.100.10",
            serverPort = 29900,
            key = "secret-key",
            crypt = "salsa20",
            mode = "fast3",
            mtu = 1350,
            dataShards = 10,
            parityShards = 3,
        )
        val args = com.example.vpn.KcptunBridge.buildCommandArgs(
            binaryPath = "/data/app/libkcptun.so",
            localTcpPort = 45001,
            localUdpRelayPort = 45002,
            config = cfg,
        )
        assertEquals("/data/app/libkcptun.so", args.first())
        assertTrue(args.contains("-l"))
        assertTrue(args.contains("127.0.0.1:45001"))
        assertTrue(args.contains("-r"))
        assertTrue(args.contains("127.0.0.1:45002"))
        assertTrue(args.contains("-key"))
        assertTrue(args.contains("secret-key"))
        assertTrue(args.contains("-crypt"))
        assertTrue(args.contains("salsa20"))
        assertTrue(args.contains("-mode"))
        assertTrue(args.contains("fast3"))
        assertTrue(args.contains("-datashard"))
        assertTrue(args.contains("-parityshard"))
        assertTrue(args.contains("-nocomp"))
        assertTrue(args.contains("-acknodelay"))
        assertTrue(args.contains("-dscp"))
        assertTrue(args.contains("46"))
    }

    @Test
    fun vpnSettings_gamingPingProDefaultsAndSmartAuto() {
        val defaults = com.example.data.VpnSettings()
        assertTrue(defaults.tcpQuickAckEnabled)
        assertTrue(defaults.lowLatencyWifiLockEnabled)
        assertTrue(defaults.parallelStartRaceEnabled)
        assertFalse(defaults.kcptunEnabled)
        assertEquals(29900, defaults.kcptunServerPort)
        assertEquals("fast3", defaults.kcptunMode)
        assertEquals("aes-128", defaults.kcptunCrypt)
        assertEquals(10, defaults.kcptunDataShards)
        assertEquals(3, defaults.kcptunParityShards)
        assertTrue("Default Gaming Ping Pro flags must keep Smart Auto true", defaults.isSmartAuto)

        assertFalse(
            "Enabling kcptun must mark custom mode (not Smart Auto)",
            defaults.copy(kcptunEnabled = true).isSmartAuto,
        )
        assertFalse(
            "Disabling TCP_QUICKACK must mark custom mode",
            defaults.copy(tcpQuickAckEnabled = false).isSmartAuto,
        )
    }

    @Test
    fun tunnelStateHolder_updatesAndResetsPingProMetrics() {
        com.example.vpn.TunnelStateHolder.setStatus(com.example.data.TunnelStatus.CONNECTED)
        com.example.vpn.TunnelStateHolder.updatePingProState(kcptunActive = true, wifiLockActive = true)
        val connected = com.example.vpn.TunnelStateHolder.metrics.value
        assertTrue(connected.kcptunActive)
        assertTrue(connected.wifiLockActive)

        com.example.vpn.TunnelStateHolder.setStatus(com.example.data.TunnelStatus.DISCONNECTED)
        val disconnected = com.example.vpn.TunnelStateHolder.metrics.value
        assertFalse(disconnected.kcptunActive)
        assertFalse(disconnected.wifiLockActive)
    }

    @Test
    fun imadServerStore_selectProbeCandidatesPreventsUkNlFromStarvingTier0Eu() {
        fun entry(region: String, idx: Int, lat: Int) = com.imad.library.ImadServerEntry(
            id = "${region}_$idx",
            ip = "198.51.$idx.${region.hashCode() and 0xFF}",
            region = region,
            sshPort = 22,
            sshUsername = "u",
            sshPassword = "p",
            sshHostKey = "",
            online = true,
            latencyMs = lat,
        )

        val entries = buildList {
            repeat(24) { add(entry("GB", it, 3)) }
            repeat(23) { add(entry("NL", it, 7)) }
            repeat(10) { add(entry("IT", it, 30)) }
            repeat(8) { add(entry("RS", it, 35)) }
            repeat(6) { add(entry("AT", it, 28)) }
            repeat(15) { add(entry("DE", it, 15)) }
            repeat(15) { add(entry("US", it, 85)) }
        }

        val selected = com.imad.library.ImadServerStore.selectProbeCandidates(
            servers = entries,
            regionFilter = "",
            maxCandidates = 72,
        )
        assertEquals(72, selected.size)
        assertEquals(10, selected.count { it.region == "IT" })
        assertEquals(8, selected.count { it.region == "RS" })
        assertEquals(6, selected.count { it.region == "AT" })
        assertTrue("Expected DE nodes well represented, got ${selected.count { it.region == "DE" }}", selected.count { it.region == "DE" } >= 10)
        assertEquals(1, selected.count { it.region == "US" })
    }

    @Test
    fun imadSocketTuner_defaultsToBestEffortDscpCs0ForTcp() {
        assertEquals(0x00, com.imad.library.ImadSocketTuner.DSCP_CS0)
        assertEquals(0xB8, com.imad.library.ImadSocketTuner.DSCP_EF_GAMING)
    }

    @Test
    fun usqueBridge_and_byeDpiBridge_buildValidCommandArgs() {
        val h3Args = com.example.vpn.UsqueBridge.buildSocksCommandArgs(
            binaryPath = "/data/libusque.so",
            runtimeConfigPath = "/files/usque_runtime.json",
            socksPort = 41001,
            relayPort = 41002,
            useHttp2 = false,
            mtu = 1320,
        )
        assertEquals("/data/libusque.so", h3Args.first())
        assertTrue(h3Args.contains("socks"))
        assertFalse("HTTP/3 mode must not pass --http2", h3Args.contains("--http2"))
        assertTrue(h3Args.contains("41001"))
        assertTrue(h3Args.contains("41002"))
        assertTrue(h3Args.contains("--always-reconnect"))
        assertTrue(h3Args.contains("--no-tunnel-ipv6"))
        assertFalse("Must preserve cert pinning (never pass --insecure)", h3Args.contains("--insecure"))
        assertEquals("162.159.198.1", com.example.vpn.UsqueBridge.stripEndpointPort("162.159.198.1:443"))
        assertEquals("162.159.198.2", com.example.vpn.UsqueBridge.stripEndpointPort(" 162.159.198.2 "))
        assertEquals("[2606:4700::1]", com.example.vpn.UsqueBridge.stripEndpointPort("[2606:4700::1]"))

        val warpHevYml = com.example.vpn.HevTunnelBridge.buildConfigYaml(
            socksPort = 41001,
            mtu = 1320,
            udpMode = "udp",
            pipeline = false,
        )
        assertTrue(warpHevYml.contains("udp: 'udp'"))
        assertTrue(warpHevYml.contains("pipeline: false"))

        val h2Args = com.example.vpn.UsqueBridge.buildSocksCommandArgs(
            binaryPath = "/data/libusque.so",
            runtimeConfigPath = "/files/usque_runtime.json",
            socksPort = 41003,
            relayPort = 41004,
            useHttp2 = true,
            mtu = 1600, // clamped to 1400
        )
        assertTrue(h2Args.contains("--http2"))
        assertTrue(h2Args.contains("1400"))

        val dpiArgs = com.example.vpn.ByeDpiBridge.buildCommandArgs(
            binaryPath = "/data/libciadpi.so",
            listenPort = 42001,
            strategy = com.example.data.ByeDpiStrategy.BALANCED,
        )
        assertEquals("/data/libciadpi.so", dpiArgs.first())
        assertTrue(dpiArgs.contains("127.0.0.1"))
        assertTrue(dpiArgs.contains("42001"))
        assertTrue(dpiArgs.contains("-U"))
        assertTrue(dpiArgs.contains("-s1+s"))
        assertTrue(dpiArgs.contains("-r1+s"))

        val defaults = com.example.data.VpnSettings()
        assertEquals(com.example.data.WarpTransport.AUTO, defaults.warpTransport)
        assertEquals(com.example.data.ByeDpiStrategy.BALANCED, defaults.byeDpiStrategy)
        assertFalse(defaults.copy(protocolMode = com.example.data.ProtocolMode.WARP_MASQUE).isSmartAuto)
        assertFalse(defaults.copy(protocolMode = com.example.data.ProtocolMode.BYEDPI_DESYNC).isSmartAuto)
    }

    @Test
    fun imadSshTunnelEngine_decideMultiHopWinner_picksStrictlyFasterPath() {
        assertTrue(com.imad.library.ImadSshTunnelEngine.decideMultiHopWinner(oneHopRttMs = 84L, twoHopRttMs = 62L))
        assertFalse(com.imad.library.ImadSshTunnelEngine.decideMultiHopWinner(oneHopRttMs = 34L, twoHopRttMs = 38L))
        assertFalse(com.imad.library.ImadSshTunnelEngine.decideMultiHopWinner(oneHopRttMs = 50L, twoHopRttMs = 50L))
        assertFalse(com.imad.library.ImadSshTunnelEngine.decideMultiHopWinner(oneHopRttMs = 40L, twoHopRttMs = -1L))
        assertTrue(com.imad.library.ImadSshTunnelEngine.decideMultiHopWinner(oneHopRttMs = -1L, twoHopRttMs = 60L))

        val defaults = com.example.data.VpnSettings()
        assertFalse(defaults.smartMultiHopEnabled)
        assertEquals("DE", defaults.relayExitRegion)
        assertFalse(defaults.copy(smartMultiHopEnabled = true).isSmartAuto)
    }
}
