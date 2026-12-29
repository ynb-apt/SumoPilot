package app.sumopilot.robot;

import java.util.List;

/** The room from above, in squares of {@link #CELL} metres. Does not change once made. */
public final class RoomMap {
    public static final double CELL = .05;
    public enum Kind { UNKNOWN, FREE, WALL }

    /** Where the camera was. @param heading radians, 0 is up in the map, clockwise */
    public record Pose(double x, double y, double heading) {
        /** The pose of something that is at this pose as seen from here. */
        Pose plus(Pose p) {
            double s = Math.sin(heading), c = Math.cos(heading);
            return new Pose(x + p.x * c + p.y * s, y - p.x * s + p.y * c, turn(heading + p.heading));
        }

        /** This pose as seen from another one: x to the right of it, y ahead. */
        Pose from(Pose o) {
            double s = Math.sin(o.heading), c = Math.cos(o.heading), dx = x - o.x, dy = y - o.y;
            return new Pose(dx * c - dy * s, dx * s + dy * c, turn(heading - o.heading));
        }

        static double turn(double a) { return a - 2 * Math.PI * Math.round(a / (2 * Math.PI)); }
    }

    /**
     * What was seen from one place.
     * @param side to the right for each metre ahead, for each column of the picture
     * @param ahead metres to the first obstacle in this column, 0 if unknown, negative if it is only known to be free that far
     * @param error how far off that may be
     */
    record Sight(Pose from, float[] side, float[] ahead, float[] error) {}

    // Up to where it believes a measurement in metres; how much seeing past a place speaks against a wall there; what it
    // takes to be one; how fast trust falls with the error; and how clearly the middle of a wall stands out.
    private static final double TRUSTED = 2.4, PASS = .5, NEED = 1, FALL = 2, SHARE = .8;

    private static final Kind[] KINDS = Kind.values();

    public final int width, height;
    /** Place of the lower left corner. */
    public final double left, bottom;
    /** Everywhere the camera has been. */
    public final List<Pose> path;
    private final byte[] kinds; // ordinals

    // The same for the larger area that is worked on.
    private final int fullWidth, fullHeight;
    private final double fullLeft, fullBottom;

    RoomMap(List<Sight> sights, List<Pose> path) {
        this.path = path;
        double x0 = 0, x1 = 0, y0 = 0, y1 = 0;
        for (Sight s : sights) for (int i = 0; i < s.ahead.length; i += 4) {
            double z = Math.min(TRUSTED, Math.abs(s.ahead[i])) + .3;
            Pose p = s.from.plus(new Pose(s.side[i] * z, z, 0));
            x0 = Math.min(x0, Math.min(p.x, s.from.x));
            x1 = Math.max(x1, Math.max(p.x, s.from.x));
            y0 = Math.min(y0, Math.min(p.y, s.from.y));
            y1 = Math.max(y1, Math.max(p.y, s.from.y));
        }
        fullLeft = Math.floor(x0 / CELL - 4) * CELL;
        fullBottom = Math.floor(y0 / CELL - 4) * CELL;
        fullWidth = (int) ((x1 - fullLeft) / CELL) + 5;
        fullHeight = (int) ((y1 - fullBottom) / CELL) + 5;
        float[] cells = new float[fullWidth * fullHeight], hits = new float[cells.length];
        for (Sight s : sights) enter(s, cells, hits);
        byte[] all = decide(cells, hits);
        // Only the part where something is known, and a little around it.
        int c0 = fullWidth, c1 = 0, r0 = fullHeight, r1 = 0;
        for (int i = 0; i < all.length; i++) {
            if (all[i] == 0) continue;
            c0 = Math.min(c0, i % fullWidth);
            c1 = Math.max(c1, i % fullWidth);
            r0 = Math.min(r0, i / fullWidth);
            r1 = Math.max(r1, i / fullWidth);
        }
        c0 = Math.max(0, c0 - 4);
        r0 = Math.max(0, r0 - 4);
        width = Math.max(1, Math.min(fullWidth - 1, c1 + 4) - c0 + 1);
        height = Math.max(1, Math.min(fullHeight - 1, r1 + 4) - r0 + 1);
        left = fullLeft + c0 * CELL;
        bottom = fullBottom + r0 * CELL;
        kinds = new byte[width * height];
        for (int row = 0; row < height; row++) System.arraycopy(all, (r0 + row) * fullWidth + c0, kinds, row * width, width);
    }

    private void enter(Sight s, float[] cells, float[] hits) {
        int n = s.ahead.length;
        double sin = Math.sin(s.from.heading), cos = Math.cos(s.from.heading), reach = TRUSTED * 1.55;
        int c0 = Math.max(0, (int) ((s.from.x - reach - fullLeft) / CELL));
        int c1 = Math.min(fullWidth - 1, (int) ((s.from.x + reach - fullLeft) / CELL));
        int r0 = Math.max(0, (int) ((s.from.y - reach - fullBottom) / CELL));
        int r1 = Math.min(fullHeight - 1, (int) ((s.from.y + reach - fullBottom) / CELL));
        for (int row = r0; row <= r1; row++) for (int column = c0; column <= c1; column++) {
            double dx = fullLeft + (column + .5) * CELL - s.from.x, dy = fullBottom + (row + .5) * CELL - s.from.y;
            double z = dx * sin + dy * cos, u = (dx * cos - dy * sin) / z;
            if (z < .08 || z > TRUSTED || u < s.side[0] || u > s.side[n - 1]) continue;
            int i = (int) ((u - s.side[0]) / (s.side[n - 1] - s.side[0]) * (n - 1));
            while (i > 0 && s.side[i] > u) i--;
            while (i < n - 2 && s.side[i + 1] < u) i++;
            if (u - s.side[i] > s.side[i + 1] - u) i++;
            double wall = s.ahead[i];
            if (wall == 0) continue;
            boolean end = wall > 0;
            if (!end) wall = -wall;
            double blur = Math.max(.03, s.error[i]), off = (z - wall) / blur, trust = 1 / (1 + Math.pow(blur / .1, FALL));
            double hit = end ? Math.exp(-off * off / 2) * Math.min(1, .1 / blur) : 0, pass = off < 0 ? 1 - Math.exp(-off * off / 4) : 0;
            int at = row * fullWidth + column;
            hits[at] += (float) (trust * hit);
            cells[at] = (float) Math.max(-5, Math.min(5, cells[at] + trust * (1.3 * hit - PASS * pass)));
        }
    }

    private byte[] decide(float[] cells, float[] hits) {
        byte[] out = new byte[cells.length];
        float[] smooth = smooth(hits);
        int[] across = {1, fullWidth, fullWidth + 1, fullWidth - 1}, weight = {1, 1, 2, 2};
        int reach = 7;
        boolean[] middle = new boolean[cells.length];
        for (int row = reach; row < fullHeight - reach; row++) for (int column = reach; column < fullWidth - reach; column++) {
            int at = row * fullWidth + column;
            if (cells[at] < NEED) continue;
            // The measured distances scatter, so a wall comes out thick: only the middle of it counts,
            // which is where there are more hits than on both sides of it.
            for (int d = 0; d < 4 && !middle[at]; d++) {
                int far = weight[d] == 1 ? reach : reach * 5 / 7;
                float here = smooth[at], one = 0, other = 0;
                for (int i = 1; i <= far; i++) {
                    one = Math.max(one, smooth[at - i * across[d]]);
                    other = Math.max(other, smooth[at + i * across[d]]);
                }
                middle[at] = here >= one && here >= other
                        && Math.max(smooth[at - far * across[d]], smooth[at + far * across[d]]) < here * SHARE;
            }
        }
        for (int i = 0; i < out.length; i++) {
            if (middle[i] || i > fullWidth && i < out.length - fullWidth && cells[i] > 0
                    && (middle[i - 1] || middle[i + 1] || middle[i - fullWidth] || middle[i + fullWidth])) out[i] = (byte) Kind.WALL.ordinal();
            else if (cells[i] < -.3) out[i] = (byte) Kind.FREE.ordinal();
        }
        // Where the robot has driven there is certainly nothing.
        int half = 2;
        for (Pose p : path) {
            int column = (int) ((p.x - fullLeft) / CELL), row = (int) ((p.y - fullBottom) / CELL);
            int c0 = Math.max(0, column - half), c1 = Math.min(fullWidth - 1, column + half);
            for (int r = Math.max(0, row - half); r <= Math.min(fullHeight - 1, row + half); r++) {
                for (int c = c0; c <= c1; c++) out[r * fullWidth + c] = (byte) Kind.FREE.ordinal();
            }
        }
        dropCrumbs(out);
        return out;
    }

    /** Single specks of wall are mistakes. */
    private void dropCrumbs(byte[] out) {
        byte wall = (byte) Kind.WALL.ordinal();
        boolean[] seen = new boolean[out.length];
        int[] group = new int[out.length];
        for (int i = 0; i < out.length; i++) {
            if (seen[i] || out[i] != wall) continue;
            int n = 1;
            group[0] = i;
            seen[i] = true;
            for (int k = 0; k < n; k++) {
                int row = group[k] / fullWidth, column = group[k] % fullWidth;
                for (int r = Math.max(0, row - 1); r <= Math.min(fullHeight - 1, row + 1); r++) {
                    for (int c = Math.max(0, column - 1); c <= Math.min(fullWidth - 1, column + 1); c++) {
                        int j = r * fullWidth + c;
                        if (seen[j] || out[j] != wall) continue;
                        seen[j] = true;
                        group[n++] = j;
                    }
                }
            }
            if (n < 9) for (int k = 0; k < n; k++) out[group[k]] = (byte) Kind.UNKNOWN.ordinal();
        }
    }

    /** By how much the map has to be turned, in radians, so that most walls run straight up or across. */
    public double slant() {
        int most = 0, bins = width + height;
        double best = 0;
        for (int degrees = -44; degrees <= 45; degrees++) {
            double s = Math.sin(Math.toRadians(degrees)), c = Math.cos(Math.toRadians(degrees));
            int[] x = new int[2 * bins], y = new int[2 * bins];
            for (int i = 0; i < kinds.length; i++) {
                if (kinds[i] != Kind.WALL.ordinal()) continue;
                int column = i % width, row = i / width;
                x[(int) (bins + column * c + row * s)]++;
                y[(int) (bins + row * c - column * s)]++;
            }
            int score = 0;
            for (int i = 0; i < x.length; i++) score += x[i] * x[i] + y[i] * y[i];
            if (score > most) {
                most = score;
                best = Math.toRadians(degrees);
            }
        }
        return best;
    }

    private float[] smooth(float[] in) {
        float[] out = new float[in.length];
        for (int i = 2 * fullWidth + 2; i < in.length - 2 * fullWidth - 2; i++) {
            float sum = 0;
            for (int r = -2; r <= 2; r++) for (int c = -2; c <= 2; c++) sum += in[i + r * fullWidth + c] * (3 - Math.abs(r)) * (3 - Math.abs(c));
            out[i] = sum / 81;
        }
        return out;
    }

    /** @param row counted from the bottom */
    public Kind at(int column, int row) {
        return column < 0 || row < 0 || column >= width || row >= height ? Kind.UNKNOWN : KINDS[kinds[row * width + column]];
    }

    /** Free floor seen so far, in square metres. */
    public double area() {
        int n = 0;
        for (byte k : kinds) if (k == Kind.FREE.ordinal()) n++;
        return n * CELL * CELL;
    }
}
