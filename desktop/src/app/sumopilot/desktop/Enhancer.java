package app.sumopilot.desktop;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.awt.image.DataBufferInt;
import java.util.stream.IntStream;

/**
 * Makes the most of the robot's small, strongly compressed pictures: removes the 8 x 8 blocks and the
 * flicker, brightens dark rooms and enlarges without blur. Works on one picture after the other and
 * needs only a few milliseconds. For the eyes only; photos and the autopilots use the original.
 */
final class Enhancer {
    private static final int BANDS = 8; // side by side on several cores

    private int w, h;
    private float[] y, cb, cr, before, steady, sharp;
    private boolean first;
    boolean brighten = true;
    private double black, white = 255, gamma = 1;
    private final int[] tone = new int[1025]; // brightness in quarter steps

    /** @return a picture of twice the size, or the same one if its format is unusual */
    BufferedImage enhance(BufferedImage in, byte[] jpeg) {
        if (in.getType() != BufferedImage.TYPE_3BYTE_BGR || in.getWidth() < 32 || in.getHeight() < 32) return in;
        if (in.getWidth() != w || in.getHeight() != h) {
            w = in.getWidth();
            h = in.getHeight();
            y = new float[w * h];
            cb = new float[w * h];
            cr = new float[w * h];
            before = new float[w * h];
            steady = new float[w * h];
            sharp = new float[w * h];
            first = true;
        }
        byte[] bgr = ((DataBufferByte) in.getRaster().getDataBuffer()).getData();
        float coarse = coarseness(jpeg);
        bands(h, (from, to) -> split(bgr, from, to));
        bands(h, (from, to) -> deblockAcross(from, to, coarse));
        deblockDown(coarse);
        float[] swap = before;
        before = steady;
        steady = swap;
        float still = 3 + coarse * .35f;
        bands(h, (from, to) -> calm(from, to, still));
        first = false;
        bands(h, (from, to) -> sharpen(from, to, 2.5f + coarse * .12f));
        adjustTone();
        BufferedImage out = new BufferedImage(2 * w, 2 * h, BufferedImage.TYPE_INT_RGB);
        int[] rgb = ((DataBufferInt) out.getRaster().getDataBuffer()).getData();
        bands(h, (from, to) -> enlarge(rgb, from, to));
        return out;
    }

    private interface Band { void run(int from, int to); }

    private static void bands(int rows, Band b) {
        IntStream.range(0, BANDS).parallel().forEach(i -> b.run(rows * i / BANDS, rows * (i + 1) / BANDS));
    }

    /** How coarsely the JPEG was rounded: the average step of the lower frequencies. */
    static float coarseness(byte[] j) {
        for (int i = 2; i + 20 < j.length && (j[i] & 0xff) == 0xff; ) {
            int kind = j[i + 1] & 0xff, size = (j[i + 2] & 0xff) << 8 | (j[i + 3] & 0xff);
            if (kind == 0xdb && (j[i + 4] & 0xff) == 0) { // table 0 with 8 bits
                float sum = 0;
                for (int k = 1; k <= 14; k++) sum += j[i + 5 + k] & 0xff;
                return Math.min(40, sum / 14);
            }
            if (kind == 0xda) break;
            i += 2 + size;
        }
        return 10;
    }

    private void split(byte[] bgr, int from, int to) {
        for (int i = from * w, p = 3 * i; i < to * w; i++, p += 3) {
            float b = bgr[p] & 0xff, g = bgr[p + 1] & 0xff, r = bgr[p + 2] & 0xff;
            float l = .299f * r + .587f * g + .114f * b;
            y[i] = l;
            cb[i] = b - l;
            cr[i] = r - l;
        }
    }

    /** Softens the step at a block edge unless it is large enough to belong to the scene. */
    private static float step(float a1, float a0, float b0, float b1, float limit) {
        float jump = b0 - a0, slope = ((a0 - a1) + (b1 - b0)) / 2, extra = jump - slope;
        float size = Math.abs(extra);
        if (size >= 2 * limit) return 0;
        return size <= limit ? extra : Math.signum(extra) * (2 * limit - size);
    }

    private void deblockAcross(int from, int to, float coarse) {
        for (int r = from; r < to; r++)
            for (int x = 8; x < w - 1; x += 8) {
                int i = r * w + x;
                float d = step(y[i - 2], y[i - 1], y[i], y[i + 1], coarse * .6f);
                y[i - 1] += d * .375f;
                y[i] -= d * .375f;
                y[i - 2] += d * .125f;
                y[i + 1] -= d * .125f;
            }
    }

    private void deblockDown(float coarse) {
        for (int r = 8; r < h - 1; r += 8)
            for (int i = r * w; i < (r + 1) * w; i++) {
                float d = step(y[i - 2 * w], y[i - w], y[i], y[i + w], coarse * .6f);
                y[i - w] += d * .375f;
                y[i] -= d * .375f;
                y[i - 2 * w] += d * .125f;
                y[i + w] -= d * .125f;
            }
    }

    /** Averages with the picture before where nothing moved. Moving parts stay as they are, so nothing smears. */
    private void calm(int from, int to, float still) {
        for (int r = from; r < to; r++)
            for (int x = 0; x < w; x++) {
                int i = r * w + x;
                float now = y[i];
                if (first) {
                    steady[i] = now;
                    continue;
                }
                float around = Math.abs(now - before[i]);
                if (x > 0 && x < w - 1)
                    around = (2 * around + Math.abs(y[i - 1] - before[i - 1]) + Math.abs(y[i + 1] - before[i + 1])) / 4;
                float keep = around >= still ? 0 : .65f * (1 - around / still);
                steady[i] = now + (before[i] - now) * keep;
            }
    }

    private void sharpen(int from, int to, float noise) {
        for (int r = from; r < to; r++) {
            int up = r > 0 ? -w : 0, down = r < h - 1 ? w : 0;
            for (int x = 0; x < w; x++) {
                int i = r * w + x, left = x > 0 ? -1 : 0, right = x < w - 1 ? 1 : 0;
                float c = steady[i], a = steady[i + left], b = steady[i + right], u = steady[i + up], d = steady[i + down];
                float detail = c - (4 * c + 2 * (a + b + u + d) + steady[i + up + left] + steady[i + up + right]
                        + steady[i + down + left] + steady[i + down + right]) / 16;
                float size = Math.abs(detail);
                detail = size < noise * .5f ? 0 : detail * Math.min(1, (size - noise * .5f) / noise); // not the noise
                float s = c + .9f * detail;
                float low = Math.min(c, Math.min(Math.min(a, b), Math.min(u, d))), high = Math.max(c, Math.max(Math.max(a, b), Math.max(u, d)));
                sharp[i] = Math.max(low - 6, Math.min(high + 6, s)); // no bright rims
            }
        }
    }

    /** Stretches dull pictures and lifts dark ones, slowly so that the picture does not pump. */
    private void adjustTone() {
        int[] histogram = new int[256];
        int n = 0;
        for (int i = 0; i < y.length; i += 7, n++) histogram[Math.max(0, Math.min(255, (int) steady[i]))]++;
        double low = level(histogram, n * .01), high = level(histogram, n * .99), middle = level(histogram, n * .5);
        double b = Math.min(low, 16), t = Math.max(high, 200);
        double m = Math.max(.02, Math.min(.98, (middle - b) / (t - b)));
        double g = m < .3 ? Math.max(.6, Math.log(.3) / Math.log(m)) : 1;
        double pace = first || tone[1024] == 0 ? 1 : .08;
        black += (b - black) * pace;
        white += (t - white) * pace;
        gamma += (g - gamma) * pace;
        for (int i = 0; i < tone.length; i++) {
            double v = Math.max(0, Math.min(1, (i / 4.0 - black) / (white - black)));
            tone[i] = (int) Math.round(brighten ? 255 * Math.pow(v, gamma) : Math.min(255, i / 4.0));
        }
    }

    private static int level(int[] histogram, double count) {
        int i = 0;
        for (double sum = histogram[0]; sum < count && i < 255; ) sum += histogram[++i];
        return i;
    }

    /** Catmull-Rom weights a quarter of a pixel off the centre, which keeps the picture in its place. */
    private static final float W0 = -.0703125f, W1 = .8671875f, W2 = .2265625f, W3 = -.0234375f;

    private void enlarge(int[] rgb, int from, int to) {
        float[] row = new float[w], u = new float[w], v = new float[w];
        for (int r = from; r < to; r++)
            for (int half = 0; half < 2; half++) {
                int away = half == 0 ? 1 : -1; // the neighbour on the far side
                int a = line(r + away), b = r * w, c = line(r - away), d = line(r - 2 * away);
                for (int x = 0; x < w; x++) {
                    row[x] = W0 * sharp[a + x] + W1 * sharp[b + x] + W2 * sharp[c + x] + W3 * sharp[d + x];
                    // The colours have half the resolution anyway, so they may be soft.
                    u[x] = .75f * cb[b + x] + .25f * cb[c + x];
                    v[x] = .75f * cr[b + x] + .25f * cr[c + x];
                }
                int o = (2 * r + half) * 2 * w;
                for (int x = 0; x < w; x++) {
                    int l2 = Math.max(0, x - 2), l = Math.max(0, x - 1), n = Math.min(w - 1, x + 1), n2 = Math.min(w - 1, x + 2);
                    rgb[o++] = pixel(W0 * row[n] + W1 * row[x] + W2 * row[l] + W3 * row[l2],
                            .75f * u[x] + .25f * u[l], .75f * v[x] + .25f * v[l]);
                    rgb[o++] = pixel(W0 * row[l] + W1 * row[x] + W2 * row[n] + W3 * row[n2],
                            .75f * u[x] + .25f * u[n], .75f * v[x] + .25f * v[n]);
                }
            }
    }

    private int line(int r) { return Math.max(0, Math.min(h - 1, r)) * w; }

    private int pixel(float l, float blue, float red) {
        float l0 = Math.max(0, Math.min(255, l));
        int t = tone[(int) (l0 * 4)];
        float colour = l0 < 8 ? 1 : Math.min(1.8f, .5f + .5f * t / l0); // brighter parts also get more colour
        int r = clamp(t + red * colour), b = clamp(t + blue * colour), g = clamp(t - (.299f * red + .114f * blue) * colour / .587f);
        return r << 16 | g << 8 | b;
    }

    private static int clamp(float v) { return v < 0 ? 0 : v > 255 ? 255 : (int) (v + .5f); }
}
