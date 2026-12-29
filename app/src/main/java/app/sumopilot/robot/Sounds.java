package app.sumopilot.robot;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/**
 * Own sounds. The robot plays fixed files at fixed occasions, so an own sound takes the place of
 * one of them, in all of its voices. The original stays on the robot under another name.
 */
public enum Sounds {
    /** Heard whenever a posture is requested, also the one it already has: that makes it a horn. */
    HORN("posture"),
    JUMP("jump"), LOAD("load"), FALL("fall"), SPIN("spin"), LOW_BATTERY("lowbattery");

    /** What the robot's own files have: mono, 16 bit. */
    public static final int RATE = 8000;
    public static final int LONGEST_S = 10;

    private static final String FOLDER = "/sumopilot", REAL_FOLDER = "/data/ftp" + FOLDER, VOICES = "/media/audio";
    private final String file;

    Sounds(String file) { this.file = file + ".wav"; }

    /** @param samples at {@link #RATE}. Blocks. */
    public void replace(String host, SumoClient.Binder binder, short[] samples) throws IOException {
        replace(host, RobotFtp.PORT, RobotShell.PORT, binder, samples);
    }

    void replace(String host, int ftpPort, int shellPort, SumoClient.Binder binder, short[] samples) throws IOException {
        try (RobotFtp ftp = new RobotFtp(host, ftpPort, binder)) {
            ftp.folder(FOLDER);
            ftp.put(FOLDER + "/" + file, wav(samples));
        }
        // Only a link goes into the system folder: hardly any space is left there.
        change(host, shellPort, binder, "[ -d $d ] || continue; f=$d/" + file + "; o=$f.original; n=" + REAL_FOLDER + "/" + file + "\n"
                + "if [ \"$(readlink $f)\" != $n ]; then [ ! -e $f ] || mv $f $o; ln -s $n $f; fi\n"
                + "[ \"$(readlink $f)\" = $n ] || bad=1");
    }

    /** Brings back all original sounds. Blocks. */
    public static void restore(String host, SumoClient.Binder binder) throws IOException {
        restore(host, RobotShell.PORT, binder);
    }

    static void restore(String host, int shellPort, SumoClient.Binder binder) throws IOException {
        StringBuilder names = new StringBuilder();
        for (Sounds s : values()) names.append(' ').append(s.file);
        change(host, shellPort, binder, "for w in" + names + "; do f=$d/$w; o=$f.original\n"
                + "case \"$(readlink $f)\" in " + REAL_FOLDER + "/*) rm $f;; esac\n"
                + "[ -e $f ] || [ ! -e $o ] || mv $o $f\n"
                + "[ ! -e $o ] || bad=1; done");
    }

    /** @param commands for every voice folder $d; they set $bad when something went wrong */
    private static void change(String host, int port, SumoClient.Binder binder, String commands) throws IOException {
        try (RobotShell shell = new RobotShell(host, port, binder)) {
            String said = shell.run("bad=; for d in " + VOICES + "/robot " + VOICES + "/insect " + VOICES + "/monster; do\n"
                    + commands + "\ndone; sync; echo RESULT$bad.");
            if (!said.contains("\nRESULT.\n")) throw new IOException("sounds not changed: " + said);
        }
    }

    static byte[] wav(short[] samples) {
        int bytes = samples.length * 2;
        ByteBuffer b = Protocol.le(44 + bytes);
        b.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + bytes).put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII));
        b.putInt(16).putShort((short) 1).putShort((short) 1).putInt(RATE).putInt(RATE * 2).putShort((short) 2).putShort((short) 16);
        b.put("data".getBytes(StandardCharsets.US_ASCII)).putInt(bytes);
        for (short s : samples) b.putShort(s);
        return b.array();
    }

    /**
     * Prepares any recording: mono, the robot's rate, no silence around it, not too long and as loud as possible.
     * @return null if there is nothing to hear
     */
    public static short[] prepare(float[] mono, double rate) {
        double step = rate / RATE;
        int n = (int) (mono.length / step), reach = (int) Math.ceil(16 * Math.max(1, step));
        float[] low = new float[n];
        double cut = Math.min(1, 1 / step) * .92; // tones too high for the new rate would turn into noise
        for (int i = 0; i < n; i++) {
            double at = i * step, sum = 0, weight = 0;
            for (int j = Math.max(0, (int) at - reach); j <= Math.min(mono.length - 1, (int) at + reach); j++) {
                double x = (j - at) * cut * Math.PI, window = .5 + .5 * Math.cos(Math.PI * Math.min(1, Math.abs(j - at) / reach));
                double w = (Math.abs(x) < 1e-6 ? 1 : Math.sin(x) / x) * window;
                sum += mono[j] * w;
                weight += w;
            }
            low[i] = (float) (weight == 0 ? 0 : sum / weight);
        }
        float peak = 0;
        for (float v : low) peak = Math.max(peak, Math.abs(v));
        if (peak < .003) return null;
        int from = 0, to = n;
        while (Math.abs(low[from]) < peak * .02) from++;
        while (Math.abs(low[to - 1]) < peak * .02) to--;
        from = Math.max(0, from - RATE / 50);
        to = Math.min(Math.min(n, to + RATE / 20), from + LONGEST_S * RATE);
        peak = 0;
        for (int i = from; i < to; i++) peak = Math.max(peak, Math.abs(low[i]));
        short[] out = new short[to - from];
        int fade = Math.min(out.length / 2, RATE / 100);
        for (int i = 0; i < out.length; i++) {
            double soft = fade == 0 ? 1 : Math.min(1, Math.min(i, out.length - 1 - i) / (double) fade);
            out[i] = (short) Math.round(low[from + i] / peak * 31000 * soft);
        }
        return out;
    }
}
