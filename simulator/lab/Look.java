package app.sumopilot.robot;

import java.awt.image.BufferedImage;
import java.io.File;

/** A sheet with the plan and some views of made-up flats. */
public final class Look {
    public static void main(String[] a) throws Exception {
        BufferedImage sheet = new BufferedImage(5 * 320, 3 * 240, BufferedImage.TYPE_INT_RGB);
        var g = sheet.createGraphics();
        long t = 0;
        for (int row = 0; row < 3; row++) {
            World w = new World(row + 1);
            g.drawImage(w.plan(), 0, row * 240, 320, 240, null);
            for (int i = 1; i < 5; i++) {
                for (int k = 0; k < 8; k++) {
                    w.drive(1 / 15.0, 0, i == 4 ? 45 : 28);
                    if (k < 7) w.next();
                }
                long s = System.nanoTime();
                g.drawImage(w.picture(.9), i * 320, row * 240, null);
                t += System.nanoTime() - s;
            }
        }
        System.out.println(t / 12e6 + " ms");
        javax.imageio.ImageIO.write(sheet, "png", new File(a[0]));
    }
}
