package app.sumopilot.robot;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Finds a colourful object in the camera pictures by its colour. The user picks it once in one
 * picture. Has no Android or desktop dependencies. Not thread safe.
 */
public final class BallTracker {
    /** Position of the centre and size (diameter of a circle of the same area), all 0..1 of the picture's width. */
    public record Ball(double x, double y, double size) {}

    public enum Reason { PALE, COMMON }

    /** The picked spot cannot be followed: too little colour, or the colour is all over the picture. */
    public static final class UnsuitableException extends Exception {
        public final Reason reason;
        UnsuitableException(Reason reason) {
            super(reason.name());
            this.reason = reason;
        }
    }

    private static final int WORK_WIDTH = 320;
    private static final int MIN_AREA = 14; // pixels at that width
    private static final int LOST_FRAMES = 15; // then the ball may turn up anywhere
    /** How far the hue may be off, and how much paler than the picked spot it may be. Loose to strict. */
    private static final float[][] TOLERANCE = {{24, .5f}, {20, .58f}, {16, .66f}, {12, .74f}, {9, .8f}};

    private static final class Blob {
        int area;
        long sumX, sumY;
        double x() { return (double) sumX / area; }
        double y() { return (double) sumY / area; }
        double size() { return Math.sqrt(area * 4 / Math.PI); }
    }

    private float hue, saturation, value, hueTolerance, paler;
    /** In use while the ball is in sight, and to recognise it again after that. Indexes of TOLERANCE. */
    private int inSight, again;
    private int width, height;
    private int[] small = new int[0];
    private int[] label = new int[0]; // -1 no match, 0 not visited, otherwise number of the blob
    private int[] stack = new int[0];
    private double lastX, lastY, lastSize;
    private int missing;

    private BallTracker() {}

    /** @param x,y the picked spot, in pixels of this picture */
    public static BallTracker pick(int[] rgb, int w, int h, int x, int y) throws UnsuitableException {
        BallTracker t = new BallTracker();
        t.shrink(rgb, w, h);
        int px = Math.min(t.width - 1, x * t.width / w), py = Math.min(t.height - 1, y * t.height / h);
        float[] c = t.hsv(t.typicalColour(px, py));
        t.hue = c[0];
        t.saturation = c[1];
        t.value = c[2];
        if (t.saturation < .35f || t.value < .2f) throw new UnsuitableException(Reason.PALE);
        Blob picked = null;
        boolean margin = true; // at least one step stricter than what mixed it up with something else
        for (int i = 0; i < TOLERANCE.length; i++) {
            t.tolerate(i);
            List<Blob> blobs = t.blobs();
            int number = t.labelNear(px, py);
            if (number == 0) break;
            Blob own = blobs.get(number - 1);
            int others = -own.area;
            for (Blob b : blobs) others += b.area;
            if (own.area > t.width * t.height * .4 || others > own.area * .3 + MIN_AREA) {
                margin = false;
                picked = null;
                continue;
            }
            if (own.area < MIN_AREA) break;
            if (!margin) {
                margin = true;
                continue;
            }
            if (picked == null) {
                picked = own;
                t.inSight = t.again = i;
            } else if (own.area > picked.area * .6) {
                t.again = i; // strict, but most of the ball still matches
            }
        }
        if (picked == null) throw new UnsuitableException(Reason.COMMON);
        t.remember(picked);
        return t;
    }

    private void tolerate(int i) {
        hueTolerance = TOLERANCE[i][0];
        paler = TOLERANCE[i][1];
    }

    /** @return null if it is not in this picture */
    public Ball find(int[] rgb, int w, int h) {
        shrink(rgb, w, h);
        // Something similar elsewhere must not pass for a ball that rolled away.
        tolerate(missing == 0 ? inSight : again);
        Blob best = null;
        double bestScore = 0;
        // It cannot jump far from one picture to the next, unlike something else of that colour.
        double reach = 40 + lastSize + 15 * missing;
        for (Blob b : blobs()) {
            double distance = Math.hypot(b.x() - lastX, b.y() - lastY);
            if (b.area < MIN_AREA) continue;
            if (missing < LOST_FRAMES && (distance > reach || b.size() < lastSize * .4 || b.size() > lastSize * 2.5 + 8))
                continue;
            double score = missing < LOST_FRAMES ? b.area / (1 + Math.pow(distance / reach * 2, 2)) : b.area;
            if (score > bestScore) {
                best = b;
                bestScore = score;
            }
        }
        if (best == null) {
            missing++;
            return null;
        }
        remember(best);
        return new Ball(best.x() / width, best.y() / width, best.size() / width);
    }

    private void remember(Blob b) {
        lastX = b.x();
        lastY = b.y();
        lastSize = b.size();
        missing = 0;
    }

    /** Averages blocks of pixels, which also removes most of the camera's noise. */
    private void shrink(int[] rgb, int w, int h) {
        int step = Math.max(1, w / WORK_WIDTH);
        width = w / step;
        height = h / step;
        if (small.length != width * height) {
            small = new int[width * height];
            label = new int[small.length];
            stack = new int[small.length];
        }
        int n = step * step;
        for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) {
            int r = 0, g = 0, b = 0;
            for (int j = 0; j < step; j++) for (int i = 0, p = (y * step + j) * w + x * step; i < step; i++, p++) {
                int c = rgb[p];
                r += c >> 16 & 255;
                g += c >> 8 & 255;
                b += c & 255;
            }
            small[y * width + x] = r / n << 16 | g / n << 8 | b / n;
        }
    }

    /** Median of the surroundings, so that hitting a reflection or the edge does not matter. */
    private int typicalColour(int cx, int cy) {
        int colour = 0;
        for (int shift = 16; shift >= 0; shift -= 8) {
            int[] v = new int[25];
            int n = 0;
            for (int y = Math.max(0, cy - 2); y <= Math.min(height - 1, cy + 2); y++)
                for (int x = Math.max(0, cx - 2); x <= Math.min(width - 1, cx + 2); x++)
                    v[n++] = small[y * width + x] >> shift & 255;
            Arrays.sort(v, 0, n);
            colour |= v[n / 2] << shift;
        }
        return colour;
    }

    private int labelNear(int cx, int cy) {
        for (int r = 0; r <= 3; r++)
            for (int y = Math.max(0, cy - r); y <= Math.min(height - 1, cy + r); y++)
                for (int x = Math.max(0, cx - r); x <= Math.min(width - 1, cx + r); x++)
                    if (label[y * width + x] > 0) return label[y * width + x];
        return 0;
    }

    private List<Blob> blobs() {
        for (int i = 0; i < small.length; i++) label[i] = matches(small[i]) ? 0 : -1;
        List<Blob> found = new ArrayList<>();
        for (int i = 0; i < small.length; i++) {
            if (label[i] != 0) continue;
            Blob b = new Blob();
            found.add(b);
            int number = found.size(), top = 0;
            label[i] = number;
            stack[top++] = i;
            while (top > 0) {
                int p = stack[--top], px = p % width, py = p / width;
                b.area++;
                b.sumX += px;
                b.sumY += py;
                // Two pixels away still counts, which bridges thin reflections.
                for (int y = Math.max(0, py - 2); y <= Math.min(height - 1, py + 2); y++)
                    for (int x = Math.max(0, px - 2); x <= Math.min(width - 1, px + 2); x++) {
                        int q = y * width + x;
                        if (label[q] != 0) continue;
                        label[q] = number;
                        stack[top++] = q;
                    }
            }
        }
        return found;
    }

    private boolean matches(int rgb) {
        float[] c = hsv(rgb);
        float off = Math.abs(c[0] - hue);
        return Math.min(off, 360 - off) <= hueTolerance && c[1] >= Math.max(.25f, saturation * paler)
                && c[2] >= Math.max(.12f, value * .35f);
    }

    private final float[] result = new float[3];

    /** Hue 0..360, saturation and value 0..1. The array is reused by the next call. */
    private float[] hsv(int rgb) {
        float[] out = result;
        int r = rgb >> 16 & 255, g = rgb >> 8 & 255, b = rgb & 255;
        int max = Math.max(r, Math.max(g, b)), range = max - Math.min(r, Math.min(g, b));
        float h = range == 0 ? 0 : max == r ? (float) (g - b) / range : max == g ? 2 + (float) (b - r) / range
                : 4 + (float) (r - g) / range;
        out[0] = (h < 0 ? h + 6 : h) * 60;
        out[1] = max == 0 ? 0 : (float) range / max;
        out[2] = max / 255f;
        return out;
    }
}
