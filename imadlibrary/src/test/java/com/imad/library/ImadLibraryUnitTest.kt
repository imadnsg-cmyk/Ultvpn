package com.imad.library

import com.jcraft.jsch.ImadJschHandshake
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream

class ImadLibraryUnitTest {

    @Test
    fun handshakeConstants_useFull2MbWindow() {
        assertEquals(2 * 1024 * 1024, ImadJschHandshake.LOCAL_WINDOW_BYTES)
        assertEquals(32768, ImadJschHandshake.LOCAL_MAX_PACKET)
    }

    @Test
    fun localHttpProxy_parsesConnectAndPlainHttpCleanly() {
        assertEquals("1.1.1.1" to 443, ImadLocalHttpProxy.parseHostPort("1.1.1.1:443", 443))
        assertEquals("::1" to 8443, ImadLocalHttpProxy.parseHostPort("[::1]:8443", 443))
        assertEquals(null, ImadLocalHttpProxy.parseHostPort("bad host:443", 443))
        assertEquals(null, ImadLocalHttpProxy.parseHostPort("example.com:99999", 443))

        val connectRaw = "CONNECT 1.1.1.1:443 HTTP/1.1\r\nHost: 1.1.1.1:443\r\nProxy-Connection: keep-alive\r\n\r\n"
        val connectReq = ImadLocalHttpProxy.readRequest(
            BufferedInputStream(connectRaw.byteInputStream(Charsets.US_ASCII)),
        ) as ImadLocalHttpProxy.Request.Connect
        assertEquals("1.1.1.1", connectReq.host)
        assertEquals(443, connectReq.port)

        val plainRaw = "GET http://example.com:8080/ping?x=1 HTTP/1.1\r\nHost: example.com:8080\r\nProxy-Connection: keep-alive\r\n\r\n"
        val plainReq = ImadLocalHttpProxy.readRequest(
            BufferedInputStream(plainRaw.byteInputStream(Charsets.US_ASCII)),
        ) as ImadLocalHttpProxy.Request.PlainHttp
        assertEquals("example.com", plainReq.host)
        assertEquals(8080, plainReq.port)
        val rewritten = String(plainReq.rewrittenHeaderBytes, Charsets.ISO_8859_1)
        assertTrue(rewritten.startsWith("GET /ping?x=1 HTTP/1.1\r\n"))
        assertFalse(rewritten.contains("Proxy-Connection", ignoreCase = true))
    }

    @Test
    fun serverStore_parsesCleanServersAndSkipsMalformedEntries() {
        val sampleJson = """
            [
              {
                "id": "srv_gb_1",
                "ip": "172.237.117.123",
                "region": "GB",
                "sshPort": 22,
                "sshUsername": "psiphon_ssh_clean",
                "sshPassword": "secret",
                "sshHostKey": "AAAAB3NzaC1yc2E=",
                "sshOpen": true,
                "initialOnline": true,
                "initialLatencyMs": 4
              },
              {
                "id": "srv_bug",
                "ip": "5.254.80.204",
                "region": "AT",
                "sshPort": 22,
                "sshUsername": "b'psiphon_ssh_bug'",
                "sshPassword": "secret",
                "sshHostKey": ""
              }
            ]
        """.trimIndent()
        val parsed = ImadServerStore.parseServersJson(sampleJson)
        assertEquals(1, parsed.size)
        assertEquals("172.237.117.123", parsed[0].ip)
        assertEquals("GB", parsed[0].region)
        assertEquals(22, parsed[0].sshPort)
    }
}
