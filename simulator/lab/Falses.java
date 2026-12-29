package app.sumopilot.robot;

import java.util.*;

/** How often the camera shows an obstacle that is not there, or misses one, on recorded drives; and for how many pictures in a row. */
public final class Falses {
    public static void main(String[] a) throws Exception {
        int[][] n = new int[2][4]; // driving, turning: pictures, clear ones, falsely blocked, blocked ones missed
        int[] blocked = new int[2];
        TreeMap<Integer, Integer> runs = new TreeMap<>();
        for (String file : a) {
            World w = new World(Integer.parseInt(file.replaceAll(".*/", "").split("-")[0]));
            FloorView v = new FloorView();
            Replay.Frame last = null;
            int run = 0;
            for (Replay.Frame f : Replay.read(file)) {
                if (f.near() == null) continue;
                v.look(f.near(), f.w(), f.near().length / f.w());
                double free = 0, seen = v.clearance(0, .175);
                while (free < 1.5 && w.gap(f.x() + Math.sin(f.h()) * free, f.y() + Math.cos(f.h()) * free) > .11) free += .03;
                int k = last != null && Math.abs(f.h() - last.h()) / (f.t() - last.t()) > .4 ? 1 : 0;
                n[k][0]++;
                if (free > .9) n[k][1]++;
                boolean wrong = free > .9 && seen < .36;
                if (wrong) { n[k][2]++; run++; }
                else if (run > 0) { runs.merge(run, 1, Integer::sum); run = 0; }
                if (free < .3) { blocked[k]++; if (seen > .5) n[k][3]++; }
                if (wrong && a.length == 1) System.out.printf(Locale.US, "%.1f free %.2f seen %.2f floor %b turning %b%n", f.t(), free, seen, v.floorSeen(), k == 1);
                last = f;
            }
        }
        for (int k = 0; k < 2; k++) System.out.printf("%s: %d pictures, of %d clear ones %d falsely blocked, of %d blocked ones %d missed%n", k == 0 ? "driving" : "turning", n[k][0], n[k][1], n[k][2], blocked[k], n[k][3]);
        System.out.println("falsely blocked pictures in a row: " + runs);
    }
}
