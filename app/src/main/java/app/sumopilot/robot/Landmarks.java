package app.sumopilot.robot;

import java.util.Arrays;

/**
 * Striking corners of a picture, each with a "fingerprint" by which it is recognised in other pictures
 * (FAST corners with BRIEF descriptors, in three sizes because things grow when coming closer).
 */
final class Landmarks {
    private static final double[] SHRINK = {1, 1 / 1.45, 1 / 2.1};
    private static final int EDGE = 17, CELL = 20, WORDS = 4;
    /** The circle around a corner. */
    private static final int[][] RING = {{0, -3}, {1, -3}, {2, -2}, {3, -1}, {3, 0}, {3, 1}, {2, 2}, {1, 3},
            {0, 3}, {-1, 3}, {-2, 2}, {-3, 1}, {-3, 0}, {-3, -1}, {-2, -2}, {-1, -3}};
    private static final byte[] PAIRS = new byte[WORDS * 64 * 4];

    static {
        java.util.Random random = new java.util.Random(11);
        for (int i = 0; i < PAIRS.length; i++) PAIRS[i] = (byte) Math.max(-14, Math.min(14, Math.round(random.nextGaussian() * 6)));
    }

    final int count;
    /** Place in the picture, 0..width and 0..height. */
    final float[] x, y;
    private final long[] prints;

    Landmarks(byte[] grey, int width, int height) {
        float[] xs = new float[2000], ys = new float[2000];
        long[] all = new long[2000 * WORDS];
        int n = 0;
        for (double shrink : SHRINK) {
            int w = (int) (width * shrink), h = (int) (height * shrink);
            int[] p = shrunk(grey, width, height, w, h), smooth = smooth(p, w, h);
            int columns = (w - 2 * EDGE) / CELL + 1, rows = (h - 2 * EDGE) / CELL + 1, per = 3;
            int[] best = new int[columns * rows * per], score = new int[best.length];
            int[] strength = new int[w * h];
            for (int y = EDGE; y < h - EDGE; y++) for (int x = EDGE; x < w - EDGE; x++) strength[y * w + x] = corner(p, w, x, y);
            for (int y = EDGE; y < h - EDGE; y++) for (int x = EDGE; x < w - EDGE; x++) {
                int i = y * w + x, s = strength[i];
                if (s == 0 || s < strength[i - 1] || s <= strength[i + 1] || s < strength[i - w] || s <= strength[i + w]
                        || s < strength[i - w - 1] || s <= strength[i + w + 1] || s < strength[i - w + 1] || s <= strength[i + w - 1]) continue;
                // Only the best of each neighbourhood, so that they spread over the picture.
                int c = ((y - EDGE) / CELL * columns + (x - EDGE) / CELL) * per;
                for (int k = c; k < c + per; k++) {
                    if (s <= score[k]) continue;
                    for (int m = c + per - 1; m > k; m--) {
                        score[m] = score[m - 1];
                        best[m] = best[m - 1];
                    }
                    score[k] = s;
                    best[k] = i;
                    break;
                }
            }
            for (int k = 0; k < best.length && n < xs.length; k++) {
                if (score[k] == 0) continue;
                int cx = best[k] % w, cy = best[k] / w;
                xs[n] = (float) ((cx + .5) / w * width);
                ys[n] = (float) ((cy + .5) / h * height);
                for (int b = 0; b < WORDS * 64; b++) {
                    int a = (cy + PAIRS[4 * b + 1]) * w + cx + PAIRS[4 * b], c = (cy + PAIRS[4 * b + 3]) * w + cx + PAIRS[4 * b + 2];
                    if (smooth[a] < smooth[c]) all[n * WORDS + b / 64] |= 1L << b;
                }
                n++;
            }
        }
        count = n;
        x = Arrays.copyOf(xs, n);
        y = Arrays.copyOf(ys, n);
        prints = Arrays.copyOf(all, n * WORDS);
    }

    /** 0 unless nine neighbours in a row are all brighter or all darker. */
    private static int corner(int[] p, int w, int x, int y) {
        int i = y * w + x, v = p[i], limit = 9;
        int up = p[i - 3 * w] - v, down = p[i + 3 * w] - v, left = p[i - 3] - v, right = p[i + 3] - v;
        int high = (up > limit ? 1 : 0) + (down > limit ? 1 : 0) + (left > limit ? 1 : 0) + (right > limit ? 1 : 0);
        int low = (up < -limit ? 1 : 0) + (down < -limit ? 1 : 0) + (left < -limit ? 1 : 0) + (right < -limit ? 1 : 0);
        if (high < 2 && low < 2) return 0;
        int run = 0, longest = 0, before = 0, sum = 0;
        for (int k = 0; k < 24; k++) {
            int[] r = RING[k & 15];
            int d = p[i + r[1] * w + r[0]] - v, kind = d > limit ? 1 : d < -limit ? -1 : 0;
            run = kind != 0 && kind == before ? run + 1 : kind != 0 ? 1 : 0;
            before = kind;
            longest = Math.max(longest, run);
            if (k < 16) sum += Math.max(0, Math.abs(d) - limit);
        }
        return longest >= 9 ? sum + 1 : 0;
    }

    private static int[] shrunk(byte[] grey, int width, int height, int w, int h) {
        int[] out = new int[w * h];
        double sx = (double) width / w, sy = (double) height / h;
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int x0 = (int) (x * sx), x1 = Math.min(width, Math.max(x0 + 1, (int) Math.ceil((x + 1) * sx)));
            int y0 = (int) (y * sy), y1 = Math.min(height, Math.max(y0 + 1, (int) Math.ceil((y + 1) * sy)));
            int sum = 0;
            for (int b = y0; b < y1; b++) for (int a = x0; a < x1; a++) sum += grey[b * width + a] & 255;
            out[y * w + x] = sum / ((x1 - x0) * (y1 - y0));
        }
        return out;
    }

    /** Average of 5 x 5 points. */
    private static int[] smooth(int[] p, int w, int h) {
        int[] rows = new int[w * h], out = new int[w * h];
        for (int y = 0; y < h; y++) for (int x = 2; x < w - 2; x++) {
            int i = y * w + x;
            rows[i] = p[i - 2] + p[i - 1] + p[i] + p[i + 1] + p[i + 2];
        }
        for (int i = 2 * w; i < (h - 2) * w; i++) out[i] = rows[i - 2 * w] + rows[i - w] + rows[i] + rows[i + w] + rows[i + 2 * w];
        return out;
    }

    /** For each of these the index of the same corner in the other picture, or -1. */
    int[] match(Landmarks other) {
        int[] to = new int[count], distance = new int[count], back = new int[other.count], backDistance = new int[other.count];
        Arrays.fill(back, -1);
        Arrays.fill(backDistance, 999);
        for (int i = 0; i < count; i++) {
            long a = prints[4 * i], b = prints[4 * i + 1], c = prints[4 * i + 2], d = prints[4 * i + 3];
            int best = 999, second = 999, at = -1;
            for (int j = 0; j < other.count; j++) {
                long[] o = other.prints;
                int bits = Long.bitCount(a ^ o[4 * j]) + Long.bitCount(b ^ o[4 * j + 1]);
                if (bits >= second) continue;
                bits += Long.bitCount(c ^ o[4 * j + 2]) + Long.bitCount(d ^ o[4 * j + 3]);
                if (bits < best) {
                    // The same corner in another size is no rival.
                    if (at < 0 || Math.abs(other.x[at] - other.x[j]) + Math.abs(other.y[at] - other.y[j]) > 6) second = best;
                    best = bits;
                    at = j;
                } else if (bits < second && Math.abs(other.x[at] - other.x[j]) + Math.abs(other.y[at] - other.y[j]) > 6) second = bits;
            }
            to[i] = best < 60 && best < second * .8 ? at : -1;
            distance[i] = best;
            if (to[i] >= 0 && best < backDistance[at]) {
                back[at] = i;
                backDistance[at] = best;
            }
        }
        for (int i = 0; i < count; i++) if (to[i] >= 0 && back[to[i]] != i) to[i] = -1;
        return to;
    }
}
