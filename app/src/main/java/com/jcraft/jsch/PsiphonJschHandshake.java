package com.jcraft.jsch;

import java.nio.charset.StandardCharsets;

/**
 * Minimal helper placed in com.jcraft.jsch to access package-private
 * Session.write(Packet) and Channel window sizing without reflection.
 */
public final class PsiphonJschHandshake {
    private static final int LOCAL_WINDOW_BYTES = 2 * 1024 * 1024; // 2 MB OpenSSH window
    private static final int LOCAL_MAX_PACKET = 32768;

    private PsiphonJschHandshake() {}

    /**
     * Sends RFC 4254 SSH_MSG_GLOBAL_REQUEST "psiphon-handshake" with raw UTF-8 JSON bytes
     * (no 4-byte string length prefix, matching Go x/crypto/ssh SendRequest wire format).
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
     * Configures a ChannelDirectTCPIP with a full 2 MB local SSH receive window
     * and 32 KB max packet size before connecting.
     */
    public static void tuneChannelWindow(ChannelDirectTCPIP channel) {
        channel.lwsize_max = LOCAL_WINDOW_BYTES;
        channel.lwsize = LOCAL_WINDOW_BYTES;
        channel.lmpsize = LOCAL_MAX_PACKET;
    }
}
