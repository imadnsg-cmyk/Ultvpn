package com.example.vpn

import java.io.BufferedInputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Lightweight localhost HTTP/HTTPS CONNECT proxy parser used by [NativeSshEngine]
 * so OkHttp / Chrome bypass the userspace TUN TCP/IP stack and SOCKS5 loopback hop.
 */
internal object LocalHttpProxyHandler {
    private const val MAX_HEADER_BYTES = 16 * 1024
    private const val MAX_LINE_BYTES = 4 * 1024

    sealed interface Request {
        val host: String
        val port: Int

        data class Connect(
            override val host: String,
            override val port: Int,
        ) : Request

        data class PlainHttp(
            override val host: String,
            override val port: Int,
            val rewrittenHeaderBytes: ByteArray,
        ) : Request
    }

    fun readRequest(cin: BufferedInputStream): Request? {
        val requestLine = readAsciiLine(cin) ?: return null
        if (requestLine.isBlank()) return null

        val parts = requestLine.split(' ')
        if (parts.size < 3) return null
        val method = parts[0].uppercase(Locale.US)
        val target = parts[1]
        val version = parts[2]

        val headers = ArrayList<String>(12)
        var totalBytes = requestLine.length
        while (true) {
            val line = readAsciiLine(cin) ?: return null
            if (line.isEmpty()) break
            totalBytes += line.length + 2
            if (totalBytes > MAX_HEADER_BYTES) return null
            headers.add(line)
        }

        if (method == "CONNECT") {
            val hostPort = parseHostPort(target, defaultPort = 443) ?: return null
            return Request.Connect(host = hostPort.first, port = hostPort.second)
        }

        // Plain HTTP proxy request (absolute URI or Host header)
        val uriInfo = parseAbsoluteHttpTarget(target, headers) ?: return null
        val sb = StringBuilder(totalBytes + 32)
        sb.append(method).append(' ').append(uriInfo.path).append(' ').append(version).append("\r\n")
        for (h in headers) {
            if (h.startsWith("Proxy-Connection:", ignoreCase = true) ||
                h.startsWith("Proxy-Authorization:", ignoreCase = true)
            ) {
                continue
            }
            sb.append(h).append("\r\n")
        }
        sb.append("\r\n")
        return Request.PlainHttp(
            host = uriInfo.host,
            port = uriInfo.port,
            rewrittenHeaderBytes = sb.toString().toByteArray(StandardCharsets.ISO_8859_1),
        )
    }

    fun writeConnectEstablished(cout: OutputStream) {
        cout.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
        cout.flush()
    }

    fun writeError(socket: Socket, statusCode: Int, reason: String) {
        runCatching {
            val out = socket.getOutputStream()
            val msg = "HTTP/1.1 $statusCode $reason\r\nConnection: close\r\nContent-Length: 0\r\n\r\n"
            out.write(msg.toByteArray(StandardCharsets.US_ASCII))
            out.flush()
        }
    }

    private data class HttpUriInfo(val host: String, val port: Int, val path: String)

    private fun parseAbsoluteHttpTarget(target: String, headers: List<String>): HttpUriInfo? {
        if (target.startsWith("http://", ignoreCase = true)) {
            val withoutScheme = target.substring(7)
            val slashIdx = withoutScheme.indexOf('/')
            val authority = if (slashIdx >= 0) withoutScheme.substring(0, slashIdx) else withoutScheme
            val path = if (slashIdx >= 0) withoutScheme.substring(slashIdx) else "/"
            val hp = parseHostPort(authority, defaultPort = 80) ?: return null
            return HttpUriInfo(hp.first, hp.second, path)
        }
        if (target.startsWith("/")) {
            val hostHeader = headers.firstOrNull { it.startsWith("Host:", ignoreCase = true) }
                ?.substringAfter(':')
                ?.trim()
                ?: return null
            val hp = parseHostPort(hostHeader, defaultPort = 80) ?: return null
            return HttpUriInfo(hp.first, hp.second, target)
        }
        return null
    }

    internal fun parseHostPort(authority: String, defaultPort: Int): Pair<String, Int>? {
        val trimmed = authority.trim()
        if (trimmed.isEmpty()) return null

        val host: String
        val port: Int
        if (trimmed.startsWith('[')) {
            val closeIdx = trimmed.indexOf(']')
            if (closeIdx <= 1) return null
            host = trimmed.substring(1, closeIdx)
            val rest = trimmed.substring(closeIdx + 1)
            port = if (rest.isEmpty()) {
                defaultPort
            } else if (rest.startsWith(':')) {
                rest.substring(1).toIntOrNull() ?: return null
            } else {
                return null
            }
        } else {
            val colonIdx = trimmed.lastIndexOf(':')
            if (colonIdx > 0) {
                host = trimmed.substring(0, colonIdx)
                port = trimmed.substring(colonIdx + 1).toIntOrNull() ?: return null
            } else {
                host = trimmed
                port = defaultPort
            }
        }
        if (host.isBlank() || host.contains('\r') || host.contains('\n') || host.contains(' ')) return null
        if (port !in 1..65535) return null
        return host to port
    }

    private fun readAsciiLine(input: InputStream): String? {
        val sb = StringBuilder(64)
        while (true) {
            val b = input.read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) {
                val len = sb.length
                if (len > 0 && sb[len - 1] == '\r') {
                    sb.setLength(len - 1)
                }
                return sb.toString()
            }
            if (sb.length >= MAX_LINE_BYTES) throw EOFException("HTTP header line too long")
            sb.append(b.toChar())
        }
    }
}
