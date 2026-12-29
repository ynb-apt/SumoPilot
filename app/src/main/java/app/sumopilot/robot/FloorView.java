package app.sumopilot.robot;

import java.util.Arrays;
import java.util.Random;

/**
 * Tells from a depth picture where the floor is free. Depth networks return "nearness" without a unit,
 * but on a flat floor it grows evenly from the horizon to the bottom of the picture. Whatever
 * is nearer than the floor would be in that place stands on it. Not thread safe.
 */
public final class FloorView {
    /** The angle was measured at a real robot, see data/sumo_camera_parameters.yaml in arnaud-ramey/rossumo. */
    static final double CAMERA_HEIGHT = .11, HALF_VIEW = Math.toRadians(49.8);
    public static final double FAR = 3;
    /** The camera looks up a little; measured at the joints of floor tiles in pictures of a real robot. */
    static final double TILT = Math.toRadians(3.75);
    /**
     * Height of the horizon in the picture, 0 top .. 1 bottom. The networks flatten out before it, so the fitted one
     * is a little lower.
     */
    static final double HORIZON = .5 + Math.tan(TILT) * focal(4, 3);
    /** Things one or two metres away look up to 1.4 times as far, compared with true distances. */
    private static final double EARLY = .7;
    private static final double FIT_FROM = .62; // the floor is looked for below this height

    private final Random random = new Random(1);
    private double horizon = -1; // of the last good pictures, 0 top .. 1 bottom
    private double[] free = new double[0], distance = new double[0], early = new double[0];
    private boolean floorSeen;
    private double slope, focal; // of the floor in the last picture

    /**
     * @param near nearness, row by row from the top left
     * @return whether the floor in front of the robot could be made out
     */
    public boolean look(float[] near, int w, int h) {
        if (free.length != w) {
            free = new double[w];
            distance = new double[w];
            early = new double[w];
        }
        Arrays.fill(free, 1);
        Arrays.fill(distance, 0);
        Arrays.fill(early, 0);
        floorSeen = false;

        int from = (int) (h * FIT_FROM);
        float[] bottom = Arrays.copyOfRange(near, from * w, h * w);
        float[] sorted = bottom.clone();
        Arrays.sort(sorted);
        double typical = sorted[sorted.length / 2];
        double bestSlope = 0, bestHorizon = 0;
        int most = 0;
        for (int i = 0; i < 160; i++) {
            int a = random.nextInt(bottom.length), b = random.nextInt(bottom.length);
            double ya = (from + a / w + .5) / h, yb = (from + b / w + .5) / h;
            if (Math.abs(ya - yb) < .1) continue;
            double slope = (bottom[a] - bottom[b]) / (ya - yb);
            if (slope <= 0) continue;
            double zero = ya - bottom[a] / slope; // where nearness would be zero
            if (zero < .15 || zero > .62 || (horizon >= 0 && Math.abs(zero - horizon) > .09)) continue;
            int fits = 0;
            for (int p = 0; p < bottom.length; p += 2)
                if (Math.abs(bottom[p] - slope * ((from + p / w + .5) / h - zero)) < .07 * typical) fits++;
            if (fits > most) {
                most = fits;
                bestSlope = slope;
                bestHorizon = zero;
            }
        }
        double share = most * 2.0 / bottom.length;
        if (share < (horizon < 0 ? .7 : .33)) return false;
        if (share > .8) horizon = horizon < 0 ? bestHorizon : horizon * .9 + bestHorizon * .1;

        // The camera hardly tilts, so for distances the average is better than a single picture.
        double level = horizon < 0 ? bestHorizon : horizon;
        this.slope = bestSlope;
        this.focal = focal(w, h);
        double tolerance = bestSlope * (1 - bestHorizon) * .04;
        for (int x = 0; x < w; x++) {
            int y = h - 1, wrong = 0, upright = 0;
            for (; y >= 0; y--) {
                double below = (y + .5) / h - bestHorizon;
                if (below < .025) break; // too far away to tell
                double floor = bestSlope * below, n = near[y * w + x];
                // Much farther than the floor means that the floor ends there, as at a step down.
                wrong = n > floor * 1.16 + tolerance || n < floor * .6 - tolerance ? wrong + 1 : 0;
                if (wrong == 2) {
                    y += 2;
                    break;
                }
                // On something upright the nearness stays the same from row to row, on the floor it falls.
                upright = y < h - 1 && near[(y + 1) * w + x] - n < bestSlope / h * .35 ? upright + 1 : 0;
                if (upright == 2) {
                    y += 2;
                    break;
                }
            }
            double edge = Math.min(1, (double) (y + 1) / h), below = edge - level;
            free[x] = edge;
            distance[x] = below < .03 ? FAR : ground(edge);
        }
        // At the height of the real horizon there is only what is taller than the camera.
        int eye = Math.max(1, Math.min(h - 2, (int) (HORIZON * h - .5)));
        for (int x = 0; x < w; x++) {
            float a = near[(eye - 1) * w + x], b = near[eye * w + x], c = near[(eye + 1) * w + x];
            double middle = Math.max(Math.min(a, b), Math.min(Math.max(a, b), c));
            early[x] = Math.min(FAR, ahead(middle) * EARLY);
            double below = free[x] - level;
            if (below >= .025 && free[x] < 1) early[x] = Math.min(early[x], ground(free[x]));
        }
        floorSeen = true;
        return true;
    }

    /** How far away the floor is at this height in the picture. */
    private static double ground(double height) {
        double q = (height - .5) / focal(4, 3), down = q * Math.cos(TILT) - Math.sin(TILT);
        return down <= 0 ? FAR : Math.min(FAR, CAMERA_HEIGHT * (Math.cos(TILT) + q * Math.sin(TILT)) / down);
    }

    private static double focal(int w, int h) { return (double) w / h / 2 / Math.tan(HALF_VIEW); }

    /** How far ahead something is, in metres, for any place in the picture. Needs a seen floor. Rough beyond the floor. */
    double ahead(double nearness) {
        // For upright things nearness goes down to zero in the distance; compared with true distances it is off by this factor.
        return CAMERA_HEIGHT * focal / Math.max(.006, nearness / slope * .83);
    }

    /** For each column how far ahead the floor ends, at most {@link #FAR}. */
    double[] distances() { return distance; }

    public boolean floorSeen() { return floorSeen; }

    /** For each column the height in the picture up to which the floor is free, 0 top .. 1 bottom. */
    public double[] freeUpTo() { return free; }

    /** How far the robot could drive in this direction, in metres (roughly). @param angle radians, right is positive */
    public double clearance(double angle, double halfWidth) { return clearance(distance, angle, halfWidth); }

    /**
     * A cautious guess that sees walls and furniture from much farther away, to slow down in time: {@link #clearance}
     * knows nothing beyond three quarters of a metre. Low things still show up late.
     */
    public double earlyClearance(double angle, double halfWidth) { return clearance(early, angle, halfWidth); }

    private double clearance(double[] distance, double angle, double halfWidth) {
        if (!floorSeen) return 0;
        double nearest = FAR, sin = Math.sin(angle), cos = Math.cos(angle);
        for (int x = 1; x < distance.length - 1; x++) { // the outermost columns are unreliable
            double z = distance[x];
            if (z >= FAR) continue;
            double side = z * ((x + .5) / distance.length * 2 - 1) * Math.tan(HALF_VIEW);
            double ahead = side * sin + z * cos, off = side * cos - z * sin;
            if (ahead > 0 && Math.abs(off) < halfWidth) nearest = Math.min(nearest, ahead);
        }
        return nearest;
    }
}
