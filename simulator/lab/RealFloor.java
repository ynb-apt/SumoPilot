package app.sumopilot.desktop;

import app.sumopilot.robot.FloorView;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.concurrent.SynchronousQueue;
import javax.imageio.ImageIO;

/** Draws what the app takes for free floor into real pictures: args are the sheet to write and the pictures. */
public final class RealFloor {
    public static void main(String[] a) throws Exception {
        var q = new SynchronousQueue<DepthEye.View>();
        DepthEye eye = new DepthEye(v -> { try { q.put(v); } catch (InterruptedException e) { } });
        int n = a.length - 1, columns = 4;
        BufferedImage sheet = new BufferedImage(columns * 480, (n + columns - 1) / columns * 360, BufferedImage.TYPE_INT_RGB);
        FloorView floor = new FloorView();
        for (int i = 0; i < n; i++) {
            BufferedImage p = ImageIO.read(new File(a[i + 1]));
            long t = System.nanoTime();
            eye.show(p);
            var v = q.take();
            double ms = (System.nanoTime() - t) / 1e6;
            floor.look(v.near(), v.width(), v.height());
            Graphics2D g = p.createGraphics();
            g.setColor(new Color(60, 255, 120, 90));
            double[] free = floor.freeUpTo();
            if (floor.floorSeen()) for (int x = 0; x < free.length; x++)
                g.fillRect(x * 640 / free.length, (int) (free[x] * 480), 640 / free.length + 1, 480);
            g.setColor(Color.YELLOW);
            g.setFont(g.getFont().deriveFont(22f));
            g.drawString(String.format("%.2f m, far %.2f m, light %.0f, %.0f ms%s", floor.clearance(0, .13), floor.earlyClearance(0, .13), v.brightness(), ms, floor.floorSeen() ? "" : "  NO FLOOR"), 8, 24);
            sheet.createGraphics().drawImage(p, i % columns * 480, i / columns * 360, 480, 360, null);
        }
        ImageIO.write(sheet, "png", new File(a[0]));
        eye.close();
        System.exit(0);
    }
}
