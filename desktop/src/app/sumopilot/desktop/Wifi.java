package app.sumopilot.desktop;

import static app.sumopilot.desktop.Text.t;

import java.io.IOException;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;

/**
 * Moves this computer to the robot's Wi-Fi and back, using NetworkManager (Linux). The profile
 * for the robot is temporary and gets deleted afterwards. All methods block.
 */
final class Wifi {
    /** Its message is meant for the user. */
    static final class Problem extends Exception {
        Problem(String message) { super(message); }
    }

    interface Chooser { String choose(List<String> names); }

    private static final String PROFILE = "SumoPilot-Roboter", ROBOT_PREFIX = "JumpingSumo";
    private static final int SCAN_MS = 45_000;

    private volatile Process running;
    private volatile BooleanSupplier wanted = () -> true;
    private String previous = "";
    private boolean joined;
    private String robot = "";

    /** Without NetworkManager the user has to pick the robot's Wi-Fi in the system settings. */
    static boolean canSwitch() {
        try {
            return new Wifi().nmcli("-g", "RUNNING", "general").equals("running");
        } catch (Problem e) {
            return false;
        }
    }

    /** @param wanted turns false when the user cancels; follow up with {@link #cancel} */
    synchronized void joinRobot(BooleanSupplier wanted, Chooser chooser) throws Problem {
        this.wanted = wanted;
        try {
            if (!nmcli("radio", "wifi").equals("enabled")) throw new Problem(t("Please switch Wi-Fi on first."));
            if (ssid().startsWith(ROBOT_PREFIX)) return; // the user connected by hand
            String device = lines("-g", "TYPE,DEVICE", "device").stream().filter(l -> l.startsWith("wifi:"))
                    .map(l -> l.substring(5)).findFirst()
                    .orElseThrow(() -> new Problem(t("This computer has no Wi-Fi.")));
            robot = choose(device, chooser);
            // When joining again after a lost connection, the usual Wi-Fi is already known.
            if (!joined) previous = lines("-g", "DEVICE,UUID", "connection", "show", "--active").stream()
                    .filter(l -> l.startsWith(device + ":")).map(l -> l.substring(device.length() + 1))
                    .findFirst().orElse("");
            forget();
            joined = true;
            nmcli("connection", "add", "save", "no", "type", "wifi", "con-name", PROFILE, "ifname", device,
                    "ssid", robot, "connection.autoconnect", "no", "ipv6.method", "disabled",
                    // The robot has no internet: a network cable, if any, stays in charge of that.
                    "ipv4.never-default", "yes", "ipv4.ignore-auto-dns", "yes", "ipv4.route-metric", "50",
                    // Saving power would delay the pictures.
                    "802-11-wireless.powersave", "2");
            nmcli("-w", "45", "connection", "up", "id", PROFILE);
        } finally {
            this.wanted = () -> true;
        }
    }

    private String choose(String device, Chooser chooser) throws Problem {
        long deadline = System.nanoTime() + SCAN_MS * 1_000_000L;
        do {
            List<String> robots = lines("-g", "SSID", "device", "wifi", "list", "ifname", device, "--rescan", "yes")
                    .stream().map(Wifi::unescape).filter(s -> s.startsWith(ROBOT_PREFIX))
                    .distinct().collect(Collectors.toList());
            if (robots.size() == 1) return robots.get(0);
            if (joined && robots.contains(robot)) return robot;
            if (!robots.isEmpty()) {
                String choice = chooser.choose(robots);
                if (choice == null) throw new Problem(t("No robot chosen."));
                return choice;
            }
            sleep(1000);
        } while (System.nanoTime() < deadline);
        throw new Problem(t("No robot found. Is it switched on and nearby?"));
    }

    /** Stops a {@link #joinRobot} running in another thread. */
    void cancel() {
        Process p = running;
        if (p != null && !wanted.getAsBoolean()) p.destroy();
    }

    /** Returns to the Wi-Fi from before. Does nothing if we did not leave it. */
    synchronized void leave(boolean wait) {
        if (!joined) return;
        joined = false;
        if (!previous.isEmpty()) try {
            nmcli("-w", wait ? "40" : "0", "connection", "up", "uuid", previous);
        } catch (Problem e) {
            // out of range by now; NetworkManager picks another known Wi-Fi by itself
        }
        forget();
    }

    private void forget() {
        try {
            nmcli("connection", "delete", "id", PROFILE);
        } catch (Problem e) {
            // it did not exist
        }
    }

    /** Name of the current Wi-Fi, or "". */
    static String currentSsid() {
        try {
            return new Wifi().ssid();
        } catch (Problem e) {
            return "";
        }
    }

    private String ssid() throws Problem {
        return lines("-g", "ACTIVE,SSID", "device", "wifi", "list", "--rescan", "no").stream()
                .filter(l -> l.startsWith("yes:")).map(l -> unescape(l.substring(4))).findFirst().orElse("");
    }

    /** Networks this computer is in, leaving out containers, virtual machines and VPNs. */
    static List<InterfaceAddress> localNetworks() {
        List<InterfaceAddress> all = new ArrayList<>();
        try {
            for (NetworkInterface n : NetworkInterface.networkInterfaces().collect(Collectors.toList())) {
                if (!n.isUp() || n.isLoopback() || n.isPointToPoint()
                        || n.getName().matches("(docker|br-|veth|virbr|vmnet|vbox|tailscale|tun|tap|wg).*")) continue;
                for (InterfaceAddress a : n.getInterfaceAddresses())
                    if (a.getAddress().getAddress().length == 4) all.add(a);
            }
        } catch (SocketException e) {
            // treated like having no network
        }
        return all;
    }

    private static String unescape(String s) { return s.replaceAll("\\\\(.)", "$1"); }

    private List<String> lines(String... args) throws Problem {
        return Arrays.asList(nmcli(args).split("\n"));
    }

    private String nmcli(String... args) throws Problem {
        List<String> command = new ArrayList<>(List.of("nmcli"));
        command.addAll(List.of(args));
        try {
            ProcessBuilder b = new ProcessBuilder(command).redirectErrorStream(true);
            b.environment().put("LC_ALL", "C.UTF-8");
            Process p = b.start();
            running = p;
            cancel(); // in case the user cancelled just before
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            if (p.waitFor() != 0) throw new Problem(t("The Wi-Fi could not be changed: {0}", out));
            return out;
        } catch (IOException e) {
            throw new Problem(t("NetworkManager (nmcli) is missing."));
        } catch (InterruptedException e) {
            throw new Problem(t("Cancelled."));
        } finally {
            running = null;
        }
    }

    private void sleep(int ms) throws Problem {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            throw new Problem(t("Cancelled."));
        }
        if (!wanted.getAsBoolean()) throw new Problem(t("Cancelled."));
    }
}
