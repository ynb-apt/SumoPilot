package app.sumopilot.robot;
import java.awt.image.BufferedImage;
/** A sheet of recorded pictures: file, output, first, step. */
public final class Show {
    public static void main(String[] a) throws Exception {
        var f = Replay.read(a[0]);
        int from = Integer.parseInt(a[2]), step = Integer.parseInt(a[3]);
        BufferedImage s = new BufferedImage(6 * 320, 4 * 240, BufferedImage.TYPE_BYTE_GRAY);
        for (int i = 0; i < 24 && from + i * step < f.size(); i++) {
            byte[] g = f.get(from + i * step).grey();
            s.getRaster().setDataElements(i % 6 * 320, i / 6 * 240, 320, 240, g);
            s.createGraphics().drawString(String.format("%d  %d/%d", from + i * step, f.get(from + i * step).speed(), f.get(from + i * step).turn()), i % 6 * 320 + 6, i / 6 * 240 + 16);
        }
        javax.imageio.ImageIO.write(s, "png", new java.io.File(a[1]));
    }
}
