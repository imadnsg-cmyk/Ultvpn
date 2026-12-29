package com.nasme.desktop;

import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RadialGradientPaint;
import java.awt.RenderingHints;
import java.awt.geom.GeneralPath;
import java.awt.geom.Point2D;
import java.awt.image.BufferedImage;
import java.io.File;

/** Generates the NASME glowing shield icon (256x256 PNG) for window icon, tray & Linux Mint menu. */
public final class NasmeIconGenerator {

    private NasmeIconGenerator() {}

    public static BufferedImage createIcon(int size) {
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = img.createGraphics();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

        float cx = size / 2f;
        float cy = size / 2f;
        float pad = size * 0.06f;
        float r = size - pad * 2f;

        // Rounded dark squircle background
        g2.setPaint(new GradientPaint(0, 0, new Color(0x0D, 0x16, 0x2B), size, size, new Color(0x06, 0x0A, 0x14)));
        g2.fillRoundRect(Math.round(pad), Math.round(pad), Math.round(r), Math.round(r),
                Math.round(size * 0.24f), Math.round(size * 0.24f));

        // Ambient cyan glow
        g2.setPaint(new RadialGradientPaint(
                new Point2D.Float(cx, cy * 0.92f), size * 0.42f,
                new float[]{0f, 1f},
                new Color[]{new Color(0x00, 0xE5, 0xFF, 85), new Color(0x00, 0xE5, 0xFF, 0)}
        ));
        g2.fillOval(Math.round(size * 0.08f), Math.round(size * 0.08f),
                Math.round(size * 0.84f), Math.round(size * 0.84f));

        // Shield outline
        GeneralPath shield = new GeneralPath();
        shield.moveTo(cx, size * 0.16f);
        shield.lineTo(size * 0.78f, size * 0.27f);
        shield.curveTo(size * 0.78f, size * 0.59f, size * 0.65f, size * 0.76f, cx, size * 0.85f);
        shield.curveTo(size * 0.35f, size * 0.76f, size * 0.22f, size * 0.59f, size * 0.22f, size * 0.27f);
        shield.closePath();

        g2.setPaint(new GradientPaint(cx, size * 0.16f, new Color(0x16, 0x2B, 0x4D), cx, size * 0.85f, new Color(0x0A, 0x13, 0x26)));
        g2.fill(shield);

        g2.setPaint(new GradientPaint(cx, size * 0.16f, new Color(0x00, 0xE5, 0xFF), cx, size * 0.85f, new Color(0x10, 0xE8, 0x9F)));
        g2.setStroke(new BasicStroke(size * 0.032f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g2.draw(shield);

        // Bold "N" monogram
        Font f = new Font(Font.SANS_SERIF, Font.BOLD, Math.round(size * 0.36f));
        g2.setFont(f);
        FontMetrics fm = g2.getFontMetrics();
        String letter = "N";
        float tx = cx - fm.stringWidth(letter) / 2f;
        float ty = cy + fm.getAscent() * 0.34f;
        g2.setColor(new Color(0xEB, 0xF6, 0xFF));
        g2.drawString(letter, tx, ty);

        g2.dispose();
        return img;
    }

    public static void main(String[] args) throws Exception {
        File out = new File(args.length > 0 ? args[0] : "nasme-icon.png");
        if (out.getParentFile() != null) out.getParentFile().mkdirs();
        ImageIO.write(createIcon(256), "PNG", out);
        System.out.println("Generated icon: " + out.getAbsolutePath());
    }
}
