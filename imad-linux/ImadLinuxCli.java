import android.content.Context;
import com.imad.library.ImadRegions;
import com.imad.library.ImadServerEntry;
import com.imad.library.ImadServerStore;
import com.imad.library.ImadSshTunnelEngine;
import kotlin.Unit;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Desktop Linux CLI runner that executes the REAL, unmodified Imadlibrary AAR engine
 * (`com.imad.library.ImadSshTunnelEngine`) directly on Linux without Android or an emulator.
 */
public final class ImadLinuxCli {

    public static void main(String[] args) throws Exception {
        File assetsDir = new File("assets");
        String region = "";
        int poolSize = 2;
        boolean runTests = false;
        boolean testFailover = false;

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--assets" -> { if (i + 1 < args.length) assetsDir = new File(args[++i]); }
                case "--region" -> { if (i + 1 < args.length) region = args[++i].trim().toUpperCase(Locale.ROOT); }
                case "--pool" -> { if (i + 1 < args.length) poolSize = Math.max(1, Math.min(8, Integer.parseInt(args[++i]))); }
                case "--test" -> runTests = true;
                case "--test-failover" -> { runTests = true; testFailover = true; }
                case "--help", "-h" -> {
                    printUsage();
                    return;
                }
            }
        }

        Context ctx = new Context(assetsDir);
        List<ImadServerEntry> loaded = ImadServerStore.INSTANCE.loadFromAssets(ctx);
        System.out.println("=== Imadlibrary Linux Runner ===");
        System.out.println("Loaded servers: " + loaded.size() + " from " + assetsDir.getPath());
        System.out.println("Region filter : " + (region.isEmpty() ? "AUTO (fastest)" : region + " (" + ImadRegions.INSTANCE.regionName(region) + ")"));
        System.out.println("Tunnel pool   : " + poolSize + "x parallel SSH (2MB window)");
        System.out.println();

        final int targetPool = poolSize;
        CountDownLatch readyLatch = new CountDownLatch(1);
        AtomicInteger socksPort = new AtomicInteger(0);
        AtomicInteger httpPort = new AtomicInteger(0);
        AtomicInteger activeTunnels = new AtomicInteger(0);
        AtomicInteger failovers = new AtomicInteger(0);
        AtomicLong totalSent = new AtomicLong(0);
        AtomicLong totalRecv = new AtomicLong(0);
        AtomicReference<String> errorRef = new AtomicReference<>(null);
        AtomicReference<ImadServerEntry> primaryNode = new AtomicReference<>(null);

        ImadSshTunnelEngine engine = new ImadSshTunnelEngine(
                ctx,
                sock -> true, // Linux does not need VpnService.protect()
                true,         // Enable HTTP/HTTPS CONNECT Fast-Path proxy
                port -> {
                    socksPort.set(port);
                    readyLatch.countDown();
                    return Unit.INSTANCE;
                },
                port -> {
                    httpPort.set(port);
                    return Unit.INSTANCE;
                },
                (entry, handshakeMs) -> {
                    primaryNode.set(entry);
                    System.out.printf(
                            "[NODE] Connected %s %s (%s:%d) in %dms%n",
                            ImadRegions.INSTANCE.regionFlag(entry.getRegion()),
                            ImadRegions.INSTANCE.regionName(entry.getRegion()),
                            entry.getIp(),
                            entry.getSshPort(),
                            handshakeMs
                    );
                    return Unit.INSTANCE;
                },
                count -> {
                    activeTunnels.set(count);
                    System.out.println("[POOL] Active tunnels: " + count + "/" + targetPool);
                    return Unit.INSTANCE;
                },
                () -> {
                    failovers.incrementAndGet();
                    System.out.println("[FAILOVER] Event #" + failovers.get() + " triggered");
                    return Unit.INSTANCE;
                },
                (sent, recv) -> {
                    totalSent.addAndGet(sent);
                    totalRecv.addAndGet(recv);
                    return Unit.INSTANCE;
                },
                (tag, msg, isErr) -> {
                    System.out.println("[" + tag + (isErr ? "!" : "") + "] " + msg);
                    return Unit.INSTANCE;
                },
                reason -> {
                    if (readyLatch.getCount() > 0) {
                        errorRef.set(reason);
                        readyLatch.countDown();
                    } else {
                        System.out.println("[DISCONNECTED] " + reason);
                    }
                    return Unit.INSTANCE;
                }
        );

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try { engine.stop(); } catch (Throwable ignored) {}
        }));

        engine.start(Collections.emptyList(), region, "", poolSize);

        if (!readyLatch.await(30, TimeUnit.SECONDS)) {
            System.err.println("ERROR: Timed out waiting for Imadlibrary tunnel.");
            engine.stop();
            System.exit(1);
        }

        if (errorRef.get() != null) {
            System.err.println("ERROR: " + errorRef.get());
            engine.stop();
            System.exit(1);
        }

        int sPort = socksPort.get();
        int hPort = httpPort.get();
        System.out.println();
        System.out.println("LOCAL HTTP FAST-PATH : http://127.0.0.1:" + hPort);
        System.out.println("LOCAL SOCKS5 PROXY   : socks5h://127.0.0.1:" + sPort);
        System.out.println();

        if (!runTests) {
            System.out.println("Tunnel is LIVE. Use those proxies in Chrome/Firefox/curl. Press Ctrl+C to stop.");
            Thread.currentThread().join();
            return;
        }

        // Wait briefly so background pool workers expand to full poolSize
        long waitEnd = System.currentTimeMillis() + 6000L;
        while (activeTunnels.get() < poolSize && System.currentTimeMillis() < waitEnd) {
            Thread.sleep(200L);
        }

        String httpProxy = "http://127.0.0.1:" + hPort;
        String socksProxy = "socks5h://127.0.0.1:" + sPort;

        System.out.println("=== 1. Exit IP & Trace (HTTP Fast-Path vs SOCKS5) ===");
        String traceHttp = runCurl(new String[]{
                "curl", "-sS", "--max-time", "10", "-x", httpProxy, "https://cloudflare.com/cdn-cgi/trace"
        });
        printTraceSummary("HTTP Fast-Path", traceHttp);

        String traceSocks = runCurl(new String[]{
                "curl", "-sS", "--max-time", "10", "-x", socksProxy, "https://cloudflare.com/cdn-cgi/trace"
        });
        printTraceSummary("SOCKS5 Tunnel ", traceSocks);

        System.out.println();
        System.out.println("=== 2. Browsing Compatibility Check (via HTTP Fast-Path) ===");
        String[] urls = {
                "https://www.google.com/",
                "https://www.youtube.com/",
                "https://github.com/",
                "https://www.gstatic.com/generate_204",
                "https://chatgpt.com/"
        };
        for (String url : urls) {
            String out = runCurl(new String[]{
                    "curl", "-sS", "-o", "/dev/null", "--max-time", "10", "-x", httpProxy,
                    "-w", "%{http_code}|%{time_connect}|%{time_starttransfer}", url
            });
            String[] parts = out.trim().split("\\|");
            if (parts.length == 3) {
                double ttfbMs = parseDouble(parts[2]) * 1000.0;
                double connMs = parseDouble(parts[1]) * 1000.0;
                System.out.printf(Locale.US, "  %-38s HTTP %-3s  connect=%.1fms  TTFB=%.1fms%n", url, parts[0], connMs, ttfbMs);
            } else {
                System.out.printf("  %-38s FAIL (%s)%n", url, out.trim());
            }
        }

        System.out.println();
        System.out.println("=== 3. Warm HTTPS Ping & Jitter (5x keep-alive to gstatic generate_204) ===");
        String pingOut = runCurl(new String[]{
                "curl", "-sS", "-o", "/dev/null", "--max-time", "15", "-x", httpProxy,
                "-w", "%{time_starttransfer}\\n",
                "https://www.gstatic.com/generate_204",
                "https://www.gstatic.com/generate_204",
                "https://www.gstatic.com/generate_204",
                "https://www.gstatic.com/generate_204",
                "https://www.gstatic.com/generate_204"
        });
        List<Double> rtts = new ArrayList<>();
        for (String line : pingOut.split("\\R")) {
            double v = parseDouble(line.trim()) * 1000.0;
            if (v > 0) rtts.add(v);
        }
        if (rtts.size() >= 2) {
            List<Double> warm = rtts.subList(1, rtts.size());
            double avg = warm.stream().mapToDouble(Double::doubleValue).average().orElse(0);
            double min = warm.stream().mapToDouble(Double::doubleValue).min().orElse(0);
            double jitter = 0;
            for (int i = 1; i < warm.size(); i++) jitter += Math.abs(warm.get(i) - warm.get(i - 1));
            jitter = warm.size() > 1 ? jitter / (warm.size() - 1) : 0;
            System.out.printf(Locale.US, "  Cold req1=%.1fms | Warm min=%.1fms  avg=%.1fms  jitter=%.1fms%n",
                    rtts.get(0), min, avg, jitter);
        } else {
            System.out.println("  Ping raw: " + pingOut.trim());
        }

        System.out.println();
        System.out.println("=== 4. Speed Test (Download 10 MB + Upload 4 MB via HTTP Fast-Path) ===");
        String dlOut = runCurl(new String[]{
                "curl", "-sS", "-o", "/dev/null", "--max-time", "25", "-x", httpProxy,
                "-w", "%{speed_download}|%{size_download}|%{time_total}",
                "https://speed.cloudflare.com/__down?bytes=10000000"
        });
        printSpeedResult("Download (HTTP)", dlOut);

        String ulBash = runCommand(new String[]{
                "bash", "-lc",
                "head -c 4194304 /dev/zero | curl -sS -o /dev/null --max-time 25 -x " + httpProxy +
                        " -X POST --data-binary @- -w '%{speed_upload}|%{size_upload}|%{time_total}' https://speed.cloudflare.com/__up"
        });
        printSpeedResult("Upload   (HTTP)", ulBash);

        if (testFailover) {
            System.out.println();
            System.out.println("=== 5. Pool Failover Check ===");
            engine.triggerPoolFailover();
            Thread.sleep(2500L);
            String postTrace = runCurl(new String[]{
                    "curl", "-sS", "--max-time", "10", "-x", httpProxy, "https://cloudflare.com/cdn-cgi/trace"
            });
            printTraceSummary("After Failover ", postTrace);
        }

        Thread.sleep(500L);
        System.out.println();
        System.out.printf(Locale.US, "=== Summary ===%nActive tunnels: %d/%d | Failovers: %d | Engine bytes: ↑%.2f MB  ↓%.2f MB%n",
                activeTunnels.get(), poolSize, failovers.get(),
                totalSent.get() / (1024.0 * 1024.0),
                totalRecv.get() / (1024.0 * 1024.0));

        engine.stop();
        // Exit immediately because JSch/Executor daemon threads finish asynchronously
        System.exit(0);
    }

    private static void printTraceSummary(String label, String trace) {
        String ip = "?", loc = "?", colo = "?";
        for (String line : trace.split("\\R")) {
            if (line.startsWith("ip=")) ip = line.substring(3).trim();
            else if (line.startsWith("loc=")) loc = line.substring(4).trim();
            else if (line.startsWith("colo=")) colo = line.substring(5).trim();
        }
        System.out.printf("  %s -> ip=%s  loc=%s  colo=%s%n", label, ip, loc, colo);
    }

    private static void printSpeedResult(String label, String out) {
        String[] parts = out.trim().split("\\|");
        if (parts.length == 3) {
            double bytesPerSec = parseDouble(parts[0]);
            double mbps = (bytesPerSec * 8.0) / 1_000_000.0;
            double mb = parseDouble(parts[1]) / (1024.0 * 1024.0);
            double sec = parseDouble(parts[2]);
            System.out.printf(Locale.US, "  %s -> %.2f Mbps (%.2f MB in %.2fs)%n", label, mbps, mb, sec);
        } else {
            System.out.println("  " + label + " -> FAIL (" + out.trim() + ")");
        }
    }

    private static double parseDouble(String s) {
        try { return Double.parseDouble(s); } catch (Exception e) { return 0.0; }
    }

    private static String runCurl(String[] cmd) {
        return runCommand(cmd);
    }

    private static String runCommand(String[] cmd) {
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = br.readLine()) != null) {
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(line);
                }
            }
            p.waitFor(30, TimeUnit.SECONDS);
            return sb.toString();
        } catch (Exception e) {
            return "ERR: " + e.getMessage();
        }
    }

    private static void printUsage() {
        System.out.println("Usage: ./imad-linux/run-linux.sh [options]");
        System.out.println("  --pool <1..8>      Number of parallel SSH tunnels (default: 2)");
        System.out.println("  --region <CODE>    Region code filter, e.g. DE, GB, NL, US (default: AUTO)");
        System.out.println("  --test             Run live IP/browsing/ping/speed test suite then exit");
        System.out.println("  --test-failover    Also trigger pool failover and verify recovery");
    }
}
