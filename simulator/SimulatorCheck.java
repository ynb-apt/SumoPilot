package app.sumopilot.robot;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Drives a running simulator through every command. Plain main(), run with a JDK. */
public final class SimulatorCheck {
    public static void main(String[] args) throws Exception {
        AtomicInteger frames = new AtomicInteger(), bad = new AtomicInteger();
        AtomicInteger battery = new AtomicInteger(-1), link = new AtomicInteger(-1);
        AtomicInteger posture = new AtomicInteger(-1), connects = new AtomicInteger();
        AtomicReference<SumoClient.End> end = new AtomicReference<>();
        SumoClient c = new SumoClient(args[0], null, new SumoClient.Listener() {
            public void onConnected() { connects.incrementAndGet(); }
            public void onDisconnected(SumoClient.End r) { end.set(r); }
            public void onVideoFrame(byte[] j) {
                frames.incrementAndGet();
                try {
                    if (javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(j)).getWidth() != 640)
                        bad.incrementAndGet();
                } catch (Exception e) { bad.incrementAndGet(); }
            }
            public void onBattery(int p) { battery.set(p); }
            public void onLinkQuality(int q) { link.set(q); }
            public void onPosture(int p) { posture.set(p); }
            public void onAlert(int a) {}
            public void onJumpProblem(int p) {}
            public void onJumpLoad(int l) {}
        });
        c.connect();
        Thread.sleep(2500);
        c.drive(60, -30);
        Thread.sleep(500);
        c.drive(-500, 0);
        Thread.sleep(300);
        c.drive(0, 0);
        for (int i = 0; i < 2; i++) c.jump(i);
        for (int i = 0; i < 3; i++) c.posture(i);
        for (int i = 1; i < 10; i++) c.animation(i);
        c.turnBy(90);
        c.turnBy(-90);
        c.volume(40);
        Thread.sleep(6000);
        c.emergencyStop();
        Thread.sleep(500);
        c.drive(50, 50);
        Thread.sleep(200);
        c.close();
        Thread.sleep(1000);
        System.out.printf("connects=%d battery=%d link=%d posture=%d frames=%d bad=%d end=%s%n",
                connects.get(), battery.get(), link.get(), posture.get(), frames.get(), bad.get(), end.get());
    }
}
