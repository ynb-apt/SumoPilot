package app.sumopilot.robot;

import static app.sumopilot.robot.Protocol.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Connection to one Jumping Sumo. Has no Android dependencies.
 * All public methods return immediately and may be called from the UI thread;
 * listener callbacks arrive on background threads. A client is used for one connection only.
 */
public final class SumoClient {
    /** Ties sockets to the robot's Wi-Fi, which has no internet and is therefore not the default. */
    public interface Binder {
        void bind(Socket socket) throws IOException;
        void bind(DatagramSocket socket) throws IOException;
    }

    /** SILENT: it accepted us, but its data does not arrive, for example because of a firewall. */
    public enum End { UNREACHABLE, REFUSED, SILENT, LOST, CLOSED }

    public interface Listener {
        void onConnected();
        void onDisconnected(End reason);
        void onVideoFrame(byte[] jpeg);
        void onBattery(int percent);
        void onLinkQuality(int zeroToSix);
        void onPosture(int posture);
        void onAlert(int alert);
        void onJumpProblem(int problem);
        void onJumpLoad(int load);
        /** The robot's own Wi-Fi. @param band 0: 2.4 GHz, 1: 5 GHz */
        default void onWifi(int band, int channel) {}
        /** The robot cannot play the light program. */
        default void onLightsRefused() {}
    }

    public static final int POSTURE_STANDING = 0, POSTURE_JUMPER = 1, POSTURE_KICKER = 2,
            POSTURE_STUCK = 3;
    public static final int JUMP_LONG = 0, JUMP_HIGH = 1;
    public static final int LOAD_UNLOADED = 1, LOAD_LOADED = 2, LOAD_LOW_BATTERY_UNLOADED = 4,
            LOAD_LOW_BATTERY_LOADED = 5;
    public static final int ALERT_NONE = 0, ALERT_CRITICAL_BATTERY = 1, ALERT_LOW_BATTERY = 2;
    public static final int JUMP_BLOCKED = 1, JUMP_OVERHEATED = 2;

    private static final int TICK_MS = 25, SHORTEST_PAUSE_MS = 5, PING_MS = 500;
    public static final int BAND_2_4_GHZ = 0, BAND_5_GHZ = 1, BAND_ANY = 2;
    private static final int RETRY_MS = 150;
    private static final int MAX_TRIES = 5;
    private static final int LOST_AFTER_MS = 5000;
    private static final int CONNECT_TIMEOUT_MS = 5000;

    private final String host;
    private final Socket greeting; // may be null
    private final Binder binder;
    private final Listener listener;

    private volatile boolean closing;
    private volatile int speed;
    private volatile int turn;
    private volatile long lastReceived;
    private volatile int posture = -1; // -1 until the robot reports it
    private volatile int jumpLoad = -1;
    private volatile int alert = ALERT_NONE;
    private volatile double delay = -1;
    private long pinged;

    private int listenPort;
    private DatagramSocket udp;
    private InetSocketAddress robot;
    private final int[] sequence = new int[256];
    private final int[] lastSeen = new int[256];
    private final VideoAssembler video = new VideoAssembler();

    // Commands that need an acknowledgement, sent strictly one after the other.
    private final ArrayDeque<byte[]> queue = new ArrayDeque<>();
    private byte[] inFlight;
    private int tries;
    private long sentAt;

    /** @param binder may be null to use the default network */
    public SumoClient(String host, Binder binder, Listener listener) {
        this(host, null, binder, listener);
    }

    /** @param found result of {@link Finder#find} */
    public SumoClient(Socket found, Binder binder, Listener listener) {
        this(found.getInetAddress().getHostAddress(), found, binder, listener);
    }

    private SumoClient(String host, Socket greeting, Binder binder, Listener listener) {
        this.host = host;
        this.greeting = greeting;
        this.binder = binder;
        this.listener = listener;
        java.util.Arrays.fill(lastSeen, -1);
    }

    /** Receives on a fixed UDP port, so that a firewall can let it through. Call before connect. */
    public void listenOn(int port) { listenPort = port; }

    public void connect() {
        new Thread(this::run, "sumo-tx").start();
    }

    /** Stops the wheels and ends the connection. */
    public void close() {
        drive(0, 0);
        closing = true;
    }

    /** Sets the desired motion, both -100..100. It stays in effect until changed. */
    public void drive(int speed, int turn) {
        if (closing) return;
        int s = clamp(speed), t = clamp(turn);
        boolean news = s != this.speed || t != this.turn;
        this.speed = s;
        this.turn = t;
        if (s != 0 || t != 0) needsRobot(LIGHTS_AFTER_MS);
        if (news) hurry();
    }

    // The robot ignores everything else while it plays a light program. So this one is stopped as soon as
    // something is to be done, and comes back when the robot has been standing around for a while.
    private static final int LIGHTS_AFTER_MS = 1500;
    private Lights lights; // wanted, null for the normal ones
    private boolean lightsAsked, lightsStarted;
    private long lightsFrom;

    /** Changes the eyes while the robot stands. @param program must be stored on the robot; null for the normal lights */
    public void lights(Lights program) {
        synchronized (queue) {
            needsRobot(300);
            lights = program;
            if (program != null) queue.add(commandStrings(SUMO, 14, 1, program.uuid(), "0")); // "has been uploaded"
        }
        hurry();
    }

    /** What the eyes show, or will show again when the robot stands. Null for the normal lights. */
    public Lights lights() {
        synchronized (queue) {
            return lights;
        }
    }

    private void needsRobot(int ms) {
        synchronized (queue) {
            lightsFrom = Math.max(lightsFrom, now() + ms);
            if (!lightsAsked) return;
            lightsAsked = lightsStarted = false;
            queue.add(commandInt(SUMO, 2, 4, 0));
        }
    }

    private void lightsAsPlanned() {
        synchronized (queue) {
            if (speed != 0 || turn != 0) lightsFrom = now() + LIGHTS_AFTER_MS;
            if (lights == null || lightsAsked || now() < lightsFrom) return;
            lightsAsked = true;
            queue.add(commandString(SUMO, 14, 3, lights.uuid()));
        }
    }

    /** @param result 0 started, 1 ended, else not possible */
    private void lightsReported(int result) {
        synchronized (queue) {
            if (!lightsAsked) return; // about a program that was stopped
            if (result == 0) lightsStarted = true;
            else if (result != 1) lightsFailed();
            else if (lightsStarted) lightsAsked = lightsStarted = false; // is over, so it plays again
        }
    }

    private void lightsFailed() {
        synchronized (queue) {
            if (lights == null) return;
            lights = null;
            lightsAsked = lightsStarted = false;
        }
        listener.onLightsRefused();
    }

    /** Plays the sound of the posture without changing it. */
    public void horn() {
        if (posture >= POSTURE_STANDING && posture <= POSTURE_KICKER) act(commandInt(SUMO, 0, 1, posture), 1000);
    }

    /** For everything that the robot does not do while it plays a light program. */
    private void act(byte[] command, int takesMs) {
        needsRobot(takesMs + LIGHTS_AFTER_MS);
        enqueue(command);
    }

    private final Object wake = new Object();
    private boolean urgent;

    /** Something new to send must not wait for the next regular turn. */
    private void hurry() {
        synchronized (wake) {
            urgent = true;
            wake.notifyAll();
        }
    }

    private void waitForTurn() {
        pause(SHORTEST_PAUSE_MS);
        synchronized (wake) {
            try {
                if (!urgent) wake.wait(TICK_MS - SHORTEST_PAUSE_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            urgent = false;
        }
    }

    /** What the robot is told right now, see {@link #drive}. */
    public int speed() { return speed; }

    public int turn() { return turn; }

    public String host() { return host; }

    /** Milliseconds until the robot answers, averaged; -1 until known. */
    public int delay() { return delay < 0 ? -1 : (int) Math.round(delay); }

    /** For how long nothing has arrived. */
    public long silentFor() { return now() - lastReceived; }

    public int pictures() { return video.complete(); }

    public int missedPictures() { return video.missed(); }

    /** Moves the robot's own Wi-Fi to another band. The connection breaks and has to be made again. */
    public void wifiBand(int band) {
        enqueue(command(SUMO, 8, 0, le(9).putInt(0).putInt(band).put((byte) 0).array()));
    }

    private static final int SETTLE_MS = 700, POSTURE_TIMEOUT_MS = 6000;
    private int plannedJump = -1;
    private long plannedUntil, jumpAt;

    /** Jumps, after getting into the jumping posture if necessary. @return whether it has to do that first */
    public boolean jump(int type) {
        dropPlannedJump();
        if (postureAllows(type)) {
            act(commandInt(SUMO, 2, 3, type), 3000);
            return false;
        }
        posture(POSTURE_JUMPER);
        synchronized (queue) {
            plannedJump = type;
            plannedUntil = now() + POSTURE_TIMEOUT_MS;
        }
        return true;
    }

    /** Forgets a jump that is still waiting for the posture. */
    public void dropPlannedJump() {
        synchronized (queue) {
            plannedJump = -1;
            jumpAt = 0;
        }
    }

    private void jumpAsPlanned() {
        synchronized (queue) {
            if (plannedJump < 0) return;
            if (jumpAt == 0 && posture == POSTURE_JUMPER) jumpAt = now() + SETTLE_MS;
            if (jumpAt != 0 && now() >= jumpAt) {
                needsRobot(3000 + LIGHTS_AFTER_MS);
                queue.add(commandInt(SUMO, 2, 3, plannedJump));
            } else if (now() < plannedUntil) return;
            plannedJump = -1;
            jumpAt = 0;
        }
    }

    /** Tensions the jump spring in advance, so that the next jump starts without delay. */
    public void loadSpring() { act(command(SUMO, 2, 2), 3000); }

    /** Takes back a tensioned spring or a jump that has not happened yet. */
    public void cancelJump() {
        dropPlannedJump();
        act(command(SUMO, 2, 1), 2000);
    }

    /** A high jump needs the jumper posture, a long jump (or kick) jumper or kicker. */
    public boolean postureAllows(int jumpType) {
        int p = posture;
        return p == -1 || p == POSTURE_JUMPER || (jumpType == JUMP_LONG && p == POSTURE_KICKER);
    }

    /** The robot refuses to jump when its battery is weak. */
    public boolean tooWeakToJump() {
        return alert == ALERT_LOW_BATTERY || alert == ALERT_CRITICAL_BATTERY
                || jumpLoad == LOAD_LOW_BATTERY_UNLOADED || jumpLoad == LOAD_LOW_BATTERY_LOADED;
    }

    public boolean springLoaded() {
        return jumpLoad == LOAD_LOADED || jumpLoad == LOAD_LOW_BATTERY_LOADED;
    }

    public void posture(int posture) {
        dropPlannedJump();
        act(commandInt(SUMO, 0, 1, posture), 3000);
    }

    /** Plays one of the built-in tricks: 1 spin, 2 tap, 3 slow shake ... 9 slalom. */
    public void animation(int id) { act(commandInt(SUMO, 2, 4, id), 9000); }

    /** Turns on the spot by the given angle. */
    public void turnBy(double degrees) {
        act(commandFloat(SUMO, 0, 2, (float) Math.toRadians(degrees)), 2000);
    }

    public void volume(int percent) {
        enqueue(command(SUMO, 12, 0, (byte) Math.max(0, Math.min(100, percent))));
    }

    /** Voice: 0 default, 1 robot, 2 insect, 3 monster. */
    public void voice(int theme) { enqueue(commandInt(SUMO, 12, 1, theme)); }

    /** Drops everything still waiting and stops wheels, tricks and the jump motor. */
    public void emergencyStop() {
        drive(0, 0);
        synchronized (queue) {
            queue.clear();
            dropPlannedJump();
            lights = null;
            lightsAsked = lightsStarted = false;
            inFlight = null;
            queue.add(command(SUMO, 2, 0));
            queue.add(commandInt(SUMO, 2, 4, 0));
        }
        hurry();
    }

    /** Asks the robot to report battery, posture and so on again. */
    public void requestStates() { enqueue(command(COMMON, 4, 0)); }

    private void enqueue(byte[] command) {
        synchronized (queue) {
            queue.add(command);
        }
        hurry();
    }

    // ---- connection thread: discovery, then sending ----

    private void run() {
        End end;
        try {
            udp = openPort();
            try {
                udp.setTrafficClass(0xb8); // "expedited": Wi-Fi sends it before other traffic
            } catch (IOException e) {
                // not supported here
            }
            if (binder != null) binder.bind(udp);
            int port = discover(udp.getLocalPort());
            if (port <= 0) {
                end = End.REFUSED;
            } else {
                robot = new InetSocketAddress(InetAddress.getByName(host), port);
                end = session();
            }
        } catch (IOException e) {
            end = closing ? End.CLOSED : End.UNREACHABLE;
        } finally {
            if (udp != null) udp.close();
        }
        listener.onDisconnected(end);
    }

    private DatagramSocket openPort() throws IOException {
        try {
            return new DatagramSocket(listenPort);
        } catch (java.net.BindException e) { // taken by another program
            return new DatagramSocket(0);
        }
    }

    /** Announces our UDP port. @return the robot's UDP port, or 0 if it refused */
    private int discover(int localPort) throws IOException {
        try (Socket tcp = greeting != null ? greeting : new Socket()) {
            if (greeting == null) {
                if (binder != null) binder.bind(tcp);
                tcp.connect(new InetSocketAddress(host, DISCOVERY_PORT), CONNECT_TIMEOUT_MS);
            }
            tcp.setSoTimeout(CONNECT_TIMEOUT_MS);
            String hello = "{\"controller_type\":\"phone\",\"controller_name\":\"SumoPilot\","
                    + "\"d2c_port\":" + localPort + "}";
            tcp.getOutputStream().write(hello.getBytes(StandardCharsets.US_ASCII));
            tcp.getOutputStream().flush();

            InputStream in = tcp.getInputStream();
            ByteArrayOutputStream reply = new ByteArrayOutputStream();
            for (int c; reply.size() < 4096 && (c = in.read()) > 0; ) {
                reply.write(c);
                if (c == '}') break;
            }
            String json = reply.toString("US-ASCII");
            if (json.isEmpty()) throw new IOException("empty discovery reply");
            if (number(json, "status", 0) != 0) return 0;
            return number(json, "c2d_port", DEFAULT_C2D_PORT);
        }
    }

    private static int number(String json, String key, int fallback) {
        Matcher m = Pattern.compile("\"" + key + "\"\\s*:\\s*\"?(-?\\d{1,9})").matcher(json);
        return m.find() ? Integer.parseInt(m.group(1)) : fallback;
    }

    private End session() {
        lastReceived = now();
        Date date = new Date();
        enqueue(commandString(COMMON, 4, 1, new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(date)));
        enqueue(commandString(COMMON, 4, 2, new SimpleDateFormat("'T'HHmmssZ", Locale.US).format(date)));
        enqueue(command(COMMON, 2, 0)); // all settings
        enqueue(command(COMMON, 4, 0)); // all states, including the battery
        enqueue(command(SUMO, 18, 0, (byte) 1)); // video on

        Thread receiver = new Thread(this::receive, "sumo-rx");
        receiver.start();
        boolean announced = false;
        End end = End.CLOSED;
        while (!closing) {
            // Only report success once the robot really talks to us over UDP.
            if (!announced && heardFromRobot) {
                announced = true;
                listener.onConnected();
            }
            if (now() - lastReceived > LOST_AFTER_MS) {
                end = announced ? End.LOST : End.SILENT;
                break;
            }
            sendMotion();
            jumpAsPlanned();
            lightsAsPlanned();
            sendQueued();
            if (now() - pinged >= PING_MS) {
                pinged = now();
                send(TYPE_DATA, BUF_PING, le(8).putLong(System.nanoTime()).array());
            }
            waitForTurn();
        }
        // Repeated because single datagrams may get lost.
        speed = turn = 0;
        for (int i = 0; i < 4; i++) {
            sendMotion();
            pause(TICK_MS);
        }
        udp.close();
        return end;
    }

    private void sendMotion() {
        int s = speed, t = turn;
        send(TYPE_DATA, BUF_CMD,
                command(SUMO, 0, 0, (byte) (s != 0 || t != 0 ? 1 : 0), (byte) s, (byte) t));
    }

    private void sendQueued() {
        byte[] out;
        synchronized (queue) {
            if (inFlight != null) {
                if (now() - sentAt < RETRY_MS) return;
                if (tries >= MAX_TRIES) inFlight = null;
            }
            if (inFlight == null) {
                byte[] next = queue.poll();
                if (next == null) return;
                inFlight = frame(TYPE_DATA_WITH_ACK, BUF_CMD_ACK, nextSequence(BUF_CMD_ACK), next);
                tries = 0;
            }
            tries++;
            sentAt = now();
            out = inFlight; // a retry keeps its sequence number, so the robot executes it once
        }
        sendRaw(out);
    }

    private void send(int type, int buffer, byte[] payload) {
        sendRaw(frame(type, buffer, nextSequence(buffer), payload));
    }

    private int nextSequence(int buffer) {
        synchronized (sequence) {
            return sequence[buffer] = (sequence[buffer] + 1) & 0xff;
        }
    }

    private void sendRaw(byte[] data) {
        try {
            udp.send(new DatagramPacket(data, data.length, robot));
        } catch (IOException | IllegalArgumentException ignored) {
            // Short radio dropouts are normal; a real loss is detected by the receive timeout.
        }
    }

    // ---- receive thread ----

    private volatile boolean heardFromRobot;

    private void receive() {
        byte[] buf = new byte[65535];
        DatagramPacket packet = new DatagramPacket(buf, buf.length);
        while (!udp.isClosed()) {
            try {
                packet.setLength(buf.length);
                udp.receive(packet);
            } catch (SocketTimeoutException e) {
                continue;
            } catch (IOException e) {
                if (udp.isClosed()) return;
                pause(TICK_MS);
                continue;
            }
            if (!packet.getAddress().equals(robot.getAddress())) continue;
            lastReceived = now();
            heardFromRobot = true;
            int pos = 0, end = packet.getLength();
            while (end - pos >= HEADER) {
                int size = ByteBuffer.wrap(buf, pos + 3, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
                if (size < HEADER || size > end - pos) break;
                handle(buf, pos, size);
                pos += size;
            }
        }
    }

    private void handle(byte[] b, int pos, int size) {
        int type = b[pos], buffer = b[pos + 1] & 0xff, seq = b[pos + 2] & 0xff;
        int data = pos + HEADER, length = size - HEADER;

        if (type == TYPE_ACK) {
            if (buffer == BUF_CMD_ACK + ACK_OFFSET && length >= 1) acknowledged(b[data]);
            return;
        }
        if (type == TYPE_DATA_WITH_ACK) {
            send(TYPE_ACK, buffer + ACK_OFFSET, new byte[] {(byte) seq});
            if (lastSeen[buffer] == seq) return; // repeated because our ACK got lost
            lastSeen[buffer] = seq;
        }
        if (buffer == BUF_PING) {
            byte[] echo = new byte[length];
            System.arraycopy(b, data, echo, 0, length);
            send(TYPE_DATA, BUF_PONG, echo);
        } else if (buffer == BUF_PONG && length == 8) {
            double took = (System.nanoTime() - ByteBuffer.wrap(b, data, 8).order(ByteOrder.LITTLE_ENDIAN).getLong()) / 1e6;
            if (took >= 0 && took < 10_000) delay = delay < 0 ? took : delay * .7 + took * .3;
        } else if (buffer == BUF_VIDEO) {
            byte[] jpeg = video.add(b, data, length);
            send(TYPE_DATA, BUF_VIDEO_ACK, video.ack());
            if (jpeg != null) listener.onVideoFrame(jpeg);
        } else if ((buffer == BUF_EVENT || buffer == BUF_NAVDATA) && length >= 5) {
            event(ByteBuffer.wrap(b, data, length).order(ByteOrder.LITTLE_ENDIAN));
        }
    }

    private void acknowledged(byte seq) {
        synchronized (queue) {
            if (inFlight != null && inFlight[2] == seq) inFlight = null;
        }
    }

    private void event(ByteBuffer e) {
        int id = (e.get() & 0xff) << 16 | (e.get() & 0xff) << 8 | (e.getShort() & 0xff);
        switch (id) {
            case 0x000501: listener.onBattery(e.get() & 0xff); break;
            case 0x030b04: listener.onLinkQuality(e.get() & 0xff); break;
            case 0x030100: if (e.remaining() >= 4) listener.onPosture(posture = e.getInt()); break;
            case 0x030101: if (e.remaining() >= 4) listener.onAlert(alert = e.getInt()); break;
            case 0x030300: if (e.remaining() >= 4) listener.onJumpLoad(jumpLoad = e.getInt()); break;
            case 0x030900: if (e.remaining() >= 9) { e.getInt(); listener.onWifi(e.getInt(), e.get() & 0xff); } break;
            case 0x030f02: if (e.remaining() >= 4 && e.getInt() != 0) lightsFailed(); break;
            case 0x030f04: if (e.remaining() >= 4) lightsReported(e.getInt()); break;
            case 0x030302: if (e.remaining() >= 4) listener.onJumpProblem(e.getInt()); break;
            default: break;
        }
    }

    private static int clamp(int v) { return Math.max(-100, Math.min(100, v)); }

    private static long now() { return System.nanoTime() / 1_000_000; }

    private static void pause(int ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
