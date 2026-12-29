package app.sumopilot.robot;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/** Constants and frame encoding of the ARSDK3 wire protocol as spoken by the Jumping Sumo. */
public final class Protocol {
    private Protocol() {}

    public static final String ROBOT_HOST = "192.168.2.1";
    public static final int DISCOVERY_PORT = 44444;
    public static final int DEFAULT_C2D_PORT = 54321;

    public static final int HEADER = 7;

    static final int TYPE_ACK = 1;
    static final int TYPE_DATA = 2;
    static final int TYPE_LOW_LATENCY = 3;
    static final int TYPE_DATA_WITH_ACK = 4;

    static final int BUF_PING = 0;
    static final int BUF_PONG = 1;
    static final int BUF_CMD = 10;
    static final int BUF_CMD_ACK = 11;
    static final int BUF_VIDEO_ACK = 13;
    static final int BUF_VIDEO = 125;
    static final int BUF_EVENT = 126;
    static final int BUF_NAVDATA = 127;
    static final int ACK_OFFSET = 128;

    static final int COMMON = 0;
    static final int SUMO = 3;

    /** One ARNetworkAL frame; the size field includes the 7 header bytes. */
    static byte[] frame(int type, int buffer, int seq, byte[] payload) {
        ByteBuffer b = le(HEADER + payload.length);
        b.put((byte) type).put((byte) buffer).put((byte) seq).putInt(HEADER + payload.length);
        return b.put(payload).array();
    }

    static byte[] command(int project, int cls, int cmd, byte... args) {
        return le(4 + args.length).put((byte) project).put((byte) cls).putShort((short) cmd)
                .put(args).array();
    }

    static byte[] commandInt(int project, int cls, int cmd, int arg) {
        return command(project, cls, cmd, le(4).putInt(arg).array());
    }

    static byte[] commandFloat(int project, int cls, int cmd, float arg) {
        return command(project, cls, cmd, le(4).putFloat(arg).array());
    }

    static byte[] commandString(int project, int cls, int cmd, String arg) {
        return command(project, cls, cmd, (arg + "\0").getBytes(StandardCharsets.UTF_8));
    }

    static byte[] commandStrings(int project, int cls, int cmd, String a, String b) {
        return commandString(project, cls, cmd, a + "\0" + b);
    }

    static ByteBuffer le(int size) {
        return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
    }
}
