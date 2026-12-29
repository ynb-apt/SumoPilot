package app.sumopilot.desktop;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.LayoutManager;
import java.awt.RenderingHints;
import java.awt.event.ActionListener;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.List;

import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.UIManager;
import javax.swing.border.Border;

/** Colours, buttons and the icon; the same look as the phone app. */
final class Look {
    private Look() {}

    static final Color INK = new Color(0x11150F), PANEL = new Color(0xB311150F, true),
            LINE = new Color(0x66EFEBD3, true), SHELL = new Color(0xEFEBD3), DIM = new Color(0xB9B8A2),
            CIRCUIT = new Color(0x55C878), WARNING = new Color(0xFF9B82), STOP = new Color(0xC8372D);

    static Font font(float size, boolean bold) {
        return new Font(Font.SANS_SERIF, bold ? Font.BOLD : Font.PLAIN, 1).deriveFont(size);
    }

    /** Colours for the few standard Swing parts we use. */
    static void install() {
        Color menu = new Color(0x23291F);
        for (String part : new String[] {"PopupMenu", "Menu", "MenuItem", "OptionPane", "Panel"}) {
            UIManager.put(part + ".background", menu);
            UIManager.put(part + ".foreground", SHELL);
            UIManager.put(part + ".selectionBackground", CIRCUIT);
            UIManager.put(part + ".selectionForeground", INK);
            UIManager.put(part + ".font", font(14, false));
        }
        UIManager.put("OptionPane.messageForeground", SHELL);
        UIManager.put("ToolTip.background", menu);
        UIManager.put("ToolTip.foreground", SHELL);
        UIManager.put("ToolTip.font", font(13, false));
        UIManager.put("ToolTip.border", BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(new Color(0x5E6353)),
                BorderFactory.createEmptyBorder(5, 8, 5, 8)));
        UIManager.put("Separator.foreground", new Color(0x5E6353));
        UIManager.put("Separator.background", menu);
        UIManager.put("PopupMenu.border", BorderFactory.createLineBorder(new Color(0x5E6353)));
        Border roomy = BorderFactory.createEmptyBorder(6, 10, 6, 10);
        UIManager.put("Menu.border", roomy);
        UIManager.put("MenuItem.border", roomy);
        UIManager.put("Menu.borderPainted", false);
        UIManager.put("MenuItem.borderPainted", false);
    }

    static JLabel label(String text, float size, Color color) {
        JLabel l = new JLabel(text);
        l.setFont(font(size, false));
        l.setForeground(color);
        l.setAlignmentX(0);
        return l;
    }

    static Button control(String text, String key, ActionListener action) {
        return new Button(text, key, PANEL, SHELL, 14, action);
    }

    static Button primary(String text, String key, ActionListener action) {
        return new Button(text, key, CIRCUIT, INK, 15, action);
    }

    static final class Button extends JButton {
        private final Color fill;
        private final String key;

        /** @param key keyboard shortcut shown in the corner, may be null */
        Button(String text, String key, Color fill, Color ink, float size, ActionListener action) {
            super(text);
            this.fill = fill;
            this.key = key;
            setFont(font(size, fill != PANEL));
            setForeground(ink);
            setContentAreaFilled(false);
            setFocusPainted(false);
            setBorder(BorderFactory.createEmptyBorder(10, 14, 10, 14));
            setAlignmentX(0);
            addActionListener(action);
        }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = smooth(g.create());
            Color c = fill;
            if (getModel().isPressed()) c = c == PANEL ? LINE : c.darker();
            else if (getModel().isRollover()) c = c == PANEL ? new Color(0xD93A4235, true) : c.brighter();
            g2.setColor(c);
            g2.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 16, 16);
            g2.setColor(isFocusOwner() ? SHELL : fill == PANEL ? LINE : c);
            g2.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 16, 16);
            if (key != null) {
                g2.setFont(font(10, false));
                g2.setColor(fill == PANEL ? DIM : getForeground());
                g2.drawString(key, getWidth() - 6 - g2.getFontMetrics().stringWidth(key), 13);
            }
            g2.dispose();
            super.paintComponent(g);
        }
    }

    static Graphics2D smooth(Graphics g) {
        Graphics2D g2 = (Graphics2D) g;
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        return g2;
    }

    /** Dark rounded background for text on top of the camera picture. */
    static JPanel plate(LayoutManager layout) {
        JPanel p = new JPanel(layout) {
            @Override protected void paintComponent(Graphics g) {
                Graphics2D g2 = smooth(g.create());
                g2.setColor(PANEL);
                g2.fillRoundRect(0, 0, getWidth(), getHeight(), 16, 16);
                g2.dispose();
            }
        };
        p.setOpaque(false);
        return p;
    }

    /** The robot seen from the front, drawn on a 108 x 108 grid. */
    static JLabel robotPicture(int size) {
        JLabel l = new JLabel() {
            @Override protected void paintComponent(Graphics g) {
                Graphics2D g2 = smooth(g.create());
                drawRobot(g2, size);
                g2.dispose();
            }
        };
        l.setPreferredSize(new Dimension(size, size));
        return l;
    }

    private static void drawRobot(Graphics2D g, int size) {
        g.scale(size / 62.0, size / 62.0);
        g.translate(-23, -23);
        g.setColor(CIRCUIT);
        g.fillRect(34, 51, 40, 6);
        g.setColor(SHELL);
        g.fillRoundRect(23, 34, 12, 40, 8, 8);
        g.fillRoundRect(73, 34, 12, 40, 8, 8);
        g.fillOval(39, 39, 30, 30);
        g.setColor(INK);
        g.fillOval(46, 46, 16, 16);
        g.setColor(CIRCUIT);
        g.fill(new java.awt.geom.Ellipse2D.Double(50.5, 50.5, 7, 7));
    }

    static BufferedImage icon(int size) {
        BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = smooth(image.createGraphics());
        g.setColor(INK);
        g.fillRoundRect(0, 0, size, size, size * 2 / 5, size * 2 / 5);
        g.translate(size * .1, size * .1);
        drawRobot(g, size * 4 / 5);
        g.dispose();
        return image;
    }

    static List<BufferedImage> icons() { return List.of(icon(16), icon(32), icon(64), icon(256)); }

    /** Writes the icon file for the installer. */
    public static void main(String[] args) throws IOException {
        ImageIO.write(icon(256), "png", new File(args[0]));
    }
}
