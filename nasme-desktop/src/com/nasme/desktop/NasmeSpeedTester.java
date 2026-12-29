package com.nasme.desktop;

import java.io.BufferedInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Pure-Java real Cloudflare speed test (no curl required — works identically on Windows & Linux Mint).
 * Measures exit IP/colo, warm HTTPS ping & jitter, download Mbps (10MB), and upload Mbps (4MB).
 */
public final class NasmeSpeedTester {

    public interface Listener {
        void onProgress(String phase, double progress, double liveMbps,
                        double pingMs, double jitterMs, double dlMbps, double ulMbps,
                        String exitIp, String colo);
    }

    public static final class Result {
        public final boolean viaVpn;
        public final double pingMs;
        public final double jitterMs;
        public final double downloadMbps;
        public final double uploadMbps;
        public final String exitIp;
        public final String colo;
        public final String error;

        public Result(boolean viaVpn, double pingMs, double jitterMs,
                      double downloadMbps, double uploadMbps,
                      String exitIp, String colo, String error) {
            this.viaVpn = viaVpn;
            this.pingMs = pingMs;
            this.jitterMs = jitterMs;
            this.downloadMbps = downloadMbps;
            this.uploadMbps = uploadMbps;
            this.exitIp = exitIp;
            this.colo = colo;
            this.error = error;
        }
    }

    private NasmeSpeedTester() {}

    public static Result run(int httpProxyPort, Listener listener) {
        boolean viaVpn = httpProxyPort > 0;
        Proxy proxy = viaVpn
                ? new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", httpProxyPort))
                : Proxy.NO_PROXY;

        double pingMs = 0, jitterMs = 0, dlMbps = 0, ulMbps = 0;
        String exitIp = "", colo = "";

        try {
            // 1. Trace (Exit IP + Cloudflare colo)
            listener.onProgress("TRACE", 0.05, 0, 0, 0, 0, 0, "", "");
            String trace = fetchText("https://cloudflare.com/cdn-cgi/trace", proxy, 10_000);
            for (String line : trace.split("\\R")) {
                if (line.startsWith("ip=")) exitIp = line.substring(3).trim();
                else if (line.startsWith("colo=")) colo = line.substring(5).trim();
            }

            // 2. Warm Ping + Jitter (1 warmup + 6 measured keep-alive probes)
            listener.onProgress("PING", 0.12, 0, 0, 0, 0, 0, exitIp, colo);
            List<Double> rtts = new ArrayList<>();
            for (int i = 0; i < 7; i++) {
                long t0 = System.nanoTime();
                HttpURLConnection conn = open("https://www.gstatic.com/generate_204", proxy, 8_000);
                conn.setRequestProperty("Connection", "keep-alive");
                int code = conn.getResponseCode();
                drain(conn.getInputStream());
                double ms = (System.nanoTime() - t0) / 1_000_000.0;
                if (i >= 1 && code >= 200 && code < 400) {
                    rtts.add(ms);
                    double avg = rtts.stream().mapToDouble(Double::doubleValue).average().orElse(0);
                    double jit = computeJitter(rtts);
                    listener.onProgress("PING", 0.12 + (i / 7.0) * 0.16, 0, avg, jit, 0, 0, exitIp, colo);
                }
            }
            if (!rtts.isEmpty()) {
                pingMs = rtts.stream().mapToDouble(Double::doubleValue).average().orElse(0);
                jitterMs = computeJitter(rtts);
            }

            // 3. Download 10 MB
            long totalDl = 10_000_000L;
            listener.onProgress("DOWNLOAD", 0.30, 0, pingMs, jitterMs, 0, 0, exitIp, colo);
            HttpURLConnection dlConn = open("https://speed.cloudflare.com/__down?bytes=" + totalDl, proxy, 20_000);
            long dlStart = System.nanoTime();
            long dlBytes = 0;
            long lastNotify = dlStart;
            byte[] buf = new byte[32 * 1024];
            try (InputStream in = new BufferedInputStream(dlConn.getInputStream(), 64 * 1024)) {
                int n;
                while ((n = in.read(buf)) >= 0) {
                    dlBytes += n;
                    long now = System.nanoTime();
                    if (now - lastNotify > 120_000_000L) {
                        double sec = Math.max(0.001, (now - dlStart) / 1_000_000_000.0);
                        double mbps = (dlBytes * 8.0) / (sec * 1_000_000.0);
                        double frac = Math.min(1.0, dlBytes / (double) totalDl);
                        listener.onProgress("DOWNLOAD", 0.30 + frac * 0.35, mbps, pingMs, jitterMs, mbps, 0, exitIp, colo);
                        lastNotify = now;
                    }
                }
            }
            double dlSec = Math.max(0.001, (System.nanoTime() - dlStart) / 1_000_000_000.0);
            dlMbps = (dlBytes * 8.0) / (dlSec * 1_000_000.0);

            // 4. Upload 4 MB
            long totalUl = 4L * 1024 * 1024;
            listener.onProgress("UPLOAD", 0.68, 0, pingMs, jitterMs, dlMbps, 0, exitIp, colo);
            HttpURLConnection ulConn = open("https://speed.cloudflare.com/__up", proxy, 20_000);
            ulConn.setRequestMethod("POST");
            ulConn.setDoOutput(true);
            ulConn.setFixedLengthStreamingMode(totalUl);
            ulConn.setRequestProperty("Content-Type", "application/octet-stream");
            byte[] chunk = new byte[32 * 1024];
            long ulStart = System.nanoTime();
            long ulBytes = 0;
            lastNotify = ulStart;
            try (OutputStream out = ulConn.getOutputStream()) {
                while (ulBytes < totalUl) {
                    int writeLen = (int) Math.min(chunk.length, totalUl - ulBytes);
                    out.write(chunk, 0, writeLen);
                    ulBytes += writeLen;
                    long now = System.nanoTime();
                    if (now - lastNotify > 120_000_000L) {
                        double sec = Math.max(0.001, (now - ulStart) / 1_000_000_000.0);
                        double mbps = (ulBytes * 8.0) / (sec * 1_000_000.0);
                        double frac = Math.min(1.0, ulBytes / (double) totalUl);
                        listener.onProgress("UPLOAD", 0.68 + frac * 0.28, mbps, pingMs, jitterMs, dlMbps, mbps, exitIp, colo);
                        lastNotify = now;
                    }
                }
                out.flush();
            }
            drain(ulConn.getInputStream());
            double ulSec = Math.max(0.001, (System.nanoTime() - ulStart) / 1_000_000_000.0);
            ulMbps = (ulBytes * 8.0) / (ulSec * 1_000_000.0);

            listener.onProgress("DONE", 1.0, dlMbps, pingMs, jitterMs, dlMbps, ulMbps, exitIp, colo);
            return new Result(viaVpn, pingMs, jitterMs, dlMbps, ulMbps, exitIp, colo, "");
        } catch (Throwable t) {
            String msg = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
            listener.onProgress("FAILED", 0.0, 0, pingMs, jitterMs, dlMbps, ulMbps, exitIp, colo);
            return new Result(viaVpn, pingMs, jitterMs, dlMbps, ulMbps, exitIp, colo, msg);
        }
    }

    private static double computeJitter(List<Double> rtts) {
        if (rtts.size() < 2) return 0;
        double sum = 0;
        for (int i = 1; i < rtts.size(); i++) {
            sum += Math.abs(rtts.get(i) - rtts.get(i - 1));
        }
        return sum / (rtts.size() - 1);
    }

    private static HttpURLConnection open(String url, Proxy proxy, int timeoutMs) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection(proxy);
        conn.setConnectTimeout(timeoutMs);
        conn.setReadTimeout(timeoutMs);
        conn.setUseCaches(false);
        conn.setRequestProperty("User-Agent", "NASME-Desktop/1.0");
        return conn;
    }

    private static String fetchText(String url, Proxy proxy, int timeoutMs) throws Exception {
        HttpURLConnection conn = open(url, proxy, timeoutMs);
        try (InputStream in = conn.getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static void drain(InputStream in) {
        if (in == null) return;
        try (InputStream s = in) {
            byte[] buf = new byte[4096];
            while (s.read(buf) >= 0) {
                // discard
            }
        } catch (Throwable ignored) {}
    }

    public static String formatMbps(double mbps) {
        if (mbps >= 100) return String.format(Locale.US, "%.0f", mbps);
        if (mbps >= 10) return String.format(Locale.US, "%.1f", mbps);
        return String.format(Locale.US, "%.2f", mbps);
    }
}
