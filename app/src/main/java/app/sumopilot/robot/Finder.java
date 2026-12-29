package app.sumopilot.robot;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Looks for a Jumping Sumo among the neighbours in the phone's Wi-Fi. */
public final class Finder {
    private Finder() {}

    private static final int CONNECT_TIMEOUT_MS = 700;

    /**
     * Tries the discovery port of every address around ours once. Blocks for a few seconds.
     * @param prefix network prefix length; networks larger than /22 are only searched nearby
     * @return an open connection for {@link SumoClient}, or null. It is handed on instead of being
     *         closed because the robot expects a greeting on every connection.
     */
    public static Socket find(InetAddress own, int prefix, SumoClient.Binder binder) {
        byte[] a = own.getAddress();
        if (a.length != 4) return null;
        int hosts = 1 << (32 - (prefix < 22 ? 24 : Math.min(prefix, 30)));
        int self = (a[0] & 0xff) << 24 | (a[1] & 0xff) << 16 | (a[2] & 0xff) << 8 | (a[3] & 0xff);
        int base = self & -hosts;

        List<Integer> candidates = new ArrayList<>();
        for (int i = 1; i < hosts - 1; i++) if (base + i != self) candidates.add(base + i);

        AtomicReference<Socket> found = new AtomicReference<>();
        ExecutorService pool = Executors.newFixedThreadPool(64);
        for (int address : candidates) {
            pool.execute(() -> {
                if (found.get() != null) return;
                Socket s = new Socket();
                try {
                    if (binder != null) binder.bind(s);
                    s.connect(new InetSocketAddress(address(address), Protocol.DISCOVERY_PORT),
                            CONNECT_TIMEOUT_MS);
                    if (found.compareAndSet(null, s)) return;
                } catch (IOException ignored) {
                    // nobody there, or not a robot
                }
                close(s);
            });
        }
        pool.shutdown();
        try {
            pool.awaitTermination(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return found.get();
    }

    public static void close(Socket s) {
        try {
            s.close();
        } catch (IOException ignored) {
            // nothing left to do
        }
    }

    private static InetAddress address(int a) throws UnknownHostException {
        return InetAddress.getByAddress(
                new byte[] {(byte) (a >>> 24), (byte) (a >>> 16), (byte) (a >>> 8), (byte) a});
    }
}
