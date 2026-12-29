"""Height of the real horizon from two tile joints at right angles: args are picture x1 y1 x2 y2 (first joint) x1 y1 x2 y2 (second)."""
import sys, math, numpy as np
from PIL import Image
F, K = 320 / math.tan(math.radians(49.8)), -.051
def joint(im, x1, y1, x2, y2):
    n = np.array([y1 - y2, x2 - x1], float); n /= np.hypot(*n); P = []
    for t in np.linspace(.03, .97, 60):
        c = np.array([x1 + t * (x2 - x1), y1 + t * (y2 - y1)]); best = None
        prof = []
        for d in np.arange(-14, 14.5, .5):
            x, y = c + n * d; xi, yi = int(x), int(y)
            if not (2 <= xi < 637 and 2 <= yi < 477): prof.append(999); continue
            prof.append(im[yi - 1:yi + 2, xi - 1:xi + 2].mean())
        prof = np.array(prof); i = prof.argmin()
        if 0 < i < len(prof) - 1 and prof[i] < np.median(prof) - 6: P.append(c + n * (-14 + .5 * i))
    P = (np.array(P) - [320, 240]) / F; r2 = (P ** 2).sum(1); k = 1 + 0 * r2
    for _ in range(4): k = 1 / (1 + K * r2 * k * k)
    P = P * k[:, None]; best = None
    for i in range(len(P)):
        for j in range(i + 5, len(P)):
            v = P[j] - P[i]; m = np.array([-v[1], v[0]]) / np.hypot(*v); e = abs((P - P[i]) @ m); ok = e < .006
            if best is None or ok.sum() > best.sum(): best = ok
    Q = P[best]; a, b = np.polyfit(Q[:, 0], Q[:, 1], 1); print("   joint: %d of %d points, slope %.3f" % (len(Q), len(P), a)); return a, b
im = np.asarray(Image.open(sys.argv[1]).convert("L"), float); v = list(map(float, sys.argv[2:10]))
(a, b), (c, d) = joint(im, *v[:4]), joint(im, *v[4:])
best = min(np.arange(-.15, .25, .0005), key=lambda h: abs((h - b) / a * (h - d) / c + 1 + h * h))
print("horizon at %.3f of the height, camera looks up %.1f degrees" % (.5 + best * F / 480, math.degrees(math.atan(best))))
