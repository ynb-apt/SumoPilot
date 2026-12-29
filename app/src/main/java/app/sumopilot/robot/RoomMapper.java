package app.sumopilot.robot;

import app.sumopilot.robot.RoomMap.Pose;
import app.sumopilot.robot.RoomMap.Sight;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/**
 * Finds out where the robot is and draws a map, only from the camera. The robot does not report how far it
 * drove. So striking corners in the pictures are recognised again: how they moved tells how the camera moved.
 * Every small distance a picture is kept as a "place". Seeing an old place again reveals the error that has
 * added up since then, and it is spread over all places in between. Not thread safe.
 */
public final class RoomMapper {
    /** Of the real camera, from the same file as in {@link FloorView}: straight lines bend a little. */
    public static final double LENS = -.051;
    private static final double HALF_VIEW = Math.tan(Math.toRadians(49.8));
    /** At 100 %. All distances here go by this, so that they fit together; {@link #size} corrects it. */
    private static final double METRES_PER_SPEED = 2;
    private static final double SIN = Math.sin(FloorView.TILT), COS = Math.cos(FloorView.TILT);
    private static final double CAMERA_AHEAD = .05; // of the axle, in metres
    private static final double NEW_PLACE_M = .18, NEW_PLACE_TURN = Math.toRadians(12);
    // Up to here the floor tells the distance; error of distances beyond it; how much worse all are while turning.
    private static final double CLOSE = .7, DEEP = .2, SMEAR = 4;
    private static final double SMEARED = .6;
    private static final double FAR_OFF = .5;
    private static final int KNOWN = 8, ENOUGH = 14, SURE = 24, WINDOW = 9;

    /** One corner is x to the right and y below the camera for each metre ahead. */
    private static final class Shot {
        Landmarks marks;
        boolean smeared;
        float[] x, y, ahead, doubt; // doubt: how wrong "ahead" may be, as a share of it
        float[] first, firstDoubt; // "ahead" as estimated from this picture alone
        boolean[] floor; // lies on the floor: these distances are right, the others only roughly
        int[] id; // the same number in several places means the same corner, 0 is none
        float[] side; // see Sight
        float[] depth, edge; // for each column how far ahead something stands: by the network and by the end of the floor
    }

    private static final class Place {
        Shot shot;
        Pose pose;
        Pose told; // way from the place before, going by the commands alone
        double nod, travelled;
        int link = -1; // to the place before
    }

    /** Place b as seen from place a. @param trust how certain (x, y, heading) are: the inverse of their covariance */
    private record Link(int a, int b, Pose is, double[][] trust, boolean again) {}

    /** @param to the corners that agree, see {@link Landmarks#match} */
    private record Match(Pose pose, int fits, int of, double[][] trust, int[] to) {}

    private final double lens;
    private final Random random = new Random(3);
    private final List<Place> places = new ArrayList<>();
    private final List<Link> links = new ArrayList<>();
    private final List<Place> trail = new ArrayList<>(); // in the order they were visited
    private int here; // the place from which the current position is counted
    private Pose moved = new Pose(0, 0, 0), told = moved; // since that place; "told" going by the commands alone
    private final List<Place> recent = new ArrayList<>(); // refined together
    private int ids;
    private double travelled;
    private int arrivals;
    private final List<Pose> elsewhere = new ArrayList<>(); // where the last pictures seem to be from instead
    private final List<Move> moves = new ArrayList<>(); // large corrections that wait for a second picture
    private int broken = -1; // the last link that no picture confirms
    private double sizes; // sum of what the single pictures say about the size of everything, as logarithms
    private double sized;
    private double speed, doubt, turnDoubt; // how wrong "moved" may be, in metres and radians
    private int blind, recognised;
    private Pose turned = new Pose(0, 0, 0);

    public RoomMapper(double lens) { this.lens = lens; }

    /**
     * @param grey picture, one byte for each point
     * @param near from the depth network @param view has looked at the same one
     * @param speed what the robot was told, -100 to 100 @param seconds since the last picture
     * @param angle how far it has turned since then, by the {@link Compass} @param sure whether that could be seen
     * @param rate how fast it was turning, radians a second: then the picture is smeared
     */
    public void picture(byte[] grey, int width, int height, float[] near, int nearWidth, int nearHeight, FloorView view,
            double speed, double seconds, double angle, boolean sure, double rate) {
        seconds = Math.min(1, seconds);
        this.speed += (speed - this.speed) * Math.min(1, seconds / .2);
        double ahead = this.speed / 100 * METRES_PER_SPEED * seconds;
        Pose step = new Pose(Math.sin(angle / 2) * ahead, Math.cos(angle / 2) * ahead, angle);
        Pose guess = moved.plus(step);
        told = told.plus(step);
        doubt += .01 + .25 * Math.abs(ahead);
        turnDoubt += sure ? .004 + .03 * Math.abs(angle) + .05 * Math.abs(ahead) : .05 + .3 * Math.abs(angle);
        boolean smeared = Math.abs(rate) > SMEARED;

        Shot shot = view.floorSeen() ? shot(grey, width, height, near, nearWidth, nearHeight, view) : null;
        if (shot != null) shot.smeared = smeared;
        if (shot == null) { // nothing to go by except what the robot was told
            if (places.isEmpty()) return;
            blind++;
            moved = guess;
            return;
        }
        if (places.isEmpty()) {
            place(shot, new Pose(0, 0, 0));
            return;
        }
        Match m = compare(places.get(here).shot, shot, guess, doubt, turnDoubt);
        boolean seen = m != null && m.fits >= KNOWN && m.fits > m.of * .35;
        // Nothing jumps: then something else only looked alike.
        if (seen && (Math.hypot(m.pose.x() - guess.x(), m.pose.y() - guess.y()) > .12 + 3 * doubt
                || Math.abs(Pose.turn(m.pose.heading() - guess.heading())) > .1 + 3 * turnDoubt)) seen = false;
        if (seen) {
            moved = m.pose;
            blind = 0;
            doubt = turnDoubt = 0;
        } else {
            moved = guess;
            blind++;
        }
        if (smeared && !seen && Math.hypot(moved.x(), moved.y()) < 2 * NEW_PLACE_M) return; // nothing to recognise later
        if (Math.hypot(moved.x(), moved.y()) > NEW_PLACE_M || Math.abs(moved.heading()) > NEW_PLACE_TURN
                || blind >= 2 || seen && m.fits < SURE + 6) arrive(shot, seen ? m : null);
    }

    private int place(Shot shot, Pose pose) {
        Place p = new Place();
        p.shot = shot;
        p.pose = pose;
        p.told = told;
        p.travelled = travelled;
        places.add(p);
        trail.add(p);
        recent.add(p);
        if (recent.size() > WINDOW) recent.remove(0);
        here = places.size() - 1;
        doubt = turnDoubt = 0;
        moved = told = new Pose(0, 0, 0);
        return here;
    }

    /** Adds the current place, or goes on from an old one if the robot has been here before. */
    private void arrive(Shot shot, Match m) {
        double distance = Math.hypot(moved.x(), moved.y());
        double[][] trust = m != null ? trust(.01 + distance * .08, .007 + Math.abs(moved.heading()) * .02)
                : trust(.03 + doubt, .02 + turnDoubt);
        travelled += distance + Math.abs(moved.heading()) * .1;
        int before = here;
        Pose way = moved, pose = places.get(here).pose.plus(moved);

        record Candidate(int place, int[] to, int n) {}
        List<Candidate> candidates = new ArrayList<>();
        arrivals++;
        for (int i = 0; i < places.size(); i++) {
            Place p = places.get(i);
            if (i == before || recent.contains(p)) continue;
            // Those that should be near, and a few others in turn in case the robot was carried away.
            boolean near = Math.hypot(p.pose.x() - pose.x(), p.pose.y() - pose.y()) < 3 + allowed(p);
            if (!near && (i + arrivals) % Math.max(1, places.size() / 40) != 0) continue;
            int[] to = places.get(i).shot.marks.match(shot.marks);
            int n = 0;
            for (int t : to) if (t >= 0) n++;
            if (n >= ENOUGH) candidates.add(new Candidate(i, to, n));
        }
        candidates.sort((a, b) -> b.n - a.n);
        List<Link> found = new ArrayList<>();
        Link jump = null;
        int same = -1;
        Pose offset = null;
        for (Candidate c : candidates.subList(0, Math.min(8, candidates.size()))) {
            Pose expected = pose.from(places.get(c.place).pose);
            Match again = compare(places.get(c.place).shot, shot, c.to, expected, 0, 0);
            if (again == null || again.fits < ENOUGH || again.fits < again.of * .4) continue;
            // How far off the position can be by now, and how certain the picture is.
            double may = allowed(places.get(c.place)), sure = Math.sqrt(1 / weakest(again.trust));
            double off = Math.hypot(again.pose.x() - expected.x(), again.pose.y() - expected.y())
                    + Math.abs(Pose.turn(again.pose.heading() - expected.heading())) * .7;
            if (sure > .18) continue;
            if (off > may + 2 * sure) {
                if (jump == null && sure < .12 && again.fits >= SURE && again.fits > again.of * .6) {
                    jump = new Link(c.place, -1, again.pose, again.trust, true);
                }
                continue;
            }
            // The farther it is from where it should be, the more has to fit: things may look alike.
            if (off > .35 && (again.fits < SURE || again.fits < again.of * .55)) continue;
            if (off > FAR_OFF && !confirmed(places.get(c.place).pose.plus(again.pose), pose)) continue;
            found.add(new Link(c.place, -1, again.pose, again.trust, true));
            if (same < 0 && again.fits > SURE + 10 && Math.hypot(again.pose.x(), again.pose.y()) < .12
                    && Math.abs(again.pose.heading()) < Math.toRadians(8)) {
                same = c.place;
                offset = again.pose;
            }
        }
        if (same >= 0) {
            // place "same" as seen from "before"
            Pose back = way.plus(new Pose(0, 0, 0).from(offset));
            links.add(new Link(before, same, back, trust, true));
            here = same;
            moved = offset;
            told = new Pose(0, 0, 0);
            doubt = turnDoubt = 0;
            recent.clear();
            recent.add(places.get(same));
            trail.add(places.get(same));
        } else {
            if (m != null) {
                Shot a = places.get(before).shot;
                for (int i = 0; i < m.to.length; i++) {
                    if (m.to[i] < 0) continue;
                    if (a.id[i] == 0) a.id[i] = ++ids;
                    shot.id[m.to[i]] = a.id[i];
                }
            }
            int now = place(shot, pose);
            refineRecent();
            Pose from = places.get(before).pose;
            way = places.get(now).pose.from(from);
            if (m == null) broken = links.size();
            places.get(now).link = links.size();
            links.add(new Link(before, now, way, trust, false));
            if (found.isEmpty() && carried(now, jump)) found.add(jump);
            for (Link l : found) links.add(new Link(l.a, now, l.is, l.trust, true));
        }
        if (!found.isEmpty()) {
            recognised++;
            elsewhere.clear();
            broken = -1;
            spread();
        }
        blind = 0;
    }

    /** A place it was at, moves the map this much. */
    private record Move(Pose by, int arrival) {}

    /**
     * Two things that look alike would tear the map apart, so a large correction needs a second picture that says the same.
     * @param there where this picture was taken according to an old one @param here according to the way since then
     */
    private boolean confirmed(Pose there, Pose here) {
        Pose by = there.plus(new Pose(0, 0, 0).from(here));
        boolean agreed = false;
        for (Move m : moves) {
            Pose p = m.by.plus(here);
            agreed |= m.arrival != arrivals && Math.hypot(p.x() - there.x(), p.y() - there.y()) < .3 && Math.abs(Pose.turn(p.heading() - there.heading())) < .2;
        }
        moves.removeIf(m -> arrivals - m.arrival > 4);
        moves.add(new Move(by, arrivals));
        return agreed;
    }

    /** How far the position can be off compared with that place, in metres. */
    private double allowed(Place p) { return .15 + .08 * (travelled - p.travelled); }

    /**
     * Whether somebody has carried the robot to another place: there was a moment without any known corner,
     * and since then several pictures in a row all say the same about where it is instead.
     * @param jump the current place as seen from an old one, or null
     */
    private boolean carried(int now, Link jump) {
        if (jump == null || broken < 0) return false;
        // Where the map would have to be moved to: the same for all places since then if it is true.
        Pose there = places.get(jump.a).pose.plus(jump.is).plus(new Pose(0, 0, 0).from(places.get(now).pose));
        if (!elsewhere.isEmpty()) {
            Pose last = elsewhere.get(elsewhere.size() - 1);
            Pose here = places.get(now).pose, p = there.plus(here), q = last.plus(here);
            if (Math.hypot(p.x() - q.x(), p.y() - q.y()) > .5 || Math.abs(Pose.turn(p.heading() - q.heading())) > .25) elsewhere.clear();
        }
        elsewhere.add(there);
        if (elsewhere.size() < 3) return false;
        Link l = links.get(broken);
        links.set(broken, new Link(l.a, l.b, l.is, trust(20, 6), false));
        for (int i = l.b; i < places.size(); i++) places.get(i).pose = there.plus(places.get(i).pose);
        for (int i = 0; i < l.b; i++) recent.remove(places.get(i));
        places.get(l.b).link = -1;
        return true;
    }

    // ---- what a picture shows ----

    private Shot shot(byte[] grey, int width, int height, float[] near, int nw, int nh, FloorView view) {
        Shot s = new Shot();
        s.marks = new Landmarks(grey, width, height);
        int n = s.marks.count;
        s.x = new float[n];
        s.y = new float[n];
        s.ahead = new float[n];
        s.doubt = new float[n];
        s.floor = new boolean[n];
        double focal = width / 2.0 / HALF_VIEW;
        float[] around = new float[9];
        for (int i = 0; i < n; i++) {
            double x = (s.marks.x[i] - width / 2.0) / focal, y = (s.marks.y[i] - height / 2.0) / focal, k = straight(x, y);
            double deep = COS + y * k * SIN; // as if the camera looked straight ahead
            s.x[i] = (float) (x * k / deep);
            s.y[i] = (float) ((y * k * COS - SIN) / deep);
            int cx = Math.max(1, Math.min(nw - 2, (int) (s.marks.x[i] / width * nw)));
            int cy = Math.max(1, Math.min(nh - 2, (int) (s.marks.y[i] / height * nh)));
            for (int j = 0; j < 9; j++) around[j] = near[(cy + j / 3 - 1) * nw + cx + j % 3 - 1];
            Arrays.sort(around);
            double z = view.ahead(around[4]), floor = s.y[i] > .05 ? FloorView.CAMERA_HEIGHT / s.y[i] : 99;
            double edge = (around[7] - around[1]) / Math.max(.01, around[4]); // near and far things meet here
            s.doubt[i] = (float) Math.min(.6, .12 + .05 * z + edge * .5);
            if (z > floor * .8) { // lies on the floor, so its height in the picture tells the distance
                z = floor;
                s.floor[i] = true;
                s.doubt[i] = (float) Math.min(.5, .04 + .12 * z);
            }
            s.ahead[i] = (float) Math.max(.08, Math.min(12, z));
        }
        s.first = s.ahead.clone();
        s.firstDoubt = s.doubt.clone();
        s.id = new int[n];
        double[] free = view.distances();
        s.side = new float[free.length];
        s.depth = new float[free.length];
        s.edge = new float[free.length];
        for (int i = 0; i < free.length; i++) {
            double x = ((i + .5) / free.length * 2 - 1) * HALF_VIEW;
            s.side[i] = (float) (x * straight(x, Math.min(.7, FloorView.CAMERA_HEIGHT / Math.max(.1, free[i]))));
            s.edge[i] = (float) free[i];
            int level = (int) (FloorView.HORIZON * nh - 1) * nw + i;
            s.depth[i] = (float) view.ahead(Math.max(near[level], near[level + nw]));
        }
        return s;
    }

    /** Takes the bending of the lens out. */
    private double straight(double x, double y) {
        double r2 = x * x + y * y, k = 1;
        for (int i = 0; i < 4; i++) k = 1 / (1 + lens * r2 * k * k);
        return k;
    }

    // ---- where one picture was taken as seen from another ----

    private Match compare(Shot a, Shot b, Pose guess, double doubt, double turnDoubt) {
        return compare(a, b, a.marks.match(b.marks), guess, doubt, turnDoubt);
    }

    /** @param doubt how far the guess may be off, 0: it may be all wrong */
    private Match compare(Shot a, Shot b, int[] to, Pose guess, double doubt, double turnDoubt) {
        int n = 0;
        int[] p = new int[to.length], q = new int[to.length];
        for (int i = 0; i < to.length; i++) if (to[i] >= 0) {
            p[n] = i;
            q[n++] = to[i];
        }
        if (n < (doubt > 0 ? KNOWN : ENOUGH)) return null;
        Pose best = guess;
        double most = score(a, b, p, q, n, guess) * 1.1;
        for (int i = 0; i < 220; i++) {
            int j = random.nextInt(n), k = random.nextInt(n);
            Pose t;
            if (i % 3 == 0) { // only turned a little differently from the guess
                double z = a.ahead[p[j]], dx = a.x[p[j]] * z - guess.x(), dz = z - guess.y();
                t = new Pose(guess.x(), guess.y(), Math.atan2(dx, dz) - Math.atan(b.x[q[j]]));
            } else {
                double ax = a.x[p[j]] * a.ahead[p[j]], az = a.ahead[p[j]], bx = b.x[q[j]] * b.ahead[q[j]], bz = b.ahead[q[j]];
                double cx = a.x[p[k]] * a.ahead[p[k]] - ax, cz = a.ahead[p[k]] - az, dx = b.x[q[k]] * b.ahead[q[k]] - bx, dz = b.ahead[q[k]] - bz;
                double l = Math.hypot(cx, cz), m = Math.hypot(dx, dz);
                if (l < .15 || m < .15 || l / m > 1.5 || m / l > 1.5) continue;
                double turn = Pose.turn(Math.atan2(cx, cz) - Math.atan2(dx, dz)), s = Math.sin(turn), c = Math.cos(turn);
                t = new Pose(ax - bx * c - bz * s, az + bx * s - bz * c, turn);
            }
            double fits = score(a, b, p, q, n, t);
            if (fits > most) {
                most = fits;
                best = t;
            }
        }
        return refine(a, b, p, q, n, best, doubt > 0 ? guess : null, doubt, turnDoubt);
    }

    /** x, y and nearness of corner i of a, as it would appear at pose t, and how much they may be off. */
    private static boolean project(Shot a, int i, double tx, double ty, double s, double c, double[] out) {
        double z = a.ahead[i], u = a.x[i], dx = u * z - tx, dz = z - ty, px = dx * c - dz * s, pz = dx * s + dz * c;
        if (pz < .06) return false;
        out[0] = px / pz;
        out[1] = a.y[i] * z / pz;
        out[2] = pz;
        double e = a.doubt[i] * z, gx = u * c - s, gz = u * s + c;
        double ex = (gx - out[0] * gz) / pz * e, ey = (a.y[i] - out[1] * gz) / pz * e, ez = gz / pz * e;
        out[3] = .012 * .012 + ex * ex;
        out[4] = .02 * .02 + ey * ey;
        out[5] = ez * ez;
        return true;
    }

    private double score(Shot a, Shot b, int[] p, int[] q, int n, Pose t) {
        double s = Math.sin(t.heading()), c = Math.cos(t.heading()), sum = 0;
        double[] o = new double[6];
        for (int k = 0; k < n; k++) {
            if (!project(a, p[k], t.x(), t.y(), s, c, o)) continue;
            double ex = o[0] - b.x[q[k]], ey = o[1] - b.y[q[k]], ez = Math.log(o[2] / b.ahead[q[k]]), dz = b.doubt[q[k]];
            double e = ex * ex / o[3] + ey * ey / (o[4] + .0012) + ez * ez / (o[5] + dz * dz);
            if (e < 9) sum += 1 - e / 9 * .5;
        }
        return sum;
    }

    /** Least squares for x, y, heading, how much the camera nods and the common error of the distances. */
    private Match refine(Shot a, Shot b, int[] p, int[] q, int n, Pose t, Pose guess, double doubt, double turnDoubt) {
        double x = t.x(), y = t.y(), turn = t.heading(), nod = 0, factor = 0;
        double[] o = new double[6];
        double[][] h = new double[5][6];
        int fits = 0;
        int[] agree = new int[a.marks.count];
        for (int round = 0; round < 12; round++) {
            for (double[] row : h) Arrays.fill(row, 0);
            double s = Math.sin(turn), c = Math.cos(turn);
            fits = 0;
            Arrays.fill(agree, -1);
            for (int k = 0; k < n; k++) {
                if (!project(a, p[k], x, y, s, c, o)) continue;
                int j = q[k];
                double z = o[2], ex = b.x[j] - o[0], ey = b.y[j] - o[1] - nod, ez = Math.log(b.ahead[j] / z) - factor, dz = b.doubt[j];
                double wx = 1 / o[3], wy = 1 / o[4], wz = 1 / (o[5] + dz * dz);
                double chi = ex * ex * wx + ey * ey * wy + ez * ez * wz;
                if (chi < 8) {
                    fits++;
                    agree[p[k]] = j;
                }
                double soft = 1 / (1 + chi / 4);
                soft *= soft;
                // Moving the camera by (x, y) moves the point by -(c, s) to the side and -(-s, c) ahead of it.
                double[] gz = {-s, -c, o[0] * z}, gx = {-c, s, -z};
                double[] jx = new double[5], jy = new double[5], jz = new double[5];
                for (int m = 0; m < 3; m++) {
                    jx[m] = (gx[m] - o[0] * gz[m]) / z;
                    jy[m] = -o[1] * gz[m] / z;
                    jz[m] = gz[m] / z;
                }
                jy[3] = 1;
                jz[4] = 1;
                add(h, jx, ex, wx * soft);
                add(h, jy, ey, wy * soft);
                add(h, jz, ez, wz * soft);
            }
            add(h, new double[] {0, 0, 0, 1, 0}, -nod, 1 / (.04 * .04));
            add(h, new double[] {0, 0, 0, 0, 1}, -factor, 1 / (.35 * .35));
            if (guess != null) {
                double way = 1 / Math.pow(.02 + doubt, 2), angle = 1 / Math.pow(.01 + turnDoubt, 2);
                add(h, new double[] {1, 0, 0, 0, 0}, guess.x() - x, way);
                add(h, new double[] {0, 1, 0, 0, 0}, guess.y() - y, way);
                add(h, new double[] {0, 0, 1, 0, 0}, Pose.turn(guess.heading() - turn), angle);
            }
            for (int m = 0; m < 5; m++) h[m][m] += 1e-6;
            double[] d = solve(h);
            if (d == null) return null;
            double limit = Math.min(1, .5 / (Math.hypot(d[0], d[1]) + Math.abs(d[2]) + 1e-9));
            x += d[0] * limit;
            y += d[1] * limit;
            turn += d[2] * limit;
            nod += d[3] * limit;
            factor += d[4] * limit;
            if (round > 3 && Math.hypot(d[0], d[1]) + Math.abs(d[2]) < 1e-4) break;
        }
        // The errors of the single corners are not independent, so never trust them completely; and if all
        // distances are off by the same share, so is the way.
        double[][] sure = inverse(h, 5);
        if (sure == null) return null;
        double[][] error = new double[3][3];
        for (int i = 0; i < 3; i++) for (int j = 0; j < 3; j++) error[i][j] = 4 * sure[i][j];
        double way = Math.hypot(x, y);
        error[0][0] += .02 * .02 + .1 * .1 * x * x;
        error[1][1] += .02 * .02 + .1 * .1 * y * y;
        error[0][1] += .1 * .1 * x * y;
        error[1][0] = error[0][1];
        error[2][2] += .015 * .015 + .02 * .02 * way * way;
        return new Match(new Pose(x, y, Pose.turn(turn)), fits, n, inverse(error, 3), agree);
    }

    private static double[][] trust(double metres, double radians) {
        double way = 1 / (metres * metres);
        return new double[][] {{way, 0, 0}, {0, way, 0}, {0, 0, 1 / (radians * radians)}};
    }

    /** How certain the position is in its worst direction. */
    private static double weakest(double[][] trust) {
        double[][] e = inverse(trust, 3);
        return e == null ? 1e-9 : 1 / (e[0][0] + e[1][1]);
    }

    private static double[][] inverse(double[][] m, int n) {
        double[][] out = new double[n][n];
        for (int c = 0; c < n; c++) {
            double[][] h = new double[n][n + 1];
            for (int i = 0; i < n; i++) System.arraycopy(m[i], 0, h[i], 0, n);
            h[c][n] = 1;
            double[] x = solve(h);
            if (x == null) return null;
            for (int i = 0; i < n; i++) out[i][c] = x[i];
        }
        return out;
    }

    private static void add(double[][] h, double[] j, double e, double w) {
        for (int a = 0; a < 5; a++) {
            if (j[a] == 0) continue;
            for (int b = 0; b < 5; b++) h[a][b] += w * j[a] * j[b];
            h[a][5] += w * j[a] * e;
        }
    }

    /** The last column is the right side. */
    private static double[] solve(double[][] given) {
        int n = given.length;
        double[][] m = new double[n][];
        for (int i = 0; i < n; i++) m[i] = given[i].clone();
        for (int i = 0; i < n; i++) {
            int top = i;
            for (int r = i + 1; r < n; r++) if (Math.abs(m[r][i]) > Math.abs(m[top][i])) top = r;
            double[] row = m[top];
            m[top] = m[i];
            m[i] = row;
            if (!(Math.abs(row[i]) > 1e-12)) return null;
            for (int r = i + 1; r < n; r++) {
                double f = m[r][i] / row[i];
                if (f != 0) for (int c = i; c <= n; c++) m[r][c] -= f * row[c];
            }
        }
        double[] x = new double[n];
        for (int i = n - 1; i >= 0; i--) {
            double v = m[i][n];
            for (int c = i + 1; c < n; c++) v -= m[i][c] * x[c];
            x[i] = v / m[i][i];
        }
        return x;
    }

    // ---- several places at once ----

    /**
     * Finds the last places and the distances of all corners seen from them so that everything fits together.
     * From one picture alone a distance is a rough guess, but seen from several places it is exact.
     */
    private void refineRecent() {
        int n = recent.size();
        if (n < 2) return;
        java.util.Map<Integer, Integer> index = new java.util.HashMap<>();
        List<int[]> seen = new ArrayList<>(); // for each corner: place, number there, place, number there ...
        for (int f = 0; f < n; f++) {
            Shot s = recent.get(f).shot;
            for (int i = 0; i < s.id.length; i++) {
                if (s.id[i] == 0) continue;
                Integer at = index.putIfAbsent(s.id[i], seen.size());
                if (at == null) seen.add(new int[] {f, i});
                else {
                    int[] o = Arrays.copyOf(seen.get(at), seen.get(at).length + 2);
                    o[o.length - 2] = f;
                    o[o.length - 1] = i;
                    seen.set(at, o);
                }
            }
        }
        int points = seen.size(), size = 5 * n;
        double[] depth = new double[points], base = new double[points], baseTrust = new double[points], sharp = new double[points];
        for (int k = 0; k < points; k++) {
            int[] o = seen.get(k);
            Shot s = recent.get(o[0]).shot;
            boolean known = o[0] == 0; // has been refined before
            base[k] = depth[k] = Math.log(known ? s.ahead[o[1]] : s.first[o[1]]);
            baseTrust[k] = 1 / Math.pow(known ? Math.max(.06, s.doubt[o[1]]) : Math.max(.5, s.firstDoubt[o[1]] * 1.5), 2);
        }
        double[][] pose = new double[n][];
        for (int f = 0; f < n; f++) {
            Place p = recent.get(f);
            pose[f] = new double[] {p.pose.x(), p.pose.y(), p.pose.heading(), p.nod, 0}; // the last is the common factor, as a logarithm
        }
        for (int round = 0; round < 8; round++) {
            double[][] h = new double[size][size + 1];
            double[][] cross = new double[points][];
            double[] pull = new double[points];
            for (int k = 0; k < points; k++) {
                int[] o = seen.get(k);
                if (o.length < 4) continue;
                double[] mix = cross[k] = new double[size];
                int a = o[0];
                Shot from = recent.get(a).shot;
                double z = Math.exp(depth[k]), u = from.x[o[1]], sa = Math.sin(pose[a][2]), ca = Math.cos(pose[a][2]);
                double px = u * z * ca + z * sa, py = -u * z * sa + z * ca, low = (from.y[o[1]] - pose[a][3]) * z;
                double own = baseTrust[k], pulled = own * (base[k] - depth[k] - pose[a][4]);
                h[5 * a + 4][5 * a + 4] += own;
                h[5 * a + 4][size] += pulled;
                mix[5 * a + 4] += own;
                for (int q = 2; q < o.length; q += 2) {
                    int f = o[q];
                    Shot to = recent.get(f).shot;
                    int j = o[q + 1];
                    double s = Math.sin(pose[f][2]), c = Math.cos(pose[f][2]);
                    double dx = pose[a][0] + px - pose[f][0], dy = pose[a][1] + py - pose[f][1], r = dx * c - dy * s, w = dx * s + dy * c;
                    if (w < .05) continue;
                    double eu = to.x[j] - r / w, ev = to.y[j] - pose[f][3] - low / w, ez = Math.log(to.first[j] / w) - pose[f][4];
                    double wu = 1 / (.007 * .007), wv = 1 / (.010 * .010), wz = 1 / Math.pow(Math.max(.5, to.firstDoubt[j] * 1.5), 2);
                    double soft = Math.pow(1 / (1 + (eu * eu * wu + ev * ev * wv) / 9), 2);
                    wz /= Math.pow(1 + ez * ez * wz / 4, 2);
                    // side and ahead: change with own x, y, heading; anchor x, y, heading; distance
                    double[] gr = {-c, s, -w, c, -s, py * c + px * s, px * c - py * s};
                    double[] gw = {-s, -c, r, s, c, py * s - px * c, px * s + py * c};
                    double[] ju = new double[10], jv = new double[10], jz = new double[10]; // own 0-3, anchor 4-7, own factor 8, distance 9
                    for (int m = 0; m < 7; m++) {
                        int t = m < 3 ? m : m < 6 ? m + 1 : 9;
                        ju[t] = (gr[m] - r / w * gw[m]) / w;
                        jv[t] = -low / w / w * gw[m];
                        jz[t] = gw[m] / w;
                    }
                    jv[3] = 1;
                    jv[7] = -z / w;
                    jv[9] += low / w;
                    jz[8] = 1;
                    int[] at = {5 * f, 5 * f + 1, 5 * f + 2, 5 * f + 3, 5 * a, 5 * a + 1, 5 * a + 2, 5 * a + 3, 5 * f + 4};
                    for (int e = 0; e < 3; e++) {
                        double[] l = e == 0 ? ju : e == 1 ? jv : jz;
                        double weight = e == 0 ? wu * soft : e == 1 ? wv * soft : wz, error = e == 0 ? eu : e == 1 ? ev : ez;
                        for (int m = 0; m < 9; m++) {
                            double x = weight * l[m];
                            if (x == 0) continue;
                            for (int t = 0; t < 9; t++) h[at[m]][at[t]] += x * l[t];
                            h[at[m]][size] += x * error;
                            mix[at[m]] += x * l[9];
                        }
                        own += weight * l[9] * l[9];
                        pulled += weight * l[9] * error;
                    }
                }
                own *= 1.0001;
                sharp[k] = own;
                pull[k] = pulled;
                for (int m = 0; m < size; m++) {
                    if (mix[m] == 0) continue;
                    double x = mix[m] / own;
                    for (int t = 0; t < size; t++) h[m][t] -= x * mix[t];
                    h[m][size] -= x * pulled;
                }
            }
            for (int f = 0; f < n; f++) {
                h[5 * f + 3][5 * f + 3] += 1 / (.03 * .03);
                h[5 * f + 3][size] -= pose[f][3] / (.03 * .03);
                double factor = f == 0 ? .2 : .35;
                h[5 * f + 4][5 * f + 4] += 1 / (factor * factor);
                h[5 * f + 4][size] -= pose[f][4] / (factor * factor);
                if (f > 0) wheels(h, size, f, pose, recent.get(f).told);
            }
            for (int m = 0; m < size; m++) {
                h[m][m] += m < 3 ? 1e12 : 1e-6;
            }
            double[] d = solve(h);
            if (d == null) return;
            double most = 0;
            for (double x : d) most = Math.max(most, Math.abs(x));
            double limit = Math.min(1, .4 / (most + 1e-9));
            for (int f = 0; f < n; f++) for (int m = 0; m < 5; m++) pose[f][m] += limit * d[5 * f + m];
            for (int k = 0; k < points; k++) {
                if (cross[k] == null) continue;
                double x = pull[k];
                for (int m = 0; m < size; m++) x -= cross[k][m] * d[m];
                depth[k] = Math.max(-2.5, Math.min(2.7, depth[k] + limit * Math.max(-.7, Math.min(.7, x / sharp[k]))));
            }
            if (most < 3e-4) break;
        }
        for (int f = 1; f < n; f++) { // a few wrong corners can pull a place far away
            Pose is = new Pose(pose[f][0], pose[f][1], pose[f][2]).from(new Pose(pose[f - 1][0], pose[f - 1][1], pose[f - 1][2]));
            Pose was = recent.get(f).pose.from(recent.get(f - 1).pose);
            if (Math.hypot(is.x() - was.x(), is.y() - was.y()) > .2 || Math.abs(Pose.turn(is.heading() - was.heading())) > .25) return;
        }
        for (int f = 0; f < n; f++) {
            recent.get(f).pose = new Pose(pose[f][0], pose[f][1], Pose.turn(pose[f][2]));
            recent.get(f).nod = pose[f][3];
            int link = recent.get(f).link;
            if (f > 0 && link >= 0) {
                Link l = links.get(link);
                links.set(link, new Link(l.a, l.b, recent.get(f).pose.from(recent.get(f - 1).pose), l.trust, false));
            }
        }
        double error = 0, weight = 0;
        for (int k = 0; k < points; k++) {
            int[] o = seen.get(k);
            if (o.length < 4) continue;
            Place a = recent.get(o[0]);
            double z = Math.exp(depth[k]);
            Pose there = a.pose.plus(new Pose(a.shot.x[o[1]] * z, z, 0));
            for (int q = 0; q < o.length; q += 2) {
                Place p = recent.get(o[q]);
                double w = there.from(p.pose).y();
                if (w < .05) continue;
                if (o[q] == n - 1 && p.shot.floor[o[q + 1]] && sharp[k] > 6 * baseTrust[k]) {
                    double e = Math.log(p.shot.first[o[q + 1]] / w), t = 1 / Math.pow(p.shot.firstDoubt[o[q + 1]], 2) / (1 + e * e * 4);
                    error += t * e;
                    weight += t;
                }
                p.shot.ahead[o[q + 1]] = (float) w;
                p.shot.doubt[o[q + 1]] = (float) Math.max(.03, Math.min(.6, 2 / Math.sqrt(sharp[k])));
            }
        }
        if (weight > 0) { // the errors within one picture belong together, so it counts at most as one
            double share = Math.min(1, weight / 40);
            sizes += share * error / weight;
            sized += share;
        }
    }

    /** Wheels do not slip sideways much, and roughly do what they are told. */
    private static void wheels(double[][] h, int size, int f, double[][] pose, Pose told) {
        double[] a = pose[f - 1], b = pose[f];
        double s = Math.sin(a[2]), c = Math.cos(a[2]), dx = b[0] - a[0], dy = b[1] - a[1], r = dx * c - dy * s, w = dx * s + dy * c;
        double turn = Pose.turn(b[2] - a[2]), t = turn / 2;
        // Driving a bow, the way points half the turn aside; the camera in front of the axle swings out in addition.
        double e1 = Math.sin(t) * w - Math.cos(t) * r + CAMERA_AHEAD * Math.sin(t), e2 = told.y() - w, e3 = Pose.turn(told.heading() - turn);
        double way = Math.abs(told.y());
        double w1 = 1 / Math.pow(.008 + .06 * way, 2), w2 = 1 / Math.pow(.02 + .05 * way, 2);
        double w3 = 1 / Math.pow(.015 + .04 * Math.abs(told.heading()), 2);
        int i = 5 * (f - 1), j = 5 * f;
        int[] at = {i, i + 1, i + 2, j, j + 1, j + 2};
        double[] gr = {-c, s, -w, c, -s, 0}, gw = {-s, -c, r, s, c, 0}, gt = {0, 0, -.5, 0, 0, .5};
        double[][] g = new double[3][6];
        for (int m = 0; m < 6; m++) {
            g[0][m] = Math.cos(t) * gr[m] - Math.sin(t) * gw[m] - (Math.cos(t) * w + Math.sin(t) * r + CAMERA_AHEAD * Math.cos(t)) * gt[m];
            g[1][m] = gw[m];
            g[2][m] = 2 * gt[m];
        }
        double[] error = {e1, e2, e3}, weight = {w1, w2, w3};
        for (int e = 0; e < 3; e++) for (int m = 0; m < 6; m++) {
            for (int q = 0; q < 6; q++) h[at[m]][at[q]] += weight[e] * g[e][m] * g[e][q];
            h[at[m]][size] += weight[e] * g[e][m] * error[e];
        }
    }

    // ---- spreading the errors over all places ----

    private void spread() {
        int n = places.size();
        double[] pose = new double[3 * n];
        for (int i = 0; i < n; i++) {
            Pose p = places.get(i).pose;
            pose[3 * i] = p.x();
            pose[3 * i + 1] = p.y();
            pose[3 * i + 2] = p.heading();
        }
        int e = links.size();
        double[] w = new double[e], sin = new double[e], cos = new double[e], side = new double[e], ahead = new double[e];
        // It goes on from the last result, so a little each time is enough.
        for (int round = 0; round < 3; round++) {
            double[] g = new double[3 * n], diagonal = new double[3 * n];
            for (int k = 0; k < e; k++) {
                Link l = links.get(k);
                int a = 3 * l.a, b = 3 * l.b;
                double s = sin[k] = Math.sin(pose[a + 2]), c = cos[k] = Math.cos(pose[a + 2]), dx = pose[b] - pose[a], dy = pose[b + 1] - pose[a + 1];
                double r = side[k] = dx * c - dy * s, f = ahead[k] = dx * s + dy * c;
                double er = l.is.x() - r, ef = l.is.y() - f, et = Pose.turn(l.is.heading() - pose[b + 2] + pose[a + 2]);
                double[][] t = l.trust;
                double chi = er * (t[0][0] * er + t[0][1] * ef + t[0][2] * et) + ef * (t[1][0] * er + t[1][1] * ef + t[1][2] * et)
                        + et * (t[2][0] * er + t[2][1] * ef + t[2][2] * et);
                // A link that contradicts all others is probably a mistake and must not bend the map.
                double soft = l.again ? Math.pow(Math.min(1, 2 * 6 / (6 + chi)), 2) : 1;
                w[k] = soft;
                double wp = Math.max(t[0][0], t[1][1]) * soft, wt = t[2][2] * soft;
                double qr = soft * (t[0][0] * er + t[0][1] * ef + t[0][2] * et), qf = soft * (t[1][0] * er + t[1][1] * ef + t[1][2] * et);
                double qt = soft * (t[2][0] * er + t[2][1] * ef + t[2][2] * et);
                g[a] += -c * qr - s * qf;
                g[a + 1] += s * qr - c * qf;
                g[a + 2] += -f * qr + r * qf - qt;
                g[b] += c * qr + s * qf;
                g[b + 1] += -s * qr + c * qf;
                g[b + 2] += qt;
                diagonal[a] += wp;
                diagonal[a + 1] += wp;
                diagonal[a + 2] += wp * (f * f + r * r) + wt;
                diagonal[b] += wp;
                diagonal[b + 1] += wp;
                diagonal[b + 2] += wt;
            }
            // Conjugate gradients; the first place stays where it is.
            double[] x = new double[3 * n], r = g.clone(), z = new double[3 * n], d = new double[3 * n], hd = new double[3 * n];
            Arrays.fill(r, 0, 3, 0);
            double rz = 0;
            for (int i = 3; i < r.length; i++) {
                d[i] = z[i] = r[i] / (diagonal[i] + 1e-6);
                rz += r[i] * z[i];
            }
            double start = rz;
            for (int it = 0; it < 150 && rz > start * 1e-8 && rz > 1e-12; it++) {
                Arrays.fill(hd, 0);
                for (int k = 0; k < e; k++) {
                    Link l = links.get(k);
                    int a = 3 * l.a, b = 3 * l.b;
                    double s = sin[k], c = cos[k], dx = d[b] - d[a], dy = d[b + 1] - d[a + 1];
                    double er = w[k] * (dx * c - dy * s - ahead[k] * d[a + 2]), ef = w[k] * (dx * s + dy * c + side[k] * d[a + 2]);
                    double et = w[k] * (d[b + 2] - d[a + 2]);
                    double[][] t = l.trust;
                    double qr = t[0][0] * er + t[0][1] * ef + t[0][2] * et, qf = t[1][0] * er + t[1][1] * ef + t[1][2] * et;
                    double qt = t[2][0] * er + t[2][1] * ef + t[2][2] * et;
                    hd[a] += -c * qr - s * qf;
                    hd[a + 1] += s * qr - c * qf;
                    hd[a + 2] += -ahead[k] * qr + side[k] * qf - qt;
                    hd[b] += c * qr + s * qf;
                    hd[b + 1] += -s * qr + c * qf;
                    hd[b + 2] += qt;
                }
                Arrays.fill(hd, 0, 3, 0);
                double dhd = 0;
                for (int i = 3; i < d.length; i++) dhd += d[i] * hd[i];
                if (dhd <= 0) break;
                double step = rz / dhd, next = 0;
                for (int i = 3; i < d.length; i++) {
                    x[i] += step * d[i];
                    r[i] -= step * hd[i];
                    z[i] = r[i] / (diagonal[i] + 1e-6);
                    next += r[i] * z[i];
                }
                for (int i = 3; i < d.length; i++) d[i] = z[i] + next / rz * d[i];
                rz = next;
            }
            double largest = 0;
            for (int i = 0; i < x.length; i++) {
                pose[i] += x[i];
                largest = Math.max(largest, Math.abs(x[i]));
            }
            if (largest < 3e-3) break;
        }
        for (int i = 0; i < n; i++) places.get(i).pose = new Pose(pose[3 * i], pose[3 * i + 1], Pose.turn(pose[3 * i + 2]));
    }

    // ---- results ----

    /** How much larger everything is than the speed alone suggests. One picture is not worth much, many are. */
    private double size() { return Math.max(.6, Math.min(1.7, Math.exp(sizes / (sized + 3)))); }

    private static Pose larger(Pose p, double by) { return new Pose(p.x() * by, p.y() * by, p.heading()); }

    /** Null before the first good picture. The first place is at 0, 0 and looks up unless the map was turned. */
    public Pose pose() { return places.isEmpty() ? null : turned.plus(larger(places.get(here).pose.plus(moved), size())); }

    /** Turns the whole map, clockwise. */
    public void turnMap(double by) { turned = new Pose(0, 0, Pose.turn(turned.heading() + by)); }

    /** Whether the last picture showed something known; else the position is only estimated from the commands. */
    public boolean sure() { return blind == 0 && !places.isEmpty(); }

    public int places() { return places.size(); }

    /** How often a former place was recognised. */
    public int recognised() { return recognised; }

    /** The distances of the network are off by a common factor in each picture. The corners seen from several places tell which. */
    private static Sight sight(Pose from, Shot s, double size) {
        double[] off = new double[s.id.length];
        int n = 0;
        for (int i = 0; i < off.length; i++) {
            if (s.id[i] != 0 && !s.floor[i] && s.doubt[i] < .15) off[n++] = Math.log(s.ahead[i] * size / s.first[i]);
        }
        float[] ahead = new float[s.depth.length], error = new float[ahead.length];
        Arrays.sort(off, 0, n);
        double factor = n < 8 ? 0 : Math.exp(off[n / 2]);
        for (int i = 0; i < ahead.length; i++) {
            double low = s.edge[i], z = s.depth[i] * factor;
            if (low < CLOSE && (z == 0 || low < z * 1.5)) { // the end of the floor is exact when it is near
                ahead[i] = (float) low;
                error[i] = (float) ((.02 + .08 * low) * (s.smeared ? SMEAR : 1));
            } else if (z == 0) { // nothing tells how far it goes on, but up to here there is floor
                ahead[i] = (float) -(CLOSE - .1);
                error[i] = (float) (.08 * (s.smeared ? SMEAR : 1));
            } else {
                ahead[i] = (float) z;
                error[i] = (float) ((.05 + DEEP * z) * (s.smeared ? SMEAR : 1));
            }
        }
        return new Sight(from, s.side, ahead, error);
    }

    /** Needs at least one place, see {@link #pose}. */
    public RoomMap map() {
        double size = size();
        List<Pose> path = new ArrayList<>();
        for (Place p : trail) path.add(turned.plus(larger(p.pose, size)));
        path.add(pose());
        return new RoomMap(sights(), path);
    }

    /** What was seen from each place, in this order. */
    List<Sight> sights() {
        double size = size();
        List<Sight> out = new ArrayList<>();
        for (Place p : places) out.add(sight(turned.plus(larger(p.pose, size)), p.shot, size));
        return out;
    }
}
