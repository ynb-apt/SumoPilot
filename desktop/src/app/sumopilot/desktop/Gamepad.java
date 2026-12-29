package app.sumopilot.desktop;

import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/** Reads a gamepad from Linux' /dev/input/js*. On other systems it simply never finds one. */
final class Gamepad {
    interface Listener {
        void onStick(double x, double y);
        /** @param button one of the constants below */
        void onButton(int button);
        /** @param name what the pad calls itself, or null when it is gone */
        void onPresence(String name);
    }

    // Linux key codes; the names are those of an Xbox pad.
    static final int A = 0x130, B = 0x131, X = 0x133, Y = 0x134, L1 = 0x136, R1 = 0x137,
            SELECT = 0x13a, START = 0x13b, LEFT_STICK = 0x13d, RIGHT_STICK = 0x13e,
            UP = 0x220, DOWN = 0x221, LEFT = 0x222, RIGHT = 0x223; // most pads report these four as an axis, which is translated
    private static final int ABS_X = 0, ABS_Y = 1, ABS_Z = 2, ABS_RX = 3, ABS_RZ = 5, ABS_GAS = 9, ABS_BRAKE = 10,
            ABS_HAT_X = 16, ABS_HAT_Y = 17;
    private static final double DEAD_ZONE = .15; // of the right stick, the left one goes through Joystick

    private final File devices, capabilities;
    private final Listener listener;

    Gamepad(Listener listener) { this(new File("/dev/input"), new File("/sys/class/input"), listener); }

    Gamepad(File devices, File capabilities, Listener listener) {
        this.devices = devices;
        this.capabilities = capabilities;
        this.listener = listener;
        Thread t = new Thread(this::run, "gamepad");
        t.setDaemon(true);
        t.start();
    }

    private void run() {
        while (true) {
            File[] found = devices.listFiles((dir, name) -> name.matches("js\\d+"));
            if (found != null) for (File f : found) {
                try {
                    read(f);
                } catch (IOException | RuntimeException e) {
                    // unplugged, out of battery or not readable
                }
            }
            try {
                Thread.sleep(1000);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    private void read(File device) throws IOException {
        // The js interface only numbers its axes and buttons. Which is which follows from the
        // device's capabilities, listed in the same order as in the kernel's joydev driver.
        BigInteger abs = bits(device, "abs"), key = bits(device, "key");
        if (!key.testBit(A)) return; // not a gamepad
        List<Integer> axes = new ArrayList<>(), buttons = new ArrayList<>();
        for (int i = 0; i < 0x40; i++) if (abs.testBit(i)) axes.add(i);
        for (int i = 0x120; i < 0x300; i++) if (key.testBit(i)) buttons.add(i);
        for (int i = 0x100; i < 0x120; i++) if (key.testBit(i)) buttons.add(i);
        boolean pedals = abs.testBit(ABS_GAS);
        int gas = pedals ? ABS_GAS : ABS_RZ, brake = pedals ? ABS_BRAKE : ABS_Z;
        // Without a separate right stick, Z and RZ are that stick and not the triggers.
        boolean triggers = pedals || abs.testBit(ABS_RX);
        int right = abs.testBit(ABS_RX) ? ABS_RX : ABS_Z;
        String name = Files.readString(new File(capabilities, device.getName() + "/device/name").toPath()).trim();

        double[] value = new double[0x40];
        if (triggers) value[gas] = value[brake] = -1;
        double oldX = 0, oldY = 0;
        try (DataInputStream in = new DataInputStream(new FileInputStream(device))) {
            listener.onPresence(name);
            byte[] e = new byte[8];
            while (true) {
                in.readFully(e);
                int amount = (short) ((e[4] & 0xff) | e[5] << 8), type = e[6] & 0x7f, number = e[7] & 0xff;
                boolean initial = e[6] < 0;
                if (type == 1 && number < buttons.size()) {
                    if (amount == 1 && !initial) listener.onButton(buttons.get(number));
                } else if (type == 2 && number < axes.size()) {
                    int axis = axes.get(number);
                    value[axis] = Math.max(-1, amount / 32767.0);
                    if (axis == ABS_HAT_X || axis == ABS_HAT_Y) {
                        if (amount != 0 && !initial)
                            listener.onButton(axis == ABS_HAT_X ? amount < 0 ? LEFT : RIGHT : amount < 0 ? UP : DOWN);
                        continue;
                    }
                    double turn = Math.abs(value[right]) < DEAD_ZONE ? 0 : value[right];
                    double x = Math.max(-1, Math.min(1, value[ABS_X] + turn)), y = -value[ABS_Y];
                    if (triggers) y += (value[gas] - value[brake]) / 2;
                    y = Math.max(-1, Math.min(1, y));
                    if (initial || (x == oldX && y == oldY)) continue;
                    listener.onStick(oldX = x, oldY = y);
                }
            }
        } finally {
            listener.onStick(0, 0); // a vanished pad cannot report "stick released" any more
            listener.onPresence(null);
        }
    }

    /** Space separated 64 bit words in hex, highest first. */
    private BigInteger bits(File device, String kind) throws IOException {
        String text = Files.readString(new File(capabilities, device.getName() + "/device/capabilities/" + kind).toPath());
        BigInteger all = BigInteger.ZERO;
        for (String word : text.trim().split("\\s+")) all = all.shiftLeft(64).or(new BigInteger(word, 16));
        return all;
    }
}
