package com.example.vpn

import com.imad.library.ImadLocalHttpProxy
import java.io.BufferedInputStream
import java.io.OutputStream
import java.net.Socket

/**
 * Thin adapter delegating to [ImadLocalHttpProxy] in `:imadlibrary`.
 */
internal object LocalHttpProxyHandler {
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

    fun readRequest(cin: BufferedInputStream): Request? = when (val req = ImadLocalHttpProxy.readRequest(cin)) {
        is ImadLocalHttpProxy.Request.Connect -> Request.Connect(req.host, req.port)
        is ImadLocalHttpProxy.Request.PlainHttp -> Request.PlainHttp(req.host, req.port, req.rewrittenHeaderBytes)
        null -> null
    }

    fun writeConnectEstablished(cout: OutputStream) = ImadLocalHttpProxy.writeConnectEstablished(cout)

    fun writeError(socket: Socket, statusCode: Int, reason: String) =
        ImadLocalHttpProxy.writeError(socket, statusCode, reason)

    internal fun parseHostPort(authority: String, defaultPort: Int): Pair<String, Int>? =
        ImadLocalHttpProxy.parseHostPort(authority, defaultPort)
}
