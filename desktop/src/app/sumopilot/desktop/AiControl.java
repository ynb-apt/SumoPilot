package app.sumopilot.desktop;

import static app.sumopilot.desktop.Text.t;

import app.sumopilot.robot.FloorView;
import app.sumopilot.robot.Lights;
import app.sumopilot.robot.RoomMap.Pose;
import app.sumopilot.robot.SumoClient;

import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.locks.ReentrantLock;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

/**
 * Does what an AI asks for, see {@link Mcp}. Only while the user allows it, only for a few seconds at a time, and
 * whatever the user does goes first.
 */
final class AiControl {
    static final List<String> JUMPS = List.of("high", "long"), POSTURES = List.of("balancing", "jumping", "kicking"),
            TRICKS = List.of("spin", "tap", "shake_head", "metronome", "waves", "spin_jump", "spin_and_stand_up", "spiral", "slalom"),
            EYES = List.of("brightest", "dimmed", "off", "red", "blinking", "alternating", "pulsing", "normal");
    private static final double HALF_WIDTH = .175; // of the robot and some reserve, metres
    private static final int FORWARD = 50, BACKWARD = 30, STEER = 30, UNPROTECTED = 25; // percent
    private static final int LONGEST_MS = 5000, NO_PICTURE_MS = 700;

    private final Main app;
    private final ReentrantLock turn = new ReentrantLock(true); // one movement after the other
    private volatile ServerSocketChannel server; // null while not allowed
    private volatile Object movement; // null unless the AI is driving; somebody else sets it to null to stop that
    private boolean patrolling; // because the AI wants to
    private Timer patrolEnd;

    /** How far it is free: left, ahead, right, in metres. */
    private record Free(double left, double ahead, double right, boolean dark, long at) {}

    private final FloorView floor = new FloorView();
    private volatile Free free;

    AiControl(Main app) { this.app = app; }

    boolean allowed() { return server != null; }

    /** Whether the robot is moving right now because the AI wants to. */
    boolean moving() { return movement != null; }

    /** The same, or on patrol for the AI. Then the window need not be in front. */
    boolean busy() { return movement != null || patrolling && app.patrolling(); }

    /** The user or something else takes over. */
    void cancel() {
        patrolling = false;
        if (movement == null) return;
        movement = null;
        app.robotDrive(0, 0);
    }

    void allow() throws IOException {
        if (server != null) return;
        Path at = Mcp.socket();
        Files.createDirectories(at.getParent());
        try {
            Files.setPosixFilePermissions(at.getParent(), java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        } catch (UnsupportedOperationException e) {
            // Windows: the folder of a user is private anyway
        }
        Files.deleteIfExists(at); // left over from a crash, or of another window: the newest one counts
        ServerSocketChannel s = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
        s.bind(UnixDomainSocketAddress.of(at));
        server = s;
        Thread t = new Thread(() -> listen(s), "ai");
        t.setDaemon(true);
        t.start();
    }

    void forbid() {
        ServerSocketChannel s = server;
        if (s == null) return;
        server = null;
        cancel();
        try {
            s.close();
            Files.deleteIfExists(Mcp.socket());
        } catch (IOException e) {
            // nobody listens there any more
        }
    }

    private void listen(ServerSocketChannel s) {
        while (server == s) {
            try {
                SocketChannel c = s.accept();
                Thread t = new Thread(() -> serve(c), "ai-call");
                t.setDaemon(true);
                t.start();
            } catch (IOException e) {
                return;
            }
        }
    }

    private void serve(SocketChannel c) {
        try (c) {
            String line = new BufferedReader(new InputStreamReader(Channels.newInputStream(c), StandardCharsets.UTF_8)).readLine();
            if (line == null) return;
            Object result;
            try {
                Object params = Json.read(line);
                result = call(String.valueOf(Json.get(params, "name")), Json.get(params, "arguments"));
            } catch (Refused e) {
                result = Mcp.problem(e.getMessage());
            } catch (Exception e) {
                System.err.println(e);
                result = Mcp.problem("That went wrong: " + e);
            }
            Channels.newOutputStream(c).write((Json.write(result) + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            // the AI's program has ended
        }
    }

    /** Something the AI should know instead of an answer. */
    private static final class Refused extends Exception {
        Refused(String why) { super(why); }
    }

    private Map<String, Object> call(String tool, Object args) throws Exception {
        if (!allowed()) throw new Refused("The user has switched AI control off.");
        if (!ui(app::connected)) throw new Refused("The robot is not connected. The user must click “" + t("Connect") + "” in SumoPilot.");
        switch (tool) {
            case "status" -> { return answer(ui(this::state)); }
            case "camera" -> { return withPicture(freeText()); }
            case "map" -> { return map(); }
            case "stop" -> {
                ui(() -> {
                    app.emergencyStop();
                    return null;
                });
                return answer("Stopped.");
            }
            default -> { }
        }
        turn.lock();
        try {
            if (!allowed()) throw new Refused("The user has switched AI control off.");
            return switch (tool) {
                case "drive" -> drive(number(args, "speed", -BACKWARD, FORWARD, null), number(args, "steering", -STEER, STEER, 0.0),
                        number(args, "seconds", .2, LONGEST_MS / 1000.0, null));
                case "turn" -> turnBy(number(args, "degrees", -180, 180, null));
                case "patrol" -> patrol(number(args, "seconds", 5, 600, 60.0));
                case "jump" -> {
                    int type = one(args, "kind", JUMPS) == 0 ? SumoClient.JUMP_HIGH : SumoClient.JUMP_LONG;
                    if (ui(app::tooWeakToJump)) throw new Refused("The battery is too low for jumping.");
                    act(t("AI: jumps"), () -> app.aiJump(type));
                    Thread.sleep(4000); // it may have to change its posture first
                    yield withPicture("Jumped, if there was enough room and charge. " + ui(this::state));
                }
                case "posture" -> {
                    int to = one(args, "posture", POSTURES);
                    act(t("AI: changes the posture"), () -> app.perform(c -> c.posture(to)));
                    Thread.sleep(2500);
                    yield answer(ui(this::state));
                }
                case "trick" -> {
                    int id = one(args, "trick", TRICKS) + 1;
                    act(t("AI: does a trick"), () -> app.perform(c -> c.animation(id)));
                    Thread.sleep(4000);
                    yield withPicture("The trick is running or finished.");
                }
                case "honk" -> {
                    act(t("AI: honks"), () -> app.perform(SumoClient::horn));
                    yield answer("Honked.");
                }
                case "eyes" -> {
                    int to = one(args, "light", EYES);
                    act(t("AI: changes the eyes"), () -> {
                        if (to < Lights.values().length) app.shine(Lights.values()[to]);
                        else app.perform(c -> c.lights(null));
                    });
                    yield answer("The eyes will change in a moment.");
                }
                default -> throw new Refused("There is no such tool: " + tool);
            };
        } finally {
            turn.unlock();
        }
    }

    // ---- moving ----

    private Map<String, Object> drive(double speed, double steer, double seconds) throws Exception {
        boolean sees = free != null && !free.dark && System.nanoTime() - free.at < 1_500_000_000L;
        double tempo = sees ? speed : Math.min(speed, UNPROTECTED);
        Object mine = new Object();
        Pose before = begin(mine, speed < 0 ? t("AI: drives backward for {0} seconds", Text.number("%.1f", seconds))
                : t("AI: drives forward for {0} seconds", Text.number("%.1f", seconds)));
        long end = System.nanoTime() + (long) (seconds * 1e9);
        String why = null;
        try {
            while (why == null && System.nanoTime() < end) {
                if (movement != mine) why = "Ended early: STOP, or the user has taken over.";
                else if (!ui(app::connected)) why = "Ended early: the connection is gone.";
                else if (app.video.pictureAge() > NO_PICTURE_MS) why = "Stopped: no more camera pictures arrive.";
                else if (tempo > 0 && sees && free.ahead < room(tempo)) why = "Stopped by itself: there is an obstacle ahead.";
                else {
                    ui(() -> {
                        if (movement == mine) app.robotDrive((int) Math.round(tempo), (int) Math.round(steer));
                        return null;
                    });
                    Thread.sleep(40);
                }
            }
        } finally {
            end(mine);
        }
        return report((why == null ? "Done driving." : why) + (tempo < speed ? " Without obstacle detection, only at speed " + UNPROTECTED + "." : ""), before);
    }

    /** The faster, the more room it needs to stop: the picture arrives late, and so does the command. */
    private static double room(double speed) { return .26 + speed * .01; }

    private Map<String, Object> turnBy(double degrees) throws Exception {
        Object mine = new Object();
        Pose before = begin(mine, t("AI: turns by {0}°", Math.round(degrees)));
        try {
            ui(() -> {
                if (movement == mine) app.robotTurn(degrees);
                return null;
            });
            long end = System.nanoTime() + (long) ((.8 + Math.abs(degrees) / 150) * 1e9);
            while (movement == mine && System.nanoTime() < end) Thread.sleep(40);
        } finally {
            end(mine);
        }
        return report("Done turning.", before);
    }

    private Map<String, Object> patrol(double seconds) throws Exception {
        String problem = ui(() -> {
            if (!app.startPatrolForAi()) return "The patrol cannot start: there is no camera picture yet.";
            patrolling = true;
            if (patrolEnd != null) patrolEnd.stop();
            patrolEnd = new Timer((int) (seconds * 1000), e -> {
                if (patrolling) app.letGo();
            });
            patrolEnd.setRepeats(false);
            patrolEnd.start();
            return null;
        });
        if (problem != null) throw new Refused(problem);
        return answer(String.format(Locale.ROOT, "The patrol will run for %.0f seconds.", seconds));
    }

    /** @return where it was */
    private Pose begin(Object mine, String what) throws Exception {
        return ui(() -> {
            app.letGo();
            if (patrolEnd != null) patrolEnd.stop();
            movement = mine;
            app.video.say(what);
            return app.position();
        });
    }

    private void end(Object mine) throws Exception {
        ui(() -> {
            if (movement == mine) {
                movement = null;
                app.robotDrive(0, 0);
            }
            return null;
        });
        Thread.sleep(600); // until it stands and the picture shows it
    }

    private void act(String what, Runnable action) throws Exception {
        ui(() -> {
            app.letGo();
            app.video.say(what);
            action.run();
            return null;
        });
    }

    // ---- seeing ----

    /** Every analysed picture. */
    void seen(DepthEye.View view) {
        if (!allowed()) return;
        floor.look(view.near(), view.width(), view.height());
        double side = Math.toRadians(30);
        free = new Free(floor.clearance(-side, HALF_WIDTH), floor.clearance(0, HALF_WIDTH), floor.clearance(side, HALF_WIDTH), view.brightness() < 28, view.at());
    }

    private String freeText() {
        Free f = free;
        if (f == null || System.nanoTime() - f.at > 2_000_000_000L) return "Free distance unknown, obstacle detection is not running right now.";
        if (f.dark) return "Free distance unknown, it is too dark.";
        return "Free distance, estimated: left (30°) " + metres(f.left) + ", ahead " + metres(f.ahead) + ", right (30°) " + metres(f.right) + ".";
    }

    private static String metres(double m) {
        return m >= FloorView.FAR - .01 ? "3 m or more" : m < .2 ? "none" : String.format(Locale.ROOT, "%.1f m", m);
    }

    private String state() {
        return app.stateForAi() + (busy() ? " It is moving." : " It is standing.") + " " + freeText() + " " + place(app.position());
    }

    private static String place(Pose p) {
        if (p == null) return "Position still unknown.";
        return String.format(Locale.ROOT, "Position on the map: x %.1f m, y %.1f m, facing %.0f° (0° is up, 90° is right).", p.x(), p.y(),
                (Math.toDegrees(p.heading()) % 360 + 360) % 360);
    }

    private Map<String, Object> report(String what, Pose before) throws Exception {
        Pose now = ui(app::position);
        String moved = before == null || now == null ? "" : String.format(Locale.ROOT, " According to the camera, moved about %.1f m and turned %.0f°.",
                Math.hypot(now.x() - before.x(), now.y() - before.y()), Math.toDegrees(turned(now.heading() - before.heading())));
        return withPicture(what + moved + " " + freeText() + " " + place(now));
    }

    private Map<String, Object> withPicture(String text) throws Exception {
        byte[] jpeg = ui(app.video::jpeg);
        if (jpeg == null || app.video.pictureAge() > 2000) return answer(text + " There is no current camera picture.");
        return answer(text, picture(jpeg, "image/jpeg"));
    }

    private Map<String, Object> map() throws Exception {
        Mapping.View now = ui(app::map);
        if (now == null) throw new Refused("There is no map yet. It is drawn while driving.");
        BufferedImage paper = MapPicture.paper(now);
        double scale = Math.min(1, 900.0 / Math.max(paper.getWidth(), paper.getHeight()));
        BufferedImage small = new BufferedImage((int) (paper.getWidth() * scale), (int) (paper.getHeight() * scale), BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D g = small.createGraphics();
        g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.drawImage(paper, 0, 0, small.getWidth(), small.getHeight(), null);
        g.dispose();
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        javax.imageio.ImageIO.write(small, "png", png);
        return answer("Walls and furniture are dark, free floor is light green, the rest is unknown. One square is 1 metre. "
                + place(ui(app::position)) + (now.sure() ? "" : " The position is only an estimate right now."), picture(png.toByteArray(), "image/png"));
    }

    private static double turned(double a) { return a - 2 * Math.PI * Math.round(a / (2 * Math.PI)); }

    // ---- small things ----

    private static Map<String, Object> picture(byte[] data, String type) {
        return Json.of("type", "image", "data", Base64.getEncoder().encodeToString(data), "mimeType", type);
    }

    @SafeVarargs private static Map<String, Object> answer(String text, Map<String, Object>... more) {
        List<Object> content = new ArrayList<>(List.of(Json.of("type", "text", "text", text)));
        content.addAll(List.of(more));
        return Json.of("content", content);
    }

    /** @param usual null if it has to be there */
    private static double number(Object args, String name, double least, double most, Double usual) throws Refused {
        Object v = Json.get(args, name);
        if (v == null && usual != null) return usual;
        if (!(v instanceof Double d) || d.isNaN()) throw new Refused("“" + name + "” must be a number.");
        return Math.max(least, Math.min(most, d));
    }

    private static int one(Object args, String name, List<String> of) throws Refused {
        int i = of.indexOf(String.valueOf(Json.get(args, name)));
        if (i < 0) throw new Refused("“" + name + "” must be one of: " + String.join(", ", of));
        return i;
    }

    /** Everything about the window and the robot happens on the UI thread. */
    private static <T> T ui(Callable<T> work) throws Exception {
        FutureTask<T> task = new FutureTask<>(work);
        SwingUtilities.invokeLater(task);
        try {
            return task.get();
        } catch (ExecutionException e) {
            throw e.getCause() instanceof Exception x ? x : e;
        }
    }
}
