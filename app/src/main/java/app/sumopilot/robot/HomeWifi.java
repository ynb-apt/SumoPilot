package app.sumopilot.robot;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Makes the robot leave its own Wi-Fi and join the one at home, through the open telnet shell
 * of its Linux. Everything runs from the robot's RAM: switching it off and on undoes it, and
 * the script restarts the robot by itself when it cannot join. Only a log file is kept.
 *
 * Based on Parrot's "Convert Bebop to client instead of access point" and on Jumping-PEAP.
 */
public final class HomeWifi {
    private HomeWifi() {}

    private static final String LOG = "/data/sumopilot.log";
    /** Whatever happens, the robot restarts after this time unless it joined. */
    private static final int GIVE_UP_S = 70;

    /** The robot has no such Wi-Fi tool, so it cannot be done this way. */
    public static final class UnsupportedException extends IOException {
        UnsupportedException() { super("bcmwl not found"); }
    }

    /** WPA2 key for this network (PBKDF2), so that the password itself never leaves the phone. */
    public static String key(String ssid, String password) {
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(password.getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
            StringBuilder hex = new StringBuilder();
            for (int block = 1; hex.length() < 64; block++) {
                mac.update(ssid.getBytes(StandardCharsets.UTF_8));
                byte[] u = mac.doFinal(new byte[] {0, 0, 0, (byte) block});
                byte[] sum = u.clone();
                for (int i = 1; i < 4096; i++) {
                    u = mac.doFinal(u);
                    for (int j = 0; j < sum.length; j++) sum[j] ^= u[j];
                }
                for (byte b : sum) hex.append(String.format("%02x", b));
            }
            return hex.substring(0, 64);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Starts joining and returns; seconds later the robot's own Wi-Fi disappears. Blocks. */
    public static void join(String host, SumoClient.Binder binder, String ssid, String key)
            throws IOException {
        join(host, RobotShell.PORT, binder, ssid, key);
    }

    static void join(String host, int port, SumoClient.Binder binder, String ssid, String key)
            throws IOException {
        String script = script(ssid, key);
        try (RobotShell shell = new RobotShell(host, port, binder)) {
            if (!shell.run("which bcmwl && echo FOUND").contains("\nFOUND"))
                throw new UnsupportedException();
            shell.run("cat > /tmp/sumopilot.sh <<'SCRIPT'\n" + script + "SCRIPT");
            // A damaged script must never run.
            String size = shell.run("echo SIZE $(wc -c < /tmp/sumopilot.sh)");
            if (!size.replaceAll("[ \r]+", " ").contains("\nSIZE " + script.length() + "\n"))
                throw new IOException("script arrived incomplete: " + size);
            shell.run("(sh /tmp/sumopilot.sh </dev/null >" + LOG + " 2>&1 &)");
        }
    }

    /** What happened at the last attempt, plus the robot's current Wi-Fi state. Blocks. */
    public static String report(String host, SumoClient.Binder binder) throws IOException {
        return report(host, RobotShell.PORT, binder);
    }

    static String report(String host, int port, SumoClient.Binder binder) throws IOException {
        StringBuilder all = new StringBuilder();
        try (RobotShell shell = new RobotShell(host, port, binder)) {
            for (String c : new String[] {"cat " + LOG, "cat /version.txt", "ifconfig",
                    "which bcmwl udhcpc udhcpd reboot", "bcmwl ver", "bcmwl status", "bcmwl cap",
                    "bcmwl country", "bcmwl channels", "bcmwl band", "ps | grep -E 'dhcp|dragon|wifi'",
                    // how the robot itself sets up its Wi-Fi, to imitate it if joining fails
                    "cat /sbin/broadcom_setup.sh", "cat /bin/bcm_wifi_config_parsing.sh"}) {
                all.append(shell.run(c)
                        // terminal control codes and the marker of run()
                        .replaceAll("\u001b\\[[0-9;]*[A-Za-z]", "").replaceAll("(?m)^.*echo END.*\n?", "")).append("\n\n");
            }
        }
        return all.toString();
    }

    /** ASCII only, no tabs, short lines: it is typed into the robot's shell. */
    static String script(String ssid, String key) {
        StringBuilder name = new StringBuilder();
        for (byte b : ssid.getBytes(StandardCharsets.UTF_8))
            name.append(String.format("\\%03o", b & 0xff));
        return String.join("\n",
                "trap '' HUP",
                "PATH=$PATH:/bin:/sbin:/usr/bin:/usr/sbin",
                "SSID=$(printf '" + name + "')",
                "rm -f /tmp/sumopilot.ok",
                "(sleep " + GIVE_UP_S + "; [ -e /tmp/sumopilot.ok ] || { echo 'FAILED: took too long'; sync; reboot; }) &",
                "I=wifi_bcm",
                "ifconfig $I >/dev/null 2>&1 || I=eth0",
                "cat > /tmp/sumopilot-ip.sh <<'IP'",
                "#!/bin/sh",
                "case \"$1\" in",
                "deconfig) ifconfig $interface 0.0.0.0;;",
                "bound|renew) ifconfig $interface $ip netmask ${subnet:-255.255.255.0}",
                "echo \"address $ip $subnet\";;",
                "esac",
                "IP",
                "chmod +x /tmp/sumopilot-ip.sh",
                "giveup() {",
                "echo \"FAILED: $1\"",
                "bcmwl status",
                "echo \"seen by the robot:\"",
                "bcmwl scanresults | grep -F -A 3 \"\\\"$SSID\\\"\"",
                "dmesg | tail -n 15",
                "sync",
                "reboot",
                "exit 1",
                "}",
                "echo \"joining on $I\"",
                "sleep 2",
                "for p in $(ps | grep udhcpd | grep -v grep | awk '{print $1}'); do kill -9 $p; done",
                "bcmwl down",
                "bcmwl ap 0",
                "bcmwl infra 1",
                "bcmwl band auto",
                "bcmwl roam_off 0",
                "bcmwl PM 0",
                "bcmwl wsec 4",
                "bcmwl sup_wpa 1",
                "bcmwl wpa_auth 128",
                "bcmwl set_pmk " + key,
                "bcmwl up",
                "ifconfig $I up",
                "joined=",
                "for try in 1 2 3; do",
                "echo \"try $try\"",
                "bcmwl join \"$SSID\" imode bss amode wpa2psk",
                "for s in 1 2 3 4 5 6 7 8; do",
                "sleep 1",
                "bcmwl bssid && joined=1 && break 2",
                "done",
                "done",
                "[ \"$joined\" ] || giveup 'network not found'",
                "sleep 2",
                "udhcpc -i $I -s /tmp/sumopilot-ip.sh -n -t 6 -T 3 || giveup 'no address, wrong password?'",
                "touch /tmp/sumopilot.ok",
                "bcmwl status",
                "echo CONNECTED",
                "");
    }
}
