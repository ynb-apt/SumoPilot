package app.sumopilot.robot;

/** How long a picture and the network take here. */
public final class Speed {
    public static void main(String[] a) throws Exception {
        World w = new World(2);
        try (var eyes = new app.sumopilot.desktop.Eyes()) {
            for (int k = 0; k < 4; k++) {
                long r = 0, n = 0;
                for (int i = 0; i < 15; i++) {
                    w.drive(1 / 15.0, 30, 10);
                    long t = System.nanoTime();
                    var p = w.picture(.9);
                    w.next();
                    long u = System.nanoTime();
                    eyes.look(p);
                    r += u - t;
                    n += System.nanoTime() - u;
                }
                System.out.printf("picture %d ms, network %d ms%n", r / 15000000, n / 15000000);
            }
        }
        System.exit(0);
    }
}
