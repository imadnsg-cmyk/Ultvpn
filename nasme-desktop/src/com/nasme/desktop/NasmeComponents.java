package com.nasme.desktop;

import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.Timer;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.LinearGradientPaint;
import java.awt.Polygon;
import java.awt.RadialGradientPaint;
import java.awt.RenderingHints;
import java.awt.geom.Arc2D;
import java.awt.geom.GeneralPath;
import java.awt.geom.Point2D;
import java.awt.geom.RoundRectangle2D;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Custom dark cyberpunk Swing UI primitives matching the NASME Android app aesthetic.
 */
public final class NasmeComponents {

    private NasmeComponents() {}

    public static final class Palette {
        public static final Color BG = new Color(0x08, 0x0D, 0x1A);
        public static final Color SURFACE = new Color(0x0E, 0x16, 0x28);
        public static final Color CARD = new Color(0x13, 0x1D, 0x33);
        public static final Color CARD_HIGH = new Color(0x1A, 0x27, 0x42);
        public static final Color BORDER = new Color(0x25, 0x35, 0x56);
        public static final Color CYAN = new Color(0x00, 0xE5, 0xFF);
        public static final Color SKY = new Color(0x38, 0xBD, 0xF8);
        public static final Color EMERALD = new Color(0x10, 0xE8, 0x9F);
        public static final Color AMBER = new Color(0xFF, 0xB7, 0x4D);
        public static final Color RED = new Color(0xFF, 0x52, 0x52);
        public static final Color TEXT = new Color(0xEB, 0xF2, 0xFC);
        public static final Color MUTED = new Color(0x8D, 0x9F, 0xBC);
    }

    public enum Status {
        DISCONNECTED, CONNECTING, CONNECTED, RECONNECTING, STOPPING, ERROR
    }

    public static Font uiFont(int style, float size) {
        return new Font(Font.SANS_SERIF, style, Math.round(size));
    }

    public static String formatRate(long bytesPerSec) {
        if (bytesPerSec < 1024L) return bytesPerSec + " B/s";
        if (bytesPerSec < 125_000L) return String.format(Locale.US, "%.0f KB/s", bytesPerSec / 1024.0);
        double mbps = (bytesPerSec * 8.0) / 1_000_000.0;
        if (mbps >= 100) return String.format(Locale.US, "%.0f Mbps", mbps);
        if (mbps >= 10) return String.format(Locale.US, "%.1f Mbps", mbps);
        return String.format(Locale.US, "%.2f Mbps", mbps);
    }

    public static String formatBytes(long bytes) {
        if (bytes < 1024L) return bytes + " B";
        if (bytes < 1024L * 1024L) return String.format(Locale.US, "%.0f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024L * 1024L) return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
        return String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0));
    }

    public static String formatDuration(long ms) {
        if (ms <= 0) return "00:00:00";
        long totalSec = ms / 1000L;
        long h = totalSec / 3600L;
        long m = (totalSec % 3600L) / 60L;
        long s = totalSec % 60L;
        return String.format(Locale.US, "%02d:%02d:%02d", h, m, s);
    }

    public static class RoundedCard extends JPanel {
        private final int radius;
        private Color fill;
        private Color stroke;

        public RoundedCard(int radius, Color fill, Color stroke) {
            this.radius = radius;
            this.fill = fill;
            this.stroke = stroke;
            setOpaque(false);
        }

        public void setBorderColor(Color c) {
            this.stroke = c;
            repaint();
        }

        public void setFillColor(Color c) {
            this.fill = c;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            RoundRectangle2D rr = new RoundRectangle2D.Float(0.5f, 0.5f, getWidth() - 1f, getHeight() - 1f, radius, radius);
            g2.setColor(fill);
            g2.fill(rr);
            if (stroke != null) {
                g2.setColor(stroke);
                g2.setStroke(new BasicStroke(1.1f));
                g2.draw(rr);
            }
            g2.dispose();
            super.paintComponent(g);
        }
    }

    public static class PillBadge extends JLabel {
        private Color bg;
        private Color border;

        public PillBadge(String text, Color fg, Color bg, Color border) {
            super(text, CENTER);
            this.bg = bg;
            this.border = border;
            setForeground(fg);
            setFont(uiFont(Font.BOLD, 11.5f));
            setOpaque(false);
        }

        public void update(String text, Color fg, Color bg, Color border) {
            setText(text);
            setForeground(fg);
            this.bg = bg;
            this.border = border;
            repaint();
        }

        @Override
        public Dimension getPreferredSize() {
            Dimension d = super.getPreferredSize();
            return new Dimension(d.width + 22, Math.max(26, d.height + 10));
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            RoundRectangle2D rr = new RoundRectangle2D.Float(0.5f, 0.5f, getWidth() - 1f, getHeight() - 1f, getHeight(), getHeight());
            g2.setColor(bg);
            g2.fill(rr);
            if (border != null) {
                g2.setColor(border);
                g2.setStroke(new BasicStroke(1f));
                g2.draw(rr);
            }
            g2.dispose();
            super.paintComponent(g);
        }
    }

    public static class StyledButton extends JButton {
        private Color bg;
        private Color hoverBg;
        private int radius = 12;

        public StyledButton(String text, Color bg, Color fg) {
            super(text);
            this.bg = bg;
            this.hoverBg = brighten(bg, 1.12f);
            setForeground(fg);
            setFont(uiFont(Font.BOLD, 12.5f));
            setContentAreaFilled(false);
            setFocusPainted(false);
            setBorderPainted(false);
            setOpaque(false);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        }

        public void setBgColor(Color c) {
            this.bg = c;
            this.hoverBg = brighten(c, 1.12f);
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            Color fill = !isEnabled() ? new Color(bg.getRed(), bg.getGreen(), bg.getBlue(), 80)
                    : (getModel().isRollover() ? hoverBg : bg);
            RoundRectangle2D rr = new RoundRectangle2D.Float(0, 0, getWidth(), getHeight(), radius, radius);
            g2.setColor(fill);
            g2.fill(rr);
            g2.dispose();
            super.paintComponent(g);
        }

        private static Color brighten(Color c, float factor) {
            return new Color(
                    Math.min(255, Math.round(c.getRed() * factor)),
                    Math.min(255, Math.round(c.getGreen() * factor)),
                    Math.min(255, Math.round(c.getBlue() * factor)),
                    c.getAlpha()
            );
        }
    }

    /** Big glowing hero Connect/Disconnect orb with pulsing halo & power glyph. */
    public static class ConnectOrbButton extends JButton {
        private Status status = Status.DISCONNECTED;
        private String elapsed = "";
        private float phase = 0f;
        private final Timer animTimer;

        public ConnectOrbButton() {
            setContentAreaFilled(false);
            setFocusPainted(false);
            setBorderPainted(false);
            setOpaque(false);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setPreferredSize(new Dimension(210, 210));
            setMinimumSize(new Dimension(190, 190));

            animTimer = new Timer(45, e -> {
                phase += (status == Status.CONNECTING || status == Status.RECONNECTING) ? 0.14f : 0.05f;
                if (phase > Math.PI * 200) phase = 0f;
                repaint();
            });
            animTimer.start();
        }

        public void setStatus(Status status, String elapsed) {
            this.status = status;
            this.elapsed = elapsed == null ? "" : elapsed;
            repaint();
        }

        public void stopAnimation() {
            animTimer.stop();
        }

        private Color accentColor() {
            return switch (status) {
                case CONNECTED -> Palette.EMERALD;
                case CONNECTING, RECONNECTING -> Palette.AMBER;
                case ERROR -> Palette.RED;
                case STOPPING -> Palette.MUTED;
                case DISCONNECTED -> Palette.CYAN;
            };
        }

        private String mainLabel() {
            return switch (status) {
                case CONNECTED -> "CONNECTED";
                case CONNECTING -> "CONNECTING";
                case RECONNECTING -> "RETRYING";
                case STOPPING -> "STOPPING";
                case ERROR -> "RETRY";
                case DISCONNECTED -> "CONNECT";
            };
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

            int size = Math.min(getWidth(), getHeight());
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            float outerR = size * 0.46f;
            float orbR = size * 0.34f;
            Color acc = accentColor();
            float pulse = (float) (0.5 + 0.5 * Math.sin(phase));

            // Soft radial ambient glow
            RadialGradientPaint glow = new RadialGradientPaint(
                    new Point2D.Float(cx, cy), outerR,
                    new float[]{0f, 0.65f, 1f},
                    new Color[]{
                            new Color(acc.getRed(), acc.getGreen(), acc.getBlue(), Math.round(70 + 35 * pulse)),
                            new Color(acc.getRed(), acc.getGreen(), acc.getBlue(), Math.round(25 + 15 * pulse)),
                            new Color(acc.getRed(), acc.getGreen(), acc.getBlue(), 0)
                    }
            );
            g2.setPaint(glow);
            g2.fillOval(Math.round(cx - outerR), Math.round(cy - outerR), Math.round(outerR * 2), Math.round(outerR * 2));

            // Pulsing outer ring
            float ringR = orbR + 10f + pulse * 6f;
            g2.setColor(new Color(acc.getRed(), acc.getGreen(), acc.getBlue(), status == Status.CONNECTED ? 110 : 70));
            g2.setStroke(new BasicStroke(2f));
            g2.drawOval(Math.round(cx - ringR), Math.round(cy - ringR), Math.round(ringR * 2), Math.round(ringR * 2));

            // Spinning progress arc when connecting
            if (status == Status.CONNECTING || status == Status.RECONNECTING) {
                g2.setColor(acc);
                g2.setStroke(new BasicStroke(3.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                float startDeg = (float) (Math.toDegrees(phase * 1.9) % 360.0);
                g2.draw(new Arc2D.Float(cx - (orbR + 7), cy - (orbR + 7), (orbR + 7) * 2, (orbR + 7) * 2, startDeg, 100, Arc2D.OPEN));
            }

            // Orb body gradient
            Color topFill = getModel().isRollover() ? new Color(0x1E, 0x2F, 0x52) : new Color(0x14, 0x22, 0x3D);
            g2.setPaint(new GradientPaint(cx, cy - orbR, topFill, cx, cy + orbR, new Color(0x0B, 0x13, 0x24)));
            g2.fillOval(Math.round(cx - orbR), Math.round(cy - orbR), Math.round(orbR * 2), Math.round(orbR * 2));

            // Crisp orb border
            g2.setColor(new Color(acc.getRed(), acc.getGreen(), acc.getBlue(), getModel().isRollover() ? 240 : 190));
            g2.setStroke(new BasicStroke(2.8f));
            g2.drawOval(Math.round(cx - orbR), Math.round(cy - orbR), Math.round(orbR * 2), Math.round(orbR * 2));

            // Power symbol
            float iconY = cy - (elapsed.isEmpty() ? 10f : 16f);
            float pr = 16f;
            g2.setColor(acc);
            g2.setStroke(new BasicStroke(3.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g2.draw(new Arc2D.Float(cx - pr, iconY - pr, pr * 2, pr * 2, 128, 284, Arc2D.OPEN));
            g2.drawLine(Math.round(cx), Math.round(iconY - pr - 3), Math.round(cx), Math.round(iconY - 2));

            // Label
            g2.setFont(uiFont(Font.BOLD, 12.5f));
            String lbl = mainLabel();
            FontMetrics fm = g2.getFontMetrics();
            g2.setColor(Palette.TEXT);
            g2.drawString(lbl, cx - fm.stringWidth(lbl) / 2f, iconY + pr + 20f);

            // Elapsed time or tap hint
            String sub = !elapsed.isEmpty() ? elapsed : (status == Status.DISCONNECTED ? "Tap to start" : "");
            if (!sub.isEmpty()) {
                g2.setFont(uiFont(Font.PLAIN, 11f));
                fm = g2.getFontMetrics();
                g2.setColor(Palette.MUTED);
                g2.drawString(sub, cx - fm.stringWidth(sub) / 2f, iconY + pr + 36f);
            }

            g2.dispose();
        }
    }

    /** Real-time dual-line throughput sparkline chart. */
    public static class SparklinePanel extends JPanel {
        private final List<Long> down = new ArrayList<>();
        private final List<Long> up = new ArrayList<>();
        private static final int MAX_POINTS = 36;

        public SparklinePanel() {
            setOpaque(false);
            setPreferredSize(new Dimension(280, 56));
        }

        public void addSample(long downBps, long upBps) {
            down.add(downBps);
            up.add(upBps);
            while (down.size() > MAX_POINTS) down.remove(0);
            while (up.size() > MAX_POINTS) up.remove(0);
            repaint();
        }

        public void clearSamples() {
            down.clear();
            up.clear();
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

            int w = getWidth();
            int h = getHeight();
            // Subtle baseline grid
            g2.setColor(new Color(0x25, 0x35, 0x56, 90));
            g2.setStroke(new BasicStroke(1f));
            g2.drawLine(0, h / 2, w, h / 2);
            g2.drawLine(0, h - 2, w, h - 2);

            if (down.size() >= 2) {
                long max = 64 * 1024L;
                for (long v : down) if (v > max) max = v;
                for (long v : up) if (v > max) max = v;

                drawSeries(g2, down, max, w, h, Palette.CYAN, true);
                drawSeries(g2, up, max, w, h, Palette.SKY, false);
            }
            g2.dispose();
        }

        private void drawSeries(Graphics2D g2, List<Long> data, long max, int w, int h, Color c, boolean fill) {
            int n = data.size();
            GeneralPath path = new GeneralPath();
            Polygon poly = new Polygon();
            for (int i = 0; i < n; i++) {
                float x = (i / (float) Math.max(1, MAX_POINTS - 1)) * (w - 2) + 1;
                float frac = Math.min(1f, data.get(i) / (float) max);
                float y = (h - 4) - frac * (h - 10);
                if (i == 0) {
                    path.moveTo(x, y);
                    poly.addPoint(Math.round(x), h - 2);
                } else {
                    path.lineTo(x, y);
                }
                poly.addPoint(Math.round(x), Math.round(y));
                if (i == n - 1) poly.addPoint(Math.round(x), h - 2);
            }
            if (fill) {
                g2.setPaint(new LinearGradientPaint(0, 0, 0, h,
                        new float[]{0f, 1f},
                        new Color[]{new Color(c.getRed(), c.getGreen(), c.getBlue(), 65), new Color(c.getRed(), c.getGreen(), c.getBlue(), 5)}));
                g2.fillPolygon(poly);
            }
            g2.setColor(c);
            g2.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g2.draw(path);
        }
    }

    /** Semicircular Mbps gauge for the Speed Test tab. */
    public static class SpeedGaugePanel extends JPanel {
        private double mbps = 0;
        private double progress = 0;
        private String phase = "READY";

        public SpeedGaugePanel() {
            setOpaque(false);
            setPreferredSize(new Dimension(260, 150));
        }

        public void update(String phase, double progress, double mbps) {
            this.phase = phase;
            this.progress = Math.max(0, Math.min(1, progress));
            this.mbps = Math.max(0, mbps);
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

            float cx = getWidth() / 2f;
            float r = Math.min(getWidth() * 0.40f, getHeight() * 0.72f);
            float cy = getHeight() - 22f;

            // Track arc
            g2.setColor(Palette.CARD_HIGH);
            g2.setStroke(new BasicStroke(12f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g2.draw(new Arc2D.Float(cx - r, cy - r, r * 2, r * 2, 180, -180, Arc2D.OPEN));

            // Active progress arc
            Color c = "UPLOAD".equals(phase) ? Palette.SKY : ("DONE".equals(phase) ? Palette.EMERALD : Palette.CYAN);
            if ("FAILED".equals(phase)) c = Palette.RED;
            if (progress > 0.005) {
                g2.setColor(c);
                g2.draw(new Arc2D.Float(cx - r, cy - r, r * 2, r * 2, 180, -(float) (progress * 180.0), Arc2D.OPEN));
            }

            // Number
            String val = mbps > 0 ? NasmeSpeedTester.formatMbps(mbps) : "—";
            g2.setFont(uiFont(Font.BOLD, 34f));
            FontMetrics fm = g2.getFontMetrics();
            g2.setColor(Palette.TEXT);
            g2.drawString(val, cx - fm.stringWidth(val) / 2f, cy - 18f);

            // Unit + phase
            g2.setFont(uiFont(Font.BOLD, 11.5f));
            String sub = mbps > 0 ? "Mbps  •  " + phase : phase;
            fm = g2.getFontMetrics();
            g2.setColor(c);
            g2.drawString(sub, cx - fm.stringWidth(sub) / 2f, cy + 4f);

            g2.dispose();
        }
    }
}
