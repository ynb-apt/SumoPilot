package app.sumopilot.desktop;

import java.awt.image.BufferedImage;
import java.util.concurrent.SynchronousQueue;

/** The depth network of the app, one picture at a time. */
public final class Eyes implements AutoCloseable {
    public record Seen(float[] near, int width, int height, double change, double brightness, byte[] grey) {}

    private final SynchronousQueue<DepthEye.View> done = new SynchronousQueue<>();
    private final DepthEye eye;

    public Eyes() throws Exception {
        eye = new DepthEye(v -> { try { done.put(v); } catch (InterruptedException e) { } });
    }

    public Seen look(BufferedImage p) throws InterruptedException {
        eye.show(p);
        var v = done.take();
        return new Seen(v.near(), v.width(), v.height(), v.change(), v.brightness(), v.grey());
    }

    @Override public void close() { eye.close(); }
}
