package app.sumopilot.desktop;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.UnsupportedAudioFileException;

import app.sumopilot.robot.Sounds;

/** Reads a sound file for the robot. WAV always works, everything else if ffmpeg is installed. */
final class Recording {
    private Recording() {}

    private static final int LONGEST_S = 120; // more is never needed and would only fill the memory

    /** @return null if there is nothing to hear */
    static short[] read(File file) throws IOException, UnsupportedAudioFileException {
        try (AudioInputStream in = AudioSystem.getAudioInputStream(file)) {
            return read(in);
        } catch (UnsupportedAudioFileException e) {
            Path wav = Files.createTempFile("sumopilot", ".wav");
            try {
                Process p = new ProcessBuilder("ffmpeg", "-v", "error", "-nostdin", "-y", "-i", file.getAbsolutePath(), "-vn",
                        "-t", "" + LONGEST_S, "-c:a", "pcm_s16le", "-f", "wav", wav.toString())
                        .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
                if (p.waitFor() != 0) throw e;
                try (AudioInputStream in = AudioSystem.getAudioInputStream(wav.toFile())) {
                    return read(in);
                }
            } catch (InterruptedException x) {
                Thread.currentThread().interrupt();
                throw e;
            } catch (IOException noFfmpeg) {
                throw e;
            } finally {
                Files.deleteIfExists(wav);
            }
        }
    }

    private static short[] read(AudioInputStream in) throws IOException {
        AudioFormat f = in.getFormat();
        int channels = f.getChannels();
        AudioFormat plain = new AudioFormat(AudioFormat.Encoding.PCM_SIGNED, f.getSampleRate(), 16, channels, 2 * channels, f.getSampleRate(), false);
        byte[] data;
        try (AudioInputStream same = AudioSystem.getAudioInputStream(plain, in)) {
            data = same.readNBytes((int) Math.min(Integer.MAX_VALUE - 8, (long) (LONGEST_S * f.getSampleRate()) * 2 * channels));
        } catch (IllegalArgumentException e) {
            throw new IOException("unknown kind of WAV", e);
        }
        ByteBuffer b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        float[] mono = new float[data.length / 2 / channels];
        for (int i = 0; i < mono.length; i++) {
            for (int c = 0; c < channels; c++) mono[i] += b.getShort() / 32768f / channels;
        }
        return Sounds.prepare(mono, f.getSampleRate());
    }
}
