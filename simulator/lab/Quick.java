package app.sumopilot.robot;

import java.awt.*;
import java.util.*;
import java.util.List;

/**
 * Many patrols in a short time: instead of drawing pictures and running the network it computes what that would see,
 * with about the same mistakes. The map is made from the same, and its position is a little off.
 * Args: first seed, seeds, level, seconds, "wander" to go without a map, folder for pictures.
 */
public final class Quick {
    public static void main(String[] a) throws Exception {
        int first = Integer.parseInt(a[0]), many = Integer.parseInt(a[1]), level = Integer.parseInt(a[2]), seconds = Integer.parseInt(a[3]);
        boolean wander = a.length > 4 && a[4].equals("wander");
        double[] sum = new double[8];
        for (int seed = first; seed < first + many; seed++) {
            double[] r = one(seed, level, seconds, wander, a.length > 5 ? a[5] : null);
            for (int i = 0; i < r.length; i++) sum[i] += r[i];
        }
        System.out.printf(Locale.US, "level %d%s: %.1f m a minute, %.2f touches per 100 m, %.0f%% of the flat after 1 min, %.0f%% after 2, %.0f%% at the end, %.0f given up, %.2f touches per minute, driving at %.0f %%%n", level, wander ? " wandering" : "",
                sum[0] / many / seconds * 60, 100 * sum[1] / sum[0], 100 * sum[2] / many, 100 * sum[3] / many, 100 * sum[4] / many, sum[5], sum[1] / many / seconds * 60, sum[6] / sum[7]);
    }

    static double[] one(int seed, int level, int seconds, boolean wander, String folder) throws Exception {
        World w = new World(seed);
        Random r = new Random(seed * 31L);
        w.fastest = 1.7 + r.nextDouble() * .6;
        w.turning = 4 + r.nextDouble() * 2.5;
        PatrolPilot pilot = new PatrolPilot(seed);
        Explorer explorer = new Explorer();
        List<RoomMap.Sight> sights = new ArrayList<>();
        List<RoomMap.Pose> path = new ArrayList<>();
        List<double[]> line = new ArrayList<>();
        Set<Integer> cells = new HashSet<>();
        int all = Drive.reachable(w);
        ArrayDeque<double[]> coming = new ArrayDeque<>();
        double[] command = {0, 0, 0};
        double driven = 0, drove = 0, lastPlan = -9, driftX = 0, driftY = 0, driftH = 0, atOne = 0, atTwo = 0, given = 0, oldX = 0, oldY = 0, oldH = 9;
        double lastX = w.x, lastY = w.y, lastH = w.heading;
        RoomMap map = null;
        double period = .15, lag = .26; // video and network
        for (double t = 0; t < seconds; t += period) {
            FloorView view = null;
            float[] near = near(w, r);
            driftX += r.nextGaussian() * .012 - driftX * .01; // as measured in the real map
            driftY += r.nextGaussian() * .012 - driftY * .01;
            driftH += r.nextGaussian() * .008 - driftH * .01;
            RoomMap.Pose at = new RoomMap.Pose(w.x + Math.sin(w.heading) * .05 + driftX, w.y + Math.cos(w.heading) * .05 + driftY, RoomMap.Pose.turn(w.heading + driftH));
            double change = .5 + (Math.hypot(w.x - lastX, w.y - lastY) * 25 + Math.abs(w.heading - lastH) * 6) / period + r.nextDouble() * .1;
            lastX = w.x;
            lastY = w.y;
            lastH = w.heading;
            double wish = wander || map == null ? Double.NaN : explorer.direction(at);
            if (!Double.isNaN(wish)) wish -= w.w * (lag + .12); // it goes on turning until the command arrives
            double known = wander || map == null ? 3 : Explorer.wallAhead(map, at, .1);
            pilot.update(near, 63, 49, change, (long) (t * 1000) + 1000, level, wish, known, w.w + r.nextGaussian() * .05, lag + .12);
            if (System.getProperty("say") != null) { double[] g = explorer.way(); System.out.printf(Locale.US, "%.1f at %.2f %.2f h %.0f goal %s wish %.0f %s %d/%d ahead %.2f early %.2f known %.2f%n", t, at.x(), at.y(), Math.toDegrees(at.heading()), g.length == 0 ? "-" : String.format(Locale.US, "%.2f %.2f", g[g.length - 2], g[g.length - 1]), Math.toDegrees(wish), pilot.state(), pilot.speed(), pilot.turn(), pilot.view().clearance(0, .155), pilot.view().earlyClearance(0, .155), known); }
            if (pilot.state() == PatrolPilot.State.DRIVING) {
                driven += pilot.speed();
                drove++;
            }
            coming.add(new double[] {t + lag, pilot.speed(), pilot.turn()});
            if (pilot.state() == PatrolPilot.State.GIVEN_UP) {
                given++;
                break;
            }
            if (!wander && Math.hypot(at.x() - oldX, at.y() - oldY) + Math.abs(at.heading() - oldH) > .3) {
                sights.add(sight(w, at, pilot.view(), r));
                path.add(at);
                oldX = at.x();
                oldY = at.y();
                oldH = at.heading();
            }
            if (!wander && t - lastPlan > 1.6) {
                map = new RoomMap(sights, new ArrayList<>(path));
                explorer.update(map, at, t);
                lastPlan = t;
            }
            for (double q = 0; q < period - 1e-9; q += .03) {
                while (!coming.isEmpty() && t + q >= coming.peek()[0]) command = coming.poll();
                w.drive(.03, (int) command[1], (int) command[2]);
            }
            line.add(new double[] {w.x, w.y, w.v});
            for (int k = 0; k < 9; k++) if (w.gap(w.x + (k % 3 - 1) * .5, w.y + (k / 3 - 1) * .5) > .15 && !w.wallBetween(w.x, w.y, w.x + (k % 3 - 1) * .5, w.y + (k / 3 - 1) * .5)) cells.add((int) ((w.x + (k % 3 - 1) * .5) / .5) * 100 + (int) ((w.y + (k / 3 - 1) * .5) / .5));
            if (t < 60) atOne = (double) cells.size() / all;
            if (t < 120) atTwo = (double) cells.size() / all;
        }
        System.out.printf(Locale.US, "%d: %.0f m, %d touches%s, %.0f%% of the flat%n", seed, w.way, w.touches, w.touched, 100.0 * cells.size() / all);
        if (folder != null) {
            var plan = w.plan();
            Graphics2D g = plan.createGraphics();
            if (map != null) for (int y = 0; y < map.height; y++) for (int x = 0; x < map.width; x++) if (map.at(x, y) != RoomMap.Kind.UNKNOWN) {
                g.setColor(map.at(x, y) == RoomMap.Kind.WALL ? new Color(230, 0, 0) : new Color(0, 200, 90, 60));
                g.fillRect((int) ((map.left + x * RoomMap.CELL) * 100), (int) ((w.depth - map.bottom - (y + 1) * RoomMap.CELL) * 100), 5, 5);
            }
            for (int i = 1; i < line.size(); i++) {
                double[] p = line.get(i - 1), q = line.get(i);
                g.setStroke(new BasicStroke(2));
                g.setColor(q[2] > .9 ? Color.MAGENTA : Color.BLUE);
                g.drawLine((int) (p[0] * 100), (int) ((w.depth - p[1]) * 100), (int) (q[0] * 100), (int) ((w.depth - q[1]) * 100));
            }
            javax.imageio.ImageIO.write(plan, "png", new java.io.File(folder + "/q" + seed + ".png"));
        }
        return new double[] {w.way, w.touches, atOne, atTwo, (double) cells.size() / all, given, driven, drove};
    }

    /** What the network makes of the true distances, see Truth. */
    static float[] near(World w, Random r) {
        int W = 63, H = 49;
        float[] z = w.distances(W, H), raw = new float[z.length], out = new float[z.length];
        double off = Math.exp(r.nextGaussian() * .1), scale = 30;
        double[] wave = {r.nextDouble() * 6, r.nextDouble() * 6, r.nextGaussian() * .1};
        for (int i = 0; i < z.length; i++) {
            double y = (i / W + .5) / H, n;
            if (z[i] < 0) n = y < .5 ? .01 : Math.max(.012, y - .5537 + .01 * Math.exp(-Math.pow((y - .5537) / .04, 2)));
            else n = .062 * .85 / z[i] * off * (1 + wave[2] * Math.sin(i % W * .15 + wave[0]));
            raw[i] = (float) (n * scale * (1 + r.nextGaussian() * .02));
        }
        for (int i = 0; i < raw.length; i++) {
            float s = 0;
            int n = 0;
            for (int b = -1; b <= 1; b++) for (int a = -1; a <= 1; a++) {
                int x = i % W + a, y = i / W + b;
                if (x < 0 || y < 0 || x >= W || y >= H) continue;
                s += raw[y * W + x];
                n++;
            }
            out[i] = s / n;
        }
        return out;
    }

    private static RoomMap.Sight sight(World w, RoomMap.Pose at, FloorView v, Random r) {
        double[] d = v.distances();
        float[] side = new float[63], ahead = new float[63], error = new float[63];
        // As with the real network: often too few corners are known to tell distances beyond the floor.
        boolean far = r.nextDouble() < .37, smeared = Math.abs(w.w) > .6;
        double off = Math.exp(r.nextGaussian() * .15), s = Math.sin(w.heading) * .05, c = Math.cos(w.heading) * .05;
        for (int i = 0; i < 63; i++) {
            side[i] = (float) (((i + .5) / 63 * 2 - 1) * World.HALF);
            if (v.floorSeen() && d[i] < .7) {
                ahead[i] = (float) d[i];
                error[i] = (float) (.02 + .08 * d[i]);
            } else {
                double z = w.ahead(w.x + s, w.y + c, w.heading, side[i]) * off * Math.exp(r.nextGaussian() * .1);
                ahead[i] = far ? (float) z : -.6f;
                error[i] = (float) (.05 + .2 * z);
            }
            if (smeared) error[i] *= 4;
        }
        return new RoomMap.Sight(at, side, ahead, error);
    }
}
