package app.sumopilot.robot;

import app.sumopilot.desktop.Eyes;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.util.*;

/** Lets the patrol drive through a made-up flat with the delays of the real one. Args: seed, level, seconds, folder for the results, "record" to keep everything for Replay. */
public final class Drive {
    static final double PICTURE = 1 / 15.0, VIDEO = .12, NETWORK = .14;

    public static void main(String[] a) throws Exception {
        int seed = Integer.parseInt(a[0]), level = Integer.parseInt(a[1]), seconds = Integer.parseInt(a[2]);
        World w = new World(seed);
        // How the real robot reacts is only roughly known, so it is different in each flat.
        Random vary = new Random(seed * 31L);
        w.fastest = 1.7 + vary.nextDouble() * .6;
        w.turning = 4 + vary.nextDouble() * 2.5;
        String name = a[3] + "/" + seed + "-" + level;
        DataOutputStream out = a.length > 4 && a[4].equals("record") ? new DataOutputStream(new BufferedOutputStream(new FileOutputStream(name + ".rec"), 1 << 20)) : null;
        PatrolPilot pilot = new PatrolPilot(seed);
        Compass compass = new Compass(World.LENS);
        Orders orders = new Orders(.3);
        RoomMapper mapper = new RoomMapper(World.LENS);
        FloorView floor = new FloorView();
        Explorer explorer = new Explorer();
        RoomMap map = null;
        double before = -1, headingBefore = 0, planned = -9;
        boolean sure = true;
        java.util.List<double[]> pairs = new ArrayList<>();
        java.util.List<double[]> path = new ArrayList<>();
        Set<Integer> cells = new HashSet<>();
        double ready = 0, fast = 0;
        int[] command = {0, 0};
        ArrayDeque<double[]> coming = new ArrayDeque<>();
        String course = "";
        try (Eyes eyes = new Eyes()) {
            for (int i = 0; i * PICTURE < seconds; i++) {
                double t = i * PICTURE;
                w.drive(PICTURE, command[0], command[1]);
                while (!coming.isEmpty() && t >= coming.peek()[0]) {
                    double[] c = coming.poll();
                    command = new int[] {(int) c[1], (int) c[2]};
                }
                boolean look = t + VIDEO + PICTURE > ready + 1e-9;
                BufferedImage p = w.picture(.9);
                // The same as in Mapping of the app, only without waiting for each other.
                byte[] grey = grey(p);
                double[] told = orders.during(t - PICTURE, t);
                compass.picture(grey, 320, 240, told[0], told[1], i == 0 ? 0 : PICTURE);
                orders.seen(t - PICTURE, t, compass.seenRate());
                sure &= compass.sure();
                w.next();
                Eyes.Seen seen = null;
                if (look) {
                    seen = eyes.look(p);
                    ready = Math.max(ready, t + VIDEO) + NETWORK;
                    double wish = Double.NaN, known = 3;
                    RoomMap.Pose at = mapper.pose();
                    if (at != null && map != null) {
                        RoomMap.Pose now = new RoomMap.Pose(at.x(), at.y(), at.heading() + compass.heading() - headingBefore);
                        wish = explorer.direction(now) - compass.rate() * orders.delay();
                        known = Explorer.wallAhead(map, now, .1);
                    }
                    pilot.update(seen.near(), seen.width(), seen.height(), seen.change(), (long) (ready * 1000) + 1000, level, wish, known, compass.rate(), orders.delay() + NETWORK);
                    if (System.getProperty("say") != null) {
                        double[] g = explorer.way();
                        FloorView v = pilot.view();
                        System.out.printf(Locale.US, "%.1f at %.2f %.2f h %.0f goal %s wish %.0f %s %d/%d ahead %.2f left %.2f right %.2f early %.2f known %.2f gap %.2f%n", t, w.x, w.y, Math.toDegrees(w.heading), g.length == 0 ? "-" : String.format(Locale.US, "%.2f %.2f", g[g.length - 2], g[g.length - 1]),
                                Math.toDegrees(wish), pilot.state(), pilot.speed(), pilot.turn(), v.clearance(0, .175), v.clearance(-.5, .175), v.clearance(.5, .175), v.earlyClearance(0, .175), known, w.gap(w.x, w.y));
                    }
                    floor.look(seen.near(), seen.width(), seen.height());
                    double dt = before < 0 ? 0 : t - before;
                    mapper.picture(grey, 320, 240, seen.near(), seen.width(), seen.height(), floor, before < 0 ? 0 : orders.during(before, t)[0], dt,
                            before < 0 ? 0 : compass.heading() - headingBefore, sure, compass.rate());
                    before = t;
                    headingBefore = compass.heading();
                    sure = true;
                    if (mapper.pose() != null) {
                        pairs.add(new double[] {mapper.pose().x(), mapper.pose().y(), mapper.pose().heading(), w.x + Math.sin(w.heading) * .05, w.y + Math.cos(w.heading) * .05, w.heading});
                        if (t - planned > 1) {
                            map = mapper.map();
                            explorer.update(map, mapper.pose(), t);
                            planned = t;
                        }
                    }
                    coming.add(new double[] {ready, pilot.speed(), pilot.turn()});
                    orders.tell(ready - .1, pilot.speed(), pilot.turn()); // the picture arrives later than it was taken
                    if (pilot.state() == PatrolPilot.State.GIVEN_UP) System.out.printf("gave up at %.0f s%n", t);
                    if (pilot.state() == PatrolPilot.State.GIVEN_UP) break;
                }
                if (out != null) record(out, w, t, command, p, seen);
                path.add(new double[] {w.x, w.y});
                cells.add((int) (w.x / .5) * 100 + (int) (w.y / .5));
                fast = Math.max(fast, w.v);
                if (i % 450 == 449) course += " " + cells.size();
            }
        }
        if (out != null) out.close();
        int all = reachable(w);
        double[] fit = Replay.fit(pairs), judged = Replay.judge(w, mapper.map(), fit, pairs);
        double off = 0, most = 0;
        for (double[] p : pairs) {
            double[] q = Replay.put(fit, p[0], p[1]);
            off += Math.pow(Math.hypot(q[0] - p[3], q[1] - p[4]), 2) / pairs.size();
            most = Math.max(most, Math.hypot(q[0] - p[3], q[1] - p[4]));
        }
        System.out.printf(Locale.US, "seed %d map: position off by %.2f m, at most %.2f, size %.2f, delay %.2f, %.0f%% of the drawn walls within 10 cm, %.0f%% of the near ones drawn%n", seed, Math.sqrt(off), most, 1 / fit[3], orders.delay(), 100 * judged[1] / judged[0], 100 * judged[3] / judged[2]);
        Replay.draw(w, mapper.map(), fit, pairs, name + "-map.png");
        System.out.printf(Locale.US, "seed %d level %d: %.1f m in %d s, top %.2f m/s, %d touches%s, visited %d of %d squares, every 30 s:%s%n", seed, level, w.way, seconds, fast, w.touches, w.touched, cells.size(), all, course);
        BufferedImage plan = w.plan();
        Graphics2D g = plan.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setStroke(new BasicStroke(3));
        g.setColor(new Color(0, 90, 220));
        for (int i = 1; i < path.size(); i++) {
            double[] p = path.get(i - 1), q = path.get(i);
            g.drawLine((int) (p[0] * 100), (int) ((w.depth - p[1]) * 100), (int) (q[0] * 100), (int) ((w.depth - q[1]) * 100));
        }
        g.setColor(Color.RED);
        g.fillOval((int) (w.startX * 100) - 7, (int) ((w.depth - w.startY) * 100) - 7, 14, 14);
        javax.imageio.ImageIO.write(plan, "png", new File(name + ".png"));
        System.exit(0);
    }

    private static byte[] grey(BufferedImage p) {
        BufferedImage grey = new BufferedImage(320, 240, BufferedImage.TYPE_BYTE_GRAY);
        grey.createGraphics().drawImage(p, 0, 0, null);
        return ((java.awt.image.DataBufferByte) grey.getRaster().getDataBuffer()).getData();
    }

    private static void record(DataOutputStream out, World w, double t, int[] c, BufferedImage p, Eyes.Seen s) throws IOException {
        out.writeDouble(t);
        out.writeDouble(w.x + Math.sin(w.heading) * .05);
        out.writeDouble(w.y + Math.cos(w.heading) * .05);
        out.writeDouble(w.heading);
        out.writeInt(c[0]);
        out.writeInt(c[1]);
        out.write(grey(p));
        out.writeInt(s == null ? 0 : s.near().length);
        if (s == null) return;
        out.writeInt(s.width());
        for (float f : s.near()) out.writeFloat(f);
    }

    /** Squares of half a metre which the robot could get to. */
    static int reachable(World w) {
        int c = (int) (w.width * 10), r = (int) (w.depth * 10);
        boolean[] seen = new boolean[c * r];
        ArrayDeque<Integer> todo = new ArrayDeque<>();
        todo.add((int) (w.startY * 10) * c + (int) (w.startX * 10));
        Set<Integer> cells = new HashSet<>();
        while (!todo.isEmpty()) {
            int i = todo.poll();
            if (i < 0 || i >= seen.length || seen[i]) continue;
            double x = (i % c + .5) / 10, y = (i / c + .5) / 10;
            if (w.gap(x, y) < .15) continue;
            seen[i] = true;
            cells.add((int) (x / .5) * 100 + (int) (y / .5));
            for (int d : new int[] {1, -1, c, -c}) todo.add(i + d);
        }
        return cells.size();
    }
}
