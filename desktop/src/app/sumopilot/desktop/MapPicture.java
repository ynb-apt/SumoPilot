package app.sumopilot.desktop;

import static app.sumopilot.desktop.Text.t;

import app.sumopilot.robot.RoomMap;
import app.sumopilot.robot.RoomMap.Pose;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.awt.image.BufferedImage;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/** Draws the map, on the screen and as a file. */
final class MapPicture {
    private MapPicture() {}

    private record Colours(int floor, int wall, Color grid, Color path, Color robot, Color text) {}

    private static final Colours SCREEN = new Colours(0xFF39453A, 0xFFEFEBD3, new Color(0x26EFEBD3, true), new Color(0x55C878),
            new Color(0xFF9B82), Look.DIM);
    private static final Colours PAPER = new Colours(0xFFE6EFE4, 0xFF1C221A, new Color(0x22000000, true), new Color(0x2E8B4F),
            new Color(0xC8372D), new Color(0x3A4038));

    /** @param x @param y @param w @param h the room for it; the map is scaled to fit */
    static void draw(Graphics2D g, Mapping.View view, double x, double y, double w, double h) {
        draw(g, view, x, y, w, h, 90, SCREEN);
    }

    private static void draw(Graphics2D g, Mapping.View view, double x, double y, double w, double h, double most, Colours colours) {
        RoomMap map = view.map();
        double cell = Math.min(Math.min(w / map.width, h / map.height), most * RoomMap.CELL), metre = cell / RoomMap.CELL;
        double x0 = x + (w - map.width * cell) / 2, y1 = y + (h + map.height * cell) / 2; // lower left corner
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        AffineTransform fit = new AffineTransform(cell, 0, 0, cell, x0, y1 - map.height * cell);
        g.drawImage(layer(map, RoomMap.Kind.FREE, colours.floor), fit, null);
        g.setColor(colours.grid);
        g.setStroke(new BasicStroke(1));
        for (double m = Math.ceil(map.left); m < map.left + map.width * RoomMap.CELL; m++) {
            double at = x0 + (m - map.left) * metre;
            g.draw(new Line2D.Double(at, y1 - map.height * cell, at, y1));
        }
        for (double m = Math.ceil(map.bottom); m < map.bottom + map.height * RoomMap.CELL; m++) {
            double at = y1 - (m - map.bottom) * metre;
            g.draw(new Line2D.Double(x0, at, x0 + map.width * cell, at));
        }
        g.drawImage(layer(map, RoomMap.Kind.WALL, colours.wall), fit, null);

        Path2D path = new Path2D.Double();
        for (Pose p : map.path) {
            double px = x0 + (p.x() - map.left) * metre, py = y1 - (p.y() - map.bottom) * metre;
            if (path.getCurrentPoint() == null) path.moveTo(px, py);
            else path.lineTo(px, py);
        }
        g.setColor(colours.path);
        g.setStroke(new BasicStroke((float) Math.max(1.2, metre * .015), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(path);
        double r = Math.max(6, metre * .09);
        double[] way = view.way();
        if (way.length >= 4 && colours == SCREEN) { // where the patrol wants to go
            Path2D ahead = new Path2D.Double();
            for (int i = 0; i < way.length; i += 2) {
                double px = x0 + (way[i] - map.left) * metre, py = y1 - (way[i + 1] - map.bottom) * metre;
                if (i == 0) ahead.moveTo(px, py);
                else ahead.lineTo(px, py);
            }
            g.setColor(colours.robot);
            g.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND, 1, new float[] {3, 4}, 0));
            g.draw(ahead);
            Point2D end = ahead.getCurrentPoint();
            g.draw(new Ellipse2D.Double(end.getX() - r * .5, end.getY() - r * .5, r, r));
            g.setColor(colours.path);
            g.setStroke(new BasicStroke((float) Math.max(1.2, metre * .015), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        }
        if (!map.path.isEmpty()) {
            Pose p = map.path.get(0);
            double px = x0 + (p.x() - map.left) * metre, py = y1 - (p.y() - map.bottom) * metre;
            g.draw(new Ellipse2D.Double(px - r * .7, py - r * .7, r * 1.4, r * 1.4));
        }
        Pose p = view.pose();
        Path2D arrow = new Path2D.Double();
        arrow.moveTo(0, -r * 1.3);
        arrow.lineTo(r, r);
        arrow.lineTo(0, r * .5);
        arrow.lineTo(-r, r);
        arrow.closePath();
        AffineTransform place = AffineTransform.getTranslateInstance(x0 + (p.x() - map.left) * metre, y1 - (p.y() - map.bottom) * metre);
        place.rotate(p.heading());
        g.setColor(colours.robot);
        if (view.sure()) g.fill(place.createTransformedShape(arrow));
        else g.draw(place.createTransformedShape(arrow));
    }

    private static BufferedImage layer(RoomMap map, RoomMap.Kind kind, int colour) {
        BufferedImage out = new BufferedImage(map.width, map.height, BufferedImage.TYPE_INT_ARGB);
        for (int row = 0; row < map.height; row++) {
            for (int column = 0; column < map.width; column++) {
                if (map.at(column, row) == kind) out.setRGB(column, map.height - 1 - row, colour);
                // The floor goes on below the walls, else there would be a gap between them.
                else if (kind == RoomMap.Kind.FREE && map.at(column, row) == RoomMap.Kind.WALL) out.setRGB(column, map.height - 1 - row, colour);
            }
        }
        return out;
    }

    /** One picture for printing or sending, with title, scale and legend. */
    static BufferedImage paper(Mapping.View view) {
        RoomMap map = view.map();
        double metre = Math.min(200, 4000 / (Math.max(map.width, map.height) * RoomMap.CELL));
        int border = 60, head = 110, foot = 130;
        int w = (int) Math.max(900, map.width * RoomMap.CELL * metre) + 2 * border, h = (int) (map.height * RoomMap.CELL * metre);
        BufferedImage out = new BufferedImage(w, head + h + foot, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, w, out.getHeight());
        draw(g, view, border, head, w - 2 * border, h, metre, PAPER);
        g.setColor(PAPER.text);
        g.setFont(Look.font(34, true));
        g.drawString(t("Map of the room"), border, 58);
        g.setFont(Look.font(18, false));
        g.drawString(LocalDateTime.now().format(DateTimeFormatter.ofPattern(t("d MMMM yyyy, HH:mm"), Text.LOCALE)) + "  ·  "
                + t("{0} of free floor seen", area(map)), border, 88);
        int y = head + h + 40;
        g.setStroke(new BasicStroke(3));
        g.drawLine(border, y, border + (int) metre, y);
        g.drawLine(border, y - 7, border, y + 7);
        g.drawLine(border + (int) metre, y - 7, border + (int) metre, y + 7);
        g.drawString("1 m", (int) (border + metre + 14), y + 6);
        int x = (int) (border + metre + 80);
        x = legend(g, x, y, new Color(PAPER.wall), t("wall, furniture"));
        x = legend(g, x, y, new Color(PAPER.floor), t("free floor"));
        x = legend(g, x, y, PAPER.path, t("path, circle = start"));
        legend(g, x, y, PAPER.robot, t("robot"));
        g.setFont(Look.font(15, false));
        g.drawString(t("Estimated from the camera picture. Sizes may be off by 10 to 20 %."), border, y + 50);
        g.dispose();
        return out;
    }

    private static int legend(Graphics2D g, int x, int y, Color colour, String text) {
        g.setColor(colour);
        g.fillRect(x, y - 9, 18, 18);
        g.setColor(PAPER.text);
        g.drawString(text, x + 26, y + 6);
        return x + 26 + g.getFontMetrics().stringWidth(text) + 28;
    }

    static String area(RoomMap map) { return Text.number("%.0f m²", map.area()); }
}
