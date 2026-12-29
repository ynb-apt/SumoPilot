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
import android.view.View;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/** Shows the newest camera picture, scaled to fill the screen. */
public final class VideoView extends View {
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final RectF target = new RectF();
    private final AtomicReference<byte[]> pending = new AtomicReference<>();
    private final Handler decoder;
    private Bitmap picture;
    private Runnable onFirstPicture;
    // Only touched on the decoder thread.
    private VideoRecorder recorder;
    private Consumer<Boolean> onRecorded;

    public VideoView(Context context, AttributeSet attrs) {
        super(context, attrs);
        HandlerThread thread = new HandlerThread("video-decoder");
        thread.start();
        decoder = new Handler(thread.getLooper());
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

    @Override protected void onDraw(Canvas canvas) {
        if (picture == null) return;
        float scale = Math.max((float) getWidth() / picture.getWidth(),
                (float) getHeight() / picture.getHeight());
        float w = picture.getWidth() * scale, h = picture.getHeight() * scale;
        target.set((getWidth() - w) / 2, (getHeight() - h) / 2,
                (getWidth() + w) / 2, (getHeight() + h) / 2);
        canvas.drawBitmap(picture, null, target, paint);
    }
}
