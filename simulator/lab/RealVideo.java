package app.sumopilot.robot;

import java.awt.image.BufferedImage;
import java.io.File;
import java.util.Arrays;

/** How well corners are recognised from picture to picture in a folder of real camera pictures (15 a second). */
public final class RealVideo {
    static byte[] grey(File f) throws Exception {
        BufferedImage in = javax.imageio.ImageIO.read(f), out = new BufferedImage(320, 240, BufferedImage.TYPE_BYTE_GRAY);
        var g = out.createGraphics();
        g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(in, 0, 0, 320, 240, null);
        return ((java.awt.image.DataBufferByte) out.getRaster().getDataBuffer()).getData();
    }

    public static void main(String[] a) throws Exception {
        File[] f = new File(a[0]).listFiles();
        Arrays.sort(f);
        int step = Integer.parseInt(a[1]);
        Landmarks last = null;
        for (int i = 0; i < f.length; i += step) {
            Landmarks m = new Landmarks(grey(f[i]), 320, 240);
            if (last != null) {
                int[] to = last.match(m);
                double[] dx = new double[to.length];
                int n = 0;
                for (int k = 0; k < to.length; k++) if (to[k] >= 0) dx[n++] = m.x[to[k]] - last.x[k];
                Arrays.sort(dx, 0, n);
                double mid = n > 0 ? dx[n / 2] : 0;
                int agree = 0;
                for (int k = 0; k < n; k++) if (Math.abs(dx[k] - mid) < 6) agree++;
                System.out.printf("%d corners %d matched %d agree %d shift %.0f%n", i, m.count, n, agree, mid);
            }
            last = m;
        }
    }
}
