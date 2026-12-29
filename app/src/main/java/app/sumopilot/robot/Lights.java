package app.sumopilot.robot;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * What the robot's eyes can do. Each eye has a green light with 256 steps and a red one that is
 * only on or off; normally green shines at its brightest. The robot takes no direct orders for
 * them, only "road plans": small programs, stored as files, which it plays while standing still.
 */
public enum Lights {
    /** Red and green together: the most light there is. */
    BRIGHT(step(255, 255, true, true, 60)),
    DIM(step(20, 20, false, false, 60)),
    OFF(step(0, 0, false, false, 60)),
    RED(step(0, 0, true, true, 60)),
    BLINK(repeat(40, step(255, 255, true, true, .5), step(0, 0, false, false, .5))),
    ALTERNATE(repeat(50, step(0, 255, true, false, .4), step(255, 0, false, true, .4))),
    PULSE(repeat(15, pulse()));

    private static final String FOLDER = "/internal_000/Jumping_Sumo/scripts";
    private final String instructions;

    Lights(String instructions) { this.instructions = instructions; }

    /** The robot knows its programs by this. */
    public String uuid() { return String.format("5c0b1107-0000-4000-8000-%012d", ordinal() + 1); }

    String json() {
        return "{\"product\":\"0902\",\"version\":1,\"uuid\":\"" + uuid() + "\",\"name\":\"SumoPilot " + name()
                + "\",\"instructions\":[" + instructions + "]}";
    }

    /** Stores the program on the robot. Afterwards {@link SumoClient#lights} can play it. Blocks. */
    public void store(String host, SumoClient.Binder binder) throws IOException { store(host, RobotFtp.PORT, binder); }

    void store(String host, int port, SumoClient.Binder binder) throws IOException {
        try (RobotFtp ftp = new RobotFtp(host, port, binder)) {
            ftp.folder(FOLDER);
            ftp.put(FOLDER + "/" + uuid() + ".json", json().getBytes(StandardCharsets.US_ASCII));
        }
    }

    private static String step(int left, int right, boolean redLeft, boolean redRight, double seconds) {
        return (left == right ? green("both", left) : green("left", left) + "," + green("right", right)) + ","
                + (redLeft == redRight ? red("both", redLeft) : red("left", redLeft) + "," + red("right", redRight))
                + ",{\"name\":\"wait\",\"duration\":" + seconds + "}"; // must have a decimal point
    }

    private static String green(String side, int value) {
        return "{\"name\":\"ledGreen\",\"side\":\"" + side + "\",\"value\":" + value + "}";
    }

    private static String red(String side, boolean lit) {
        return "{\"name\":\"ledRed\",\"side\":\"" + side + "\",\"lit\":" + lit + "}";
    }

    private static String pulse() {
        String[] steps = new String[24];
        for (int i = 0; i < steps.length; i++) // squared, because eyes see dark steps better than bright ones
            steps[i] = step((int) Math.round(255 * Math.pow(Math.sin(Math.PI * i / steps.length), 2)),
                    (int) Math.round(255 * Math.pow(Math.sin(Math.PI * i / steps.length), 2)), false, false, .1);
        return String.join(",", steps);
    }

    private static String repeat(int times, String... steps) {
        String once = String.join(",", steps);
        StringBuilder all = new StringBuilder(once);
        for (int i = 1; i < times; i++) all.append(',').append(once);
        return all.toString();
    }
}
