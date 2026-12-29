package app.sumopilot.robot;

import java.io.File;
import java.util.Arrays;

/** The compass on real pictures. Going through them forwards, backwards and with every other one must give the same. */
public final class RealCompass {
    public static void main(String[] a) throws Exception {
        File[] f = new File(a[0]).listFiles();
        Arrays.sort(f);
        int from = Integer.parseInt(a[1]), to = Integer.parseInt(a[2]);
        byte[][] p = new byte[f.length][];
        for (int i = from; i < to; i++) p[i] = RealVideo.grey(f[i]);
        double[] one = new double[f.length], back = new double[f.length], two = new double[f.length];
        Compass c = new Compass(RoomMapper.LENS), d = new Compass(RoomMapper.LENS), e = new Compass(RoomMapper.LENS);
        StringBuilder unsure = new StringBuilder();
        long t = System.nanoTime();
        for (int i = from; i < to; i++) {
            c.picture(p[i], 320, 240, 0, 0, 1 / 15.0);
            one[i] = c.heading();
            if (!c.sure()) unsure.append(i).append(' ');
        }
        double ms = (System.nanoTime() - t) / 1e6 / (to - from);
        for (int i = to - 1; i >= from; i--) {
            d.picture(p[i], 320, 240, 0, 0, 1 / 15.0);
            back[i] = d.heading();
        }
        for (int i = from; i < to; i += 2) {
            e.picture(p[i], 320, 240, 0, 0, 1 / 15.0);
            two[i] = e.heading();
        }
        for (int i = from; i < to; i += 4) System.out.printf("%d: %.1f  back %.1f  every other %.1f%n", i, Math.toDegrees(one[i]),
                Math.toDegrees(back[i] - back[from]), Math.toDegrees(two[i]));
        System.out.printf("%.1f ms, unsure: %s%n", ms, unsure);
    }
}
