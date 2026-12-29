package app.sumopilot;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.Uri;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.view.Surface;

import java.io.IOException;
import java.nio.ByteBuffer;

/** Writes the camera pictures as an MP4 into the gallery. Use from one thread only. */
final class VideoRecorder {
    private static final int BITS_PER_SECOND = 3_000_000;
    private static final int DRAIN_TIMEOUT_US = 10_000;

    private final ContentResolver resolver;
    private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
    private Uri uri;
    private ParcelFileDescriptor file;
    private MediaMuxer muxer;
    private MediaCodec codec;
    private Surface surface;
    private Rect frame;
    private int track = -1;
    private long firstUs = -1, lastUs = -1;

    VideoRecorder(Context context) { resolver = context.getContentResolver(); }

    /** The size of the first picture becomes the size of the video. */
    void add(Bitmap picture) throws IOException {
        if (codec == null) start(picture.getWidth() & ~1, picture.getHeight() & ~1);
        Canvas canvas = surface.lockHardwareCanvas();
        try {
            canvas.drawBitmap(picture, null, frame, null);
        } finally {
            surface.unlockCanvasAndPost(canvas);
        }
        drain(false);
    }

    private void start(int width, int height) throws IOException {
        frame = new Rect(0, 0, width, height);
        ContentValues v = new ContentValues();
        v.put(MediaStore.Video.Media.DISPLAY_NAME, "Sumo-" + System.currentTimeMillis() + ".mp4");
        v.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
        v.put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/SumoPilot");
        v.put(MediaStore.Video.Media.IS_PENDING, 1);
        uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v);
        file = uri == null ? null : resolver.openFileDescriptor(uri, "rw");
        if (file == null) throw new IOException("no file");
        muxer = new MediaMuxer(file.getFileDescriptor(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);

        MediaFormat format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height);
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        format.setInteger(MediaFormat.KEY_BIT_RATE, BITS_PER_SECOND);
        format.setInteger(MediaFormat.KEY_FRAME_RATE, 15);
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
        codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        surface = codec.createInputSurface();
        codec.start();
    }

    private void drain(boolean toTheEnd) {
        long deadline = System.nanoTime() + 3_000_000_000L;
        while (System.nanoTime() < deadline) {
            int i = codec.dequeueOutputBuffer(info, toTheEnd ? DRAIN_TIMEOUT_US : 0);
            if (i == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!toTheEnd) return;
            } else if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                track = muxer.addTrack(codec.getOutputFormat());
                muxer.start();
            } else if (i >= 0) {
                ByteBuffer data = codec.getOutputBuffer(i);
                boolean config = (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
                if (data != null && !config && info.size > 0 && track >= 0) {
                    if (firstUs < 0) firstUs = info.presentationTimeUs;
                    // Players need strictly rising times that start at zero.
                    lastUs = info.presentationTimeUs = Math.max(lastUs + 1, info.presentationTimeUs - firstUs);
                    muxer.writeSampleData(track, data, info);
                }
                codec.releaseOutputBuffer(i, false);
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return;
            }
        }
    }

    /** Ends the recording. @return whether a video was saved */
    boolean finish() {
        boolean ok = false;
        try {
            if (codec != null) {
                codec.signalEndOfInputStream();
                drain(true);
                codec.stop();
            }
            if (lastUs >= 0) {
                muxer.stop();
                ok = true;
            }
        } catch (IllegalStateException ignored) {
            // an unfinished file is useless and gets removed below
        }
        if (codec != null) codec.release();
        if (surface != null) surface.release();
        if (muxer != null) muxer.release();
        try {
            if (file != null) file.close();
        } catch (IOException e) {
            ok = false;
        }
        if (uri != null && ok) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.Video.Media.IS_PENDING, 0);
            resolver.update(uri, v, null, null);
        } else if (uri != null) {
            resolver.delete(uri, null, null);
        }
        return ok;
    }
}
