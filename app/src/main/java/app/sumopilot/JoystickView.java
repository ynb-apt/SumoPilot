package app.sumopilot;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

import java.util.List;

/** Round thumb stick that springs back to the centre when released. */
public final class JoystickView extends View {
    /** x: -1 left .. 1 right, y: -1 back .. 1 forward */
    public interface OnMove { void onMove(float x, float y); }

    private static final float DEAD_ZONE = 0.12f;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private OnMove listener;
    private float x, y;

    public JoystickView(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    void setOnMove(OnMove listener) { this.listener = listener; }

    void release() { set(0, 0); }

    /** Shows a position that comes from somewhere else, such as a gamepad. */
    void push(float x, float y) { set(x, y); }

    private float travel() { return Math.min(getWidth(), getHeight()) * 0.32f; }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        // Keeps the system's back gesture from firing while steering at the screen edge.
        setSystemGestureExclusionRects(List.of(new Rect(0, 0, r - l, b - t)));
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_MOVE:
                float dx = (e.getX() - getWidth() / 2f) / travel();
                float dy = (getHeight() / 2f - e.getY()) / travel();
                float length = (float) Math.hypot(dx, dy);
                if (length > 1) {
                    dx /= length;
                    dy /= length;
                }
                set(dx, dy);
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                release();
                return true;
            default:
                return true;
        }
    }

    private void set(float nx, float ny) {
        x = nx;
        y = ny;
        invalidate();
        if (listener != null) listener.onMove(shape(x), shape(y));
    }

    /** Dead zone, then finer control near the centre. */
    private static float shape(float v) {
        float a = Math.abs(v);
        if (a < DEAD_ZONE) return 0;
        a = (a - DEAD_ZONE) / (1 - DEAD_ZONE);
        return Math.signum(v) * (0.4f * a + 0.6f * a * a);
    }

    @Override protected void onDraw(Canvas c) {
        float cx = getWidth() / 2f, cy = getHeight() / 2f;
        float outer = Math.min(cx, cy) - 2 * getResources().getDisplayMetrics().density;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(getContext().getColor(R.color.panel));
        c.drawCircle(cx, cy, outer, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(getResources().getDisplayMetrics().density * 2);
        paint.setColor(getContext().getColor(R.color.line));
        c.drawCircle(cx, cy, outer, paint);
        c.drawLine(cx, cy - outer * .9f, cx, cy - outer * .75f, paint);
        c.drawLine(cx, cy + outer * .9f, cx, cy + outer * .75f, paint);
        c.drawLine(cx - outer * .9f, cy, cx - outer * .75f, cy, paint);
        c.drawLine(cx + outer * .9f, cy, cx + outer * .75f, cy, paint);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(getContext().getColor(x == 0 && y == 0 ? R.color.shell : R.color.circuit));
        c.drawCircle(cx + x * travel(), cy - y * travel(), outer * 0.34f, paint);
    }
}
