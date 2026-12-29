package app.sumopilot.robot;

import java.util.ArrayDeque;
import java.util.Iterator;

/**
 * Remembers what the robot was told, and finds out how much later that shows in the pictures: the command and the
 * video both take their time. If that were wrong, every turn would count for another place. Not thread safe.
 */
public final class Orders {
    private record Order(double from, double speed, double turn) {}

    private static final int DELAYS = 20;
    private static final double STEP = .04, INERTIA = .15; // seconds
    private static final double MEMORY = 60;

    private final ArrayDeque<Order> all = new ArrayDeque<>();
    private final double[] smooth = new double[DELAYS], both = new double[DELAYS], own = new double[DELAYS];
    private double turned; // sum of the squares of what was seen
    private double delay;

    /** @param delay first guess, in seconds */
    public Orders(double delay) { this.delay = delay; }

    /** Has to be called whenever something changes. @param at seconds */
    public void tell(double at, double speed, double turn) {
        Order last = all.peekLast();
        if (last != null && last.speed == speed && last.turn == turn) return;
        all.add(new Order(at, speed, turn));
        while (all.size() > 500) all.poll();
    }

    /** In seconds, from the command to the picture that shows its effect. */
    public double delay() { return delay; }

    /** What the robot was told on average while this happened. @return speed and turn, -100 to 100 */
    public double[] during(double from, double to) { return mean(from - delay, to - delay); }

    private double[] mean(double from, double to) {
        double speed = 0, turn = 0;
        if (to <= from) return new double[2];
        Iterator<Order> i = all.iterator();
        Order o = i.hasNext() ? i.next() : null;
        while (o != null) {
            Order next = i.hasNext() ? i.next() : null;
            double a = Math.max(from, o.from), b = next == null ? to : Math.min(to, next.from);
            if (b > a) {
                speed += o.speed * (b - a) / (to - from);
                turn += o.turn * (b - a) / (to - from);
            }
            o = next;
        }
        return new double[] {speed, turn};
    }

    /** @param rate how fast the pictures show the robot turning, radians a second, NaN if that could not be seen */
    public void seen(double from, double to, double rate) {
        double seconds = to - from;
        if (seconds <= 0 || seconds > 1) return;
        double fade = Math.exp(-seconds / MEMORY);
        boolean known = !Double.isNaN(rate);
        turned = turned * fade + (known ? rate * rate * seconds : 0);
        for (int i = 0; i < DELAYS; i++) {
            double turn = mean(from - i * STEP, to - i * STEP)[1] / 100;
            smooth[i] += (turn - smooth[i]) * (1 - Math.exp(-seconds / INERTIA));
            both[i] = both[i] * fade + (known ? smooth[i] * rate * seconds : 0);
            own[i] = own[i] * fade + (known ? smooth[i] * smooth[i] * seconds : 0);
        }
        if (turned < 1.5) return; // too little turning so far to tell
        int best = 0;
        double most = -1;
        for (int i = 0; i < DELAYS; i++) {
            double alike = both[i] <= 0 ? 0 : both[i] * both[i] / (own[i] * turned + 1e-9);
            if (alike > most) {
                most = alike;
                best = i;
            }
        }
        if (most > .4) delay += (best * STEP - delay) * Math.min(1, seconds * 2);
    }
}
