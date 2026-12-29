package app.sumopilot.robot;

/**
 * Tells from the camera picture how far the robot has turned. Corners cannot be recognised while it turns, because the
 * picture is smeared then. But the rough distribution of light and dark still moves sideways as a whole, and that
 * is enough. Wants every picture, not only those the depth network has time for. Not thread safe.
 */
public final class Compass {
    private static final double HALF_VIEW = Math.toRadians(49.8);
    private static final int COLUMNS = 160, ROWS = 40; // each column is the same angle, so turning is a plain shift
    private static final double STEP = 2 * HALF_VIEW * .97 / COLUMNS;
    private static final int MOST = 72; // columns between two pictures
    private static final int NOD = 3; // rows

    private static final double SWAY = .8; // radians for each second at 100 % speed

    /** How fast it turns by itself when told an angle, a cautious guess in radians a second, and when that is over. */
    private static final double BY_ITSELF = 2, OVER_AFTER = 4;

    private final double lens;
    private double owed, owedFor; // radians still to come, and for how many seconds more
    private int width, height;
    private int[] from; // for each point of the unrolled picture the place in the camera picture
    private float[] key, last;
    private double keyHeading, heading, rate, seenRate = Double.NaN, speed, told, power = 5; // radians a second at 100 %
    private boolean sure;
    private double flicker = 1e9;

    public Compass(double lens) { this.lens = lens; }

    /** In radians since the first picture, clockwise. */
    public double heading() { return heading; }

    /** False when the last picture did not show how far it turned. */
    public boolean sure() { return sure; }

    /** How fast it turned between the last two pictures, in radians a second. */
    public double rate() { return rate; }

    /** The same, but only what this picture showed, and NaN if it did not show anything: for {@link Orders#seen}. */
    public double seenRate() { return seenRate; }

    /** The robot was told to turn by this angle on its own, clockwise. Tells how far it got where nothing can be seen. */
    public void turnsBy(double radians) {
        owed = radians;
        owedFor = OVER_AFTER;
    }

    /** @param speed @param turn what the robot was told, -100 to 100 @param seconds since the last picture */
    public void picture(byte[] grey, int w, int h, double speed, double turn, double seconds) {
        told += (turn / 100 - told) * Math.min(1, seconds / .2);
        double before = heading;
        this.speed += (speed / 100 - this.speed) * Math.min(1, seconds / .2);
        double expected = told * power * seconds;
        owedFor -= seconds;
        if (owedFor <= 0 || speed != 0 || turn != 0) owed = 0; // over, or something else was wanted
        expected += Math.max(-BY_ITSELF * seconds, Math.min(BY_ITSELF * seconds, owed));
        look(unroll(grey, w, h), expected);
        double rest = owed - (heading - before);
        owed = rest * owed > 0 ? rest : 0;
        seenRate = sure && seconds > 0 ? (heading - before) / seconds : Double.NaN;
        if (sure) {
            // While driving, near things move sideways too. Then the robot rather does what it was told.
            double seen = .004 + SWAY * Math.abs(this.speed) * seconds, guessed = .04 * seconds + .25 * Math.abs(expected);
            double share = seen * seen / (seen * seen + guessed * guessed);
            if (share > .1) {
                heading = before + (heading - before) * (1 - share) + expected * share;
                key = last;
                keyHeading = heading;
            }
        }
        rate = seconds > 0 ? (heading - before) / seconds : 0;
        // How much the robot turns when told to depends on the floor and the battery.
        if (sure && Math.abs(told) > .12 && rate / told > 1 && rate / told < 15) power += (rate / told - power) * Math.min(.1, seconds / 2);
    }

    private void look(float[] now, double expected) {
        if (key == null) {
            key = last = now;
            sure = true;
            return;
        }
        // Does it differ more than two pictures of the same thing do anyway? If not, the robot is stuck or stands.
        double differs = 0;
        for (int i = 0; i < now.length; i++) differs += (now[i] - last[i]) * (now[i] - last[i]) / now.length;
        flicker = Math.min(flicker * 1.001 + 1e-6, Math.max(1e-4, differs));
        boolean still = differs < flicker * 1.25;
        // Compared with one picture for as long as possible, so that small errors do not add up.
        double guess = heading + expected - keyHeading;
        double[] far = Math.abs(guess) < STEP * COLUMNS * .3 ? shift(key, now, guess / STEP, 14) : null;
        if (far != null && far[1] > .55) {
            sure = true;
            heading = keyHeading + far[0] * STEP;
        } else {
            double[] near = shift(last, now, expected / STEP, MOST);
            sure = near[1] > .35;
            if (!sure) near[0] = still ? 0 : expected / STEP; // close to a plain wall there is hardly anything to see
            heading += near[0] * STEP;
            key = now;
            keyHeading = heading;
        }
        last = now;
    }

    /** @return shift in columns and how well it fits, up to 1 */
    private static double[] shift(float[] a, float[] b, double guess, int reach) {
        int middle = (int) Math.round(guess), from = Math.max(-MOST, middle - reach), to = Math.min(MOST, middle + reach);
        double most = -1;
        int best = middle, bestNod = 0;
        double[] all = new double[2 * MOST + 1];
        for (int nod = -NOD; nod <= NOD; nod += NOD) for (int s = from; s <= to; s++) {
            double c = alike(a, b, s, nod, 2) - .002 * Math.abs(s - guess) / 4;
            if (c > most) {
                most = c;
                best = s;
                bestNod = nod;
            }
        }
        most = -1;
        int around = bestNod;
        for (int nod = around - 2; nod <= around + 2; nod++) {
            double c = alike(a, b, best, nod, 1);
            if (c > most) {
                most = c;
                bestNod = nod;
            }
        }
        for (int s = Math.max(-MOST, best - 3); s <= Math.min(MOST, best + 3); s++) all[s + MOST] = alike(a, b, s, bestNod, 1);
        int top = best;
        for (int s = Math.max(-MOST, best - 2); s <= Math.min(MOST, best + 2); s++) if (all[s + MOST] > all[top + MOST]) top = s;
        double fine = 0;
        if (Math.abs(top) < MOST && Math.abs(top - best) < 3) {
            double l = all[top - 1 + MOST], m = all[top + MOST], r = all[top + 1 + MOST], bend = l - 2 * m + r;
            if (bend < -1e-9 && l != 0 && r != 0) fine = Math.max(-.5, Math.min(.5, (l - r) / 2 / bend));
        }
        return new double[] {top + fine, all[top + MOST]};
    }

    /** Correlation if the second picture was taken after turning by this many columns to the right. */
    private static double alike(float[] a, float[] b, int s, int nod, int step) {
        int x0 = Math.max(0, s), x1 = Math.min(COLUMNS, COLUMNS + s), y0 = Math.max(0, -nod), y1 = Math.min(ROWS, ROWS - nod);
        double ab = 0, aa = 0, bb = 0, ma = 0, mb = 0;
        int n = 0;
        for (int y = y0; y < y1; y += step) {
            int i = y * COLUMNS, j = (y + nod) * COLUMNS - s;
            for (int x = x0; x < x1; x += step) {
                double p = a[i + x], q = b[j + x];
                ab += p * q;
                aa += p * p;
                bb += q * q;
                ma += p;
                mb += q;
                n++;
            }
        }
        double va = aa - ma * ma / n, vb = bb - mb * mb / n;
        return (ab - ma * mb / n) / Math.sqrt((va + n * .5) * (vb + n * .5));
    }

    /** Onto a cylinder, only what is above the floor in front: that is far away and hardly moves when driving. */
    private float[] unroll(byte[] grey, int w, int h) {
        if (w != width || h != height) {
            width = w;
            height = h;
            from = new int[COLUMNS * ROWS];
            double focal = w / 2.0 / Math.tan(HALF_VIEW);
            for (int r = 0; r < ROWS; r++) for (int c = 0; c < COLUMNS; c++) {
                double angle = (c + .5 - COLUMNS / 2.0) * STEP, x = Math.tan(angle);
                double y = ((r + .5) / ROWS * 1.1 - .62) / Math.cos(angle), r2 = x * x + y * y, k = 1 + lens * r2;
                int px = (int) (w / 2.0 + x * k * focal), py = (int) (h / 2.0 + y * k * focal);
                from[r * COLUMNS + c] = px < 2 || py < 2 || px >= w - 2 || py >= h - 2 ? -1 : py * w + px;
            }
        }
        float[] raw = new float[from.length];
        for (int i = 0; i < raw.length; i++) {
            if (from[i] < 0) {
                raw[i] = Float.NaN;
                continue;
            }
            int sum = 0;
            for (int y = -1; y <= 1; y++) for (int x = -1; x <= 1; x++) sum += grey[from[i] + y * w + x] & 255;
            raw[i] = (float) Math.log(sum / 9f + 6); // so that brighter light only adds something
        }
        // Without what changes slowly, or changing light and dark corners of the picture would count.
        float[] out = new float[raw.length];
        int far = 40;
        for (int r = 0; r < ROWS; r++) {
            double sum = 0;
            int n = 0;
            for (int c = -far; c < COLUMNS; c++) {
                if (c + far < COLUMNS && !Float.isNaN(raw[r * COLUMNS + c + far])) {
                    sum += raw[r * COLUMNS + c + far];
                    n++;
                }
                if (c - far - 1 >= 0 && !Float.isNaN(raw[r * COLUMNS + c - far - 1])) {
                    sum -= raw[r * COLUMNS + c - far - 1];
                    n--;
                }
                if (c >= 0) out[r * COLUMNS + c] = Float.isNaN(raw[r * COLUMNS + c]) || n == 0 ? 0 : (float) Math.max(-6, Math.min(6, (raw[r * COLUMNS + c] - sum / n) * 10));
            }
        }
        float[] soft = new float[out.length];
        for (int r = 0; r < ROWS; r++) for (int c = 0; c < COLUMNS; c++) {
            float sum = 0;
            int n = 0;
            for (int d = -3; d <= 3; d++) if (c + d >= 0 && c + d < COLUMNS) {
                sum += out[r * COLUMNS + c + d];
                n++;
            }
            soft[r * COLUMNS + c] = sum / n;
        }
        return soft;
    }
}
