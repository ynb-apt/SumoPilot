package app.sumopilot;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.AttributeSet;
import android.util.DisplayMetrics;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/** Shows the newest camera picture, scaled to fill the screen or once for each eye of a VR headset. */
public final class VideoView extends View {
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final RectF target = new RectF();
    private final AtomicReference<byte[]> pending = new AtomicReference<>();
    private final Handler decoder;
    private Bitmap picture;
    private Runnable onFirstPicture;

    // VR
    private static final int NOTICE_MS = 3500;
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Runnable noticeOver = () -> showNotice(null);
    private final GestureDetector doubleTap;
    private Runnable onLeaveVr;
    private String readout = "", notice;
    private float eyes = 63, size = 1;
    private int curve = 1;
    private float[] mesh; // null: has to be worked out again
    private float meshAspect;

    // Only touched on the decoder thread.
    private VideoRecorder recorder;
    private Consumer<Boolean> onRecorded;

    public VideoView(Context context, AttributeSet attrs) {
        super(context, attrs);
        HandlerThread thread = new HandlerThread("video-decoder");
        thread.start();
        decoder = new Handler(thread.getLooper());
        text.setTextAlign(Paint.Align.CENTER);
        // A single tap happens all the time while the phone slides into the headset.
        doubleTap = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }
            @Override public boolean onDoubleTap(MotionEvent e) {
                if (onLeaveVr != null) onLeaveVr.run();
                return true;
            }
        });
    }

    /** Called from any thread. Pictures arriving faster than they can be decoded are skipped. */
    void show(byte[] jpeg) {
        if (pending.getAndSet(jpeg) == null) decoder.post(this::decode);
    }

    private void decode() {
        byte[] jpeg = pending.getAndSet(null);
        if (jpeg == null) return;
        Bitmap decoded = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
        if (decoded == null) return;
        if (recorder != null) {
            try {
                recorder.add(decoded);
            } catch (IOException | RuntimeException e) { // full storage or no working encoder
                finishRecording(false);
            }
        }
        post(() -> {
            if (picture == null && onFirstPicture != null) onFirstPicture.run();
            picture = decoded;
            invalidate();
        });
    }

    void reset(Runnable onFirstPicture) {
        this.onFirstPicture = onFirstPicture;
        picture = null;
        invalidate();
    }

    /** @param onEnd called on the UI thread when the recording ended: true if it was saved */
    void startRecording(Consumer<Boolean> onEnd) {
        decoder.post(() -> {
            if (recorder != null) return;
            recorder = new VideoRecorder(getContext().getApplicationContext());
            onRecorded = onEnd;
        });
    }

    void stopRecording() { decoder.post(() -> finishRecording(true)); }

    private void finishRecording(boolean wanted) {
        if (recorder == null) return;
        boolean saved = recorder.finish() && wanted;
        recorder = null;
        Consumer<Boolean> end = onRecorded;
        post(() -> end.accept(saved));
    }

    Bitmap picture() { return picture; }

    void shutdown() { decoder.getLooper().quitSafely(); }

    // ---- VR: the same picture for both eyes ----

    /** @param onLeave called when the screen is tapped twice; null shows the normal picture again */
    void setVr(Runnable onLeave) {
        onLeaveVr = onLeave;
        showNotice(null);
    }

    /**
     * @param eyes distance between the middles of the two pictures, in millimetres
     * @param size 1 for the largest picture that is not cut off
     * @param curve how much the headset's lenses stretch, 0 to {@link VrOptics#CURVES} - 1
     */
    void setOptics(float eyes, float size, int curve) {
        this.eyes = eyes;
        this.size = size;
        this.curve = curve;
        mesh = null;
        invalidate();
    }

    /** Always visible in VR. */
    void setReadout(String readout) {
        this.readout = readout;
        if (onLeaveVr != null) invalidate();
    }

    /** Shown for a moment in VR, where only one eye would see a normal message. */
    void showNotice(String notice) {
        this.notice = notice;
        removeCallbacks(noticeOver);
        if (notice != null) postDelayed(noticeOver, NOTICE_MS);
        invalidate();
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) { mesh = null; }

    @Override public boolean onTouchEvent(MotionEvent e) {
        return onLeaveVr != null && doubleTap.onTouchEvent(e);
    }

    private void drawVr(Canvas canvas) {
        DisplayMetrics screen = getResources().getDisplayMetrics();
        float mm = screen.xdpi / 25.4f; // the pads on the controller make up for phones that report it wrongly
        float half = VrOptics.halfWidth(getWidth() / mm, eyes, size);
        float aspect = picture == null ? 4f / 3 : (float) picture.getWidth() / picture.getHeight();
        if (mesh == null || meshAspect != aspect) {
            mesh = VrOptics.mesh(half, aspect, curve, mm);
            meshAspect = aspect;
        }
        for (int side = -1; side <= 1; side += 2) {
            canvas.save();
            if (side < 0) canvas.clipRect(0, 0, getWidth() / 2, getHeight());
            else canvas.clipRect(getWidth() / 2, 0, getWidth(), getHeight());
            canvas.translate(getWidth() / 2f + side * eyes / 2 * mm, getHeight() / 2f);
            if (picture != null)
                canvas.drawBitmapMesh(picture, VrOptics.COLUMNS, VrOptics.ROWS, mesh, 0, null, 0, paint);
            text.setTextSize(half * mm * 0.085f);
            // Close to the middle: towards the edge the lenses blur everything.
            float below = Math.min(half * mm / aspect * 0.72f, getHeight() * 0.42f);
            write(canvas, readout, below, R.color.shell);
            write(canvas, notice != null ? notice : picture == null ? getContext().getString(R.string.no_video) : "",
                    0, R.color.circuit);
            canvas.restore();
        }
    }

    /** Lines around the given height, on a dark ground. */
    private void write(Canvas canvas, String lines, float y, int color) {
        if (lines.isEmpty()) return;
        String[] all = lines.split("\n");
        float line = text.getTextSize() * 1.3f, width = 0;
        for (String s : all) width = Math.max(width, text.measureText(s));
        float top = y - line * all.length / 2, side = width / 2 + line / 2;
        text.setColor(getContext().getColor(R.color.panel));
        canvas.drawRoundRect(-side, top - line * 0.2f, side, top + line * (all.length + 0.2f), line / 3, line / 3, text);
        text.setColor(getContext().getColor(color));
        for (int i = 0; i < all.length; i++) canvas.drawText(all[i], 0, top + line * (i + 0.78f), text);
    }

    @Override protected void onDraw(Canvas canvas) {
        if (onLeaveVr != null) {
            drawVr(canvas);
            return;
        }
        if (picture == null) return;
        float scale = Math.max((float) getWidth() / picture.getWidth(),
                (float) getHeight() / picture.getHeight());
        float w = picture.getWidth() * scale, h = picture.getHeight() * scale;
        target.set((getWidth() - w) / 2, (getHeight() - h) / 2,
                (getWidth() + w) / 2, (getHeight() + h) / 2);
        canvas.drawBitmap(picture, null, target, paint);
    }
}
