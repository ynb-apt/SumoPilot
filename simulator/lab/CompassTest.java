package app.sumopilot.robot;

import java.util.*;

/** The compass alone on recorded drives; with "v" as last argument every step that is off by more than 2 degrees. */
public final class CompassTest {
    public static void main(String[] a) throws Exception {
        boolean all = a[a.length - 1].equals("v");
        for (String file : a) {
            if (file.equals("v")) continue;
            var f = Replay.read(file);
            Compass c = new Compass(World.LENS);
            double e0 = 0, worst = 0, sum = 0;
            int bad = 0, unsure = 0;
            for (int i = 0; i < f.size(); i++) {
                var told = f.get(Math.max(0, i - 2));
                c.picture(f.get(i).grey(), 320, 240, told.speed(), told.turn(), i == 0 ? 0 : 1 / 15.0);
                double e = Math.toDegrees(c.heading() - f.get(i).h() + f.get(0).h()), step = i == 0 ? 0 : Math.toDegrees(f.get(i).h() - f.get(i - 1).h());
                if (!c.sure()) unsure++;
                if (Math.abs(e - e0) > 2) {
                    bad++;
                    if (all) System.out.printf(Locale.US, "  %d: true step %.1f, off by %.1f, told %d, speed %d, sure %b%n", i, step, e - e0, told.turn(), told.speed(), c.sure());
                }
                if (all && i % 12 == 0) System.out.printf(Locale.US, "%d: %.0f true %.0f err %.1f %s%n", i, f.get(i).speed() * 1.0, Math.toDegrees(f.get(i).h() - f.get(0).h()), e, c.sure());
                worst = Math.max(worst, Math.abs(e));
                sum += e * e;
                e0 = e;
            }
            System.out.printf(Locale.US, "%s: end %.1f, worst %.1f, mean %.1f degrees, %d bad steps, %d unsure of %d%n", file.replaceAll(".*/", ""), e0, worst, Math.sqrt(sum / f.size()), bad, unsure, f.size());
        }
    }
}
