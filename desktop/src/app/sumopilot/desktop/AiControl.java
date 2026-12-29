package app.sumopilot.desktop;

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
    static final List<String> JUMPS = List.of("hoch", "weit"), POSTURES = List.of("balancieren", "springen", "kicken"),
            TRICKS = List.of("drehen", "klopfen", "kopfschuetteln", "metronom", "wellen", "drehsprung", "drehen_und_aufstellen", "spirale", "slalom"),
            EYES = List.of("am_hellsten", "gedimmt", "aus", "rot", "blinken", "wechselblinker", "pulsieren", "normal");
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
                result = Mcp.problem("Das ging schief: " + e);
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
        if (!allowed()) throw new Refused("Der Mensch hat die KI-Steuerung ausgeschaltet.");
        if (!ui(app::connected)) throw new Refused("Der Roboter ist nicht verbunden. Der Mensch muss in SumoPilot „Verbinden“ anklicken.");
        switch (tool) {
            case "status" -> { return answer(ui(this::state)); }
            case "kamera" -> { return withPicture(freeText()); }
            case "karte" -> { return map(); }
            case "stopp" -> {
                ui(() -> {
                    app.emergencyStop();
                    return null;
                });
                return answer("Angehalten.");
            }
            default -> { }
        }
        turn.lock();
        try {
            if (!allowed()) throw new Refused("Der Mensch hat die KI-Steuerung ausgeschaltet.");
            return switch (tool) {
                case "fahren" -> drive(number(args, "tempo", -BACKWARD, FORWARD, null), number(args, "lenkung", -STEER, STEER, 0.0),
                        number(args, "sekunden", .2, LONGEST_MS / 1000.0, null));
                case "drehen" -> turnBy(number(args, "grad", -180, 180, null));
                case "patrouille" -> patrol(number(args, "sekunden", 5, 600, 60.0));
                case "springen" -> {
                    int type = one(args, "art", JUMPS) == 0 ? SumoClient.JUMP_HIGH : SumoClient.JUMP_LONG;
                    if (ui(app::tooWeakToJump)) throw new Refused("Zum Springen ist der Akku zu leer.");
                    act("springt", () -> app.aiJump(type));
                    Thread.sleep(4000); // it may have to change its posture first
                    yield withPicture("Gesprungen, falls Platz und Akku reichten. " + ui(this::state));
                }
                case "haltung" -> {
                    int to = one(args, "haltung", POSTURES);
                    act("wechselt die Haltung", () -> app.perform(c -> c.posture(to)));
                    Thread.sleep(2500);
                    yield answer(ui(this::state));
                }
                case "trick" -> {
                    int id = one(args, "trick", TRICKS) + 1;
                    act("macht einen Trick", () -> app.perform(c -> c.animation(id)));
                    Thread.sleep(4000);
                    yield withPicture("Der Trick läuft oder ist fertig.");
                }
                case "hupen" -> {
                    act("hupt", () -> app.perform(SumoClient::horn));
                    yield answer("Gehupt.");
                }
                case "augen" -> {
                    int to = one(args, "licht", EYES);
                    act("stellt die Augen um", () -> {
                        if (to < Lights.values().length) app.shine(Lights.values()[to]);
                        else app.perform(c -> c.lights(null));
                    });
                    yield answer("Die Augen stellen sich gleich um.");
                }
                default -> throw new Refused("Das gibt es nicht: " + tool);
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
        Pose before = begin(mine, String.format(Locale.GERMAN, "fährt %.1f Sekunden %s", seconds, speed < 0 ? "zurück" : "vorwärts"));
        long end = System.nanoTime() + (long) (seconds * 1e9);
        String why = null;
        try {
            while (why == null && System.nanoTime() < end) {
                if (movement != mine) why = "Abgebrochen: STOPP, oder der Mensch hat übernommen.";
                else if (!ui(app::connected)) why = "Abgebrochen: Die Verbindung ist weg.";
                else if (app.video.pictureAge() > NO_PICTURE_MS) why = "Angehalten: Es kommt kein Kamerabild mehr.";
                else if (tempo > 0 && sees && free.ahead < room(tempo)) why = "Von selbst angehalten: Vor ihm ist ein Hindernis.";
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
        return report((why == null ? "Gefahren." : why) + (tempo < speed ? " Ohne Hinderniserkennung nur mit Tempo " + UNPROTECTED + "." : ""), before);
    }

    /** The faster, the more room it needs to stop: the picture arrives late, and so does the command. */
    private static double room(double speed) { return .26 + speed * .01; }

    private Map<String, Object> turnBy(double degrees) throws Exception {
        Object mine = new Object();
        Pose before = begin(mine, String.format(Locale.GERMAN, "dreht sich um %.0f°", degrees));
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
        return report("Gedreht.", before);
    }

    private Map<String, Object> patrol(double seconds) throws Exception {
        String problem = ui(() -> {
            if (!app.startPatrolForAi()) return "Die Patrouille geht nicht: Es ist noch kein Kamerabild da.";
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
        return answer(String.format(Locale.GERMAN, "Die Patrouille läuft %.0f Sekunden lang.", seconds));
    }

    /** @return where it was */
    private Pose begin(Object mine, String what) throws Exception {
        return ui(() -> {
            app.letGo();
            if (patrolEnd != null) patrolEnd.stop();
            movement = mine;
            app.video.say("KI: " + what);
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
            app.video.say("KI: " + what);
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
        if (f == null || System.nanoTime() - f.at > 2_000_000_000L) return "Freie Strecke unbekannt, die Hinderniserkennung läuft gerade nicht.";
        if (f.dark) return "Freie Strecke unbekannt, es ist zu dunkel.";
        return "Freie Strecke, geschätzt: links (30°) " + metres(f.left) + ", geradeaus " + metres(f.ahead) + ", rechts (30°) " + metres(f.right) + ".";
    }

    private static String metres(double m) {
        return m >= FloorView.FAR - .01 ? "3 m oder mehr" : m < .2 ? "nichts" : String.format(Locale.GERMAN, "%.1f m", m);
    }

    private String state() {
        return app.stateForAi() + (busy() ? " Er ist unterwegs." : " Er steht.") + " " + freeText() + " " + place(app.position());
    }

    private static String place(Pose p) {
        if (p == null) return "Standort noch unbekannt.";
        return String.format(Locale.GERMAN, "Standort auf der Karte: x %.1f m, y %.1f m, Blickrichtung %.0f° (0° ist oben, 90° rechts).", p.x(), p.y(),
                (Math.toDegrees(p.heading()) % 360 + 360) % 360);
    }

    private Map<String, Object> report(String what, Pose before) throws Exception {
        Pose now = ui(app::position);
        String moved = before == null || now == null ? "" : String.format(Locale.GERMAN, " Laut Kamera etwa %.1f m bewegt und %.0f° gedreht.",
                Math.hypot(now.x() - before.x(), now.y() - before.y()), Math.toDegrees(turned(now.heading() - before.heading())));
        return withPicture(what + moved + " " + freeText() + " " + place(now));
    }

    private Map<String, Object> withPicture(String text) throws Exception {
        byte[] jpeg = ui(app.video::jpeg);
        if (jpeg == null || app.video.pictureAge() > 2000) return answer(text + " Es ist kein aktuelles Kamerabild da.");
        return answer(text, picture(jpeg, "image/jpeg"));
    }

    private Map<String, Object> map() throws Exception {
        Mapping.View now = ui(app::map);
        if (now == null) throw new Refused("Es gibt noch keine Karte. Sie entsteht beim Fahren.");
        BufferedImage paper = MapPicture.paper(now);
        double scale = Math.min(1, 900.0 / Math.max(paper.getWidth(), paper.getHeight()));
        BufferedImage small = new BufferedImage((int) (paper.getWidth() * scale), (int) (paper.getHeight() * scale), BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D g = small.createGraphics();
        g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.drawImage(paper, 0, 0, small.getWidth(), small.getHeight(), null);
        g.dispose();
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        javax.imageio.ImageIO.write(small, "png", png);
        return answer("Dunkel sind Wände und Möbel, hellgrün ist freier Boden, der Rest ist unbekannt. Ein Kästchen ist 1 Meter. "
                + place(ui(app::position)) + (now.sure() ? "" : " Der Standort ist gerade nur geschätzt."), picture(png.toByteArray(), "image/png"));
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
        if (!(v instanceof Double d) || d.isNaN()) throw new Refused("„" + name + "“ muss eine Zahl sein.");
        return Math.max(least, Math.min(most, d));
    }

    private static int one(Object args, String name, List<String> of) throws Refused {
        int i = of.indexOf(String.valueOf(Json.get(args, name)));
        if (i < 0) throw new Refused("„" + name + "“ muss eins davon sein: " + String.join(", ", of));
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
