package app.sumopilot.desktop;

import static app.sumopilot.desktop.Text.t;

import java.awt.Component;
import java.awt.Container;
import java.awt.KeyboardFocusManager;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;

import app.sumopilot.robot.Sounds;

import javax.imageio.ImageIO;
import javax.swing.AbstractButton;
import javax.swing.JLabel;
import javax.swing.JPasswordField;
import javax.swing.JTextField;
import javax.swing.MenuSelectionManager;
import javax.swing.SwingUtilities;

/** Operates the real window like a user would. Started by run.sh, which provides the fake robot. */
public final class DesktopCheck {
    private static Main app;
    private static File shots, log;
    private static int failed;
    private static boolean helpWanted;

    public static void main(String[] args) throws Exception {
        System.setProperty("awt.useSystemAAFontSettings", "on");
        shots = new File(args[1]);
        log = new File(args[2]);
        switch (args[0]) {
            case "drive" -> driving();
            case "home" -> home();
            case "silent" -> silent();
            case "lost" -> lost();
            case "band" -> band();
            case "extras" -> extras();
            case "patrol", "patrol-dark", "patrol-blind" -> patrol(args[0]);
            case "ai" -> ai();
            case "ball-still", "ball-circle", "ball-away", "ball-hide" -> ball(args[0].substring(5));
            case "gamepad" -> gamepad();
            case "luna" -> luna();
            case "language" -> language();
            default -> throw new IllegalArgumentException(args[0]);
        }
        System.out.println(args[0] + ": " + (failed == 0 ? "OK" : failed + " FAILED"));
        if (app == null) System.exit(failed); // the gamepad check needs no window
        // Quits like a user, run.sh notices a crash.
        SwingUtilities.invokeLater(() -> app.frame.dispatchEvent(new java.awt.event.WindowEvent(app.frame, java.awt.event.WindowEvent.WINDOW_CLOSING)));
        Thread.sleep(8000);
        System.out.println(args[0] + ": FAILED to quit");
        Runtime.getRuntime().halt(1);
    }

    private static void open(String host) throws Exception {
        var saved = java.util.prefs.Preferences.userRoot().node("sumopilot");
        if (!helpWanted) saved.putBoolean("help_seen", true);
        app = ui(() -> new Main(host));
        ui(() -> { app.frame.setVisible(true); return null; });
        until("window active", () -> app.frame.isActive());
    }

    /** The app starts anew in the other language, while this one quits. */
    private static void language() throws Exception {
        open(null);
        String other = either("Deutsch", "English"), connect = either("Verbinden", "Connect");
        shot("start");
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                Thread.sleep(3000);
                var next = ProcessHandle.current().children().findFirst();
                check("the next one is running", next.isPresent() && next.get().isAlive());
                Process mcp = mcp();
                String said = tool("status", "{}");
                check("and speaks the other language", said.contains("“" + connect + "”"));
                mcp.destroy();
                next.ifPresent(ProcessHandle::destroy);
            } catch (Exception e) {
                failed++;
            }
            System.out.println("language: " + (failed == 0 ? "OK" : failed + " FAILED"));
        }));
        click(t("Language: English"));
        shot("choice");
        choose(other);
        Thread.sleep(20_000);
    }

    private static void driving() throws Exception {
        helpWanted = true;
        open("127.0.0.1");
        shot("start");
        click(t("Connect"));
        until("connected", () -> visible(t("STOP")));
        check("help at the first start", app.frame.getGlassPane().isVisible());
        shot("help");
        key(KeyEvent.VK_W);
        check("any key closes the help", !app.frame.getGlassPane().isVisible() && moves().isEmpty());
        until("camera picture", () -> app.video.picture() != null);
        until("battery shown", () -> visible(either("Battery 87 %", "Akku 87 %")));
        shot("drive");

        // A held key on Linux: released and pressed again and again.
        key(KeyEvent.VK_3);
        press(KeyEvent.VK_W, true);
        for (int i = 0; i < 25; i++) {
            Thread.sleep(33);
            press(KeyEvent.VK_W, false);
            press(KeyEvent.VK_W, true);
        }
        press(KeyEvent.VK_D, true);
        Thread.sleep(700);
        shot("steering");
        check("full speed with right turn", lastMove().contains("\"speed\": 100, \"turn\": 70"));
        press(KeyEvent.VK_W, false);
        press(KeyEvent.VK_D, false);
        Thread.sleep(200);
        check("stops when keys are released", lastMove().contains("\"speed\": 0, \"turn\": 0"));
        long dips = moves().stream().skip(1).filter(l -> l.contains("\"speed\": 0,")).count();
        check("no stutter while a key is held", dips == 1);

        key(KeyEvent.VK_H); // not in jumping posture yet
        until("posture changed", () -> visible(t("Jumping")));
        until("jumps by itself after that", () -> count("\"kind\": \"high\"") == 1);
        for (int k : new int[] {KeyEvent.VK_J, KeyEvent.VK_F, KeyEvent.VK_Q, KeyEvent.VK_E, KeyEvent.VK_R})
            key(k);
        until("spring button follows", () -> visible(t("Release spring")));
        for (String wanted : new String[] {"\"to\": \"jumper\"", "\"kind\": \"high\"", "\"kind\": \"long\"", "jump_load",
                "\"deg\": -90", "\"deg\": 90", "\"deg\": 180"}) until(wanted, () -> count(wanted) == 1);

        key(KeyEvent.VK_T);
        shot("tricks");
        choose(t("Slalom"));
        until("trick", () -> count("slalom") == 1);
        key(KeyEvent.VK_G);
        choose(t("Kicking"));
        until("kick button", () -> visible(t("Kick")));
        key(KeyEvent.VK_M);
        shot("more");
        choose(t("Quiet"));
        key(KeyEvent.VK_M);
        choose(t("Monster"));
        until("volume and voice", () -> count("\"percent\": 30") == 1 && count("monster") == 1);

        click(t("Self-drive ▾"));
        shot("auto");
        choose(t("Record a drive"));
        press(KeyEvent.VK_UP, true);
        Thread.sleep(600);
        press(KeyEvent.VK_UP, false);
        Thread.sleep(200);
        key(KeyEvent.VK_Q);
        click(t("■ End recording"));
        long before = moves().size();
        click(t("Self-drive ▾"));
        choose(t("Repeat the recorded drive"));
        check("button ends the repetition", visible(t("■ End")));
        until("drive repeated", () -> count("\"deg\": -90") == 3);
        check("repeated drive moves", moves().size() > before + 3);

        key(KeyEvent.VK_G); // a jump that is still planned must not outlive STOPP
        choose(t("Balancing"));
        until("standing again", () -> visible(t("Balancing")));
        long high = count("\"kind\": \"high\"");
        key(KeyEvent.VK_H);
        key(KeyEvent.VK_SPACE);
        Thread.sleep(1500);
        check("STOPP drops the planned jump", count("\"kind\": \"high\"") == high);

        key(KeyEvent.VK_I);
        Thread.sleep(700);
        shot("numbers");
        System.out.println("  " + all().stream().map(DesktopCheck::text).filter(x -> x.contains(either("pictures/s", "Bilder/s"))).findFirst().orElse("no numbers"));
        check("good connection", visible(t("Connection good")) && visible(either("Answer", "Antwort")));
        key(KeyEvent.VK_P);
        until("photo", () -> String.valueOf(app.video.message()).startsWith(either("Photo saved", "Foto gespeichert")));
        shot("photo");
        key(KeyEvent.VK_V);
        Thread.sleep(3000);
        key(KeyEvent.VK_V);
        until("video", () -> String.valueOf(app.video.message()).startsWith(either("Video saved", "Video gespeichert")));

        press(KeyEvent.VK_UP, true);
        Thread.sleep(500);
        key(KeyEvent.VK_SPACE);
        Thread.sleep(200);
        check("STOPP while the key is still down", lastMove().contains("\"speed\": 0, \"turn\": 0") && count("jump_stop") == 2);
        press(KeyEvent.VK_UP, false);
        Thread.sleep(100);
        press(KeyEvent.VK_UP, true);
        Thread.sleep(300);
        ui(() -> { app.frame.dispatchEvent(new java.awt.event.WindowEvent(app.frame, java.awt.event.WindowEvent.WINDOW_DEACTIVATED)); return null; });
        Thread.sleep(200);
        check("stops when the window loses the focus", lastMove().contains("\"speed\": 0, \"turn\": 0"));

        ui(() -> { app.frame.setSize(app.frame.getMinimumSize()); return null; });
        Thread.sleep(700);
        shot("small");
        key(KeyEvent.VK_F1);
        shot("help-small");
        key(KeyEvent.VK_ESCAPE);
        click(t("Disconnect"));
        until("back on start page", () -> visible(t("Connect")));
        shot("start-small");
    }

    private static void home() throws Exception {
        open(null);
        click(t("Drive all over the house: set up home Wi-Fi"));
        until("own Wi-Fi suggested", () -> field(JTextField.class).getText().equals("Zuhause: Süd"));
        click(t("Join"));
        check("password required", visible(t("The password must have 8 to 63 characters")));
        ui(() -> { field(JPasswordField.class).setText("geheim123"); return null; });
        shot("home");
        click(t("Join"));
        until("robot found at home", () -> visible(t("STOP")));
        shot("home-drive");
        click(t("Disconnect"));
        click(t("Drive all over the house: set up home Wi-Fi"));
        shot("home-saved");
        click(t("Get the error report from the robot"));
        until("report", () -> visible(t("Copy")));
        shot("report");
        click(t("Back"));
        click(t("Connect"));
        until("one button also finds the robot at home", () -> visible(t("STOP")));
        click(t("Disconnect"));
        Thread.sleep(700);
    }

    private static void ball(String kind) throws Exception {
        open("127.0.0.1");
        click(t("Connect"));
        until("camera picture", () -> visible(t("STOP")) && app.video.picture() != null);
        key(KeyEvent.VK_2);
        key(KeyEvent.VK_B);
        check("asks for a click", String.valueOf(app.video.hint()).startsWith(either("Click on the ball", "Klicke im Bild")));
        clickPicture(320, 60); // the grey wall
        check("refuses the wall", String.valueOf(app.video.message()).startsWith(either("Not enough colour", "Zu wenig Farbe")));
        clickPicture(100, 460); // the brown floor
        String answer = String.valueOf(app.video.message()); // the noise decides which of the two
        check("refuses the floor", answer.startsWith(either("There is too much", "Die Farbe kommt")) || answer.startsWith(either("Not enough colour", "Zu wenig Farbe")));
        int[] spot = findBall();
        clickPicture(spot[0], spot[1]);
        until("follows", () -> String.valueOf(app.video.hint()).startsWith(either("Following", "Folgt")));
        shot("ball");
        double begin = distance();
        if (kind.equals("hide")) {
            until("notices that the ball is gone", () -> String.valueOf(app.video.hint()).startsWith(either("The ball is out of sight", "Ball nicht zu sehen")));
            Thread.sleep(2000);
            check("stands still without a ball", standing());
            shot("ball-gone");
            key(KeyEvent.VK_B);
            check("ends", app.video.hint() == null);
            return;
        }
        double worst = 0;
        for (int i = 0; i < 24; i++) {
            Thread.sleep(500);
            if (i > 18) worst = Math.max(worst, distance());
        }
        shot("ball-later");
        System.out.printf("  distance %.1f, later at most %.1f, now %.1f%n", begin, worst, distance());
        check("stays behind the ball", worst < (kind.equals("still") ? 1.3 : 2.5) && distance() > .3);
        if (kind.equals("still")) {
            check("waits in front of the ball", String.valueOf(app.video.hint()).startsWith(either("The ball is near", "Ball ist nah")) && standing());
            press(KeyEvent.VK_DOWN, true);
            Thread.sleep(400);
            check("steering takes over", app.video.hint() == null && lastMove().contains("\"speed\": -"));
            press(KeyEvent.VK_DOWN, false);
            Thread.sleep(300);
            check("and stops", standing());
        } else {
            key(KeyEvent.VK_SPACE);
            Thread.sleep(300);
            check("STOPP ends it", app.video.hint() == null && standing());
            Thread.sleep(700);
            check("and it stays ended", standing());
        }
    }

    private static void patrol(String kind) throws Exception {
        open("127.0.0.1");
        click(t("Connect"));
        until("camera picture", () -> visible(t("STOP")) && app.video.picture() != null);
        key(KeyEvent.VK_2);
        key(KeyEvent.VK_U);
        until("sets off", () -> String.valueOf(app.video.hint()).startsWith(either("Patrol: ", "Patrouille: ")) && !standing());
        if (!kind.equals("patrol")) {
            String hint = kind.equals("patrol-dark") ? either("Too dark", "Zu dunkel") : either("No camera picture", "Kein Kamerabild");
            // For good: a stuttering picture may stop the robot for a moment before that, too.
            long[] since = {System.currentTimeMillis()};
            until("notices: " + hint, () -> {
                if (!String.valueOf(app.video.hint()).startsWith(hint)) since[0] = System.currentTimeMillis();
                return System.currentTimeMillis() - since[0] > 2000;
            });
            check("stands still", standing());
            Thread.sleep(2000);
            check("keeps standing", standing());
            return;
        }
        key(KeyEvent.VK_V);
        for (int i = 0; i < 5; i++) {
            Thread.sleep(3500);
            shot("patrol" + i);
        }
        key(KeyEvent.VK_V);
        until("saves the video", () -> String.valueOf(app.video.message()).startsWith(either("Video saved in ", "Video gespeichert in ")));
        File[] logs = new File(System.getProperty("user.home"), "SumoPilot").listFiles((d, n) -> n.endsWith(".txt"));
        check("with the driving commands", logs != null && logs.length == 1 && java.nio.file.Files.readAllLines(logs[0].toPath()).size() > 5
                && new File(logs[0].getPath().replace(".txt", ".avi")).length() > 100_000);
        System.out.println("  " + flat("length") + " m, " + flat("hits") + " hits");
        check("drives about", flat("length") > 2);
        check("bumps into nothing", flat("hits") == 0);
        check("draws a map", app.map() != null && app.map().map().area() > .8);
        key(KeyEvent.VK_SPACE);
        Thread.sleep(2500); // the map is a little behind
        // The map begins where the robot stood, looking up; the flat knows where it really was.
        double real = Math.hypot(flat("x") - 1.4, flat("y") - .6);
        var start = app.map().map().path.get(0);
        double drawn = Math.hypot(app.map().pose().x() - start.x(), app.map().pose().y() - start.y());
        System.out.printf("  from the start: %.2f m, on the map %.2f m%n", real, drawn);
        // Blender takes so much time that there are few pictures here: only a rough check.
        check("knows roughly where it is", Math.abs(real - drawn) < .6 + .3 * real);
        shot("map");
        click(t("Save"));
        until("saves the map", () -> String.valueOf(app.video.message()).startsWith(either("Map saved in ", "Karte gespeichert in ")));
        File[] maps = new File(System.getProperty("user.home"), "SumoPilot").listFiles((d, n) -> n.endsWith(".png"));
        check("as one picture", maps != null && maps.length == 1 && ImageIO.read(maps[0]).getWidth() > 900);
        click(t("New"));
        until("starts a new map", () -> app.map() == null || app.map().map().path.size() < 20);
        key(KeyEvent.VK_K);
        check("hides the map", !visible(t("New")));
        key(KeyEvent.VK_K);
        check("shows it again", visible(t("New")));
        key(KeyEvent.VK_U);
        until("sets off once more", () -> !standing());
        press(KeyEvent.VK_DOWN, true);
        Thread.sleep(300);
        check("steering takes over", app.video.hint() == null && lastMove().contains("\"speed\": -"));
        press(KeyEvent.VK_DOWN, false);
        Thread.sleep(300);
        key(KeyEvent.VK_U);
        until("sets off again", () -> !standing());
        key(KeyEvent.VK_SPACE);
        Thread.sleep(300);
        check("STOPP ends it", app.video.hint() == null && standing());
        Thread.sleep(1000);
        check("and it stays ended", standing());
    }

    // What an AI's program does: starts "SumoPilot --mcp" and talks to it line by line.
    private static java.io.BufferedReader fromMcp;
    private static java.io.PrintStream toMcp;
    private static int asked;

    /** Another process, as an AI's program would start it. */
    private static Process mcp() throws Exception {
        Process mcp = new ProcessBuilder(ProcessHandle.current().info().command().orElseThrow(), "-cp", System.getProperty("java.class.path"),
                "-Duser.home=" + System.getProperty("user.home"), "app.sumopilot.desktop.Main", "--mcp").redirectError(ProcessBuilder.Redirect.INHERIT).start();
        fromMcp = mcp.inputReader(java.nio.charset.StandardCharsets.UTF_8);
        toMcp = new java.io.PrintStream(mcp.getOutputStream(), true, "UTF-8");
        return mcp;
    }

    private static void ask(String method, String params) {
        toMcp.println("{\"jsonrpc\":\"2.0\",\"id\":" + ++asked + ",\"method\":\"" + method + "\",\"params\":" + params + "}");
    }

    private static String told() throws Exception {
        String line = fromMcp.readLine();
        System.out.println("  AI: " + line.replaceAll("(\"data\":\"[^\"]{20})[^\"]*", "$1…").replaceAll("^(.{420}).*", "$1…"));
        return line;
    }

    private static String tool(String name, String arguments) throws Exception {
        ask("tools/call", "{\"name\":\"" + name + "\",\"arguments\":" + arguments + "}");
        return told();
    }

    private static void keep(String answer, String name) throws Exception {
        String data = answer.replaceAll(".*\"data\":\"([^\"]*)\".*", "$1");
        Files.write(new File(shots, name).toPath(), java.util.Base64.getDecoder().decode(data));
        check("a picture: " + name, ImageIO.read(new File(shots, name)).getWidth() > 200);
    }

    private static void ai() throws Exception {
        Process mcp = mcp();
        ask("initialize", "{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{},\"clientInfo\":{\"name\":\"check\",\"version\":\"1\"}}");
        check("introduces itself", told().contains("\"protocolVersion\":\"2025-06-18\""));
        toMcp.println("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
        ask("tools/list", "{}");
        check("lists its tools", told().contains("\"drive\""));
        check("does nothing before the window is there", tool("drive", "{\"speed\":30,\"seconds\":1}").contains("\"isError\":true"));
        open("127.0.0.1");
        click(t("Connect"));
        until("camera picture", () -> visible(t("STOP")) && app.video.picture() != null);
        check("nor before the user allows it", tool("drive", "{\"speed\":30,\"seconds\":1}").contains("AI control is off") && moves().isEmpty());
        key(KeyEvent.VK_M);
        choose(t("The AI may drive"));
        for (int i = 0; i < 20 && !tool("status", "{}").contains("ahead"); i++) Thread.sleep(500); // the network is loading
        check("sees how far it is free", tool("status", "{}").contains("ahead"));
        check("knows the battery", tool("status", "{}").contains("Battery 87 %"));
        keep(tool("camera", "{}"), "ai-camera.jpg");
        double x = flat("x"), y = flat("y");
        String answer = tool("drive", "{\"speed\":30,\"seconds\":1.5}");
        keep(answer, "ai-drove.jpg");
        shot("ai");
        double went = Math.hypot(flat("x") - x, flat("y") - y);
        System.out.printf("  drove %.2f m%n", went);
        check("drives as long as asked", went > .5 && went < 1.3 && standing());
        // The user writes to the AI in another window meanwhile.
        ask("tools/call", "{\"name\":\"drive\",\"arguments\":{\"speed\":-20,\"seconds\":2}}");
        until("reverses", () -> lastMove().contains("\"speed\": -20"));
        ui(() -> { app.frame.dispatchEvent(new java.awt.event.WindowEvent(app.frame, java.awt.event.WindowEvent.WINDOW_DEACTIVATED)); return null; });
        Thread.sleep(300);
        check("goes on when the window is not in front", !standing());
        told();
        for (int i = 0; i < 4 && !answer.contains("obstacle ahead"); i++) answer = tool("drive", "{\"speed\":50,\"seconds\":5}");
        check("stops in front of an obstacle by itself", answer.contains("obstacle ahead") && standing());
        System.out.println("  " + flat("hits") + " hits");
        check("without touching it", flat("hits") == 0);
        String turned = tool("turn", "{\"degrees\":90}");
        double degrees = Double.parseDouble(turned.replaceAll(".* and turned (-?[0-9]+)°.*", "$1"));
        check("turns and sees by how much", count("\"deg\": 90") == 1 && Math.abs(degrees - 90) < 25);
        check("refuses nonsense", tool("drive", "{\"speed\":\"fast\"}").contains("isError") && tool("trick", "{\"trick\":\"salto\"}").contains("isError"));
        tool("patrol", "{\"seconds\":6}");
        until("on patrol", () -> !standing());
        until("the patrol ends by itself", () -> app.video.hint() == null && standing());
        keep(tool("map", "{}"), "ai-map.png");
        ask("tools/call", "{\"name\":\"drive\",\"arguments\":{\"speed\":-15,\"seconds\":5}}");
        until("drives again", () -> !standing());
        tool("stop", "{}");
        Thread.sleep(100); // the fake robot has to write it down
        check("stop gets through at once", standing());
        told();
        ask("tools/call", "{\"name\":\"drive\",\"arguments\":{\"speed\":-15,\"seconds\":5}}");
        until("drives once more", () -> !standing());
        click(t("STOP"));
        Thread.sleep(200);
        check("the user's STOPP ends it", standing() && told().contains("user has"));
        check("and locks the AI out", tool("drive", "{\"speed\":30,\"seconds\":1}").contains("isError") && standing());
        mcp.getOutputStream().close();
        check("ends with the AI's program", mcp.waitFor(5, java.util.concurrent.TimeUnit.SECONDS));
    }

    private static String either(String english, String german) { return Text.LANGUAGE.equals("de") ? german : english; }

    private static double flat(String what) throws Exception {
        String last = lines().stream().filter(l -> l.contains("\"flat\"")).reduce((a, b) -> b).orElseThrow();
        return Double.parseDouble(last.replaceAll(".*\"" + what + "\": ([0-9.]+).*", "$1"));
    }

    private static double distance() throws Exception {
        String last = lines().stream().filter(l -> l.contains("\"ball\"")).reduce((a, b) -> b).orElseThrow();
        return Double.parseDouble(last.replaceAll(".*\"distance\": ([0-9.]+).*", "$1"));
    }

    private static boolean standing() throws Exception { return lastMove().contains("\"speed\": 0, \"turn\": 0"); }

    /** Middle of the greenish yellow pixels. */
    private static int[] findBall() throws Exception {
        BufferedImage p = ui(() -> app.video.picture());
        long x = 0, y = 0, n = 0;
        for (int j = 0; j < 430; j++) for (int i = 0; i < p.getWidth(); i++) {
            int c = p.getRGB(i, j), r = c >> 16 & 255, g = c >> 8 & 255, b = c & 255;
            if (g > r + 8 && g > b + 60) { x += i; y += j; n++; }
        }
        return new int[] {(int) (x / n), (int) (y / n)};
    }

    /** A real click into the window, in pixels of the camera picture. */
    private static void clickPicture(int x, int y) throws Exception {
        ui(() -> {
            double scale = Math.min(app.video.getWidth() / 640.0, app.video.getHeight() / 480.0);
            var at = SwingUtilities.convertPoint(app.video, (int) ((app.video.getWidth() - 640 * scale) / 2 + x * scale),
                    (int) ((app.video.getHeight() - 480 * scale) / 2 + y * scale), app.frame);
            for (int id : new int[] {java.awt.event.MouseEvent.MOUSE_PRESSED, java.awt.event.MouseEvent.MOUSE_RELEASED})
                app.frame.dispatchEvent(new java.awt.event.MouseEvent(app.frame, id, System.currentTimeMillis(),
                        java.awt.event.InputEvent.BUTTON1_DOWN_MASK, at.x, at.y, 1, false, java.awt.event.MouseEvent.BUTTON1));
            return null;
        });
        Thread.sleep(150);
    }

    /** The robot never shows up at home: the app has to give up on time and say what to do. */
    private static void lost() throws Exception {
        open(null);
        app.homeTimeoutMs = 9000;
        click(t("Drive all over the house: set up home Wi-Fi"));
        until("own Wi-Fi suggested", () -> field(JTextField.class).getText().equals("Zuhause: Süd"));
        ui(() -> { field(JPasswordField.class).setText("geheim123"); return null; });
        click(t("Join"));
        until("countdown", () -> visible(either("At most 7 more seconds", "Noch höchstens 7 Sekunden")));
        shot("countdown");
        long begin = System.currentTimeMillis();
        until("gives up", () -> visible(either("did not reach your home Wi-Fi", "nicht im Haus-WLAN angekommen")));
        check("on time", System.currentTimeMillis() - begin < 9000);
        shot("lost");
        Thread.sleep(1500);
        check("stays on the start page", visible(t("Connect")));
        for (int i = 0; i < 2; i++) { // the last time the fake nmcli hangs while connecting
            click(t("Connect"));
            Thread.sleep(i == 0 ? 9000 : 3000);
            shot("searching" + i);
            if (visible(t("Cancel"))) click(t("Cancel"));
            Thread.sleep(500);
        }
        check("cancelled", visible(t("Connect")));
    }

    /** Horn, own sounds and the eyes. */
    private static void extras() throws Exception {
        open("127.0.0.1");
        click(t("Connect"));
        until("camera picture", () -> visible(t("STOP")) && app.video.picture() != null);
        Path shell = log.toPath().resolveSibling("shell"), stored = shell.resolve("data/ftp/sumopilot/posture.wav");
        Path[] voices = {shell.resolve("audio/robot"), shell.resolve("audio/insect"), shell.resolve("audio/monster")};

        // One second of a tone in stereo, with silence around it.
        float rate = 44100;
        byte[] pcm = new byte[(int) rate * 3 * 4];
        for (int i = (int) rate; i < 2 * rate; i++) {
            int v = (int) (6000 * Math.sin(2 * Math.PI * 440 * i / rate));
            pcm[4 * i] = pcm[4 * i + 2] = (byte) v;
            pcm[4 * i + 1] = pcm[4 * i + 3] = (byte) (v >> 8);
        }
        File wav = new File(shots, "ton.wav"), mp3 = new File(shots, "ton.mp3"), quiet = new File(shots, "still.wav");
        var format = new javax.sound.sampled.AudioFormat(rate, 16, 2, true, false);
        for (File f : new File[] {wav, quiet}) {
            byte[] data = f == wav ? pcm : new byte[40000];
            javax.sound.sampled.AudioSystem.write(new javax.sound.sampled.AudioInputStream(new java.io.ByteArrayInputStream(data),
                    format, data.length / 4), javax.sound.sampled.AudioFileFormat.Type.WAVE, f);
        }
        key(KeyEvent.VK_N);
        until("horn", () -> count("\"posture\"") == 1);
        use(Sounds.HORN, wav);
        until("own sound arrives", () -> said(either("The new sound for", "Neuer Ton für")));
        until("and is played", () -> count("\"posture\"") == 2);
        try (var in = javax.sound.sampled.AudioSystem.getAudioInputStream(stored.toFile())) {
            var f = in.getFormat();
            double seconds = in.getFrameLength() / f.getSampleRate();
            byte[] data = in.readAllBytes();
            int waves = 0, peak = 0, before = 0;
            for (int i = 0; i + 1 < data.length; i += 2) {
                int v = (short) (data[i] & 0xff | data[i + 1] << 8);
                if (Math.abs(v) > 1000) { // not the silence around it
                    if (before < 0 && v > 0) waves++;
                    before = v;
                }
                peak = Math.max(peak, Math.abs(v));
            }
            System.out.printf("  %s, %.2f s, %d waves, peak %d%n", f, seconds, waves, peak);
            check("like the robot's own files", f.getSampleRate() == 8000 && f.getChannels() == 1 && f.getSampleSizeInBits() == 16);
            check("only the tone, same pitch, louder", seconds > 1 && seconds < 1.15 && Math.abs(waves - 440) <= 3 && peak > 29000);
        }
        for (Path v : voices) check("used by " + v.getFileName() + ", original kept", Files.readSymbolicLink(v.resolve("posture.wav")).toString()
                .equals("/data/ftp/sumopilot/posture.wav") && Files.readString(v.resolve("posture.wav.original")).startsWith("original"));

        use(Sounds.HORN, quiet);
        until("silence refused", () -> said(either("nothing to hear", "nichts zu hören")));
        if (new ProcessBuilder("ffmpeg", "-v", "error", "-i", wav.getPath(), mp3.getPath()).start().waitFor() == 0) {
            use(Sounds.FALL, mp3);
            until("mp3", () -> said(either("Falling” is on", "Herunterfallen“ ist auf")));
        }
        use(Sounds.HORN, wav); // a second time: the original must survive
        until("changed again", () -> count("\"posture\"") == 3);
        use(Sounds.HORN, log);
        until("no sound file", () -> said(either("cannot be read", "nicht lesen")));
        key(KeyEvent.VK_M);
        shot("menu");
        choose(t("Restore all original sounds"));
        until("originals back", () -> said(either("as they were when new", "wie ab Werk")));
        for (Path v : voices) check(v.getFileName() + " as before", Files.readString(v.resolve("posture.wav")).equals("original " + v.getFileName() + " posture")
                && Files.exists(v.resolve("fall.wav")) && Files.list(v).noneMatch(f -> f.toString().endsWith(".original")));
        check("also a linked one", Files.readSymbolicLink(voices[0].resolve("fall.wav")).toString().equals("fail.wav"));

        key(KeyEvent.VK_M);
        choose(t("Red"));
        until("red eyes", () -> lines().get(lines().size() - 1).contains("[0, 0, true, true]"));
        shot("red");
        press(KeyEvent.VK_UP, true);
        until("drives in spite of it", () -> !moves().isEmpty() && !standing());
        press(KeyEvent.VK_UP, false);
        until("stands", DesktopCheck::standing);
        until("red again", () -> count("\"plan\"") >= 2);
        until("plays again when over", () -> count("plan_over") >= 1 && count("\"plan\"") >= 3);
        key(KeyEvent.VK_M);
        choose(t("Alternating"));
        until("alternates", () -> count("[0, 255, true, false]") > 2 && count("[255, 0, false, true]") > 2);
        key(KeyEvent.VK_M);
        choose(t("Normal (green)"));
        Thread.sleep(600);
        long plans = count("\"plan\"");
        Thread.sleep(2500);
        check("normal eyes stay", count("\"plan\"") == plans && lines().get(lines().size() - 1).contains("plan_stopped"));
        check("robot understood everything", count("BAD_PLAN") + count("UNKNOWN") == 0);
        key(KeyEvent.VK_H);
        until("jump", () -> count("\"kind\": \"high\"") == 1);
    }

    private static void use(Sounds s, File file) throws Exception {
        ui(() -> { app.video.say(null); app.useSound(s, file); return null; });
    }

    private static boolean said(String text) { return app.video.message() != null && app.video.message().contains(text); }

    /** Another Wi-Fi band means a lost connection, which the app has to restore by itself. */
    private static void band() throws Exception {
        open("127.0.0.1");
        click(t("Connect"));
        until("camera picture", () -> visible(t("STOP")) && app.video.picture() != null);
        key(KeyEvent.VK_I);
        until("band shown", () -> visible(either("2.4 GHz, channel 6", "2,4 GHz, Kanal 6")));
        key(KeyEvent.VK_M);
        choose(t("5 GHz: less interference"));
        until("robot told", () -> count("wifi_band") == 1);
        until("notices the loss", () -> visible(either("is reconnecting", "verbindet sich neu")));
        shot("reconnecting");
        until("connected again", () -> visible(t("STOP")));
        until("new band", () -> visible(either("5 GHz, channel 40", "5 GHz, Kanal 40")) && app.video.picture() != null);
        press(KeyEvent.VK_UP, true);
        Thread.sleep(400);
        check("drives again", !standing());
        press(KeyEvent.VK_UP, false);
        Thread.sleep(300);
        check("stops", standing());
    }

    private static void silent() throws Exception {
        open("127.0.0.2");
        click(t("Connect"));
        until("firewall hint", () -> visible(either("firewall", "Firewall")));
        shot("silent");
    }

    /** Feeds the events of an Xbox pad through a named pipe. */
    private static void gamepad() throws Exception {
        List<String> seen = new ArrayList<>();
        Path input = log.toPath().resolve("input"), sys = log.toPath().resolve("sys");
        new Gamepad(input.toFile(), sys.toFile(), new Gamepad.Listener() {
            public void onStick(double x, double y) { seen.add(String.format(java.util.Locale.US, "%.1f/%.1f", x, y)); }
            public void onButton(int b) { seen.add(Integer.toHexString(b)); }
            public void onPresence(String name) { seen.add(String.valueOf(name)); }
        });
        try (FileOutputStream pad = new FileOutputStream(input.resolve("js0").toFile())) {
            for (int[] e : new int[][] {{0, 0x82, 0}, {-32767, 0x82, 2}, {-32767, 0x82, 5}, {-32767, 2, 1}, {0, 2, 1},
                    {32767, 2, 5}, {-32767, 2, 5}, {32767, 2, 2}, {-32767, 2, 2}, {16384, 2, 0}, {1, 1, 0}, {0, 1, 0},
                    {1, 1, 1}, {1, 1, 2}, {1, 1, 3}, {1, 1, 4}, {1, 1, 5}})
                pad.write(new byte[] {0, 0, 0, 0, (byte) e[0], (byte) (e[0] >> 8), (byte) e[1], (byte) e[2]});
            Thread.sleep(500);
        }
        Thread.sleep(500);
        System.out.println(seen);
        check("sticks, triggers, buttons, unplugging", seen.toString().replace("-0.0", "0.0").equals("[Test Pad, 0.0/1.0, 0.0/0.0, "
                + "0.0/1.0, 0.0/0.0, 0.0/-1.0, 0.0/0.0, 0.5/0.0, 130, 131, 133, 134, 136, 137, 0.0/0.0, null]"));
    }

    private static FileOutputStream pad;

    /** @param type 1 button, 2 axis; plus 0x80 for what the driver reports when the pad is opened */
    private static void send(int type, int number, int value) throws Exception {
        pad.write(new byte[] {0, 0, 0, 0, (byte) value, (byte) (value >> 8), (byte) type, (byte) number});
        Thread.sleep(150);
    }

    private static void tap(int button) throws Exception {
        send(1, button, 1);
        send(1, button, 0);
    }

    private static void cross(int axis, int way) throws Exception {
        send(2, axis, way * 32767);
        send(2, axis, 0);
    }

    /** The whole app with a Luna controller. Numbers of its buttons and axes: SDL's list for 0171:0419 on Linux. */
    private static void luna() throws Exception {
        final int a = 0, b = 1, x = 2, y = 3, lb = 4, rb = 5, menu = 6, leftStick = 7, rightStick = 8;
        final int leftX = 0, leftY = 1, rightX = 2, rightY = 3, rt = 4, lt = 5, crossX = 6, crossY = 7;
        helpWanted = true;
        open("127.0.0.1");
        pad = new FileOutputStream("/dev/input/js0");
        for (int i = 0; i < 8; i++) send(0x82, i, i == rt || i == lt ? -32767 : 0);
        until("shown on the start page", () -> visible(either("Luna Gamepad connected. Menu button or A: connect to the robot", "Luna Gamepad verbunden. Menü-Taste oder A: Roboter verbinden")));
        shot("start");
        tap(menu);
        until("menu button connects", () -> visible(t("STOP")));
        shot("help");
        tap(a);
        check("a button only closes the help", !app.frame.getGlassPane().isVisible() && count("\"kind\"") == 0);
        until("camera picture", () -> app.video.picture() != null);

        cross(crossY, -1);
        cross(crossY, -1);
        cross(crossY, -1);
        check("cross up: fast", app.video.message().equals(either("Speed: Fast", "Tempo: Schnell")));
        send(2, leftY, -32767);
        check("stick forward", lastMove().contains("\"speed\": 100, \"turn\": 0"));
        send(2, rightX, 32767);
        check("right stick turns", lastMove().contains("\"speed\": 100, \"turn\": 70"));
        send(2, rightX, 0);
        send(2, leftY, 0);
        check("letting go stops", lastMove().contains("\"speed\": 0, \"turn\": 0"));
        send(2, rightY, 32767);
        send(2, rightY, 0);
        send(2, rt, 32767);
        check("right trigger is the throttle", lastMove().contains("\"speed\": 100, \"turn\": 0"));
        send(2, rt, -32767);
        send(2, lt, 32767);
        check("left trigger goes back", lastMove().contains("\"speed\": -100, \"turn\": 0"));
        send(2, lt, -32767);
        check("and stops", lastMove().contains("\"speed\": 0, \"turn\": 0"));
        cross(crossY, 1);
        cross(crossY, 1);
        check("cross down: slow", app.video.message().equals(either("Speed: Slow", "Tempo: Langsam")));

        tap(lb);
        tap(rb);
        tap(rightStick);
        for (String wanted : new String[] {"\"deg\": -90", "\"deg\": 90", "\"deg\": 180"}) until(wanted, () -> count(wanted) == 1);
        tap(a);
        until("jumps high", () -> count("\"kind\": \"high\"") == 1);
        tap(x);
        until("jumps far", () -> count("\"kind\": \"long\"") == 1);
        tap(y);
        until("loads the spring", () -> count("jump_load") == 1);
        cross(crossX, 1);
        until("takes a photo", () -> String.valueOf(app.video.message()).startsWith(either("Photo saved", "Foto gespeichert")));
        cross(crossX, -1);
        until("draws the map", () -> visible(t("New")));
        cross(crossX, -1);
        until("and not", () -> !visible(t("New")));
        tap(menu);
        until("goes on patrol", () -> visible(t("■ End")));
        Thread.sleep(500);
        tap(b);
        check("B stops it", visible(t("Self-drive ▾")) && standing());
        tap(menu);
        until("patrol again", () -> visible(t("■ End")));
        send(2, leftY, -32767);
        check("the stick takes over", visible(t("Self-drive ▾")) && lastMove().contains("\"speed\": 3"));
        pad.close(); // battery empty while driving
        until("a lost controller stops the robot", () -> standing());
        until("and is announced", () -> t("Gamepad disconnected").equals(app.video.message()));
    }

    // ---- helpers ----

    private static <T> T ui(Callable<T> c) throws Exception {
        FutureTask<T> task = new FutureTask<>(c);
        SwingUtilities.invokeLater(task);
        return task.get();
    }

    private static void check(String what, boolean ok) {
        System.out.println((ok ? "  ok    " : "  FAIL  ") + what);
        if (!ok) failed++;
    }

    private static void until(String what, Callable<Boolean> condition) throws Exception {
        long deadline = System.currentTimeMillis() + 15_000;
        while (!ui(condition) && System.currentTimeMillis() < deadline) Thread.sleep(50);
        check(what, ui(condition));
        if (!ui(condition)) {
            shot("failure");
            throw new AssertionError(what);
        }
    }

    private static void press(int code, boolean down) throws Exception {
        ui(() -> KeyboardFocusManager.getCurrentKeyboardFocusManager().dispatchEvent(new KeyEvent(app.frame,
                down ? KeyEvent.KEY_PRESSED : KeyEvent.KEY_RELEASED, System.currentTimeMillis(), 0, code, (char) code)));
    }

    private static void key(int code) throws Exception {
        press(code, true);
        press(code, false);
        Thread.sleep(120);
    }

    private static void collect(Container from, List<Component> into) {
        for (Component c : from.getComponents()) {
            if (!c.isVisible()) continue;
            into.add(c);
            if (c instanceof Container inner) collect(inner, into);
        }
    }

    private static List<Component> all() {
        List<Component> found = new ArrayList<>();
        collect(app.frame.getContentPane(), found);
        return found;
    }

    private static String text(Component c) {
        return c instanceof AbstractButton b ? b.getText() : c instanceof JLabel l ? String.valueOf(l.getText()) : "";
    }

    private static boolean visible(String text) { return all().stream().anyMatch(c -> text(c).contains(text)); }

    private static <T extends Component> T field(Class<T> type) {
        return type.cast(all().stream().filter(c -> c.getClass() == type).findFirst().orElseThrow());
    }

    private static void click(String text) throws Exception {
        ui(() -> {
            ((AbstractButton) all().stream().filter(c -> c instanceof AbstractButton && text(c).equals(text))
                    .findFirst().orElseThrow(() -> new AssertionError("no button " + text))).doClick(0);
            return null;
        });
        Thread.sleep(150);
    }

    /** Picks an entry of the open menu or of one of its submenus. */
    private static void choose(String text) throws Exception {
        ui(() -> {
            var menu = (javax.swing.JPopupMenu) MenuSelectionManager.defaultManager().getSelectedPath()[0];
            for (Component c : menu.getComponents()) {
                if (!(c instanceof javax.swing.JMenuItem item)) continue; // a line
                if (item instanceof javax.swing.JMenu sub) {
                    for (Component d : sub.getMenuComponents())
                        if (d instanceof AbstractButton b && b.getText().equals(text)) item = (javax.swing.JMenuItem) d;
                }
                if (!item.getText().equals(text)) continue;
                MenuSelectionManager.defaultManager().clearSelectedPath();
                item.doClick(0);
                return null;
            }
            throw new AssertionError("no entry " + text);
        });
        Thread.sleep(150);
    }

    private static List<String> lines() throws Exception { return Files.readAllLines(log.toPath()); }

    private static long count(String part) throws Exception { return lines().stream().filter(l -> l.contains(part)).count(); }

    private static List<String> moves() throws Exception { return lines().stream().filter(l -> l.contains("\"move\"")).toList(); }

    private static String lastMove() throws Exception { return moves().isEmpty() ? "" : moves().get(moves().size() - 1); }

    private static void shot(String name) throws Exception {
        Thread.sleep(200);
        BufferedImage image = ui(() -> {
            Container c = app.frame.getRootPane();
            BufferedImage i = new BufferedImage(c.getWidth(), c.getHeight(), BufferedImage.TYPE_INT_RGB);
            c.printAll(i.getGraphics());
            Object[] path = MenuSelectionManager.defaultManager().getSelectedPath();
            if (path.length > 0) {
                Component menu = (Component) path[0];
                var at = menu.getLocationOnScreen();
                var base = c.getLocationOnScreen();
                menu.printAll(i.getGraphics().create(at.x - base.x, at.y - base.y, menu.getWidth(), menu.getHeight()));
            }
            return i;
        });
        ImageIO.write(image, "png", new File(shots, name + ".png"));
    }
}
