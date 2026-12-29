package app.sumopilot.robot;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.util.*;
import java.util.List;

/** Draws the map from recorded drives and compares it with the truth: args are the seeds' .rec files. */
public final class Replay {
    record Frame(double t, double x, double y, double h, int speed, int turn, byte[] grey, float[] near, int w) {}

    static List<Frame> read(String file) throws IOException {
        List<Frame> out = new ArrayList<>();
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(file), 1 << 20))) {
            while (true) {
                double t = in.readDouble(), x = in.readDouble(), y = in.readDouble(), h = in.readDouble();
                int s = in.readInt(), u = in.readInt();
                byte[] g = in.readNBytes(320 * 240);
                int n = in.readInt(), w = n == 0 ? 0 : in.readInt();
                float[] near = n == 0 ? null : new float[n];
                for (int i = 0; i < n; i++) near[i] = in.readFloat();
                out.add(new Frame(t, x, y, h, s, u, g, near, w));
            }
        } catch (EOFException e) {
            return out;
        }
    }

    public static void main(String[] a) throws Exception {
        for (String file : a) {
            List<Frame> all = read(file);
            Compass c = new Compass(World.LENS);
            RoomMapper m = new RoomMapper(World.LENS);
            FloorView floor = new FloorView();
            Orders orders = new Orders(.3);
            Frame first = all.get(0), last = null;
            double seen = 0, worst = 0, sum = 0, speed = 0, before = 0;
            int unsure = 0, n = 0, guessed = 0;
            boolean sure = true;
            List<double[]> pairs = new ArrayList<>();
            List<Frame> truth = new ArrayList<>();
            long start = System.nanoTime();
            for (int i = 0; i < all.size(); i++) {
                Frame f = all.get(i);
                double from = i == 0 ? f.t : all.get(i - 1).t;
                // the lower the earlier the pictures seem to be
                orders.tell(f.t - Double.parseDouble(System.getProperty("lag", ".2")), i + 1 < all.size() ? all.get(i + 1).speed : 0, i + 1 < all.size() ? all.get(i + 1).turn : 0);
                double[] told = orders.during(from, f.t);
                c.picture(f.grey, 320, 240, told[0], told[1], f.t - from);
                orders.seen(from, f.t, c.seenRate());
                sure &= c.sure();
                if (!c.sure()) unsure++;
                speed += told[0] * (f.t - from);
                double e = Math.toDegrees(c.heading() - (f.h - first.h));
                worst = Math.max(worst, Math.abs(e));
                sum = e;
                if (f.near == null) continue;
                floor.look(f.near, f.w, f.near.length / f.w);
                double dt = last == null ? 0 : f.t - last.t;
                m.picture(f.grey, 320, 240, f.near, f.w, f.near.length / f.w, floor, dt == 0 ? 0 : speed / dt, dt, c.heading() - before, sure, c.rate());
                before = c.heading();
                last = f;
                speed = 0;
                sure = true;
                while (truth.size() < m.places()) truth.add(f);
                if (m.pose() == null) continue;
                n++;
                if (!m.sure()) guessed++;
                pairs.add(new double[] {m.pose().x(), m.pose().y(), m.pose().heading(), f.x, f.y, f.h});
            }
            double ms = (System.nanoTime() - start) / 1e6 / n;
            // The finished path instead of what was known while driving would look better, but this is what steers.
            double[] fit = fit(pairs);
            double way = 0, most = 0, turnError = 0;
            if (System.getProperty("trace") != null) for (int i = 0; i < pairs.size(); i += 6) {
                double[] p = pairs.get(i), q = put(fit, p[0], p[1]);
                System.out.printf(Locale.US, "%d: %.2f m %.0f deg%s", i, Math.hypot(q[0] - p[3], q[1] - p[4]), Math.toDegrees(RoomMap.Pose.turn(p[2] + fit[2] - p[5])), i % 48 == 42 ? "\n" : "   ");
            }
            for (double[] p : pairs) {
                double[] q = put(fit, p[0], p[1]);
                double e = Math.hypot(q[0] - p[3], q[1] - p[4]);
                way += e * e;
                most = Math.max(most, e);
                turnError += Math.abs(RoomMap.Pose.turn(p[2] + fit[2] - p[5]));
            }
            RoomMap map = m.map();
            World w = new World(Integer.parseInt(new File(file).getName().split("-")[0]));
            double[] q0 = judge(w, map, fit, pairs);
            int walls = (int) q0[0], right = (int) q0[1], could = (int) q0[2], drawn = (int) q0[3];
            System.out.printf(Locale.US, "%s: delay %.2f, compass off by %.1f at the end, at most %.1f degrees, %d unsure | position off by %.2f m, at most %.2f, heading %.1f degrees, size %.2f, %.0f%% guessed | walls: middle %.2f m off, %.0f%% within 10 cm, %.0f%% of the near ones drawn | %d places, %d recognised, %.0f m2, %.0f ms%n",
                    new File(file).getName(), orders.delay(), sum, worst, unsure, Math.sqrt(way / n), most, Math.toDegrees(turnError / n), 1 / fit[3], 100.0 * guessed / n,
                    q0[4], 100.0 * right / Math.max(1, walls), 100.0 * drawn / Math.max(1, could), m.places(), m.recognised(), map.area(), ms);
            if (System.getProperty("sights") != null) sights(m.sights(), truth, w);
            int far = 0, some = 0;
            for (var s : m.sights()) for (int i = 0; i < s.ahead().length; i++) if (s.ahead()[i] <= 0 || s.ahead()[i] > .7) {
                some++;
                if (s.ahead()[i] > 0 && s.error()[i] < 1) far++;
            }
            System.out.printf("  farther than the floor shows it knows a distance in %d%% of the columns%n", 100 * far / Math.max(1, some));
            draw(w, map, fit, pairs, file.replace(".rec", "-map.png"));
        }
        System.exit(0);
    }

    /** Squares of wall, those within 10 cm of a real one, points of real walls the robot was close to, those drawn, middle error. */
    static double[] judge(World w, RoomMap map, double[] fit, List<double[]> pairs) {
            double[] off = new double[map.width * map.height];
            int walls = 0, right = 0;
            for (int r = 0; r < map.height; r++) for (int k = 0; k < map.width; k++) if (map.at(k, r) == RoomMap.Kind.WALL) {
                double[] q = put(fit, map.left + (k + .5) * RoomMap.CELL, map.bottom + (r + .5) * RoomMap.CELL);
                double d = edge(w, q[0], q[1]);
                off[walls++] = d;
                if (d < .1) right++;
            }
            Arrays.sort(off, 0, walls);
            int could = 0, drawn = 0;
            for (World.Box b : w.boxes) if (b.z0() < .11) for (double t = 0; t < 2 * (b.x1() - b.x0() + b.y1() - b.y0()); t += .05) {
                double dx = b.x1() - b.x0(), dy = b.y1() - b.y0(), x = t < dx ? b.x0() + t : t < dx + dy ? b.x1() : t < 2 * dx + dy ? b.x1() - (t - dx - dy) : b.x0();
                double y = t < dx ? b.y0() : t < dx + dy ? b.y0() + t - dx : t < 2 * dx + dy ? b.y1() : b.y1() - (t - 2 * dx - dy);
                boolean close = false, there = false;
                for (double[] p : pairs) if (Math.hypot(p[3] - x, p[4] - y) < .9) {
                    double ux = p[3] - x, uy = p[4] - y; // seen from this side, nothing in between
                    boolean free = true;
                    for (double q = .1; q < 1 && free; q += .15) free = w.gap(x + ux * q, y + uy * q) > .001;
                    if (free) { close = true; break; }
                }
                if (!close) continue;
                could++;
                double u = x - fit[0], v = y - fit[1], s = Math.sin(fit[2]), c2 = Math.cos(fit[2]);
                int k = (int) (((u * c2 - v * s) / fit[3] - map.left) / RoomMap.CELL), r = (int) (((u * s + v * c2) / fit[3] - map.bottom) / RoomMap.CELL);
                for (int i = -2; i <= 2 && !there; i++) for (int j = -2; j <= 2; j++) there |= map.at(k + i, r + j) == RoomMap.Kind.WALL;
                if (there) drawn++;
            }
            return new double[] {walls, right, could, drawn, walls == 0 ? 9 : off[walls / 2]};
    }

    /** Each measured distance compared with the true one. */
    static void sights(List<RoomMap.Sight> all, List<Frame> truth, World w) {
        List<double[]> near = new ArrayList<>(), deep = new ArrayList<>();
        for (int i = 0; i < all.size(); i++) {
            var s = all.get(i);
            Frame f = truth.get(i);
            for (int k = 1; k < s.ahead().length - 1; k += 2) {
                if (s.ahead()[k] <= 0) continue;
                double real = w.ahead(f.x, f.y, f.h, s.side()[k]);
                (s.error()[k] < .021 + .08 * s.ahead()[k] ? near : deep).add(new double[] {s.ahead()[k], real / s.ahead()[k]});
            }
        }
        System.out.println("  by the floor: distance, true / measured (10%, middle, 90%)");
        for (double d = .15; d < 1.4; d += .15) Truth.print(near, d, d + .15, 1);
        System.out.println("  by the depth");
        for (double d = .2; d < 5; d *= 1.4) Truth.print(deep, d, d * 1.4, 1);
    }

    static double edge(World w, double x, double y) {
        double best = 9;
        for (World.Box b : w.boxes) if (b.z0() < .11) {
            double dx = Math.max(b.x0() - x, x - b.x1()), dy = Math.max(b.y0() - y, y - b.y1());
            best = Math.min(best, dx <= 0 && dy <= 0 ? -Math.max(dx, dy) : Math.hypot(Math.max(0, dx), Math.max(0, dy)));
        }
        return best;
    }

    /** Turn, shift and scale that lays the estimated positions best onto the true ones: x, y, turn, scale. */
    static double[] fit(List<double[]> p) {
        double mx = 0, my = 0, tx = 0, ty = 0, a = 0, b = 0, s = 0;
        int n = p.size();
        for (double[] q : p) { mx += q[0] / n; my += q[1] / n; tx += q[3] / n; ty += q[4] / n; }
        for (double[] q : p) {
            double x = q[0] - mx, y = q[1] - my, u = q[3] - tx, v = q[4] - ty;
            a += x * u + y * v;
            b += y * u - x * v; // clockwise
            s += x * x + y * y;
        }
        double turn = Math.atan2(b, a), scale = Math.hypot(a, b) / s;
        double[] f = {0, 0, turn, 1 / scale};
        f[3] = scale;
        double[] c = put(f, mx, my);
        f[0] = tx - c[0];
        f[1] = ty - c[1];
        return f;
    }

    static double[] put(double[] f, double x, double y) {
        double s = Math.sin(f[2]), c = Math.cos(f[2]);
        return new double[] {f[0] + f[3] * (x * c + y * s), f[1] + f[3] * (y * c - x * s)};
    }

    static void draw(World w, RoomMap map, double[] fit, List<double[]> pairs, String file) throws IOException {
        BufferedImage p = w.plan();
        Graphics2D g = p.createGraphics();
        for (int r = 0; r < map.height; r++) for (int k = 0; k < map.width; k++) {
            RoomMap.Kind kind = map.at(k, r);
            if (kind == RoomMap.Kind.UNKNOWN) continue;
            double[] q = put(fit, map.left + (k + .5) * RoomMap.CELL, map.bottom + (r + .5) * RoomMap.CELL);
            g.setColor(kind == RoomMap.Kind.WALL ? new Color(230, 0, 0) : new Color(0, 200, 90, 60));
            g.fillRect((int) (q[0] * 100) - 2, (int) ((w.depth - q[1]) * 100) - 2, 5, 5);
        }
        double[] old = null;
        for (double[] q : pairs) {
            double[] e = put(fit, q[0], q[1]);
            if (old != null) {
                g.setColor(Color.BLUE);
                g.drawLine((int) (old[3] * 100), (int) ((w.depth - old[4]) * 100), (int) (q[3] * 100), (int) ((w.depth - q[4]) * 100));
                double[] o = put(fit, old[0], old[1]);
                g.setColor(Color.ORANGE);
                g.drawLine((int) (o[0] * 100), (int) ((w.depth - o[1]) * 100), (int) (e[0] * 100), (int) ((w.depth - e[1]) * 100));
            }
            old = q;
        }
        javax.imageio.ImageIO.write(p, "png", new File(file));
    }
}
