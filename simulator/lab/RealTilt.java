package app.sumopilot.desktop;

import app.sumopilot.robot.FloorView;
import java.io.File;
import java.util.*;
import java.util.concurrent.SynchronousQueue;

/** Which way the real camera looks: the height of the horizon in the pictures, 0 top to 1 bottom. */
public final class RealTilt {
    public static void main(String[] a) throws Exception {
        var q = new SynchronousQueue<DepthEye.View>();
        DepthEye eye = new DepthEye(v -> { try { q.put(v); } catch (InterruptedException e) { } });
        List<Double> all = new ArrayList<>();
        for (String s : a) {
            eye.show(javax.imageio.ImageIO.read(new File(s)));
            var v = q.take();
            FloorView f = new FloorView(); // without memory of the last picture
            if (!f.look(v.near(), v.width(), v.height())) continue;
            var field = FloorView.class.getDeclaredField("horizon");
            field.setAccessible(true);
            double h = field.getDouble(f);
            if (h > 0) all.add(h);
            if (a.length < 12) System.out.printf("%s %.3f%n", new File(s).getName(), h);
        }
        Collections.sort(all);
        System.out.printf("%d of %d pictures, horizon as fitted: 10%% %.3f, middle %.3f, 90%% %.3f%n", all.size(), a.length, all.get(all.size() / 10), all.get(all.size() / 2), all.get(all.size() * 9 / 10));
        eye.close();
        System.exit(0);
    }
}
