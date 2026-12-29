package com.nasme.desktop;

import android.content.Context;
import com.imad.library.ImadRegions;
import com.imad.library.ImadServerEntry;
import com.imad.library.ImadServerStore;
import com.imad.library.ImadSshTunnelEngine;
import kotlin.Unit;

import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import java.awt.GraphicsEnvironment;
import java.awt.image.BufferedImage;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Entry point for NASME Desktop (Windows 10/11 & Linux Mint).
 * Default: Launches the dark cyberpunk Swing GUI.
 * Flags:
 *   --test         Runs a live headless connectivity, ping & speed test using the embedded engine.
 *   --render-check Instantiates GUI primitives offscreen to verify no runtime UI errors.
 */
public final class NasmeMain {

    public static void main(String[] args) throws Exception {
        boolean testMode = false;
        boolean renderCheck = false;
        String region = "";
        int pool = 2;

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--test" -> testMode = true;
                case "--render-check" -> renderCheck = true;
                case "--region" -> { if (i + 1 < args.length) region = args[++i].trim().toUpperCase(Locale.ROOT); }
                case "--pool" -> { if (i + 1 < args.length) pool = Math.max(1, Math.min(6, Integer.parseInt(args[++i]))); }
                default -> {}
            }
        }

        // Enable crisp text anti-aliasing on both Windows and Linux Mint
        System.setProperty("awt.useSystemAAFontSettings", "on");
        System.setProperty("swing.aatext", "true");

        Context ctx = new Context(); // loads /assets/imad_servers.json directly from JAR!
        List<ImadServerEntry> servers = ImadServerStore.INSTANCE.loadFromAssets(ctx);

        if (renderCheck) {
            BufferedImage icon = NasmeIconGenerator.createIcon(128);
            System.out.println("RENDER_CHECK_OK servers=" + servers.size() + " icon=" + icon.getWidth() + "x" + icon.getHeight());
            return;
        }

        if (testMode || GraphicsEnvironment.isHeadless()) {
            runHeadlessTest(ctx, servers, region, pool);
            return;
        }

        try {
            UIManager.setLookAndFeel(UIManager.getCrossPlatformLookAndFeelClassName());
        } catch (Throwable ignored) {}

        SwingUtilities.invokeLater(() -> {
            try {
                NasmeFrame frame = new NasmeFrame(ctx, servers);
                frame.setVisible(true);
            } catch (Throwable t) {
                t.printStackTrace();
                JOptionPane.showMessageDialog(null,
                        "Failed to start NASME:\n" + t.getMessage(),
                        "NASME Error", JOptionPane.ERROR_MESSAGE);
                System.exit(1);
            }
        });
    }

    private static void runHeadlessTest(Context ctx, List<ImadServerEntry> servers, String region, int pool) throws Exception {
        System.out.println("=== NASME Desktop Self-Test ===");
        System.out.println("Embedded servers: " + servers.size());
        System.out.println("Mode: " + (region.isEmpty() ? "AUTO (Best Auto)" : region) + " | Pool: " + pool + "x");

        CountDownLatch ready = new CountDownLatch(1);
        AtomicInteger httpPort = new AtomicInteger(0);
        AtomicInteger socksPort = new AtomicInteger(0);
        AtomicReference<String> err = new AtomicReference<>(null);

        ImadSshTunnelEngine eng = new ImadSshTunnelEngine(
                ctx,
                sock -> true,
                true,
                port -> { socksPort.set(port); return Unit.INSTANCE; },
                port -> { httpPort.set(port); ready.countDown(); return Unit.INSTANCE; },
                (entry, ms) -> {
                    System.out.printf("[NODE] %s (%s) handshake=%dms%n",
                            ImadRegions.INSTANCE.regionName(entry.getRegion()), entry.getIp(), ms);
                    return Unit.INSTANCE;
                },
                count -> { System.out.println("[POOL] Active tunnels=" + count); return Unit.INSTANCE; },
                () -> { System.out.println("[FAILOVER]"); return Unit.INSTANCE; },
                (s, r) -> Unit.INSTANCE,
                (tag, msg, isErr) -> { System.out.println("[" + tag + "] " + msg); return Unit.INSTANCE; },
                reason -> { err.set(reason); ready.countDown(); return Unit.INSTANCE; }
        );

        eng.start(Collections.emptyList(), region, "", pool);
        if (!ready.await(35, TimeUnit.SECONDS) || err.get() != null || httpPort.get() <= 0) {
            System.err.println("FAIL: " + (err.get() != null ? err.get() : "timeout"));
            eng.stop();
            System.exit(1);
        }

        NasmeSpeedTester.Result r = NasmeSpeedTester.run(httpPort.get(),
                (phase, prog, mbps, ping, jit, dl, ul, ip, colo) -> {});
        System.out.printf(Locale.US,
                "RESULT viaVpn=%s ip=%s colo=%s ping=%.1fms jitter=%.1fms dl=%.2fMbps ul=%.2fMbps err=%s%n",
                r.viaVpn, r.exitIp, r.colo, r.pingMs, r.jitterMs, r.downloadMbps, r.uploadMbps, r.error);
        eng.stop();
        System.exit(r.error.isEmpty() ? 0 : 1);
    }
}
