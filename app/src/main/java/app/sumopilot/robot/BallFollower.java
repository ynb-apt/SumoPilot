package app.sumopilot.robot;

/** Decides how to drive so that the ball stays in front of the robot. Feed it with every picture. */
public final class BallFollower {
    public enum State { FOLLOWING, NEAR, LOST }

    /** Sizes, as part of the picture's width, at which the robot stops and starts again. */
    private static final double STOP_SIZE = .22, GO_SIZE = .16;
    private static final int[] MAX_SPEED = {18, 30, 45};
    /** Begins to slow down at this many times the stopping distance, plus one. */
    private static final double[] BRAKING = {2, 3, 4.5};
    private static final double[] TURN = {15, 17, 20};
    private static final int MIN_SPEED = 10, MIN_TURN = 5;
    /**
     * The picture shows a turn only a quarter of a second later or so. To keep the robot from swinging
     * back and forth, it starts turning only when clearly off and stops well before the middle.
     */
    private static final double START_TURN = .16, START_TURN_NEAR = .3, END_TURN = .09;
    private static final int BLINK_MS = 350; // a blurred picture or two
    private static final int LOOK_MS = 1500;

    private State state = State.FOLLOWING;
    private int speed, turn;
    private double error, trend;
    private boolean turning;
    private double strength = 1; // of the steering, learnt while driving
    private double side;
    private long sideSince;
    private long seen = -1;

    public State state() { return state; }

    /** For {@link SumoClient#drive}. */
    public int speed() { return speed; }

    public int turn() { return turn; }

    /** Milliseconds since the ball was last in the picture. */
    public long missingFor(long now) { return seen < 0 ? 0 : now - seen; }

    /**
     * @param ball null if it is not in the picture
     * @param now any clock in milliseconds
     * @param level how fast, 0 to 2
     */
    public void update(BallTracker.Ball ball, long now, int level) {
        if (seen < 0) seen = now;
        if (ball == null) {
            long missing = now - seen;
            if (missing <= BLINK_MS) return;
            state = State.LOST;
            speed = 0;
            // It left at the side: turn after it for a moment, but never drive on blindly.
            boolean look = Math.abs(error) > .5 && missing < LOOK_MS;
            turn = look ? (int) Math.round(Math.signum(error) * TURN[level]) : 0;
            return;
        }
        double e = ball.x() * 2 - 1, dt = Math.max(.02, (now - seen) / 1000.0);
        trend = dt > BLINK_MS / 1000.0 ? 0 : trend * .5 + (e - error) / dt * .5;
        error = e;
        seen = now;

        boolean near = ball.size() >= (state == State.NEAR ? GO_SIZE : STOP_SIZE);
        state = near ? State.NEAR : State.FOLLOWING;
        learn(e, now, dt);
        double ahead = e + trend * .25; // where it will be once the robot reacts
        turning = Math.abs(e) > (turning ? END_TURN : near ? START_TURN_NEAR : START_TURN) && ahead * e > 0;
        turn = !turning ? 0 : (int) Math.round(Math.signum(e)
                * Math.max(MIN_TURN, Math.min(1, Math.abs(ahead)) * (1 + Math.abs(e)) * TURN[level] * strength));
        // Slower when it is close or far to the side.
        double way = Math.min(1, (STOP_SIZE / ball.size() - 1) / BRAKING[level]) * (1 - Math.min(1, Math.abs(e)));
        speed = near ? 0 : Math.abs(e) > .75 ? 0 : (int) Math.round(Math.max(MIN_SPEED, MAX_SPEED[level] * way));
    }

    /**
     * Floors and robots differ in how far one turns. Swinging past the ball to the other side means
     * too strong, being unable to bring it to the middle means too weak.
     */
    private void learn(double e, long now, double dt) {
        if (Math.abs(e) < .15) return;
        if (e * side < 0 && now - sideSince < 2500) strength = Math.max(.25, strength * .65);
        if (e * side <= 0) sideSince = now;
        side = e;
        if (Math.abs(e) > .3 && now - sideSince > 1000) strength = Math.min(2, strength * (1 + .5 * dt));
    }
}
