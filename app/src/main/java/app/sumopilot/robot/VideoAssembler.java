package app.sumopilot.robot;

import java.io.ByteArrayOutputStream;

/** Rebuilds JPEG images from the fragments of the ARStream video channel. Not thread safe. */
final class VideoAssembler {
    static final int HEADER = 5;

    private int frame = -1;
    private byte[][] parts = new byte[0][];
    private int received;
    private long low;
    private long high;
    private int last = -1; // number of the last complete image
    private volatile int complete, missed;

    /**
     * Adds one fragment (payload of a video frame, starting at the ARStream header).
     * @return the complete JPEG if this fragment was the last one missing, otherwise null
     */
    byte[] add(byte[] data, int offset, int length) {
        if (length < HEADER) return null;
        int number = (data[offset] & 0xff) | (data[offset + 1] & 0xff) << 8;
        int index = data[offset + 3] & 0xff;
        int count = data[offset + 4] & 0xff;
        if (count == 0 || index >= count || count > 128) return null;

        if (number != frame || count != parts.length) {
            // A late fragment of an older image must not throw away the current one.
            // Far-away numbers are treated as a restarted stream.
            int age = (frame - number) & 0xffff;
            if (frame >= 0 && age > 0 && age < 30) return null;
            frame = number;
            parts = new byte[count][];
            received = 0;
            low = high = 0;
        }
        if (parts[index] != null) return null;

        byte[] part = new byte[length - HEADER];
        System.arraycopy(data, offset + HEADER, part, 0, part.length);
        parts[index] = part;
        received++;
        if (index < 64) low |= 1L << index; else high |= 1L << (index - 64);
        if (received < parts.length) return null;
        int gap = (frame - last) & 0xffff;
        if (last >= 0 && gap > 1 && gap < 100) missed += gap - 1;
        last = frame;
        complete++;

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] p : parts) out.write(p, 0, p.length);
        return out.toByteArray();
    }

    int complete() { return complete; }

    int missed() { return missed; }

    /** Acknowledgement for the image currently being received. */
    byte[] ack() {
        return Protocol.le(18).putShort((short) frame).putLong(high).putLong(low).array();
    }
}
