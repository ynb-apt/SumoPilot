package app.sumopilot.desktop;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.io.IOException;
import java.io.InputStream;
import java.nio.FloatBuffer;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/** Estimates distances in the camera picture with a neural network, on this computer only. */
final class DepthEye implements AutoCloseable {
    /**
     * Nearness (larger is closer), and how much the picture changed since the one before, apart from turning.
     * @param grey the picture itself, GREY_WIDTH x GREY_HEIGHT @param at when it arrived, in System.nanoTime()
     */
    record View(float[] near, int width, int height, double change, double brightness, byte[] grey, long at) {}

    static final int GREY_WIDTH = 320, GREY_HEIGHT = 240;

    private static final int WIDTH = 252, HEIGHT = 196, BLOCK = 4; // the network needs multiples of 14
    private static final float[] MEAN = {.485f, .456f, .406f}, SPREAD = {.229f, .224f, .225f};

    private final OrtEnvironment environment = OrtEnvironment.getEnvironment();
    private final OrtSession network;
    private record Picture(BufferedImage image, long at) {}

    private final AtomicReference<Picture> pending = new AtomicReference<>();
    private final Consumer<View> result;
    private final Thread worker = new Thread(this::run, "depth-eye");
    private volatile boolean closed;
    private float[] before;

    /** Takes a moment. @param result called on a background thread */
    DepthEye(Consumer<View> result) throws OrtException, IOException {
        this.result = result;
        try (OrtSession.SessionOptions options = new OrtSession.SessionOptions();
                InputStream model = DepthEye.class.getResourceAsStream("/depth.onnx")) {
            if (model == null) throw new IOException("depth.onnx is missing");
            options.setIntraOpNumThreads(2); // leaves the laptop some air
            network = environment.createSession(model.readAllBytes(), options);
        }
        worker.setDaemon(true);
        worker.start();
    }

    void show(BufferedImage picture) { show(picture, System.nanoTime()); }

    /** Called from any thread. Pictures arriving faster than they can be analysed are skipped. @param at when it arrived */
    void show(BufferedImage picture, long at) {
        synchronized (pending) {
            pending.set(new Picture(picture, at));
            pending.notify();
        }
    }

    /** Waits for the picture being analysed: ending the program in the middle of one crashes in the library. */
    @Override public void close() {
        closed = true;
        synchronized (pending) {
            pending.notify();
        }
        try {
            worker.join(3000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void run() {
        try (network) {
            while (true) {
                Picture picture;
                synchronized (pending) {
                    while ((picture = pending.getAndSet(null)) == null && !closed) pending.wait();
                }
                if (closed) return;
                View v = analyse(picture.image, picture.at);
                if (!closed) result.accept(v);
            }
        } catch (OrtException | InterruptedException e) {
            // Without results the caller stops the robot.
        }
    }

    private View analyse(BufferedImage picture, long at) throws OrtException {
        BufferedImage small = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = small.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(picture, 0, 0, WIDTH, HEIGHT, null);
        g.dispose();
        int[] rgb = small.getRGB(0, 0, WIDTH, HEIGHT, null, 0, WIDTH);

        int w = WIDTH / BLOCK, h = HEIGHT / BLOCK;
        float[] grey = new float[WIDTH * h], near = new float[w * h];
        FloatBuffer input = FloatBuffer.allocate(3 * WIDTH * HEIGHT);
        for (int c = 0; c < 3; c++) for (int i = 0; i < rgb.length; i++) {
            int v = rgb[i] >> (16 - 8 * c) & 255;
            input.put((v / 255f - MEAN[c]) / SPREAD[c]);
            grey[i / WIDTH / BLOCK * WIDTH + i % WIDTH] += v / (3f * BLOCK);
        }
        input.rewind();
        try (OnnxTensor tensor = OnnxTensor.createTensor(environment, input, new long[] {1, 3, HEIGHT, WIDTH});
                OrtSession.Result out = network.run(Map.of(network.getInputNames().iterator().next(), tensor))) {
            FloatBuffer depth = ((OnnxTensor) out.get(0)).getFloatBuffer();
            for (int i = 0; i < WIDTH * HEIGHT; i++)
                near[i / WIDTH / BLOCK * w + i % WIDTH / BLOCK] += depth.get(i) / (BLOCK * BLOCK);
        }
        double brightness = 0;
        for (float v : grey) brightness += v / grey.length;
        double change = before == null ? 0 : change(before, grey, h);
        before = grey;
        return new View(near, w, h, change, brightness, grey(picture), at);
    }

    static byte[] grey(BufferedImage picture) {
        BufferedImage small = new BufferedImage(GREY_WIDTH, GREY_HEIGHT, BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D g = small.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(picture, 0, 0, GREY_WIDTH, GREY_HEIGHT, null);
        g.dispose();
        return ((DataBufferByte) small.getRaster().getDataBuffer()).getData();
    }

    /** Turning shifts the whole picture sideways, so the best matching shift takes it out. */
    private static double change(float[] before, float[] now, int h) {
        double least = Double.MAX_VALUE;
        for (int shift = -40; shift <= 40; shift++) {
            double sum = 0;
            int from = Math.max(0, -shift), to = Math.min(WIDTH, WIDTH - shift);
            for (int y = 0; y < h; y++)
                for (int x = from; x < to; x++) sum += Math.abs(now[y * WIDTH + x] - before[y * WIDTH + x + shift]);
            least = Math.min(least, sum / h / (to - from));
        }
        return least;
    }
}
