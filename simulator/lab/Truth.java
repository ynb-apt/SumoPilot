package app.sumopilot.robot;

import java.util.*;

/** What the network says compared with the true distances: nearness * distance, and how good FloorView is. */
public final class Truth {
    public static void main(String[] a) throws Exception {
        int from = Integer.parseInt(a[0]), to = Integer.parseInt(a[1]);
        List<double[]> up = new ArrayList<>(), flat = new ArrayList<>(), way = new ArrayList<>();
        List<Double> horizon = new ArrayList<>();
        Random r = new Random(from);
        try (var eyes = new app.sumopilot.desktop.Eyes()) {
            for (int seed = from; seed < to; seed++) {
                World w = new World(seed);
                for (int i = 0; i < 12; i++) {
                    do { w.x = .3 + r.nextDouble() * (w.width - .6); w.y = .3 + r.nextDouble() * (w.depth - .6); } while (w.gap(w.x, w.y) < .3);
                    w.heading = r.nextDouble() * 6.28;
                    w.next();
                    var v = eyes.look(w.picture(.9));
                    float[] z = w.distances(v.width(), v.height());
                    FloorView f = new FloorView();
                    if (!f.look(v.near(), v.width(), v.height())) continue;
                    double slope = get(f, "slope"), h = get(f, "horizon");
                    if (h > 0) horizon.add(h);
                    for (int k = 0; k < z.length; k += 7) {
                        double n = v.near()[k] / slope;
                        if (z[k] > 0) up.add(new double[] {z[k], n * z[k] / (FloorView.CAMERA_HEIGHT * .5638)});
                        else if (k / v.width() > v.height() * .55) flat.add(new double[] {(k / v.width() + .5) / v.height(), n});
                    }
                    for (int x = 2; x < v.width() - 2; x += 3) {
                        double true_ = 9;
                        for (int y = v.height() / 2; y < v.height(); y++) if (z[y * v.width() + x] > 0) true_ = Math.min(true_, z[y * v.width() + x]);
                        double[] e = (double[]) field(f, "early");
                        way.add(new double[] {true_, f.distances()[x], e[x]});
                    }
                }
            }
        }
        Collections.sort(horizon);
        System.out.println("fitted horizon " + horizon.get(horizon.size() / 2) + " of " + horizon.size());
        System.out.println("upright: distance, nearness*distance (10%, middle, 90%)");
        for (double d = .1; d < 6; d *= 1.5) print(up, d, d * 1.5, 1);
        System.out.println("floor: height in the picture, nearness");
        for (double d = .55; d < 1; d += .05) print(flat, d, d + .05, 1);
        System.out.println("first obstacle, seen at / early");
        for (double d = .1; d < 6; d *= 1.5) { print(way, d, d * 1.5, 1); print(way, d, d * 1.5, 2); }
        System.exit(0);
    }

    static Object field(Object o, String n) throws Exception { var f = o.getClass().getDeclaredField(n); f.setAccessible(true); return f.get(o); }
    static double get(Object o, String n) throws Exception { return (double) field(o, n); }

    static void print(List<double[]> l, double from, double to, int c) {
        double[] v = l.stream().filter(p -> p[0] >= from && p[0] < to).mapToDouble(p -> p[c]).sorted().toArray();
        if (v.length > 5) System.out.printf(Locale.US, "  %.2f-%.2f: %.2f %.2f %.2f (%d)%n", from, to, v[v.length / 10], v[v.length / 2], v[v.length * 9 / 10], v.length);
    }
}
