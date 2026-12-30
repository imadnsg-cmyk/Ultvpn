package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.vpn.DnsResponseCache
import com.imad.library.ImadRegions
import com.imad.library.ImadServerStore
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @Test
    fun readStringsAndDeveloperCreditFromContext() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        val devName = context.getString(R.string.developer_name)
        assertTrue("Expected non-blank app_name", appName.isNotBlank())
        assertEquals("عماد الدين النسمة", devName)
    }

    @Test
    fun dnsCache_hitsCaseInsensitivelyAndPatchesTransactionId() {
        val cache = DnsResponseCache(maxEntries = 16)
        val queryLower = buildDnsQuery(txId = 0x1234, labels = listOf("example", "com"))
        val queryMixed = buildDnsQuery(txId = 0xABCD, labels = listOf("ExAmPlE", "CoM"))
        val response = buildDnsResponse(
            txId = 0x1234,
            labels = listOf("example", "com"),
            rcode = 0,
            anCount = 1,
            ttlSeconds = 120,
        )

        cache.put(queryLower, response)
        val cached = cache.get(queryMixed)
        assertNotNull("Expected cache hit for mixed-case query", cached)
        cached!!
        assertEquals(0xAB.toByte(), cached[0])
        assertEquals(0xCD.toByte(), cached[1])
        // Remaining payload must match the original cached DNS answer
        assertArrayEquals(
            response.copyOfRange(2, response.size),
            cached.copyOfRange(2, cached.size),
        )

        cache.clear()
        assertNull("Expected cache miss after clear()", cache.get(queryLower))
    }

    @Test
    fun dnsCache_skipsNegativeRcodeAndEmptyAnswers() {
        val cache = DnsResponseCache(maxEntries = 16)
        val query = buildDnsQuery(txId = 0x0042, labels = listOf("missing", "test"))

        val nxDomain = buildDnsResponse(
            txId = 0x0042,
            labels = listOf("missing", "test"),
            rcode = 3,
            anCount = 1,
            ttlSeconds = 60,
        )
        cache.put(query, nxDomain)
        assertNull("NXDOMAIN must not be cached", cache.get(query))

        val noAnswers = buildDnsResponse(
            txId = 0x0042,
            labels = listOf("missing", "test"),
            rcode = 0,
            anCount = 0,
            ttlSeconds = 60,
        )
        cache.put(query, noAnswers)
        assertNull("Empty answer responses must not be cached", cache.get(query))
    }

    @Test
    fun imadRegions_andServerStore_loadCleanServersFromAssets() {
        assertEquals("Fastest Auto", ImadRegions.regionName(""))
        assertEquals("⚡", ImadRegions.regionFlag(""))
        assertEquals("Germany", ImadRegions.regionName("de"))
        assertEquals("🇩🇪", ImadRegions.regionFlag("DE"))
        assertEquals("ZZ", ImadRegions.regionName("zz"))
        assertEquals("🌐", ImadRegions.regionFlag("zz"))

        val context = ApplicationProvider.getApplicationContext<Context>()
        val entries = ImadServerStore.loadFromAssets(context)
        assertEquals(300, entries.size)
        assertTrue(entries.all { it.sshPort == 22 && it.sshUsername.isNotBlank() && it.sshPassword.isNotBlank() })
    }

    @Test
    fun dnsCache_honorsGamingMinTtlFloor() {
        val cache = DnsResponseCache(maxEntries = 16)
        val query = buildDnsQuery(txId = 0x5511, labels = listOf("matchmaking", "riotgames", "com"))
        // Upstream sends a tiny 5s TTL; gaming mode floor of 120s must keep it cached cleanly
        val response = buildDnsResponse(
            txId = 0x5511,
            labels = listOf("matchmaking", "riotgames", "com"),
            rcode = 0,
            anCount = 1,
            ttlSeconds = 5,
        )
        cache.put(query, response, minTtlSeconds = 120L)
        val hit = cache.get(buildDnsQuery(txId = 0x7799, labels = listOf("matchmaking", "riotgames", "com")))
        assertNotNull("Expected DNS cache hit under 120s gaming TTL floor", hit)
        assertEquals(0x77.toByte(), hit!![0])
        assertEquals(0x99.toByte(), hit[1])
    }

    @Test
    fun realAssetProbeSelection_includesAllTier0AndTier1EuropeanHubs() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val entries = ImadServerStore.loadFromAssets(context)
        val selected = ImadServerStore.selectProbeCandidates(
            servers = entries,
            regionFilter = "",
            maxCandidates = 128,
        )
        assertEquals(128, selected.size)

        val totalIt = entries.count { it.region == "IT" && it.online }
        val totalRs = entries.count { it.region == "RS" && it.online }
        val totalAt = entries.count { it.region == "AT" && it.online }
        assertEquals(totalIt, selected.count { it.region == "IT" && it.online })
        assertEquals(totalRs, selected.count { it.region == "RS" && it.online })
        assertEquals(totalAt, selected.count { it.region == "AT" && it.online })
        assertTrue("Expected >= 15 DE nodes probed, got ${selected.count { it.region == "DE" }}", selected.count { it.region == "DE" } >= 15)

        val pkgInfo = context.packageManager.getPackageInfo(
            context.packageName,
            android.content.pm.PackageManager.GET_PERMISSIONS,
        )
        assertTrue(
            "WAKE_LOCK permission must be declared for WifiManager low-latency lock",
            pkgInfo.requestedPermissions?.contains(android.Manifest.permission.WAKE_LOCK) == true,
        )
    }

    private fun buildDnsQuery(txId: Int, labels: List<String>): ByteArray {
        val out = ArrayList<Byte>(32)
        out.add(((txId ushr 8) and 0xFF).toByte())
        out.add((txId and 0xFF).toByte())
        // Flags (standard query), QDCOUNT=1, AN=0, NS=0, AR=0
        out.addAll(listOf(0x01, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00).map { it.toByte() })
        for (label in labels) {
            out.add(label.length.toByte())
            label.toByteArray(Charsets.US_ASCII).forEach { out.add(it) }
        }
        out.add(0x00) // terminator
        // QTYPE=A (1), QCLASS=IN (1)
        out.addAll(listOf(0x00, 0x01, 0x00, 0x01).map { it.toByte() })
        return out.toByteArray()
    }

    private fun buildDnsResponse(
        txId: Int,
        labels: List<String>,
        rcode: Int,
        anCount: Int,
        ttlSeconds: Int,
    ): ByteArray {
        val out = ArrayList<Byte>(64)
        out.add(((txId ushr 8) and 0xFF).toByte())
        out.add((txId and 0xFF).toByte())
        // QR=1, RD=1, RA=1, RCODE
        out.add(0x81.toByte())
        out.add((0x80 or (rcode and 0x0F)).toByte())
        // QDCOUNT=1, ANCOUNT, NS=0, AR=0
        out.addAll(listOf(0x00, 0x01).map { it.toByte() })
        out.add(((anCount ushr 8) and 0xFF).toByte())
        out.add((anCount and 0xFF).toByte())
        out.addAll(listOf(0x00, 0x00, 0x00, 0x00).map { it.toByte() })
        for (label in labels) {
            out.add(label.length.toByte())
            label.toByteArray(Charsets.US_ASCII).forEach { out.add(it) }
        }
        out.add(0x00)
        out.addAll(listOf(0x00, 0x01, 0x00, 0x01).map { it.toByte() })
        repeat(anCount) {
            // Pointer to offset 12, TYPE=A, CLASS=IN, TTL, RDLENGTH=4, 1.1.1.1
            out.addAll(listOf(0xC0, 0x0C, 0x00, 0x01, 0x00, 0x01).map { it.toByte() })
            out.add(((ttlSeconds ushr 24) and 0xFF).toByte())
            out.add(((ttlSeconds ushr 16) and 0xFF).toByte())
            out.add(((ttlSeconds ushr 8) and 0xFF).toByte())
            out.add((ttlSeconds and 0xFF).toByte())
            out.addAll(listOf(0x00, 0x04, 0x01, 0x01, 0x01, 0x01).map { it.toByte() })
        }
        return out.toByteArray()
    }
}
