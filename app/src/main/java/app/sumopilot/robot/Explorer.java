package app.sumopilot.robot;

import app.sumopilot.robot.RoomMap.Kind;
import app.sumopilot.robot.RoomMap.Pose;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.PriorityQueue;

/**
 * Decides where the patrol goes next. As long as going about freely finds something new it does not interfere. Then it
 * leads to the nearest place where it has not been yet, and once it was everywhere, to where it has not been for the
 * longest time. It only gives a direction; avoiding things is up to {@link PatrolPilot}.
 */
public final class Explorer {
    private static final int SCALE = 2; // squares of the map for one here
    private static final double CELL = RoomMap.CELL * SCALE;
    private static final double AVOID = .16, CAREFUL = .36, STAND = .3; // from the middle of the robot to a wall, metres
    private static final double REACHED = .35, AROUND = .7, VISITED = .65, LOOK_AHEAD = .7, FAR_ENOUGH = 1, CLOSE = .5, AHEAD = .8;
    /** What is unknown attracts more than free floor it has only seen from a distance. */
    private static final double SEEN = .5, WORTH_IT = .22, VALUE = 7, TURNING = .8; // VALUE and TURNING in metres of detour
    private static final double NEW_WITHIN = 1.4, NEW_SHARE = .4;
    private static final double STALE_AFTER = 8, NEW_AREA = 1.2; // seconds, m2
    private static final int INTO = 12; // squares beyond the known floor
    private static final double GIVE_UP_AFTER = 14, FORGET_AFTER = 150; // seconds

    /** A place it did not get to, or where there was nothing new after all. */
    private record Spot(double x, double y, double until) {}

    private final List<Spot> done = new ArrayList<>();
    private double goalX, goalY, nearest, since;
    private boolean going;
    private volatile double[] way = {}; // x, y, x, y ...

    /** The way to the goal in the map, x and y in turn, empty if there is none. */
    public double[] way() { return way; }

    /** Tell when the whole map was turned clockwise about 0, 0. */
    public void turnMap(double by) {
        double s = Math.sin(by), c = Math.cos(by), x = goalX;
        goalX = x * c + goalY * s;
        goalY = goalY * c - x * s;
        for (int i = 0; i < done.size(); i++) {
            Spot d = done.get(i);
            done.set(i, new Spot(d.x * c + d.y * s, d.y * c - d.x * s, d.until));
        }
    }

    /** Plans again. @param now seconds */
    public void update(RoomMap map, Pose at, double now) {
        int w = map.width / SCALE + 3, h = map.height / SCALE + 3; // unknown squares all around
        double left = map.left - CELL, bottom = map.bottom - CELL;
        Kind[] kind = new Kind[w * h];
        for (int i = 0; i < kind.length; i++) {
            int free = 0, wall = 0;
            for (int a = 0; a < SCALE * SCALE; a++) {
                Kind k = map.at((i % w - 1) * SCALE + a % SCALE, (i / w - 1) * SCALE + a / SCALE);
                if (k == Kind.WALL) wall++;
                if (k == Kind.FREE) free++;
            }
            kind[i] = wall > 0 ? Kind.WALL : free > 0 ? Kind.FREE : Kind.UNKNOWN;
        }
        float[] wall = distance(kind, w, h);
        int start = square(at.x(), at.y(), left, bottom, w, h);
        double[] cost = new double[w * h];
        int[] from = new int[w * h];
        Arrays.fill(cost, 1e9);
        PriorityQueue<double[]> next = new PriorityQueue<>((a, b) -> Double.compare(a[0], b[0]));
        cost[start] = 0;
        from[start] = -1;
        next.add(new double[] {0, start});
        while (!next.isEmpty()) {
            double[] n = next.poll();
            int i = (int) n[1], x = i % w, y = i / w;
            if (n[0] > cost[i]) continue;
            for (int dy = -1; dy <= 1; dy++) for (int dx = -1; dx <= 1; dx++) {
                int a = x + dx, b = y + dy, j = b * w + a;
                if (a < 0 || b < 0 || a >= w || b >= h || dx == 0 && dy == 0) continue;
                // It may be standing closer to a wall than allowed, then away from there.
                if (wall[j] < AVOID && wall[j] <= wall[i]) continue;
                double c = n[0] + CELL * Math.hypot(dx, dy) * (1 + (wall[j] < CAREFUL ? 4 : 0) + (kind[j] == Kind.UNKNOWN ? 2 : 0));
                if (c < cost[j]) {
                    cost[j] = c;
                    from[j] = i;
                    next.add(new double[] {c, j});
                }
            }
        }

        boolean[] visited = visited(map, w, h, left, bottom);
        known = new Known(kind, visited, w, h, left, bottom);
        done.removeIf(d -> d.until < now);
        if (going) {
            double far = Math.hypot(goalX - at.x(), goalY - at.y());
            int goal = square(goalX, goalY, left, bottom, w, h);
            if (cost[goal] < nearest - .15) {
                nearest = cost[goal];
                since = now;
            }
            boolean there = far < REACHED;
            if (there || now - since > GIVE_UP_AFTER || cost[goal] > 1e8) {
                if (!there) done.add(new Spot(goalX, goalY, now + FORGET_AFTER));
                going = false;
            } else if (goalNew && worth(kind, visited, cost, w, h, goal) < .12) {
                going = false; // passed close enough
            }
        }
        // Going where it is free finds more at first than any plan, so it only gets a goal when that brings nothing new.
        double area = 0;
        for (boolean v : visited) if (v) area += CELL * CELL;
        found.add(new double[] {now, area});
        while (found.size() > 1 && now - found.peekFirst()[0] > STALE_AFTER) found.removeFirst();
        boolean stale = now - found.peekFirst()[0] > STALE_AFTER * .7 && area - found.peekFirst()[1] < NEW_AREA;
        if (!going && !stale) {
            way = new double[0];
            return;
        }
        if (!going) choose(map, kind, wall, visited, cost, w, h, left, bottom, at, now);

        List<Integer> back = new ArrayList<>();
        for (int i = going ? square(goalX, goalY, left, bottom, w, h) : -1; i >= 0; i = from[i]) back.add(i);
        double[] out = new double[2 * back.size()];
        for (int i = 0; i < back.size(); i++) {
            int k = back.get(back.size() - 1 - i);
            out[2 * i] = left + (k % w + .5) * CELL;
            out[2 * i + 1] = bottom + (k / w + .5) * CELL;
        }
        way = out;
    }

    private boolean goalNew;
    private final java.util.ArrayDeque<double[]> found = new java.util.ArrayDeque<>(); // when, how much it has visited in m2

    private void choose(RoomMap map, Kind[] kind, float[] wall, boolean[] visited, double[] cost, int w, int h, double left, double bottom, Pose at, double now) {
        double best = 1e9;
        int goal = -1;
        for (int i = 0; i < kind.length; i++) {
            if (cost[i] > 1e8 || wall[i] < STAND || !free(kind, w, h, i)) continue;
            int x = i % w, y = i / w;
            double much = worth(kind, visited, cost, w, h, i);
            if (much < WORTH_IT) continue;
            double px = left + (x + .5) * CELL, py = bottom + (y + .5) * CELL;
            if (away(px, py)) continue;
            // What lies ahead is cheaper than what is behind.
            double turn = Math.abs(Pose.turn(Math.atan2(px - at.x(), py - at.y()) - at.heading()));
            // Straight ahead something close will do, or it would turn round wherever the known floor ends.
            if (Math.hypot(px - at.x(), py - at.y()) < (turn < AHEAD ? CLOSE : FAR_ENOUGH)) continue;
            double c = cost[i] * .7 + TURNING * turn - VALUE * much;
            if (c < best) {
                best = c;
                goal = i;
            }
        }
        goalNew = goal >= 0;
        if (goal < 0) goal = longAgo(map, kind, wall, cost, w, h, left, bottom, at);
        if (goal < 0) return;
        going = true;
        goalX = left + (goal % w + .5) * CELL;
        goalY = bottom + (goal / w + .5) * CELL;
        nearest = cost[goal];
        since = now;
    }

    /** Free or right next to it: the way into a room may be known, but not the room yet. */
    private static boolean free(Kind[] kind, int w, int h, int i) {
        if (kind[i] != Kind.UNKNOWN) return kind[i] == Kind.FREE;
        for (int d = 1; d <= INTO; d++) {
            if (i % w >= d && kind[i - d] == Kind.FREE || i % w < w - d && kind[i + d] == Kind.FREE
                    || i >= d * w && kind[i - d * w] == Kind.FREE || i < (h - d) * w && kind[i + d * w] == Kind.FREE) return true;
        }
        return false;
    }

    /** The free place that was not visited for the longest time. */
    private int longAgo(RoomMap map, Kind[] kind, float[] wall, double[] cost, int w, int h, double left, double bottom, Pose at) {
        double[] last = new double[kind.length];
        int reach = (int) (.6 / CELL);
        for (int n = 0; n < map.path.size(); n++) {
            Pose p = map.path.get(n);
            int i = square(p.x(), p.y(), left, bottom, w, h);
            for (int b = Math.max(0, i / w - reach); b <= Math.min(h - 1, i / w + reach); b++) {
                for (int a = Math.max(0, i % w - reach); a <= Math.min(w - 1, i % w + reach); a++) last[b * w + a] = n + 1;
            }
        }
        int best = -1;
        double most = -1;
        for (int i = 0; i < kind.length; i++) {
            if (kind[i] != Kind.FREE || cost[i] > 1e8 || wall[i] < STAND) continue;
            double px = left + (i % w + .5) * CELL, py = bottom + (i / w + .5) * CELL;
            if (away(px, py) || Math.hypot(px - at.x(), py - at.y()) < 1) continue;
            double score = 1 - last[i] / (map.path.size() + 1) + .02 * Math.min(5, cost[i]);
            if (score > most) {
                most = score;
                best = i;
            }
        }
        return best;
    }

    private boolean away(double x, double y) {
        for (Spot d : done) if (Math.hypot(d.x - x, d.y - y) < AROUND) return true;
        return false;
    }

    /** The share around a square where it has not been yet. */
    private static double worth(Kind[] kind, boolean[] visited, double[] cost, int w, int h, int i) {
        double n = 0, all = 0;
        int reach = (int) (AROUND / CELL);
        for (int y = i / w - reach; y <= i / w + reach; y++) for (int x = i % w - reach; x <= i % w + reach; x++) {
            all++;
            if (x < 0 || y < 0 || x >= w || y >= h) {
                n++;
                continue;
            }
            int j = y * w + x;
            if (visited[j] || cost[j] > cost[i] + 3) continue;
            n += kind[j] == Kind.FREE ? SEEN : kind[j] == Kind.UNKNOWN ? 1 : 0;
        }
        return n / all;
    }

    private static boolean[] visited(RoomMap map, int w, int h, double left, double bottom) {
        boolean[] out = new boolean[w * h];
        int reach = (int) (VISITED / CELL);
        for (Pose p : map.path) {
            int i = square(p.x(), p.y(), left, bottom, w, h);
            for (int y = Math.max(0, i / w - reach); y <= Math.min(h - 1, i / w + reach); y++) {
                for (int x = Math.max(0, i % w - reach); x <= Math.min(w - 1, i % w + reach); x++) out[y * w + x] = true;
            }
        }
        return out;
    }

    private static int square(double x, double y, double left, double bottom, int w, int h) {
        return Math.max(0, Math.min(h - 1, (int) ((y - bottom) / CELL))) * w + Math.max(0, Math.min(w - 1, (int) ((x - left) / CELL)));
    }

    /** From each square to the nearest wall, in metres. */
    private static float[] distance(Kind[] kind, int w, int h) {
        float[] d = new float[w * h];
        for (int i = 0; i < d.length; i++) d[i] = kind[i] == Kind.WALL ? 0 : 99;
        float one = (float) CELL, two = (float) (CELL * 1.414);
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int i = y * w + x;
            if (x > 0) d[i] = Math.min(d[i], d[i - 1] + one);
            if (y > 0) d[i] = Math.min(d[i], d[i - w] + one);
            if (x > 0 && y > 0) d[i] = Math.min(d[i], d[i - w - 1] + two);
            if (x < w - 1 && y > 0) d[i] = Math.min(d[i], d[i - w + 1] + two);
        }
        for (int y = h - 1; y >= 0; y--) for (int x = w - 1; x >= 0; x--) {
            int i = y * w + x;
            if (x < w - 1) d[i] = Math.min(d[i], d[i + 1] + one);
            if (y < h - 1) d[i] = Math.min(d[i], d[i + w] + one);
            if (x < w - 1 && y < h - 1) d[i] = Math.min(d[i], d[i + w + 1] + two);
            if (x > 0 && y < h - 1) d[i] = Math.min(d[i], d[i + w - 1] + two);
        }
        return d;
    }

    /** What the last plan was made from. */
    private record Known(Kind[] kind, boolean[] visited, int w, int h, double left, double bottom) {}

    private volatile Known known;

    /** It is already heading for somewhere new, so better go on than turn round for something else. */
    private boolean newAhead(Pose at) {
        Known k = known;
        if (k == null) return false;
        double s = Math.sin(at.heading()), c = Math.cos(at.heading());
        int fresh = 0, all = 0;
        for (double z = .2; z < NEW_WITHIN; z += CELL) {
            boolean here = false;
            for (double x = -.15; x < .16; x += .15) {
                double px = at.x() + x * c + z * s, py = at.y() - x * s + z * c;
                int i = square(px, py, k.left, k.bottom, k.w, k.h);
                if (k.kind[i] == Kind.WALL) return fresh > all * NEW_SHARE && all > 5;
                here |= !k.visited[i];
            }
            all++;
            if (here) fresh++;
        }
        return fresh > all * NEW_SHARE;
    }

    /** Where to go from here, in radians, right is positive; NaN if there is no goal. */
    public double direction(Pose at) {
        if (newAhead(at)) return Double.NaN;
        double[] w = way;
        if (w.length < 4 || Math.hypot(w[w.length - 2] - at.x(), w[w.length - 1] - at.y()) < REACHED) return Double.NaN;
        int near = 0;
        double least = 1e9;
        for (int i = 0; i < w.length; i += 2) {
            double d = Math.hypot(w[i] - at.x(), w[i + 1] - at.y());
            if (d < least) {
                least = d;
                near = i;
            }
        }
        int to = near;
        while (to < w.length - 2 && Math.hypot(w[to] - at.x(), w[to + 1] - at.y()) < LOOK_AHEAD) to += 2;
        double dx = w[to] - at.x(), dy = w[to + 1] - at.y();
        return Math.hypot(dx, dy) < .1 ? Double.NaN : Pose.turn(Math.atan2(dx, dy) - at.heading());
    }

    /** How far ahead the map shows a wall, in metres, at most 3. */
    public static double wallAhead(RoomMap map, Pose at, double halfWidth) {
        double s = Math.sin(at.heading()), c = Math.cos(at.heading());
        for (double z = .1; z < FloorView.FAR; z += RoomMap.CELL) for (double x = -halfWidth; x <= halfWidth + .001; x += halfWidth / 3) {
            int column = (int) ((at.x() + x * c + z * s - map.left) / RoomMap.CELL), row = (int) ((at.y() - x * s + z * c - map.bottom) / RoomMap.CELL);
            if (map.at(column, row) == Kind.WALL) return z;
        }
        return FloorView.FAR;
    }
}
