package com.jcraft.jsch;

import java.nio.charset.StandardCharsets;

/**
 * Core Imadlibrary protocol helper placed in com.jcraft.jsch to access package-private
 * Session.write(Packet) and ChannelDirectTCPIP window sizing without reflection.
 */
public final class ImadJschHandshake {
    public static final int LOCAL_WINDOW_BYTES = 2 * 1024 * 1024; // 2 MB OpenSSH window
    public static final int LOCAL_MAX_PACKET = 32768;

    private ImadJschHandshake() {}

    /**
     * Sends RFC 4254 SSH_MSG_GLOBAL_REQUEST "psiphon-handshake" with raw UTF-8 JSON bytes
     * (without 4-byte length prefix) required to unlock direct-tcpip forwarding channels.
     */
    public static void sendHandshake(Session session, String jsonPayload) throws Exception {
        byte[] nameBytes = "psiphon-handshake".getBytes(StandardCharsets.US_ASCII);
        byte[] payloadBytes = jsonPayload.getBytes(StandardCharsets.UTF_8);
        Buffer buf = new Buffer(payloadBytes.length + nameBytes.length + 64);
        Packet packet = new Packet(buf);
        packet.reset();
        buf.putByte((byte) Session.SSH_MSG_GLOBAL_REQUEST);
        buf.putString(nameBytes);
        buf.putByte((byte) 1); // want_reply = true
        buf.putByte(payloadBytes);
        session.write(packet);
    }

    /**
     * Configures ChannelDirectTCPIP with a full 2 MB local SSH receive window
     * (eliminating the 128 KB single-stream throughput bottleneck).
     */
    public static void tuneChannelWindow(ChannelDirectTCPIP channel) {
        channel.lwsize_max = LOCAL_WINDOW_BYTES;
        channel.lwsize = LOCAL_WINDOW_BYTES;
        channel.lmpsize = LOCAL_MAX_PACKET;
    }
}
