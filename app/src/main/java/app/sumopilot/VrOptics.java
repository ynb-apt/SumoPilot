package app.sumopilot;

/**
 * Where the camera picture has to be on the phone's screen for each eye of a headset the phone slides into.
 * Its lenses stretch the edges of what they show, so the picture is squeezed there by the same amount.
 * Lengths are in millimetres on the screen.
 */
final class VrOptics {
    static final int COLUMNS = 24, ROWS = 18;
    static final int CURVES = 3;
    static final float MIN_EYES = 50, MAX_EYES = 76, MIN_SIZE = 0.6f, MAX_SIZE = 1.6f;

    /** From the lens to the screen in common headsets. */
    private static final float LENS = 40;
    // How much a lens stretches: none, light, strong (the last as in Google's Cardboard viewer).
    private static final float[] K1 = {0, 0.17f, 0.34f}, K2 = {0, 0.27f, 0.55f};

    private VrOptics() {}

    /** Half the width of a picture of normal size: up to the middle of the screen or its outer edge. */
    static float halfWidth(float screenWidth, float eyes, float size) {
        return Math.max(1, Math.min(eyes / 2, (screenWidth - eyes) / 2)) * size;
    }

    /**
     * @param pixels per millimetre
     * @return x and y of every grid point, row by row, from the middle of the picture; its left and right
     *         edges stay at half the width whatever the curve is
     */
    static float[] mesh(float halfWidth, float aspect, int curve, float pixels) {
        float[] points = new float[(COLUMNS + 1) * (ROWS + 1) * 2];
        float edge = stretch(halfWidth / LENS, curve);
        int i = 0;
        for (int row = 0; row <= ROWS; row++) {
            float y = (2f * row / ROWS - 1) * edge / aspect;
            for (int column = 0; column <= COLUMNS; column++) {
                float x = (2f * column / COLUMNS - 1) * edge;
                float seen = (float) Math.hypot(x, y);
                float scale = seen == 0 ? 0 : squeeze(seen, curve) / seen * LENS * pixels;
                points[i++] = x * scale;
                points[i++] = y * scale;
            }
        }
        return points;
    }

    /** What the eye sees of a point this far from the middle of the lens. */
    static float stretch(float r, int curve) {
        return r * (1 + K1[curve] * r * r + K2[curve] * r * r * r * r);
    }

    /** The reverse of {@link #stretch}. */
    static float squeeze(float seen, int curve) {
        float r = seen;
        for (int i = 0; i < 25; i++) {
            float slope = 1 + 3 * K1[curve] * r * r + 5 * K2[curve] * r * r * r * r;
            r -= (stretch(r, curve) - seen) / slope;
        }
        return r;
    }
}
