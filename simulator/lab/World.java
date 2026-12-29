package app.sumopilot.robot;

import java.awt.image.BufferedImage;
import java.util.*;

/**
 * A made-up flat with several rooms and a robot in it, seen through a camera like the real one: it looks up by 3.75 degrees,
 * smears while turning, is noisy and does not have much light. Metres; x to the right, y up, heading 0 is up, clockwise.
 */
public final class World {
    static final double TILT = Math.toRadians(3.75), HEIGHT = .11, HALF = Math.tan(Math.toRadians(49.8)), LENS = -.051;
    static final int W = 320, H = 240;

    record Box(double x0, double y0, double z0, double x1, double y1, double z1, int stuff, int color) {}

    final List<Box> boxes = new ArrayList<>();
    final List<double[]> lamps = new ArrayList<>();
    final double width, depth;
    double startX, startY, startHeading;
    private final Random random;
    private final int seed;
    // the real robot is not known exactly, so these are varied
    double fastest = 2, turning = 5, delay = .12, light = 1;
    // state of the robot
    double x, y, heading, v, w, nod, way;
    int touches;
    String touched = "";
    private double lastX, lastY, lastHeading, sinceTouch = 9;
    private final ArrayDeque<double[]> underway = new ArrayDeque<>();
    private double time, speed, turn;

    public World(int seed) {
        this.seed = seed;
        random = new Random(seed * 977L + 5);
        width = 8.4 + random.nextInt(3) * .4;
        depth = 6.4 + random.nextInt(3) * .4;
        double wx = 4 + random.nextInt(4) * .3, wy = 3 + random.nextInt(3) * .3;
        int paint = 0xE8E2CC;
        wall(0, 0, width, .1, paint);
        wall(0, depth - .1, width, depth, paint);
        wall(0, 0, .1, depth, paint);
        wall(width - .1, 0, width, depth, paint);
        // four rooms, joined by three or four doors
        double[] doors = {.6 + random.nextDouble() * (wy - 1.8), wy + .5 + random.nextDouble() * (depth - wy - 1.7),
                .6 + random.nextDouble() * (wx - 1.8), wx + .5 + random.nextDouble() * (width - wx - 1.7)};
        int closed = random.nextInt(5);
        upright(wx, 0, wy, closed == 0 ? -1 : doors[0], paint);
        upright(wx, wy, depth, closed == 1 ? -1 : doors[1], paint);
        across(wy, 0, wx, closed == 2 ? -1 : doors[2], paint);
        across(wy, wx, width, closed == 3 ? -1 : doors[3], paint);
        double[][] rooms = {{.1, .1, wx - .05, wy - .05}, {wx + .05, .1, width - .1, wy - .05}, {.1, wy + .05, wx - .05, depth - .1}, {wx + .05, wy + .05, width - .1, depth - .1}};
        double[][] free = new double[4][];
        for (int i = 0; i < 4; i++) free[i] = new double[] {i % 2 == 0 ? wx : wx, 0};
        List<double[]> keep = new ArrayList<>(); // in front of the doors
        keep.add(new double[] {wx, doors[0] + .4});
        keep.add(new double[] {wx, doors[1] + .4});
        keep.add(new double[] {doors[2] + .4, wy});
        keep.add(new double[] {doors[3] + .4, wy});
        for (double[] r : rooms) {
            lamps.add(new double[] {(r[0] + r[2]) / 2 + random.nextGaussian() * .4, (r[1] + r[3]) / 2 + random.nextGaussian() * .4, 2.2});
            int pieces = 3 + random.nextInt(3);
            for (int k = 0, tries = 0; k < pieces && tries < 60; tries++) {
                double a = .4 + random.nextDouble() * 1.2, b = .35 + random.nextDouble() * .5, h = .4 + random.nextDouble() * 1.5;
                boolean up = random.nextBoolean();
                double sx = up ? b : a, sy = up ? a : b;
                double px = r[0] + random.nextDouble() * (r[2] - r[0] - sx), py = r[1] + random.nextDouble() * (r[3] - r[1] - sy);
                if (up) px = random.nextBoolean() ? r[0] : r[2] - sx;
                else py = random.nextBoolean() ? r[1] : r[3] - sy;
                if (blocks(px, py, px + sx, py + sy, keep, .75)) continue;
                boxes.add(new Box(px, py, 0, px + sx, py + sy, h, 2 + random.nextInt(4), color()));
                k++;
            }
            // a table and a chair, only legs near the floor
            for (int k = 0; k < 2; k++) {
                double s = k == 0 ? .8 : .4, t = k == 0 ? .55 : .4, px = r[0] + .5 + random.nextDouble() * Math.max(.1, r[2] - r[0] - 1 - s), py = r[1] + .5 + random.nextDouble() * Math.max(.1, r[3] - r[1] - 1 - t);
                if (blocks(px, py, px + s, py + t, keep, .6)) continue;
                double l = k == 0 ? .06 : .035, z = k == 0 ? .7 : .43;
                int c = color();
                for (int q = 0; q < 4; q++) {
                    double lx = q % 2 == 0 ? px : px + s - l, ly = q / 2 == 0 ? py : py + t - l;
                    boxes.add(new Box(lx, ly, 0, lx + l, ly + l, z, 1, c));
                }
                boxes.add(new Box(px, py, z, px + s, py + t, z + .04, 1, c));
            }
            // small things on the floor
            for (int k = 0; k < 2; k++) {
                double s = .12 + random.nextDouble() * .2, px = r[0] + .4 + random.nextDouble() * (r[2] - r[0] - 1), py = r[1] + .4 + random.nextDouble() * (r[3] - r[1] - 1);
                if (blocks(px, py, px + s, py + s, keep, .5)) continue;
                boxes.add(new Box(px, py, 0, px + s, py + s, .08 + random.nextDouble() * .25, 5, color()));
            }
            // pictures, lights and so on at the walls
            for (int k = 0; k < 5; k++) {
                double s = .3 + random.nextDouble() * .6, z = .3 + random.nextDouble() * 1.1, h = .3 + random.nextDouble() * .6;
                boolean side = random.nextBoolean(), low = random.nextBoolean();
                if (side) {
                    double py = r[1] + random.nextDouble() * (r[3] - r[1] - s), px = low ? r[0] : r[2] - .01;
                    if (!blocks(px, py, px + .01, py + s, keep, .5)) boxes.add(new Box(px, py, z, px + .01, py + s, z + h, 6, random.nextInt()));
                } else {
                    double px = r[0] + random.nextDouble() * (r[2] - r[0] - s), py = low ? r[1] : r[3] - .01;
                    if (!blocks(px, py, px + s, py + .01, keep, .5)) boxes.add(new Box(px, py, z, px + s, py + .01, z + h, 6, random.nextInt()));
                }
            }
        }
        for (int i = 0; i < 4000; i++) {
            startX = .5 + random.nextDouble() * (width - 1);
            startY = .5 + random.nextDouble() * (depth - 1);
            startHeading = random.nextDouble() * 6.28;
            if (gap(startX, startY) > .45) break;
        }
        x = lastX = startX;
        y = lastY = startY;
        heading = lastHeading = startHeading;
    }

    private int color() { return java.awt.Color.HSBtoRGB(random.nextFloat(), .15f + random.nextFloat() * .55f, .3f + random.nextFloat() * .6f) & 0xffffff; }

    private static boolean blocks(double x0, double y0, double x1, double y1, List<double[]> keep, double reach) {
        for (double[] k : keep) if (Math.hypot(k[0] - Math.max(x0, Math.min(x1, k[0])), k[1] - Math.max(y0, Math.min(y1, k[1]))) < reach) return true;
        return false;
    }

    private void wall(double x0, double y0, double x1, double y1, int c) { if (x1 > x0 && y1 > y0) boxes.add(new Box(x0, y0, 0, x1, y1, 2.4, 0, c)); }

    private void upright(double x, double y0, double y1, double door, int c) {
        if (door < 0) wall(x - .05, y0, x + .05, y1, c);
        else {
            wall(x - .05, y0, x + .05, door, c);
            wall(x - .05, door + .85, x + .05, y1, c);
            boxes.add(new Box(x - .05, door, 2, x + .05, door + .85, 2.4, 0, c));
        }
    }

    private void across(double y, double x0, double x1, double door, int c) {
        if (door < 0) wall(x0, y - .05, x1, y + .05, c);
        else {
            wall(x0, y - .05, door, y + .05, c);
            wall(door + .85, y - .05, x1, y + .05, c);
            boxes.add(new Box(door, y - .05, 2, door + .85, y + .05, 2.4, 0, c));
        }
    }

    boolean wallBetween(double x0, double y0, double x1, double y1) {
        for (double t = 0; t <= 1; t += .1) if (gap(x0 + (x1 - x0) * t, y0 + (y1 - y0) * t) < .02) return true;
        return false;
    }

    /** From a point to the nearest thing that a robot 11 cm high would touch. */
    double gap(double px, double py) {
        double g = 9;
        for (Box b : boxes) if (b.z0 < .11) g = Math.min(g, Math.hypot(px - Math.max(b.x0, Math.min(b.x1, px)), py - Math.max(b.y0, Math.min(b.y1, py))));
        return g;
    }

    /** The robot is 19 cm wide with its wheels and these are 11 cm across; the camera is between them at the front. */
    private Box hit(double px, double py, double h) {
        double s = Math.sin(h), c = Math.cos(h);
        for (Box b : boxes) {
            if (b.z0 > .11) continue;
            for (int i = 0; i <= 8; i++) for (int j = -1; j <= 1; j++) {
                double r = (i / 4.0 - 1) * .095, f = j * .055, qx = px + r * c + f * s, qy = py - r * s + f * c;
                if (qx > b.x0 && qx < b.x1 && qy > b.y0 && qy < b.y1) return b;
            }
            if (b.x1 - b.x0 < .1) { // thin legs may be between these points
                double dx = (b.x0 + b.x1) / 2 - px, dy = (b.y0 + b.y1) / 2 - py;
                if (Math.abs(dx * c - dy * s) < .095 + .01 && Math.abs(dx * s + dy * c) < .055 + .01) return b;
            }
        }
        return null;
    }

    void drive(double seconds, int speed, int turn) {
        underway.add(new double[] {time + delay, speed, turn});
        for (double t = 0; t < seconds - 1e-9; t += .01) {
            time += .01;
            while (!underway.isEmpty() && underway.peek()[0] <= time) {
                double[] c = underway.poll();
                this.speed = c[1];
                this.turn = c[2];
            }
            // small commands do less than their share, as with any motor
            double want = Math.signum(this.speed) * Math.max(0, Math.abs(this.speed) - 3) / 97 * fastest;
            double before = v;
            v += (want - v) * .065;
            w += (this.turn / 100 * turning - w) * .09;
            nod += (-(v - before) * .5 + random.nextGaussian() * .0012 * Math.min(1, Math.abs(v) * 3) - nod * .12);
            double nx = x + Math.sin(heading) * v * .01, ny = y + Math.cos(heading) * v * .01, nh = heading + w * .01;
            sinceTouch += .01;
            Box b = hit(nx, ny, nh);
            if (b == null) {
                way += Math.abs(v) * .01;
                x = nx;
                y = ny;
                heading = nh;
            } else {
                if (sinceTouch > 1) {
                    touches++;
                    touched += String.format(Locale.US, " %.0fs:%s%s", time, b.stuff == 0 ? "wall" : b.x1 - b.x0 < .1 ? "leg" : b.z1 < .35 ? "small" : "furniture", String.format(Locale.US, "(%.1f)", v));
                }
                sinceTouch = 0;
                v *= .5;
                if (hit(x, y, nh) == null) heading = nh;
                else w *= .5;
            }
        }
    }

    // ---- camera ----

    /** What the camera sees now; it was open since the picture before. */
    BufferedImage picture(double open) {
        double turned = heading - lastHeading, pixels = Math.abs(turned) * open * 135 * 2;
        int parts = (int) Math.max(2, Math.min(14, pixels / 2.5));
        float[] sum = new float[W * H * 3];
        for (int i = 0; i < parts; i++) {
            double back = open * (1 - (i + .5) / parts);
            render(x + (lastX - x) * back, y + (lastY - y) * back, heading - turned * back, nod, i, sum);
        }
        double mean = 0;
        for (float f : sum) mean += f / sum.length / parts;
        double gain = Math.min(2.6, 85 * light / Math.max(8, mean)) / parts;
        BufferedImage out = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);
        int[] rgb = new int[W * H];
        for (int i = 0; i < rgb.length; i++) {
            int c = 0;
            for (int k = 0; k < 3; k++) {
                double f = sum[3 * i + k] * gain * (k == 2 ? .75 : k == 1 ? 1.03 : 1) + random.nextGaussian() * 4;
                c = c << 8 | (int) Math.max(0, Math.min(255, f));
            }
            rgb[i] = c;
        }
        out.setRGB(0, 0, W, H, rgb, 0, W);
        return out;
    }

    /** The next picture begins. */
    void next() {
        lastX = x;
        lastY = y;
        lastHeading = heading;
    }

    private void render(double ax, double ay, double h, double nod, int part, float[] sum) {
        double s = Math.sin(h), c = Math.cos(h), cx = ax + s * .05, cy = ay + c * .05, focal = W / 2.0 / HALF;
        double ts = Math.sin(TILT + nod), tc = Math.cos(TILT + nod);
        int bins = 180;
        Box[][] near = new Box[bins][];
        for (int b = 0; b < bins; b++) {
            List<Box> l = new ArrayList<>();
            double a0 = (b / (double) bins * 2 - 1) * 1.0, a1 = ((b + 1) / (double) bins * 2 - 1) * 1.0;
            for (Box q : boxes) if (within(q, cx, cy, h + a0 - .01, h + a1 + .01)) l.add(q);
            near[b] = l.toArray(new Box[0]);
        }
        java.util.stream.IntStream.range(0, 3).parallel().forEach(third -> { for (int py = third * H / 3; py < (third + 1) * H / 3; py++) for (int px = 0; px < W; px++) {
            double u = (px + ((part * 7 + 3) % 10) / 10.0 - W / 2.0) / focal, q = (py + ((part * 3 + 5) % 10) / 10.0 - H / 2.0) / focal, r2 = u * u + q * q, k = 1;
            for (int i = 0; i < 3; i++) k = 1 / (1 + LENS * r2 * k * k);
            u *= k;
            q *= k;
            double f = tc + q * ts, dz = ts - q * tc; // ahead and up
            double dx = u * c + f * s, dy = -u * s + f * c, best = 1e9;
            Box box = null;
            int axis = 0;
            for (Box b : near[(int) Math.max(0, Math.min(bins - 1, (Math.atan2(u, f) / 1.0 + 1) / 2 * bins))]) {
                double tx0 = (b.x0 - cx) / dx, tx1 = (b.x1 - cx) / dx, ty0 = (b.y0 - cy) / dy, ty1 = (b.y1 - cy) / dy, tz0 = (b.z0 - HEIGHT) / dz, tz1 = (b.z1 - HEIGHT) / dz;
                double ex = Math.min(tx0, tx1), ey = Math.min(ty0, ty1), ez = Math.min(tz0, tz1);
                double in = Math.max(ex, Math.max(ey, ez)), end = Math.min(Math.max(tx0, tx1), Math.min(Math.max(ty0, ty1), Math.max(tz0, tz1)));
                if (in < end && in > 0 && in < best) {
                    best = in;
                    box = b;
                    axis = in == ex ? 0 : in == ey ? 1 : 2;
                }
            }
            double floor = dz < 0 ? -HEIGHT / dz : (2.4 - HEIGHT) / dz;
            if (floor < best) {
                best = floor;
                box = null;
                axis = 2;
            }
            double wx = cx + dx * best, wy = cy + dy * best, wz = HEIGHT + dz * best;
            int color = box == null ? wz > 1 ? 0xE0E0DC : floor(wx, wy) : stuff(box, axis, wx, wy, wz);
            double bright = .28;
            for (double[] l : lamps) {
                double lx = l[0] - wx, ly = l[1] - wy, lz = l[2] - wz, d2 = lx * lx + ly * ly + lz * lz;
                double facing = axis == 0 ? -Math.signum(dx) * lx : axis == 1 ? -Math.signum(dy) * ly : -Math.signum(dz) * lz;
                if (facing > 0 && d2 < 16) bright += facing / Math.sqrt(d2) * 1.5 / (1 + d2) * (1 - d2 / 16);
            }
            if (box != null && wz < .15) bright *= .8 + wz * 1.3; // darker down in the corner
            int i = 3 * (py * W + px);
            sum[i] += (float) ((color >> 16 & 255) * bright);
            sum[i + 1] += (float) ((color >> 8 & 255) * bright);
            sum[i + 2] += (float) ((color & 255) * bright);
        } });
    }

    /** The true distances ahead, metres, for each point of a small picture; negative for the floor and the ceiling. */
    float[] distances(int w, int h) {
        float[] out = new float[w * h];
        double s = Math.sin(heading), c = Math.cos(heading), cx = x + s * .05, cy = y + c * .05, focal = w / 2.0 / HALF, ts = Math.sin(TILT + nod), tc = Math.cos(TILT + nod);
        for (int i = 0; i < out.length; i++) {
            double u = (i % w + .5 - w / 2.0) / focal, q = ((i / w + .5) / h - .5) * 1.5 * HALF, r2 = u * u + q * q, k = 1;
            for (int n = 0; n < 3; n++) k = 1 / (1 + LENS * r2 * k * k);
            u *= k;
            q *= k;
            double f = tc + q * ts, dz = ts - q * tc, dx = u * c + f * s, dy = -u * s + f * c, best = dz < 0 ? -HEIGHT / dz : (2.4 - HEIGHT) / dz;
            boolean upright = false;
            for (Box b : boxes) {
                double tx0 = (b.x0 - cx) / dx, tx1 = (b.x1 - cx) / dx, ty0 = (b.y0 - cy) / dy, ty1 = (b.y1 - cy) / dy, tz0 = (b.z0 - HEIGHT) / dz, tz1 = (b.z1 - HEIGHT) / dz;
                double in = Math.max(Math.min(tx0, tx1), Math.max(Math.min(ty0, ty1), Math.min(tz0, tz1))), end = Math.min(Math.max(tx0, tx1), Math.min(Math.max(ty0, ty1), Math.max(tz0, tz1)));
                if (in < end && in > 0 && in < best) {
                    best = in;
                    upright = true;
                }
            }
            out[i] = (float) (upright ? best * f : -best * f);
        }
        return out;
    }

    /** How far ahead the first thing is that stands on the floor, from a camera there looking so far to the side. */
    double ahead(double cx, double cy, double h, double side) {
        double s = Math.sin(h), c = Math.cos(h), dx = side * c + s, dy = -side * s + c, best = 20;
        for (Box b : boxes) {
            if (b.z0 > .11) continue;
            double x0 = (b.x0 - cx) / dx, x1 = (b.x1 - cx) / dx, y0 = (b.y0 - cy) / dy, y1 = (b.y1 - cy) / dy;
            double in = Math.max(Math.min(x0, x1), Math.min(y0, y1)), out = Math.min(Math.max(x0, x1), Math.max(y0, y1));
            if (in < out && in > 0) best = Math.min(best, in);
        }
        return best;
    }

    private static boolean within(Box b, double cx, double cy, double a0, double a1) {
        // any corner between the two directions, or the box covers both
        double lx = Math.sin(a0), ly = Math.cos(a0), rx = Math.sin(a1), ry = Math.cos(a1);
        boolean left = true, right = true, behind = true;
        for (int i = 0; i < 4; i++) {
            double dx = (i % 2 == 0 ? b.x0 : b.x1) - cx, dy = (i < 2 ? b.y0 : b.y1) - cy;
            left &= dx * ly - dy * lx < 0;
            right &= dx * ry - dy * rx > 0;
            behind &= dx * (lx + rx) + dy * (ly + ry) < 0;
        }
        return !left && !right && !behind;
    }

    private double noise(double a, double b, int salt) {
        int i = (int) Math.floor(a), j = (int) Math.floor(b);
        double u = a - i, v = b - j;
        return (hash(i, j, salt) * (1 - u) + hash(i + 1, j, salt) * u) * (1 - v) + (hash(i, j + 1, salt) * (1 - u) + hash(i + 1, j + 1, salt) * u) * v;
    }

    private double hash(int a, int b, int c) {
        int h = a * 73856093 ^ b * 19349663 ^ c * 83492791 ^ seed * 2654435;
        h = (h ^ h >>> 13) * 1274126177;
        return ((h ^ h >>> 16) & 0xffff) / 65535.0;
    }

    private static int shade(int c, double f) {
        return (int) Math.min(255, (c >> 16 & 255) * f) << 16 | (int) Math.min(255, (c >> 8 & 255) * f) << 8 | (int) Math.min(255, (c & 255) * f);
    }

    private int floor(double x, double y) {
        double f = .85 + .3 * noise(x * 9, y * 9, 1) * .6 + .12 * noise(x * 60, y * 60, 2);
        if (seed % 2 == 0) { // tiles
            double a = x * .8 + y * .6, b = y * .8 - x * .6, u = a / .33 - Math.floor(a / .33), v = b / .33 - Math.floor(b / .33);
            if (u < .025 || v < .025) return 0x4A4436;
            return shade(0xB8926A, f * (.92 + .16 * hash((int) Math.floor(a / .33), (int) Math.floor(b / .33), 3)));
        }
        int plank = (int) Math.floor(x / .14);
        double along = y / 1.1 + hash(plank, 0, 4);
        if (x / .14 - plank < .03 || along - Math.floor(along) < .004) return 0x5A3C22;
        return shade(0xB47C4C, (.8 + .3 * hash(plank, (int) Math.floor(along), 5)) * (.86 + .28 * noise(x * 90, y * 4, 6)));
    }

    private int stuff(Box b, int axis, double x, double y, double z) {
        double u = axis == 0 ? y : x, v = axis == 2 ? y : z;
        int salt = (int) (b.x0 * 100) * 31 + (int) (b.y0 * 100);
        switch (b.stuff) {
            case 0:
                if (z < .07) return u * 3 - Math.floor(u * 3) < .02 ? 0x5C4630 : 0xA07C58; // skirting
                return shade(b.color, .9 + .1 * noise(u * 2, v * 2, 7) + .05 * noise(u * 40, v * 40, 8));
            case 1: return shade(b.color, .85 + .3 * noise(u * 30, v * 8, salt));
            case 2: { // shelf with books
                int row = (int) Math.floor(v / .3);
                if (v / .3 - row < .08) return shade(b.color, .7);
                int book = (int) Math.floor(u / .045);
                if (v / .3 - row > .55 + .4 * hash(book, row, salt)) return 0x282420;
                return java.awt.Color.HSBtoRGB((float) hash(book, row, salt + 1), .5f, (float) (.3 + .6 * hash(book, row, salt + 2))) & 0xffffff;
            }
            case 3: { // chest of drawers
                double e = v / .22 - Math.floor(v / .22), g = Math.abs(u - (axis == 0 ? b.y0 + b.y1 : b.x0 + b.x1) / 2);
                if (e < .05) return shade(b.color, .45);
                if (g < .06 && e > .45 && e < .6) return 0x30302C;
                return shade(b.color, .9 + .15 * noise(u * 25, v * 6, salt));
            }
            case 4: return shade(b.color, .6 + .7 * noise(u * 7, v * 7, salt) * noise(u * 23, v * 23, salt + 1) + .2); // fabric
            case 5: return shade(b.color, hash((int) (u * 18), (int) (v * 18), salt) > .7 ? 1.3 : .85);
            default: { // picture
                int m = (int) (u * 14), n = (int) (v * 14);
                if (hash(m / 2, n / 2, b.color) > .55) return java.awt.Color.HSBtoRGB((float) hash(m / 3, n / 2, b.color + 1), .6f, (float) (.25 + .7 * hash(m, n, b.color + 2))) & 0xffffff;
                return shade(0xC8C8C0, .5 + .5 * hash(m / 3, n / 3, b.color + 3));
            }
        }
    }

    /** From above: 100 points for a metre. */
    BufferedImage plan() {
        BufferedImage out = new BufferedImage((int) (width * 100), (int) (depth * 100), BufferedImage.TYPE_INT_RGB);
        var g = out.createGraphics();
        g.setColor(java.awt.Color.WHITE);
        g.fillRect(0, 0, 2000, 2000);
        for (Box b : boxes) if (b.z0 < .11) {
            g.setColor(new java.awt.Color(b.stuff == 0 ? 0x303030 : 0x909090));
            g.fillRect((int) (b.x0 * 100), (int) ((depth - b.y1) * 100), (int) Math.max(2, (b.x1 - b.x0) * 100), (int) Math.max(2, (b.y1 - b.y0) * 100));
        }
        return out;
    }
}
