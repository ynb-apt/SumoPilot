package app.sumopilot.desktop;

import app.sumopilot.robot.Compass;
import app.sumopilot.robot.Explorer;
import app.sumopilot.robot.FloorView;
import app.sumopilot.robot.Orders;
import app.sumopilot.robot.RoomMap;
import app.sumopilot.robot.RoomMap.Pose;
import app.sumopilot.robot.RoomMapper;

import java.awt.image.BufferedImage;
import java.util.ArrayDeque;
import java.util.function.Consumer;

/** Draws the map in the background while the robot drives, and tells the patrol where there is something new. */
final class Mapping {
    /** @param sure false while the position is only estimated from the driving commands @param way to the next goal, x and y in turn */
    record View(RoomMap map, Pose pose, boolean sure, double[] way) {}

    /** What the compass said when a picture arrived. */
    private record Heading(long at, double heading, boolean sure, double rate) {}

    /** Where the robot was when the compass said this. */
    private record Fix(Pose pose, double heading) {}

    private static final double USUAL_DELAY = .3; // until it has been measured, see Orders
    private static final double ROBOT = .1; // half of its width, metres

    /** Of the lens; the simulator's has no distortion. */
    private final double lens;
    private final Consumer<View> shown;
    private RoomMapper mapper;
    private FloorView floor = new FloorView();
    private DepthEye.View pending;
    private long before;
    private double headingBefore;
    private boolean fresh = true;

    private final Object turning = new Object(); // for these:
    private final Orders orders = new Orders(USUAL_DELAY);
    private final Compass compass;
    private final ArrayDeque<Heading> headings = new ArrayDeque<>();
    private long lastFrame;

    private volatile Explorer explorer = new Explorer();
    private volatile Fix fix;
    private volatile RoomMap map;

    /** @param shown called on a background thread */
    Mapping(double lens, Consumer<View> shown) {
        this.lens = lens;
        this.shown = shown;
        mapper = new RoomMapper(lens);
        compass = new Compass(lens);
        Thread t = new Thread(this::run, "mapping");
        t.setDaemon(true);
        t.start();
    }

    /** Has to be told all the time how the robot is driving. */
    void driving(int speed, int turn) {
        synchronized (turning) {
            orders.tell(System.nanoTime() / 1e9, speed, turn);
        }
    }

    /** The robot was told to turn by this angle on its own, radians clockwise. */
    void turnsBy(double angle) {
        synchronized (turning) {
            compass.turnsBy(angle);
        }
    }

    /** Wants every picture, from any one thread. It takes a few milliseconds. @param at when it arrived */
    void frame(BufferedImage picture, long at) {
        byte[] grey = DepthEye.grey(picture);
        synchronized (turning) {
            double from = lastFrame / 1e9, to = at / 1e9;
            boolean goesOn = lastFrame != 0 && to - from < 1;
            double[] told = goesOn ? orders.during(from, to) : new double[2];
            compass.picture(grey, DepthEye.GREY_WIDTH, DepthEye.GREY_HEIGHT, told[0], told[1], goesOn ? to - from : 0);
            if (goesOn) orders.seen(from, to, compass.seenRate());
            lastFrame = at;
            headings.add(new Heading(at, compass.heading(), compass.sure(), compass.rate()));
            while (headings.size() > 100) headings.poll();
        }
    }

    /** Called from any thread, for pictures that {@link #frame} has got. Those arriving faster than they can be used are skipped. */
    synchronized void add(DepthEye.View picture) {
        if (picture.brightness() < 28) return; // too dark to recognise anything
        pending = picture;
        notifyAll();
    }

    /** Starts a new map. */
    synchronized void clear() {
        fresh = true;
        pending = null;
        notifyAll();
    }

    /** Where the robot should go by the time a command reaches it: radians to the right, NaN if that does not matter. */
    double wish() {
        Pose at = now();
        if (at == null) return Double.NaN;
        double goesOn;
        synchronized (turning) {
            goesOn = compass.rate() * orders.delay();
        }
        double direction = explorer.direction(at);
        return Double.isNaN(direction) ? direction : direction - goesOn;
    }

    /** How far ahead the map shows a wall, in metres. */
    double wallAhead() {
        Pose at = now();
        RoomMap m = map;
        return at == null || m == null ? 9 : Explorer.wallAhead(m, at, ROBOT);
    }

    /** How fast the robot is turning, radians a second to the right. */
    double rate() {
        synchronized (turning) {
            return lastFrame == 0 ? Double.NaN : compass.rate();
        }
    }

    /** Seconds until a command shows in the picture. */
    double delay() {
        synchronized (turning) {
            return orders.delay();
        }
    }

    /** The last known position, turned as the newest picture shows it. From any thread, null if unknown. */
    Pose position() { return now(); }

    private Pose now() {
        Fix f = fix;
        if (f == null) return null;
        synchronized (turning) {
            return new Pose(f.pose.x(), f.pose.y(), f.pose.heading() + compass.heading() - f.heading);
        }
    }

    private void run() {
        long drawn = 0, cost = 0;
        while (true) {
            DepthEye.View picture;
            boolean restart;
            synchronized (this) {
                try {
                    while (pending == null && !fresh) wait();
                } catch (InterruptedException e) {
                    return;
                }
                picture = pending;
                pending = null;
                restart = fresh;
                fresh = false;
            }
            if (restart) {
                mapper = new RoomMapper(lens);
                floor = new FloorView();
                explorer = new Explorer();
                fix = null;
                map = null;
                before = 0;
                drawn = 0;
                shown.accept(null);
            }
            if (picture == null) continue;
            use(picture);
            if (mapper.pose() == null || System.nanoTime() - drawn < Math.max(700_000_000L, 5 * cost)) continue;
            long start = System.nanoTime();
            RoomMap map = mapper.map();
            double slant = map.slant();
            // Not with every small change, or the map would never lie still.
            if (map.area() > 4 && Math.abs(slant) > Math.toRadians(4)) {
                mapper.turnMap(slant);
                explorer.turnMap(slant);
                map = mapper.map();
                fix = new Fix(mapper.pose(), headingBefore);
            }
            explorer.update(map, mapper.pose(), start / 1e9);
            this.map = map;
            drawn = System.nanoTime();
            cost = drawn - start;
            boolean overtaken;
            synchronized (this) {
                overtaken = fresh;
            }
            if (!overtaken) shown.accept(new View(map, mapper.pose(), mapper.sure(), explorer.way()));
        }
    }

    private void use(DepthEye.View p) {
        double seconds = before == 0 ? 0 : (p.at() - before) / 1e9, speed = 0;
        Heading here = null;
        boolean sure = true;
        synchronized (turning) {
            for (Heading h : headings) {
                if (h.at > p.at()) break;
                if (h.at > before) sure &= h.sure;
                here = h;
            }
            if (before != 0) speed = orders.during(before / 1e9, p.at() / 1e9)[0];
        }
        if (here == null) return;
        floor.look(p.near(), p.width(), p.height());
        mapper.picture(p.grey(), DepthEye.GREY_WIDTH, DepthEye.GREY_HEIGHT, p.near(), p.width(), p.height(), floor,
                speed, seconds, before == 0 ? 0 : here.heading - headingBefore, sure, here.rate);
        before = p.at();
        headingBefore = here.heading;
        Pose at = mapper.pose();
        fix = at == null ? null : new Fix(at, here.heading);
    }
}
