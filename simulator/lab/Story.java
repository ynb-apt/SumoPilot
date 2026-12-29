package app.sumopilot.robot;

import java.awt.*;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.io.*;
import java.util.*;
import java.util.List;
import javax.imageio.ImageIO;

/**
 * Pictures that explain a recorded drive: what the camera saw, what the network made of it, and the map so far over the
 * true flat. Args: recording, folder, number of moments. Writes 00-camera.jpg, 00-depth.jpg, 00-map.png ..., story.json
 * and Simulation.png with the last moment.
 */
public final class Story {
    public static void main(String[] a) throws Exception {
        List<Replay.Frame> all = Replay.read(a[0]);
        World w = new World(Integer.parseInt(new File(a[0]).getName().split("-")[0]));
        int moments = Integer.parseInt(a[2]), done = 0;
        Compass c = new Compass(World.LENS);
        RoomMapper m = new RoomMapper(World.LENS);
        FloorView floor = new FloorView();
        Orders orders = new Orders(.3);
        Explorer explorer = new Explorer();
        Replay.Frame first = all.get(0), last = null;
        double before = 0, way = 0, planned = -9;
        boolean sure = true;
        List<double[]> pairs = new ArrayList<>();
        StringBuilder json = new StringBuilder("[");
        double end = all.get(all.size() - 1).t();
        for (int i = 0; i < all.size(); i++) {
            Replay.Frame f = all.get(i), next = all.get(Math.min(i + 1, all.size() - 1));
            double from = i == 0 ? f.t() : all.get(i - 1).t();
            orders.tell(f.t() - .2, next.speed(), next.turn());
            double[] told = orders.during(from, f.t());
            c.picture(f.grey(), 320, 240, told[0], told[1], f.t() - from);
            orders.seen(from, f.t(), c.seenRate());
            sure &= c.sure();
            if (i > 0) way += Math.hypot(f.x() - all.get(i - 1).x(), f.y() - all.get(i - 1).y());
            if (f.near() == null) continue;
            int h = f.near().length / f.w();
            floor.look(f.near(), f.w(), h);
            double dt = last == null ? 0 : f.t() - last.t();
            m.picture(f.grey(), 320, 240, f.near(), f.w(), h, floor, dt == 0 ? 0 : orders.during(last.t(), f.t())[0], dt, c.heading() - before, sure, c.rate());
            before = c.heading();
            last = f;
            sure = true;
            if (m.pose() == null) continue;
            pairs.add(new double[] {m.pose().x(), m.pose().y(), m.pose().heading(), f.x(), f.y(), f.h()});
            if (f.t() - planned > 1) {
                explorer.update(m.map(), m.pose(), f.t());
                planned = f.t();
            }
            if (f.t() < end * done / Math.max(1, moments - 1) - .1) continue;
            // As long as it has hardly moved, the place where it started tells how the map lies.
            double[] fit = way > 2 ? Replay.fit(pairs) : new double[] {first.x(), first.y(), first.h(), 1};
            BufferedImage camera = new BufferedImage(320, 240, BufferedImage.TYPE_BYTE_GRAY);
            camera.getRaster().setDataElements(0, 0, 320, 240, f.grey());
            BufferedImage depth = depth(f.near(), f.w(), h), map = map(w, m.map(), fit, pairs, explorer.way(), f);
            String name = String.format("%s/%02d-", a[1], done);
            ImageIO.write(camera, "jpg", new File(name + "camera.jpg"));
            ImageIO.write(depth, "jpg", new File(name + "depth.jpg"));
            ImageIO.write(map, "png", new File(name + "map.png"));
            double[] here = Replay.put(fit, m.pose().x(), m.pose().y());
            json.append(String.format(Locale.US, "%s{\"t\":%.0f,\"way\":%.1f,\"area\":%.1f,\"off\":%.2f,\"places\":%d,\"known\":%d,\"speed\":%d,\"turn\":%d,\"free\":%.1f}", done == 0 ? "" : ",", f.t(), way, m.map().area(),
                    Math.hypot(here[0] - f.x(), here[1] - f.y()), m.places(), m.recognised(), f.speed(), f.turn(), floor.clearance(0, .175)));
            if (++done == moments) sheet(camera, depth, map, a[1] + "/Simulation.png");
        }
        try (Writer out = new FileWriter(a[1] + "/story.json")) {
            out.write(json + "]");
        }
    }

    /** Red is near, blue is far. */
    private static BufferedImage depth(float[] near, int w, int h) {
        BufferedImage small = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        float[] order = near.clone();
        Arrays.sort(order);
        float least = order[order.length / 50], most = order[order.length * 49 / 50];
        for (int i = 0; i < near.length; i++) {
            float n = Math.max(0, Math.min(1, (near[i] - least) / Math.max(1e-6f, most - least)));
            small.setRGB(i % w, i / w, Color.HSBtoRGB(.66f * (1 - (float) Math.sqrt(n)), .82f, .55f + .4f * n));
        }
        BufferedImage out = new BufferedImage(320, 240, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.drawImage(small, 0, 0, 320, 240, null);
        return out;
    }

    private static BufferedImage map(World w, RoomMap map, double[] fit, List<double[]> pairs, double[] plan, Replay.Frame at) {
        BufferedImage p = w.plan();
        Graphics2D g = p.createGraphics();
        for (int r = 0; r < map.height; r++) for (int k = 0; k < map.width; k++) {
            RoomMap.Kind kind = map.at(k, r);
            if (kind == RoomMap.Kind.UNKNOWN) continue;
            double[] q = Replay.put(fit, map.left + (k + .5) * RoomMap.CELL, map.bottom + (r + .5) * RoomMap.CELL);
            int px = (int) (q[0] * 100), py = (int) ((w.depth - q[1]) * 100);
            if (px < 0 || py < 0 || px >= p.getWidth() || py >= p.getHeight()) continue;
            boolean wall = kind == RoomMap.Kind.WALL;
            g.setColor(wall ? new Color(214, 40, 30) : new Color(190, 236, 210));
            if (!wall && (p.getRGB(px, py) & 0xFF) < 0xA0) continue; // the furniture stays visible
            g.fillRect(px - 3, py - 3, 6, 6);
        }
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        Path2D path = new Path2D.Double();
        for (double[] q : pairs) {
            double x = q[3] * 100, y = (w.depth - q[4]) * 100;
            if (path.getCurrentPoint() == null) path.moveTo(x, y);
            else path.lineTo(x, y);
        }
        g.setColor(new Color(20, 70, 210));
        g.setStroke(new BasicStroke(2.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(path);
        if (plan.length > 3) {
            Path2D goal = new Path2D.Double();
            for (int i = 0; i < plan.length; i += 2) {
                double[] q = Replay.put(fit, plan[i], plan[i + 1]);
                if (i == 0) goal.moveTo(q[0] * 100, (w.depth - q[1]) * 100);
                else goal.lineTo(q[0] * 100, (w.depth - q[1]) * 100);
            }
            g.setColor(new Color(240, 130, 0));
            g.setStroke(new BasicStroke(3, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1, new float[] {3, 8}, 0));
            g.draw(goal);
            g.fill(new java.awt.geom.Ellipse2D.Double(goal.getCurrentPoint().getX() - 7, goal.getCurrentPoint().getY() - 7, 14, 14));
        }
        g.translate(at.x() * 100, (w.depth - at.y()) * 100);
        g.rotate(at.h());
        Path2D arrow = new Path2D.Double();
        arrow.moveTo(0, -19);
        arrow.lineTo(13, 13);
        arrow.lineTo(0, 6);
        arrow.lineTo(-13, 13);
        arrow.closePath();
        g.setColor(new Color(20, 70, 210));
        g.fill(arrow);
        g.setColor(Color.WHITE);
        g.setStroke(new BasicStroke(2));
        g.draw(arrow);
        return p;
    }

    private static void sheet(BufferedImage camera, BufferedImage depth, BufferedImage map, String file) throws IOException {
        int mapWidth = 1240, mapHeight = map.getHeight() * mapWidth / map.getWidth();
        BufferedImage out = new BufferedImage(2000, Math.max(1100, mapHeight + 180), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, 2000, 3000);
        g.drawImage(camera, 40, 55, 640, 480, null);
        g.drawImage(depth, 40, 590, 640, 480, null);
        g.drawImage(map, 720, 55, mapWidth, mapHeight, null);
        g.setColor(Color.BLACK);
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 23));
        g.drawString("1. Was der Roboter sieht (nachgestellt)", 40, 40);
        g.drawString("2. Was die KI daraus macht: rot nah, blau fern", 40, 576);
        g.drawString("3. Die erfundene Wohnung von oben und seine Karte", 720, 40);
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 21));
        int y = mapHeight + 95;
        g.drawString("Grau: echte Möbel.   Rot: was er für Wand hält.   Grün: freier Boden auf seiner Karte.", 720, y);
        g.drawString("Blau: gefahrener Weg und Roboter.   Orange: sein nächstes Ziel.", 720, y + 34);
        ImageIO.write(out, "png", new File(file));
    }
}
