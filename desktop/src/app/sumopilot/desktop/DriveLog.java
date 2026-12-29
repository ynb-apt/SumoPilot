package app.sumopilot.desktop;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;

/**
 * Writes down next to a video how the robot was driven: milliseconds since the start, speed and turn. With both, a
 * drive can be gone through again later to improve map and patrol.
 */
final class DriveLog {
    private final PrintWriter out;
    private final long begin = System.nanoTime();
    private int speed, turn;

    DriveLog(File target) throws IOException {
        out = new PrintWriter(target, StandardCharsets.UTF_8);
        out.println("# SumoPilot: milliseconds since the video began, speed, steering (-100 to 100)");
        out.println("0 0 0");
    }

    /** Has to be called all the time. */
    void driving(int speed, int turn) {
        if (speed == this.speed && turn == this.turn) return;
        this.speed = speed;
        this.turn = turn;
        out.println((System.nanoTime() - begin) / 1_000_000 + " " + speed + " " + turn);
    }

    void finish() {
        out.println((System.nanoTime() - begin) / 1_000_000 + " " + speed + " " + turn);
        out.close();
    }

    /** Beside the video, with the same name. */
    static File of(File video) { return new File(video.getPath().replaceFirst("\\.avi$", "") + ".txt"); }
}
