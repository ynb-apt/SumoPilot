package app.sumopilot.desktop;

import static app.sumopilot.desktop.Text.t;

import app.sumopilot.robot.BallTracker;
import app.sumopilot.robot.BallTracker.Ball;

import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Cursor;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import javax.imageio.ImageIO;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

/** Shows the newest camera picture, uncropped, and short messages. The controls lie on top. */
final class VideoPanel extends JPanel {
    private record Arrival(byte[] jpeg, long at) {}

    /** @param shown the picture for the eyes, see {@link Enhancer} */
    private record Frame(byte[] jpeg, BufferedImage picture, BufferedImage shown, BallTracker tracker, Ball ball, long arrived) {}

    private final AtomicReference<Arrival> pending = new AtomicReference<>();
    private final Timer messageEnd = new Timer(3500, e -> say(null));
    private volatile Frame frame;
    /** Sharper and brighter picture, or the robot's own. */
    volatile boolean enhance = true;
    private long measured;
    private double ownDelay;
    private final ArrayDeque<Long> recent = new ArrayDeque<>();
    private String message, hint;
    /** Height of the messages; lower when something else is above them. */
    int messageAt = 92;
    private volatile BallTracker tracker;
    private Consumer<Ball> onBall;
    private Runnable onPick;
    private volatile Consumer<BufferedImage> watcher;
    private double[] floor; // free floor per column, null unless on patrol

    VideoPanel() {
        super(new BorderLayout());
        setBackground(Look.INK);
        messageEnd.setRepeats(false);
        Thread decoder = new Thread(this::decode, "video-decoder");
        decoder.setDaemon(true);
        decoder.start();
        addMouseListener(new MouseAdapter() {
            @Override public void mousePressed(MouseEvent e) {
                if (onPick != null && frame != null) pick(e.getX(), e.getY());
            }
        });
    }

    // ---- following a ball ----

    /**
     * Lets the user click on something in the picture.
     * @param then called after the click, {@link #track} has the result
     */
    void letPick(Runnable then) {
        onPick = then;
        setCursor(Cursor.getPredefinedCursor(then != null ? Cursor.CROSSHAIR_CURSOR : Cursor.DEFAULT_CURSOR));
    }

    private int pickedX, pickedY;

    private void pick(int x, int y) {
        BufferedImage p = frame.picture;
        double scale = scale(p);
        pickedX = (int) ((x - (getWidth() - p.getWidth() * scale) / 2) / scale);
        pickedY = (int) ((y - (getHeight() - p.getHeight() * scale) / 2) / scale);
        if (pickedX >= 0 && pickedY >= 0 && pickedX < p.getWidth() && pickedY < p.getHeight()) onPick.run();
    }

    /** @param onBall gets the ball's position with every new picture, null when it is not in it */
    void track(Consumer<Ball> onBall) throws BallTracker.UnsuitableException {
        BufferedImage p = frame.picture;
        tracker = BallTracker.pick(pixels(p), p.getWidth(), p.getHeight(), pickedX, pickedY);
        this.onBall = onBall;
    }

    void stopTracking() {
        tracker = null;
        onBall = null;
        hint = null;
        repaint();
    }

    /** Stays until replaced, unlike {@link #say}. */
    void hint(String text) {
        hint = text;
        repaint();
    }

    String hint() { return hint; }

    private static int[] pixels(BufferedImage p) {
        return p.getRGB(0, 0, p.getWidth(), p.getHeight(), null, 0, p.getWidth());
    }

    private double scale(BufferedImage p) {
        return Math.min((double) getWidth() / p.getWidth(), (double) getHeight() / p.getHeight());
    }

    /** @param watcher gets every new picture on a background thread, null for none */
    void watch(Consumer<BufferedImage> watcher) {
        this.watcher = watcher;
        floor = null;
        repaint();
    }

    /** Colours the floor. @param freeUpTo for each column, 0 top .. 1 bottom; null for nothing */
    void showFloor(double[] freeUpTo) {
        floor = freeUpTo;
        repaint();
    }

    // ---- pictures and messages ----

    /** Called from any thread. Pictures arriving faster than they can be decoded are skipped. */
    void show(byte[] jpeg) {
        synchronized (pending) {
            pending.set(new Arrival(jpeg, System.nanoTime()));
            pending.notify();
        }
    }

    private void decode() {
        ImageIO.setUseCache(false);
        Enhancer enhancer = new Enhancer();
        while (true) {
            Arrival next;
            try {
                synchronized (pending) {
                    while ((next = pending.getAndSet(null)) == null) pending.wait();
                }
                byte[] jpeg = next.jpeg;
                BufferedImage picture = ImageIO.read(new ByteArrayInputStream(jpeg));
                if (picture == null) continue;
                Consumer<BufferedImage> w = watcher;
                if (w != null) w.accept(picture);
                BallTracker t = tracker;
                Ball ball = t == null ? null : t.find(pixels(picture), picture.getWidth(), picture.getHeight());
                Frame f = new Frame(jpeg, picture, enhance ? enhancer.enhance(picture, jpeg) : picture, t, ball, next.at);
                SwingUtilities.invokeLater(() -> {
                    frame = f;
                    recent.add(f.arrived);
                    if (f.tracker != null && f.tracker == tracker) onBall.accept(f.ball);
                    repaint();
                });
            } catch (IOException | RuntimeException e) {
                // a damaged picture; the next one follows shortly
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    /** Pictures shown during the last second. */
    int perSecond() {
        while (!recent.isEmpty() && System.nanoTime() - recent.peek() > 1_000_000_000L) recent.poll();
        return recent.size();
    }

    /** Milliseconds from the arrival of a picture until it is on the screen. */
    int ownDelay() { return (int) Math.round(ownDelay); }

    void reset() {
        frame = null;
        recent.clear();
        letPick(null);
        stopTracking();
        watch(null);
        say(null);
    }

    void say(String text) {
        message = text;
        if (text != null) messageEnd.restart();
        repaint();
    }

    String message() { return message; }

    byte[] jpeg() { return frame == null ? null : frame.jpeg; }

    /** Milliseconds since the newest picture arrived. From any thread. */
    long pictureAge() {
        Frame f = frame;
        return f == null ? Long.MAX_VALUE : (System.nanoTime() - f.arrived) / 1_000_000;
    }

    BufferedImage picture() { return frame == null ? null : frame.picture; }

    @Override protected void paintComponent(Graphics g) {
        super.paintComponent(g);
        Graphics2D g2 = Look.smooth(g.create());
        if (frame == null) {
            centred(g2, t("Waiting for the camera picture …"), getHeight() / 2, false);
        } else {
            BufferedImage p = frame.picture;
            double scale = scale(p);
            int w = (int) Math.round(p.getWidth() * scale), h = (int) Math.round(p.getHeight() * scale);
            g2.drawImage(frame.shown, (getWidth() - w) / 2, (getHeight() - h) / 2, w, h, null);
            if (floor != null) {
                double left = (getWidth() - w) / 2.0, top = (getHeight() - h) / 2.0, step = (double) w / floor.length;
                Path2D area = new Path2D.Double();
                area.moveTo(left, top + h);
                for (int i = 0; i < floor.length; i++) area.lineTo(left + (i + .5) * step, top + floor[i] * h);
                area.lineTo(left + w, top + h);
                area.closePath();
                g2.setColor(new java.awt.Color(0x5557C97A, true));
                g2.fill(area);
            }
            if (frame.ball != null && frame.tracker == tracker) {
                double r = frame.ball.size() * w / 2 + 6;
                Ellipse2D ring = new Ellipse2D.Double((getWidth() - w) / 2.0 + frame.ball.x() * w - r,
                        (getHeight() - h) / 2.0 + frame.ball.y() * w - r, 2 * r, 2 * r);
                g2.setStroke(new BasicStroke(6));
                g2.setColor(Look.INK);
                g2.draw(ring);
                g2.setStroke(new BasicStroke(3));
                g2.setColor(Look.SHELL);
                g2.draw(ring);
            }
        }
        String text = message != null ? message : hint;
        if (text != null) centred(g2, text, messageAt, true);
        g2.dispose();
        if (frame != null && frame.arrived != measured) {
            measured = frame.arrived;
            SwingUtilities.invokeLater(() -> { // after the buttons are painted, too
                getToolkit().sync(); // otherwise X11 may hold the finished picture back
                double took = (System.nanoTime() - measured) / 1e6;
                ownDelay = ownDelay == 0 ? took : ownDelay * .8 + took * .2;
            });
        }
    }

    private void centred(Graphics2D g, String text, int y, boolean box) {
        g.setFont(Look.font(15, false));
        FontMetrics m = g.getFontMetrics();
        int w = m.stringWidth(text), x = (getWidth() - w) / 2;
        if (box) {
            g.setColor(new java.awt.Color(0xE611150F, true));
            g.fillRoundRect(x - 16, y - m.getAscent() - 9, w + 32, m.getHeight() + 18, 18, 18);
        }
        g.setColor(Look.SHELL);
        g.drawString(text, x, y);
    }
}
