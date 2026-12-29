package app.sumopilot.robot;

import java.util.Random;

/** Wanders about and avoids obstacles. Feed it with every analysed camera picture. */
public final class PatrolPilot {
    public enum State { DRIVING, TURNING, BACKING, GIVEN_UP }

    private static final int[] SPEED = {28, 36, 62};
    private static final int SLOWEST = 12, BACKWARDS = 20, STEER = 18;
    /**
     * Seconds from seeing something to standing still: the closer it is, the slower it has to drive.
     * With few pictures per second, on a busy computer, more time passes.
     */
    private static final double REACTION = .3, REACTION_PICTURES = 2;
    private static final double METRES_PER_SECOND = .02; // for each step of speed
    private static final double OPEN = 1.5;
    private static final int OPEN_PICTURES = 2;
    /** At high speed it needs more room at the sides, and all of it has to be free as far as the camera and the map tell. */
    private static final double FAST_HALF_WIDTH = .25;
    private static final double METRES_PER_PICTURE = .135;
    private static final double HALF_WIDTH = .175; // of the robot with its wheels (19 cm) and some reserve, in metres
    private static final double STOP = .36, GO = .65;
    private static final double FAST_TURN = 1.35;
    private static final double MAX_ANGLE = Math.toRadians(30);
    /** After passing something closely it goes straight on for this distance. */
    private static final double PASS = .45;
    private static final double NOT_TURNING = .15; // radians a second
    private static final int TURN_LIMIT_MS = 9000, STUCK_MS = 1500, BACK_MS = 600, LEARN_MS = 900;
    /** Turning changes the picture even when pushing against glass, so now and then it goes straight to see. */
    private static final int PROBE_EVERY_MS = 2200, PROBE_FROM_MS = 900, PROBE_MS = 1500;
    /** Farther from the wanted direction it turns on the spot, nearer it steers while driving. */
    private static final double TURN_FROM = Math.toRadians(55), TURN_TO = Math.toRadians(22);
    private static final int DRIVE_AT_LEAST_MS = 1300;

    private final FloorView view = new FloorView();
    private final Random random;
    private State state = State.TURNING; // looks around until the way is free
    private int speed, turn, direction = 1, tries, clearInARow, open;
    private double turnPower = 28, bias, interval = .2; // seconds between two pictures
    private long begin = -1, previous, since, biasUntil, stillSince, turnAtLeast, leftUntil, rightUntil, probe;
    private double stillness = 9; // how much two pictures differ although nothing moves
    private double usual; // and while driving
    private int caught; // how often it could not turn
    private boolean swung; // has changed the direction while turning
    private double wish = Double.NaN, known = FloorView.FAR;
    private double turnsOn; // radians before a command can stop it
    private static final double BRAKING = .12; // seconds it rolls on after the command arrived; at the highest level this only cost speed
    private double reaction = REACTION;
    private double probed; // the largest difference during the probe

    public PatrolPilot(long seed) { random = new Random(seed); }

    public State state() { return state; }

    /** For {@link SumoClient#drive}. */
    public int speed() { return speed; }

    public int turn() { return turn; }

    public FloorView view() { return view; }

    /**
     * @param near nearness from the depth network
     * @param change how much this picture differs from the one before, any unit
     * @param level how fast, 0 to 2
     * @param wish where it should rather go, radians to the right, NaN if that does not matter; see {@link Explorer}
     * @param known how far ahead the map shows a wall, in metres
     * @param rate how fast it is turning, radians a second to the right, NaN if unknown; see {@link Compass}
     * @param delay seconds until a command takes effect
     */
    public void update(float[] near, int w, int h, double change, long now, int level, double wish, double known, double rate, double delay) {
        turnsOn = Double.isNaN(rate) ? 0 : Math.max(-MAX_ANGLE, Math.min(MAX_ANGLE, rate * delay));
        this.wish = tries > 0 ? Double.NaN : wish; // getting away comes first
        this.known = known;
        reaction = Double.isNaN(delay) ? REACTION : Math.max(REACTION, Math.min(.8, delay + (level == 2 ? 0 : BRAKING)));
        view.look(near, w, h);
        if (begin >= 0) interval += (Math.min(1, (now - previous) / 1000.0) - interval) * (now - previous > interval * 1000 ? .5 : .1);
        previous = now;
        if (begin < 0) {
            begin = now;
            direction = random.nextBoolean() ? 1 : -1;
        }
        if (now - begin < LEARN_MS) { // has not moved yet: how much does the picture flicker by itself?
            stillness = Math.min(stillness, Math.max(.3, change));
            go(ahead() >= GO ? State.DRIVING : State.TURNING, now);
            probe = now + PROBE_EVERY_MS;
            return;
        }
        // Noise alone can look like a change, for instance close to a bright wall, but not like turning.
        if (change > stillness * 1.5 && !(state == State.TURNING && Math.abs(rate) < NOT_TURNING)) stillSince = now;
        if (state == State.DRIVING) usual += (Math.min(change, usual * 2 + 1) - usual) * .04;

        switch (state) {
            case DRIVING -> drive(change, now, level);
            case TURNING -> turnAway(now);
            case BACKING -> {
                if (now - since > BACK_MS) go(State.TURNING, now);
            }
            case GIVEN_UP -> { }
        }
        switch (state) {
            case BACKING -> set(-BACKWARDS, 0);
            case TURNING -> set(0, (int) Math.round(direction * turnPower * (level == 2 ? FAST_TURN : 1) * (ahead() < .45 || Math.abs(wish) > Math.toRadians(70) ? 1 : .65)));
            case GIVEN_UP -> set(0, 0);
            default -> { }
        }
    }

    /** The robot itself noticed that it cannot go on. */
    public void stuck(long now) {
        if (begin >= 0 && state == State.DRIVING) bumped(now);
    }

    /** There is something the camera does not show, so only a clear turn helps. */
    private void bumped(long now) {
        direction = side();
        go(State.BACKING, now);
        turnAtLeast = now + BACK_MS + 900 + random.nextInt(1200);
    }

    private void drive(double change, long now, int level) {
        double ahead = ahead();
        if (!Double.isNaN(wish) && Math.abs(wish) > TURN_FROM && now - since > DRIVE_AT_LEAST_MS && now > (wish < 0 ? leftUntil : rightUntil)) {
            direction = wish < 0 ? -1 : 1;
            go(State.TURNING, now);
            return;
        }
        if (ahead < STOP) {
            direction = side();
            go(State.TURNING, now);
            return;
        }
        boolean straight = now >= probe && ahead > .55;
        if (!straight) {
            probe = Math.max(probe, now + (now >= probe ? PROBE_EVERY_MS / 2 : 0));
            probed = 0;
        } else if (now - probe > PROBE_MS) {
            if (probed < Math.max(stillness * 1.5, usual * .35)) { // wheels turn, picture stands still
                bumped(now);
                return;
            }
            probe = now + PROBE_EVERY_MS * (Double.isNaN(wish) ? 1 : 2);
            probed = 0;
        } else if (now - probe > PROBE_FROM_MS) {
            probed = Math.max(probed, change);
        }
        if (now - since > 3000) tries = caught = 0;
        if (now > biasUntil) { // a new favourite direction now and then, or it would circle in one room
            bias = (random.nextDouble() * 2 - 1) * Math.toRadians(14);
            biasUntil = now + 4000 + random.nextInt(4000);
        }
        double bias = Double.isNaN(wish) ? this.bias : caught > 0 && now - since < DRIVE_AT_LEAST_MS ? 0 : Math.max(-MAX_ANGLE, Math.min(MAX_ANGLE, wish));
        long pass = Math.round(PASS / (Math.max(SLOWEST, speed) * METRES_PER_SECOND) * 1000);
        // What is passed closely leaves the picture before the robot is past it: do not turn that way yet.
        if (view.clearance(-MAX_ANGLE, HALF_WIDTH) < .5) leftUntil = now + pass;
        if (view.clearance(MAX_ANGLE, HALF_WIDTH) < .5) rightUntil = now + pass;
        double best = 0, bestScore = -1;
        for (int i = -6; i <= 6; i++) {
            if ((i < 0 && now < leftUntil) || (i > 0 && now < rightUntil)) continue;
            double angle = i / 6.0 * MAX_ANGLE;
            double score = Math.min(1.5, view.clearance(angle, HALF_WIDTH)) - Math.abs(angle - bias) * .7;
            if (score > bestScore) {
                bestScore = score;
                best = angle;
            }
        }
        // One picture alone may miss an obstacle, so a way that suddenly looks free is only believed bit by bit.
        double early = Math.min(known, view.earlyClearance(0, HALF_WIDTH));
        believed = Math.min(Math.min(ahead, early), believed + (level == 2 && open >= OPEN_PICTURES ? .25 : .05));
        // Faster than medium speed there is no stopping in time for what the floor alone shows, so it takes a way
        // that has been free far ahead for a while.
        open = Math.min(known, view.earlyClearance(0, FAST_HALF_WIDTH)) > OPEN && ahead > OPEN ? open + 1 : 0;
        boolean fast = open >= OPEN_PICTURES && level == 2;
        int limit = fast ? SPEED[level] : Math.min(SPEED[level], SPEED[1]);
        double safe = (believed - STOP + .08) / (reaction + REACTION_PICTURES * interval) / METRES_PER_SECOND;
        // Obstacles are often noticed only from .75 m on, so few pictures mean driving slowly even if all looks free.
        if (!fast) safe = Math.min(safe, METRES_PER_PICTURE / interval / METRES_PER_SECOND);
        set((int) Math.round(Math.max(SLOWEST, Math.min(limit, safe))),
                straight ? 0 : (int) Math.round(best / MAX_ANGLE * STEER * turnPower / 28));
    }

    private void turnAway(long now) {
        if (now - stillSince > STUCK_MS) { // too weak to turn on this floor, or a wheel is caught
            if (turnPower < 48) turnPower += 5;
            if (++caught % 2 == 1 && ahead() > STOP + .1) {
                setOff(now); // straight on, away from what holds the wheel
            } else {
                direction = -direction;
                go(State.BACKING, now);
            }
            return;
        }
        // Something new to go to on the other side. Only once, and not in front of an obstacle, or it would swing to and fro.
        if (!swung && ahead() >= GO && Math.abs(wish) > TURN_TO && Math.abs(wish) < Math.toRadians(130) && wish * direction < 0 && now > turnAtLeast) {
            direction = -direction;
            swung = true;
        }
        // The longer it takes, the less it matters where it goes.
        boolean right = Double.isNaN(wish) || Math.abs(wish) < TURN_TO + Math.max(0, now - since - 1500) / 1000.0 * Math.toRadians(25);
        // It turns on for a moment, so what counts is the way it will be facing then.
        clearInARow = view.clearance(turnsOn, HALF_WIDTH) >= (tries == 0 ? GO : .5) ? clearInARow + 1 : 0;
        if (clearInARow >= 2 && right && now > turnAtLeast) {
            setOff(now);
        } else if (now - since > TURN_LIMIT_MS) {
            if (++tries >= 3) {
                go(State.GIVEN_UP, now);
            } else {
                direction = -direction;
                go(State.BACKING, now);
            }
        }
    }

    private void setOff(long now) {
        go(State.DRIVING, now);
        probe = now + PROBE_EVERY_MS * (Double.isNaN(wish) ? 1 : 2);
        probed = 0;
        believed = START;
        open = 0;
        drive(0, now, 0);
    }

    private static final double START = .46; // sets off gently, something may be just ahead
    private double believed = START; // free way ahead in metres, as far as several pictures agree

    private double ahead() { return view.clearance(0, HALF_WIDTH); }

    /** Where it should go, or else the side with more room. */
    private int side() {
        if (!Double.isNaN(wish) && Math.abs(wish) > Math.toRadians(35)) return wish < 0 ? -1 : 1;
        double left = 0, right = 0;
        for (int i = 1; i <= 6; i++) {
            left += view.clearance(-i / 6.0 * MAX_ANGLE, HALF_WIDTH);
            right += view.clearance(i / 6.0 * MAX_ANGLE, HALF_WIDTH);
        }
        if (Math.abs(left - right) < .3) return random.nextBoolean() ? 1 : -1;
        return right > left ? 1 : -1;
    }

    private void go(State next, long now) {
        if (next != state) swung = false;
        state = next;
        since = now;
        clearInARow = 0;
        stillSince = now;
    }

    private void set(int speed, int turn) {
        this.speed = speed;
        this.turn = turn;
    }
}
