package app.sumopilot.desktop;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * Stores the robot's JPEG pictures unchanged as a Motion JPEG video. AVI has a fixed rate, so
 * pictures are repeated or dropped to match the time they really arrived. Thread safe.
 */
final class AviWriter {
    private static final int FPS = 15; // what the robot sends
    private static final int HEADER = 224; // up to and including the word "movi"
    private static final long MAX_SIZE = 1_900_000_000L;

    private final RandomAccessFile file;
    private final int width, height;
    private final ByteArrayOutputStream index = new ByteArrayOutputStream();
    private byte[] last;
    private int frames;
    private long begin;
    private boolean finished;

    AviWriter(File target, int width, int height) throws IOException {
        this.width = width;
        this.height = height;
        file = new RandomAccessFile(target, "rw");
        file.setLength(0);
        file.write(header(0));
    }

    synchronized void add(byte[] jpeg) throws IOException {
        if (finished || file.getFilePointer() > MAX_SIZE) return;
        long now = System.nanoTime();
        if (last == null) begin = now;
        int due = due(now);
        while (last != null && frames < due) write(last);
        if (frames <= due) write(jpeg);
        last = jpeg;
    }

    private int due(long now) { return (int) Math.round((now - begin) * (double) FPS / 1e9); }

    private void write(byte[] jpeg) throws IOException {
        int offset = (int) (file.getFilePointer() - HEADER + 4);
        ByteBuffer b = le(8 + jpeg.length + (jpeg.length & 1));
        file.write(text(b, "00dc").putInt(jpeg.length).put(jpeg).array());
        index.write(text(le(16), "00dc").putInt(0x10).putInt(offset).putInt(jpeg.length).array());
        frames++;
    }

    /** @return false if there was nothing to save */
    synchronized boolean finish() throws IOException {
        if (finished) return frames > 0;
        finished = true;
        try (file) {
            int movie = (int) (file.getFilePointer() - HEADER + 4);
            file.write(text(le(8), "idx1").putInt(index.size()).array());
            file.write(index.toByteArray());
            int size = (int) file.getFilePointer();
            file.seek(0);
            file.write(header(movie));
            file.seek(4);
            file.write(le(4).putInt(size - 8).array());
        }
        return frames > 0;
    }

    private byte[] header(int movie) {
        ByteBuffer b = le(HEADER);
        text(b, "RIFF").putInt(0);
        text(b, "AVI LIST").putInt(192);
        text(b, "hdrlavih").putInt(56).putInt(1_000_000 / FPS).putInt(0).putInt(0).putInt(0x10)
                .putInt(frames).putInt(0).putInt(1).putInt(0).putInt(width).putInt(height)
                .putInt(0).putInt(0).putInt(0).putInt(0);
        text(b, "LIST").putInt(116);
        text(b, "strlstrh").putInt(56);
        text(b, "vidsMJPG").putInt(0).putInt(0).putInt(0).putInt(1).putInt(FPS).putInt(0).putInt(frames)
                .putInt(0).putInt(-1).putInt(0).putShort((short) 0).putShort((short) 0)
                .putShort((short) width).putShort((short) height);
        text(b, "strf").putInt(40).putInt(40).putInt(width).putInt(height).putShort((short) 1).putShort((short) 24);
        text(b, "MJPG").putInt(width * height * 3).putInt(0).putInt(0).putInt(0).putInt(0);
        text(b, "LIST").putInt(movie);
        text(b, "movi");
        return b.array();
    }

    private static ByteBuffer le(int size) { return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN); }

    private static ByteBuffer text(ByteBuffer b, String s) { return b.put(s.getBytes(StandardCharsets.US_ASCII)); }
}
