package app.sumopilot.desktop;

import java.awt.BasicStroke;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;

import javax.swing.JComponent;

/** Round stick that springs back to the centre when released. */
final class Joystick extends JComponent {
    /** x: -1 left .. 1 right, y: -1 back .. 1 forward */
    interface OnMove { void onMove(double x, double y); }

    private static final double DEAD_ZONE = 0.12;

    private final OnMove listener;
    private double x, y;

    Joystick(OnMove listener) {
        this.listener = listener;
        setPreferredSize(new Dimension(200, 200));
        MouseAdapter mouse = new MouseAdapter() {
            @Override public void mousePressed(MouseEvent e) { drag(e); }
            @Override public void mouseDragged(MouseEvent e) { drag(e); }
            @Override public void mouseReleased(MouseEvent e) { release(); }
        };
        addMouseListener(mouse);
        addMouseMotionListener(mouse);
    }

    void release() { push(0, 0); }

    void push(double nx, double ny) {
        x = nx;
        y = ny;
        repaint();
        listener.onMove(shape(x), shape(y));
    }

    private void drag(MouseEvent e) {
        double dx = (e.getX() - getWidth() / 2.0) / travel(), dy = (getHeight() / 2.0 - e.getY()) / travel();
        double length = Math.max(1, Math.hypot(dx, dy));
        push(dx / length, dy / length);
    }

    private double travel() { return Math.min(getWidth(), getHeight()) * 0.32; }

    /** Dead zone, then finer control near the centre. */
    private static double shape(double v) {
        double a = Math.abs(v);
        if (a < DEAD_ZONE) return 0;
        a = (a - DEAD_ZONE) / (1 - DEAD_ZONE);
        return Math.signum(v) * (0.4 * a + 0.6 * a * a);
    }

    @Override protected void paintComponent(Graphics g) {
        Graphics2D g2 = Look.smooth(g.create());
        double cx = getWidth() / 2.0, cy = getHeight() / 2.0, r = Math.min(cx, cy) - 2;
        g2.setStroke(new BasicStroke(2));
        g2.setColor(Look.PANEL);
        g2.fill(circle(cx, cy, r));
        g2.setColor(Look.LINE);
        g2.draw(circle(cx, cy, r));
        for (int[] d : new int[][] {{0, 1}, {0, -1}, {1, 0}, {-1, 0}})
            g2.draw(new Line2D.Double(cx + d[0] * r * .75, cy + d[1] * r * .75, cx + d[0] * r * .9, cy + d[1] * r * .9));
        g2.setColor(x == 0 && y == 0 ? Look.SHELL : Look.CIRCUIT);
        double length = Math.max(1, Math.hypot(x, y)); // keys and gamepads reach the corners
        g2.fill(circle(cx + x / length * travel(), cy - y / length * travel(), r * .34));
        g2.dispose();
    }

    private static Ellipse2D circle(double x, double y, double r) {
        return new Ellipse2D.Double(x - r, y - r, 2 * r, 2 * r);
    }
}
