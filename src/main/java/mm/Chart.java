package mm;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import javax.imageio.ImageIO;

/** Minimal headless line chart writer (PNG). */
public final class Chart {
    private static final Color[] COLORS = {new Color(0x1f77b4), new Color(0xd62728), new Color(0x2ca02c), new Color(0xff7f0e)};

    public static void lines(String file, String title, String[] names, double[][] series) throws IOException {
        System.setProperty("java.awt.headless", "true");
        int w = 1000, h = 520, l = 70, r = 20, tp = 40, b = 50;
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, w, h);
        double min = Double.MAX_VALUE, max = -Double.MAX_VALUE;
        int n = 0;
        for (double[] s : series) {
            n = Math.max(n, s.length);
            for (double x : s) { min = Math.min(min, x); max = Math.max(max, x); }
        }
        if (max - min < 1e-9) { max += 1; min -= 1; }
        g.setColor(new Color(0xdddddd));
        for (int i = 0; i <= 5; i++) {
            int y = tp + (h - tp - b) * i / 5;
            g.drawLine(l, y, w - r, y);
        }
        g.setColor(Color.BLACK);
        g.drawRect(l, tp, w - l - r, h - tp - b);
        if (min < 0 && max > 0) {
            int y0 = (int) (tp + (h - tp - b) * (max / (max - min)));
            g.setColor(Color.GRAY);
            g.drawLine(l, y0, w - r, y0);
        }
        boolean text = true;
        try {
            g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 13));
            g.setColor(Color.BLACK);
            g.drawString(title, l, 25);
            for (int i = 0; i <= 5; i++) {
                int y = tp + (h - tp - b) * i / 5;
                g.drawString(String.format("%.0f", max - (max - min) * i / 5), 8, y + 5);
            }
            g.drawString("step 0", l, h - 20);
            g.drawString("step " + n, w - r - 60, h - 20);
        } catch (Throwable t) { text = false; }
        g.setStroke(new BasicStroke(1.6f));
        for (int k = 0; k < series.length; k++) {
            g.setColor(COLORS[k % COLORS.length]);
            double[] s = series[k];
            int px = 0, py = 0;
            for (int i = 0; i < s.length; i++) {
                int x = l + (int) ((w - l - r) * (i / (double) Math.max(1, n - 1)));
                int y = tp + (int) ((h - tp - b) * ((max - s[i]) / (max - min)));
                if (i > 0) g.drawLine(px, py, x, y);
                px = x; py = y;
            }
            g.fillRect(l + 10 + k * 260, h - 38, 14, 4);
            if (text) { g.setColor(Color.BLACK); g.drawString(names[k], l + 30 + k * 260, h - 32); }
        }
        g.dispose();
        File f = new File(file);
        if (f.getParentFile() != null) f.getParentFile().mkdirs();
        ImageIO.write(img, "png", f);
    }

    private Chart() { }
}
