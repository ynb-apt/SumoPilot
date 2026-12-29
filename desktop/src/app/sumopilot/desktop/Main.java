package app.sumopilot.desktop;

import app.sumopilot.robot.BallFollower;
import app.sumopilot.robot.BallTracker;
import app.sumopilot.robot.Finder;
import app.sumopilot.robot.PatrolPilot;
import app.sumopilot.robot.HomeWifi;
import app.sumopilot.robot.Lights;
import app.sumopilot.robot.Protocol;
import app.sumopilot.robot.RoomMapper;
import app.sumopilot.robot.Sounds;
import app.sumopilot.robot.SumoClient;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FileDialog;
import java.awt.FlowLayout;
import java.awt.GraphicsDevice;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.KeyboardFocusManager;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.KeyEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.net.InterfaceAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;
import java.util.prefs.Preferences;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.MenuSelectionManager;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

/** SumoPilot for the computer: the same functions as the phone app, plus the keyboard. */
public final class Main {
    /** The robot sends its data here; a firewall has to let it through. */
    static final int UDP_PORT = 43210;
    /** How long the robot may take to show up in the home Wi-Fi. The test shortens it. */
    int homeTimeoutMs = 100_000;
    private static final int RECONNECT_MS = 45_000;
    private static final int[] SPEED_LIMIT = {35, 65, 100}, TURN_LIMIT = {30, 45, 70}, VOLUME = {0, 30, 60, 100};
    private static final String[] SPEEDS = {"Langsam", "Mittel", "Schnell"},
            VOLUMES = {"Stumm", "Leise", "Mittel", "Laut"},
            // The order of these matches the numbers of the robot.
            VOICES = {"Normal", "Roboter", "Insekt", "Monster"},
            // In the order of Lights and Sounds.
            LIGHTS = {"Am hellsten (Grün und Rot)", "Gedimmt", "Aus", "Rot", "Blinken", "Wechselblinker", "Pulsieren"},
            SOUNDS = {"Hupe", "Springen", "Feder spannen", "Herunterfallen", "Drehen", "Akku schwach"},
            POSTURES = {"Balancieren", "Springen", "Kicken"},
            TRICKS = {"Drehen", "Klopfen", "Kopfschütteln", "Metronom", "Wellen", "Drehsprung",
                    "Drehen und aufstellen", "Spirale", "Slalom"};
    private static final String UNREACHABLE = "In diesem Netz antwortet kein Jumping Sumo.",
            LOST = "Verbindung verloren. Ist der Roboter zu weit weg oder der Akku leer?",
            HOME_FAILED = "Der Roboter ist nicht im Haus-WLAN angekommen. Warte, bis seine Augen wieder dauerhaft leuchten "
                    + "(sonst aus- und einschalten). Dann zeigt „Haus-WLAN“ → „Fehlerbericht“, woran es lag.",
            LOW_BATTERY = "Akku schwach: Der Roboter springt erst wieder, wenn er geladen ist.";

    final JFrame frame = new JFrame("SumoPilot");
    private final CardLayout cards = new CardLayout();
    private final JPanel root = new JPanel(cards);
    final VideoPanel video = new VideoPanel();
    private final Joystick joystick = new Joystick(this::steer);
    private final Preferences saved = Preferences.userRoot().node("sumopilot");
    private final String simulator;

    private final Wifi wifi = new Wifi();
    private final boolean canSwitch = Wifi.canSwitch();
    /** Changing the Wi-Fi takes long and must happen in order. */
    private final ExecutorService wifiWork = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "wifi");
        t.setDaemon(true);
        return t;
    });
    private final ExecutorService fileWork = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "files");
        t.setDaemon(true);
        return t;
    });
    private SumoClient client;
    private volatile int attempt; // grows whenever a connection attempt ends, so late results are ignored
    private boolean driving;
    private Runnable again; // finds and connects to the same robot once more
    private long reconnectUntil; // 0 unless a lost connection is being restored
    private boolean rejoin; // the robot's Wi-Fi is known to be gone, so look for it at once
    private int signal = -1, band = -1, channel;

    private int speedLevel;
    private double stickX, stickY;

    // "Repeat drive": everything done between start and end, with its time.
    private record Step(long at, RobotAction action) {}
    private final List<Step> tape = new ArrayList<>();
    private long tapeStart;
    private boolean taping;
    private Timer playback; // null unless playing

    private BallFollower follower; // null unless following a ball
    private boolean picking;
    private long lastPicture;
    private volatile Thread eyeStart;
    private volatile DepthEye eye; // null until the first patrol or map, then kept
    private boolean loadingEye;
    private PatrolPilot patrol; // null unless on patrol
    private boolean preparingPatrol;
    private final Timer blind = new Timer(100, e -> stopWhenBlind());

    private Mapping mapping; // null until the first map, then kept
    private boolean drawingMap;
    private Mapping.View map; // null before the first picture
    private final Timer mapCommands = new Timer(30, e -> {
        if (client != null) mapping.driving(client.speed(), client.turn());
    });

    private final AiControl ai = new AiControl(this);

    private volatile AviWriter recorder; // null unless recording
    private File recordedFile;
    private DriveLog driveLog; // the same as recorder
    private final Timer driveLogging = new Timer(30, e -> {
        if (driveLog != null && client != null) driveLog.driving(client.speed(), client.turn());
    });

    public static void main(String[] args) throws IOException {
        if (args.length == 1 && args[0].equals("--mcp")) { // an AI's program wants to talk to the window
            Mcp.run(System.in, new java.io.PrintStream(new java.io.FileOutputStream(java.io.FileDescriptor.out)));
            System.exit(0);
        }
        System.setProperty("awt.useSystemAAFontSettings", "on");
        String simulator = args.length == 2 && args[0].equals("--host") ? args[1] : null;
        SwingUtilities.invokeLater(() -> new Main(simulator).frame.setVisible(true));
    }

    /** @param simulator address to connect to instead of looking for a robot, or null */
    Main(String simulator) {
        this.simulator = simulator;
        Look.install();
        root.setBackground(Look.INK);
        root.add(startPage(), "start");
        root.add(homePage(), "home");
        root.add(reportPage(), "report");
        root.add(drivePage(), "drive");
        frame.setContentPane(root);
        frame.setGlassPane(helpPage());
        frame.setIconImages(Look.icons());
        frame.setMinimumSize(new Dimension(1060, 600));
        frame.setSize(saved.getInt("width", 1180), saved.getInt("height", 760));
        frame.setLocationRelativeTo(null);
        frame.setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        frame.addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent e) { quit(); }
            // Never keep driving while the keys go to another window.
            // What the AI does goes on: the user writes to it in another window.
            @Override public void windowDeactivated(WindowEvent e) {
                if (ai.busy()) releaseKeys();
                else letGo();
            }
        });
        // Also when the computer shuts down: the profile must go and the usual Wi-Fi come back.
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            attempt++;
            ai.forbid();
            wifi.cancel();
            try {
                AviWriter w = recorder;
                if (w != null) w.finish();
            } catch (IOException e) {
                // nobody left to tell
            }
            wifi.leave(false);
        }));
        KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(this::onKey);
        new Gamepad(new Gamepad.Listener() {
            private volatile double[] stick; // the latest position not yet used; pads send more than the screen can show
            @Override public void onStick(double x, double y) {
                boolean waiting = stick != null;
                stick = new double[] {x, y};
                if (!waiting) SwingUtilities.invokeLater(() -> {
                    double[] now = stick;
                    stick = null;
                    if (driving && frame.isActive()) joystick.push(now[0], now[1]);
                });
            }
            @Override public void onButton(int button) {
                SwingUtilities.invokeLater(() -> {
                    if (!frame.isActive()) return;
                    if (driving) gamepadButton(button);
                    else if ((button == Gamepad.START || button == Gamepad.A) && search.isShowing()) search();
                });
            }
            @Override public void onPresence(String name) { SwingUtilities.invokeLater(() -> showPad(name)); }
        });
        setSpeedLevel(saved.getInt("speed", 0));
        video.enhance = saved.getBoolean("enhance", true);
        showNumbers();
        health.start();
        showStart(null, false);
    }

    private void quit() {
        if (frame.getGraphicsConfiguration().getDevice().getFullScreenWindow() != frame
                && frame.getExtendedState() == JFrame.NORMAL) {
            saved.putInt("width", frame.getWidth());
            saved.putInt("height", frame.getHeight());
        }
        frame.setVisible(false);
        disconnect(null);
        // Lets the client send its last "stop" before the Wi-Fi goes away.
        new Thread(() -> {
            try {
                Thread.sleep(300);
                if (eyeStart != null) eyeStart.join(3000);
            } catch (InterruptedException e) {
                // then quit right away
            }
            if (eye != null) eye.close();
            System.exit(0);
        }, "quit").start();
    }

    // ---- pages ----

    private final JLabel status = Look.label("", 15, Look.CIRCUIT);
    private final JLabel padStatus = Look.label("", 14, Look.DIM);
    private final JComponent search = Look.primary("Verbinden", null, e -> search());
    private final JComponent homeWifi = Look.control("Im ganzen Haus fahren: Haus-WLAN einrichten", null, e -> showHome());
    private final JComponent cancel = Look.control("Abbrechen", null, e -> disconnect(null));

    private JPanel startPage() {
        String third = canSwitch
                ? "3.&nbsp; „Verbinden“ anklicken. Um das WLAN kümmert sich die App. Das Internet über WLAN ist "
                        + "solange weg und kommt beim Trennen zurück."
                : "3.&nbsp; Den Computer mit dem WLAN „JumpingSumo-…“ verbinden, dann „Verbinden“ anklicken.";
        JPanel column = column(
                Look.label("SumoPilot", 34, Look.SHELL),
                Look.label("Steuerung für den Parrot Jumping Sumo", 16, Look.DIM), gap(18),
                Look.label(html("1.&nbsp; Akku einsetzen und den Roboter einschalten.<br><br>"
                        + "2.&nbsp; Warten, bis beide Augen dauerhaft leuchten.<br><br>" + third), 15, Look.SHELL), gap(14),
                padStatus, status, gap(14), search, gap(8), homeWifi, cancel);
        JPanel page = page();
        page.add(Look.robotPicture(170), at(0, 48));
        page.add(column, at(1, 0));
        return page;
    }

    private final JTextField homeName = field(new JTextField());
    private final JPasswordField homePassword = field(new JPasswordField());
    private final JLabel homeError = Look.label(" ", 14, Look.WARNING);
    private final JLabel homeHint = Look.label("", 14, Look.DIM);

    private JPanel homePage() {
        JPanel page = page();
        page.add(column(
                Look.label("Haus-WLAN", 26, Look.SHELL), gap(12),
                Look.label(html("Der Roboter wechselt aus seinem eigenen WLAN in dein Haus-WLAN (WPA2). "
                        + "Aus- und Einschalten macht das rückgängig.<br><br>Der Roboter hat keinen Passwortschutz: "
                        + "Jeder im selben WLAN kann ihn steuern und den WLAN-Schlüssel auslesen. Auch beim "
                        + "Einrichten wird der Schlüssel unverschlüsselt gefunkt."), 14, Look.SHELL), gap(16),
                Look.label("WLAN-Name", 14, Look.DIM), gap(4), homeName, gap(10),
                Look.label("WLAN-Passwort", 14, Look.DIM), gap(4), homePassword, gap(4), homeHint, homeError, gap(8),
                Look.primary("Einwählen", null, e -> submitHome()), gap(8),
                Look.control("Fehlerbericht vom Roboter holen", null, e -> fetchReport()), gap(8),
                Look.control("Zurück", null, e -> showStart(null, false))), at(0, 0));
        homePassword.addActionListener(e -> submitHome());
        return page;
    }

    private final JTextArea report = new JTextArea();

    private JPanel reportPage() {
        report.setEditable(false);
        report.setBackground(Look.INK);
        report.setForeground(Look.SHELL);
        report.setFont(new java.awt.Font(java.awt.Font.MONOSPACED, java.awt.Font.PLAIN, 13));
        JPanel page = new JPanel(new BorderLayout(0, 12));
        page.setBackground(Look.INK);
        page.setBorder(BorderFactory.createEmptyBorder(16, 16, 16, 16));
        page.add(Look.label("Fehlerbericht", 26, Look.SHELL), BorderLayout.NORTH);
        page.add(new JScrollPane(report), BorderLayout.CENTER);
        JPanel buttons = clear(new FlowLayout(FlowLayout.LEFT, 8, 0));
        buttons.add(Look.primary("Kopieren", null, e -> Toolkit.getDefaultToolkit().getSystemClipboard()
                .setContents(new StringSelection(report.getText()), null)));
        buttons.add(Look.control("Zurück", null, e -> showStart(null, false)));
        page.add(buttons, BorderLayout.SOUTH);
        return page;
    }

    private final JLabel battery = Look.label("", 14, Look.SHELL), link = Look.label("", 14, Look.SHELL),
            postureText = Look.label("", 14, Look.SHELL);
    private final Look.Button[] speeds = new Look.Button[SPEEDS.length];
    private final Look.Button auto = Look.control("Selbst fahren ▾", null, e -> autoButton());
    private final JLabel numberText = Look.label(" ", 13, Look.SHELL);
    private final JPanel numbers = Look.plate(new FlowLayout(FlowLayout.LEFT, 12, 5));
    private final Timer health = new Timer(500, e -> showHealth());
    private final Look.Button record = Look.control("Video", "V", e -> toggleRecording());
    private final Look.Button spring = Look.control("", "F", e -> perform(this::toggleSpring));
    private final Look.Button longJump = Look.primary("", "J", e -> perform(c -> jump(c, SumoClient.JUMP_LONG)));
    private final Look.Button posture = Look.control("Haltung", "G", e -> showPostures());
    private final Look.Button tricks = Look.control("Tricks", "T", e -> showTricks());
    private final Look.Button more = Look.control("Mehr", "M", e -> showMore());

    private JPanel drivePage() {
        JPanel left = Look.plate(new FlowLayout(FlowLayout.LEFT, 14, 11)), right = clear(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        for (JLabel l : new JLabel[] {battery, link, postureText}) left.add(l);
        JPanel tempo = clear(new GridLayout(1, 0, 3, 0));
        for (int i = 0; i < SPEEDS.length; i++) {
            int level = i;
            tempo.add(speeds[i] = tip(tight(Look.control(SPEEDS[i], String.valueOf(i + 1), e -> setSpeedLevel(level))),
                    "So schnell fährt der Roboter höchstens"));
        }
        tempo.setPreferredSize(new Dimension(234, 42));
        for (JComponent c : new JComponent[] {tempo, tip(auto, "Patrouille, Karte vom Raum, Ball verfolgen oder eine Fahrt wiederholen"),
                tip(Look.control("Foto", "P", e -> savePhoto()), "Speichert das Kamerabild"),
                tip(record, "Nimmt das Kamerabild auf"), tip(more, "Ton, Bild, WLAN, Vollbild und Hilfe"),
                tip(Look.control("Trennen", null, e -> disconnect(null)), "Beendet die Verbindung")}) right.add(c);
        JPanel top = clear(new BorderLayout());
        top.add(left, BorderLayout.WEST);
        top.add(right, BorderLayout.EAST);
        numbers.add(numberText);
        JPanel below = clear(new FlowLayout(FlowLayout.LEFT, 0, 8));
        below.add(numbers);
        top.add(below, BorderLayout.SOUTH);

        JPanel choices = clear(new GridLayout(1, 0, 8, 0)), turns = clear(new GridLayout(1, 0, 8, 0)),
                jumps = clear(new GridLayout(1, 0, 8, 0));
        choices.add(tip(posture, "Balancieren, Springen oder Kicken"));
        choices.add(tip(tricks, "Eingebaute Kunststücke"));
        turns.add(tight(Look.control("↶ 90°", "Q", e -> turnBy(-90))));
        turns.add(tight(Look.control("180°", "R", e -> turnBy(180))));
        turns.add(tight(Look.control("90° ↷", "E", e -> turnBy(90))));
        jumps.add(tight(longJump));
        jumps.add(tight(Look.primary(jumpText("Hoch"), "H", e -> perform(c -> jump(c, SumoClient.JUMP_HIGH)))));
        JPanel actions = clear(new GridBagLayout());
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = 0;
        c.weightx = 1;
        c.fill = GridBagConstraints.BOTH;
        c.insets.top = 8;
        int row = 0;
        tip(spring, "Spannt die Sprungfeder schon vor, dann geht der Sprung sofort los");
        for (JComponent part : new JComponent[] {choices, turns, spring, jumps}) {
            part.setPreferredSize(new Dimension(256, part == jumps ? 76 : 42));
            c.gridy = row++;
            actions.add(part, c);
        }

        JPanel stick = clear(new BorderLayout(0, 6));
        stick.add(joystick, BorderLayout.CENTER);
        stick.add(hint("W A S D oder Pfeiltasten"), BorderLayout.SOUTH);
        Look.Button stop = new Look.Button("STOPP", null, Look.STOP, Color.WHITE, 18, e -> userStop());
        stop.setPreferredSize(new Dimension(150, 58));
        JPanel stopBox = clear(new BorderLayout(0, 6)), middle = clear(new GridBagLayout());
        stopBox.add(stop, BorderLayout.CENTER);
        stopBox.add(hint("Leertaste"), BorderLayout.SOUTH);
        GridBagConstraints down = new GridBagConstraints();
        down.weighty = 1;
        down.anchor = GridBagConstraints.SOUTH;
        middle.add(stopBox, down);

        JPanel bottom = clear(new BorderLayout());
        bottom.add(stick, BorderLayout.WEST);
        bottom.add(middle, BorderLayout.CENTER);
        bottom.add(anchorBottom(actions), BorderLayout.EAST);
        video.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        video.add(top, BorderLayout.NORTH);
        video.add(bottom, BorderLayout.SOUTH);
        video.add(mapBox(), BorderLayout.WEST);
        // The keys belong to the robot here; otherwise the space bar would also press a button.
        noFocus(video);
        return video;
    }

    /** Small text that stays readable on top of the camera picture. */
    private static JComponent hint(String text) {
        JPanel plate = Look.plate(new FlowLayout(FlowLayout.CENTER, 10, 3)), row = clear(new FlowLayout(FlowLayout.CENTER, 0, 0));
        plate.add(Look.label(text, 12, Look.SHELL));
        row.add(plate);
        return row;
    }

    private static JPanel anchorBottom(JComponent c) {
        JPanel p = clear(new BorderLayout());
        p.add(c, BorderLayout.SOUTH);
        return p;
    }

    private static Look.Button tip(Look.Button b, String text) {
        b.setToolTipText(text);
        return b;
    }

    // ---- help ----

    private final JLabel keyHelp = Look.label("", 15, Look.SHELL);
    private String withPad, withoutPad;

    private static String table(String[][] rows) {
        StringBuilder table = new StringBuilder("<table cellpadding=4>");
        for (String[] r : rows)
            table.append("<tr><td><font color=#55C878>").append(r[0]).append("</font></td><td>").append(r[1]).append("</td></tr>");
        return table + "</table>";
    }

    private JPanel helpPage() {
        String[][] keys = {{"W A S D, Pfeiltasten", "fahren und lenken, auch mit Maus oder Gamepad"},
                {"Leertaste", "<b>STOPP</b>, hält alles an"}, {"1 &nbsp;2 &nbsp;3", "langsam, mittel, schnell"},
                {"H / J", "hoch springen / weit springen"}, {"Q / E / R", "90° links / 90° rechts / umdrehen"},
                {"G / T / N", "Haltung / Tricks / hupen"}, {"U / B", "Patrouille / Ball verfolgen"},
                {"K", "Karte vom Raum zeichnen"},
                {"P / V", "Foto / Video starten und beenden"}, {"F11 / Esc", "Vollbild an / aus"},
                {"I", "Messwerte zu Bild und Verbindung"}, {"F1", "diese Hilfe"}};
        String[][] pad = {{"<b>Gamepad</b>", ""}, {"Linker Stick", "fahren und lenken"}, {"RT / LT", "Gas / rückwärts"},
                {"Rechter Stick", "lenken, gedrückt: umdrehen"}, {"B", "<b>STOPP</b>, hält alles an"},
                {"A / X", "hoch springen / weit springen"}, {"Y", "Feder spannen oder entspannen"},
                {"LB / RB", "90° links / 90° rechts"}, {"Menü (☰)", "Patrouille starten und beenden"},
                {"Kreuz oben / unten", "schneller / langsamer"}, {"Kreuz links / rechts", "Karte / Foto"},
                {"Linker Stick gedrückt", "hupen"}};
        String left = table(keys);
        withPad = "<html><table cellpadding=0><tr valign=top><td>" + left + "</td><td width=30></td><td>" + table(pad) + "</td></tr></table></html>";
        withoutPad = "<html>" + left + "</html>";
        keyHelp.setText(withoutPad);
        JPanel shade = new JPanel(new GridBagLayout()) {
            @Override protected void paintComponent(java.awt.Graphics g) {
                g.setColor(new Color(0xD811150F, true));
                g.fillRect(0, 0, getWidth(), getHeight());
            }
        };
        shade.setOpaque(false);
        shade.add(column(Look.label("So steuerst du", 26, Look.SHELL), gap(8),
                keyHelp, gap(8),
                Look.label(html("Ein Klick in ein anderes Fenster hält den Roboter an."), 14, Look.DIM), gap(14),
                Look.primary("Los geht’s", null, e -> closeHelp())), at(0, 0));
        shade.addMouseListener(new java.awt.event.MouseAdapter() { // keeps clicks from reaching the buttons below
            @Override public void mousePressed(java.awt.event.MouseEvent e) { closeHelp(); }
        });
        noFocus(shade);
        return shade;
    }

    private void openHelp() {
        letGo();
        frame.getGlassPane().setVisible(true);
    }

    private void closeHelp() {
        frame.getGlassPane().setVisible(false);
        saved.putBoolean("help_seen", true);
    }

    // ---- state of the connection ----

    private int poor;
    private boolean advised;

    /** Says in one word how good the connection is, and in detail if wanted. */
    private void showHealth() {
        if (!driving || client == null) return;
        int pictures = video.perSecond(), delay = client.delay();
        boolean started = video.picture() != null;
        String word;
        if (client.silentFor() > 1200 || started && pictures == 0) word = "stockt";
        else if (!started) word = "…";
        else if (signal >= 0 && signal <= 1 || delay > 150 || pictures < 6) word = "schwach";
        else if (signal >= 0 && signal <= 2 || delay > 60 || pictures < 10) word = "mittel";
        else word = "gut";
        link.setText("Verbindung " + word);
        link.setForeground(word.equals("stockt") || word.equals("schwach") ? Look.WARNING : Look.SHELL);

        // Much signal but few pictures: perhaps other Wi-Fi is in the way. Must not hide another message.
        poor = word.equals("gut") || word.equals("…") || signal < 3 ? 0 : poor + 1;
        if (poor >= 16 && !advised && video.message() == null && video.hint() == null && ownWifi() && band == SumoClient.BAND_2_4_GHZ) {
            advised = true;
            video.say("Das Bild stockt. Vielleicht hilft „Mehr“ → „WLAN-Band“ → „5 GHz“");
        }
        int all = client.pictures() + client.missedPictures();
        numberText.setText((signal < 0 ? "" : "Signal " + signal + "/6  ·  ") + (delay < 0 ? "" : "Antwort " + delay + " ms  ·  ")
                + pictures + " Bilder/s  ·  " + (all == 0 ? 0 : Math.round(100.0 * client.missedPictures() / all)) + " % verloren  ·  App "
                + video.ownDelay() + " ms" + (band < 0 || !ownWifi() ? "" : "  ·  " + (band == 0 ? "2,4" : "5") + " GHz, Kanal " + channel));
    }

    /** Whether we are in the Wi-Fi the robot makes itself, not in the one at home. */
    private boolean ownWifi() {
        return client != null && (simulator != null || client.host().equals(Protocol.ROBOT_HOST));
    }

    private void showNumbers() {
        numbers.setVisible(saved.getBoolean("numbers", false));
        video.messageAt = numbers.isVisible() ? 128 : 92;
        video.revalidate();
        video.repaint();
    }

    private void toggleNumbers() {
        saved.putBoolean("numbers", !numbers.isVisible());
        showNumbers();
    }

    private void switchBand(int to) {
        perform(c -> c.wifiBand(to));
        rejoin = true;
        video.say("Der Roboter wechselt das WLAN-Band. Die App verbindet sich gleich neu.");
    }

    private static Look.Button tight(Look.Button b) {
        b.setBorder(BorderFactory.createEmptyBorder(8, 2, 6, 2));
        return b;
    }

    private static void noFocus(java.awt.Container parent) {
        for (java.awt.Component c : parent.getComponents()) {
            c.setFocusable(false);
            if (c instanceof java.awt.Container inner) noFocus(inner);
        }
    }

    private static <T extends JTextField> T field(T f) {
        f.setFont(Look.font(15, false));
        f.setBackground(new Color(0x23291F));
        f.setForeground(Look.SHELL);
        f.setCaretColor(Look.SHELL);
        f.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(new Color(0x5E6353)),
                BorderFactory.createEmptyBorder(8, 10, 8, 10)));
        f.setAlignmentX(0);
        return f;
    }

    private static JPanel page() {
        JPanel p = new JPanel(new GridBagLayout());
        p.setBackground(Look.INK);
        return p;
    }

    private static GridBagConstraints at(int column, int gapRight) {
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = column;
        c.insets.right = gapRight;
        return c;
    }

    private static JPanel column(JComponent... parts) {
        JPanel p = clear(null);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        for (JComponent c : parts) {
            if (!(c instanceof JLabel)) c.setMaximumSize(new Dimension(440, c.getPreferredSize().height));
            p.add(c);
        }
        JComponent width = (JComponent) Box.createHorizontalStrut(440);
        width.setAlignmentX(0);
        p.add(width);
        return p;
    }

    private static JComponent gap(int height) {
        JComponent c = (JComponent) Box.createVerticalStrut(height);
        c.setAlignmentX(0);
        return c;
    }

    private static JPanel clear(java.awt.LayoutManager layout) {
        JPanel p = new JPanel(layout);
        p.setOpaque(false);
        return p;
    }

    private static String html(String text) { return "<html><div style='width:330px'>" + text + "</div></html>"; }

    private static String jumpText(String how) { return "<html><center>" + how + "<br>springen</center></html>"; }

    /** @param message may be null */
    private void showStart(String message, boolean busy) {
        if (busy && reconnectUntil != 0) message = "Verbindung verloren. Die App verbindet sich neu …";
        MenuSelectionManager.defaultManager().clearSelectedPath();
        frame.getGlassPane().setVisible(false);
        driving = false;
        status.setText(message == null ? "" : html(message));
        status.setForeground(busy ? Look.CIRCUIT : Look.WARNING);
        search.setVisible(!busy);
        homeWifi.setVisible(!busy && canSwitch);
        cancel.setVisible(busy);
        cards.show(root, "start");
        (busy ? cancel : search).requestFocusInWindow();
    }

    private void showDrive() {
        driving = true;
        postureText.setText("");
        longJump.setText(jumpText("Weit"));
        spring.setText("Feder spannen");
        battery.setText("Akku –");
        battery.setForeground(Look.SHELL);
        link.setText("Verbindung …");
        signal = band = -1;
        poor = 0;
        video.reset();
        showAuto();
        cards.show(root, "drive");
        frame.requestFocusInWindow();
        client.requestStates(); // the first answers may have arrived before this page was shown
        if (reconnectUntil != 0) video.say("Wieder verbunden");
        reconnectUntil = 0;
        rejoin = false;
        watch();
        if (!saved.getBoolean("help_seen", false)) openHelp();
    }

    // ---- connecting ----

    /** One button for everything: first the network we are in, then the robot's own Wi-Fi. */
    private void search() {
        if (simulator != null) {
            again = () -> connect(events -> new SumoClient(simulator, null, events));
            again.run();
            return;
        }
        showStart("Suche nach dem Roboter …", true);
        int mine = attempt;
        Thread t = new Thread(() -> {
            Socket found = findNearby();
            SwingUtilities.invokeLater(() -> {
                if (attempt != mine) {
                    if (found != null) Finder.close(found);
                } else if (found != null) {
                    connectTo(found);
                } else {
                    again = () -> {
                        if (rejoin) viaRobotWifi();
                        else connect(events -> new SumoClient(Protocol.ROBOT_HOST, null, events)); // perhaps only a short dropout
                        rejoin = true;
                    };
                    viaRobotWifi();
                }
            });
        }, "finder");
        t.setDaemon(true);
        t.start();
    }

    private void viaRobotWifi() {
        inRobotWifi(() -> connect(events -> new SumoClient(Protocol.ROBOT_HOST, null, events)));
    }

    /** @return a robot in one of the networks this computer is in right now, or null */
    private static Socket findNearby() {
        for (InterfaceAddress a : Wifi.localNetworks()) {
            Socket found = Finder.find(a.getAddress(), a.getNetworkPrefixLength(), null);
            if (found != null) return found;
        }
        return null;
    }

    private void connectTo(Socket found) {
        again = () -> {
            showStart("Suche nach dem Roboter …", true);
            findRobot((int) Math.max(1, reconnectUntil - now()), LOST);
        };
        connect(events -> new SumoClient(found, null, events));
    }

    /** @param use runs on the UI thread once the computer is in the robot's Wi-Fi */
    private void inRobotWifi(Runnable use) {
        if (!canSwitch) {
            use.run();
            return;
        }
        showStart("Suche nach dem Roboter …", true);
        int mine = attempt;
        wifiWork.execute(() -> {
            if (attempt != mine) return;
            String problem = null;
            try {
                wifi.joinRobot(() -> attempt == mine, this::choose);
            } catch (Wifi.Problem e) {
                problem = e.getMessage();
            }
            String message = problem;
            SwingUtilities.invokeLater(() -> {
                if (attempt != mine) return;
                if (message != null) disconnect(message);
                else use.run();
            });
        });
    }

    private String choose(List<String> robots) {
        Object[] choice = new Object[1];
        try {
            SwingUtilities.invokeAndWait(() -> choice[0] = JOptionPane.showInputDialog(frame, "Welcher Roboter?",
                    "SumoPilot", JOptionPane.PLAIN_MESSAGE, null, robots.toArray(), robots.get(0)));
        } catch (InterruptedException | java.lang.reflect.InvocationTargetException e) {
            return null;
        }
        return (String) choice[0];
    }

    /** Looks for the robot among all devices in the network, again and again until the time is up. */
    private void findRobot(int timeoutMs, String failure) {
        int mine = attempt;
        long deadline = now() + timeoutMs;
        Thread t = new Thread(() -> {
            do {
                Socket found = findNearby();
                if (found != null) {
                    SwingUtilities.invokeLater(() -> {
                        if (attempt == mine && client == null) connectTo(found);
                        else Finder.close(found);
                    });
                    return;
                }
                sleep(1000);
            } while (attempt == mine && now() < deadline);
            SwingUtilities.invokeLater(() -> {
                if (attempt == mine) disconnect(failure);
            });
        }, "finder");
        t.setDaemon(true);
        t.start();
    }

    private void connect(Function<SumoClient.Listener, SumoClient> create) {
        showStart("Verbinde mit dem Roboter …", true);
        RobotEvents events = new RobotEvents();
        client = events.source = create.apply(events);
        client.listenOn(UDP_PORT);
        client.connect();
    }

    /** Keeps trying for a while, without the user having to do anything. */
    private void reconnect() {
        if (reconnectUntil == 0) reconnectUntil = now() + RECONNECT_MS;
        if (client != null) client.close();
        client = null;
        int mine = ++attempt;
        if (recorder != null) toggleRecording();
        letGo();
        showStart(LOST, true);
        Timer t = new Timer(1000, e -> {
            if (attempt == mine) again.run();
        });
        t.setRepeats(false);
        t.start();
    }

    /** Ends whatever is going on and shows the start page, with a message unless null. */
    private void disconnect(String message) {
        reconnectUntil = 0;
        rejoin = false;
        if (client != null) client.close();
        client = null;
        attempt++;
        wifi.cancel();
        wifiWork.execute(() -> {
            sleep(300); // lets the client send its last "stop"
            wifi.leave(true);
        });
        if (recorder != null) toggleRecording();
        letGo();
        if (drawingMap) stopMap();
        tape.clear();
        taping = false;
        showStart(message, false);
    }

    /** Forwards events to the UI thread and ignores connections we already gave up on. */
    private final class RobotEvents implements SumoClient.Listener {
        SumoClient source;

        private void post(Runnable r) {
            SwingUtilities.invokeLater(() -> {
                if (client == source) r.run();
            });
        }

        private void say(String text) { post(() -> video.say(text)); }

        @Override public void onConnected() { post(Main.this::showDrive); }

        @Override public void onDisconnected(SumoClient.End reason) {
            post(() -> {
                boolean trying = reconnectUntil != 0;
                if (trying ? now() < reconnectUntil : reason == SumoClient.End.LOST) reconnect();
                else disconnect(trying ? LOST : explain(reason));
            });
        }

        private String explain(SumoClient.End reason) {
            return switch (reason) {
                case LOST -> LOST;
                case REFUSED -> "Der Roboter ist schon mit einem anderen Gerät verbunden.";
                case SILENT -> "Der Roboter ist da, aber seine Daten kommen nicht an. Vermutlich blockiert sie die "
                        + "Firewall. Sie muss den UDP-Port " + UDP_PORT + " erlauben"
                        + (canSwitch ? ", bei ufw im Terminal mit:<br><b>sudo ufw allow " + UDP_PORT + "/udp</b>" : ".");
                default -> canSwitch ? UNREACHABLE
                        : UNREACHABLE + " Ist der Computer mit dem WLAN „JumpingSumo-…“ verbunden?";
            };
        }

        @Override public void onVideoFrame(byte[] jpeg) {
            video.show(jpeg);
            AviWriter w = recorder;
            if (w == null) return;
            try {
                w.add(jpeg);
            } catch (IOException e) { // disk full
                post(() -> {
                    if (recorder == w) toggleRecording();
                    video.say("Aufnahme abgebrochen: " + e.getMessage());
                });
            }
        }

        @Override public void onBattery(int percent) {
            post(() -> {
                battery.setText("Akku " + percent + " %");
                battery.setForeground(percent <= 15 ? Look.WARNING : Look.SHELL);
            });
        }

        @Override public void onLinkQuality(int q) { post(() -> signal = q); }

        @Override public void onWifi(int b, int c) {
            post(() -> {
                band = b;
                channel = c;
            });
        }

        @Override public void onLightsRefused() { say("Dieser Roboter kennt das Lichtprogramm nicht"); }

        @Override public void onPosture(int p) {
            if (p == SumoClient.POSTURE_STUCK) say("Der Roboter steckt fest");
            post(() -> {
                if (p == SumoClient.POSTURE_STUCK) {
                    stopBall();
                    if (patrol != null) patrol.stuck(now());
                }
                postureText.setText(p >= 0 && p < POSTURES.length ? POSTURES[p] : "");
                longJump.setText(p == SumoClient.POSTURE_KICKER ? "Kicken" : jumpText("Weit"));
            });
        }

        @Override public void onAlert(int alert) {
            if (alert == SumoClient.ALERT_LOW_BATTERY) say("Akku ist fast leer");
            if (alert == SumoClient.ALERT_CRITICAL_BATTERY) say("Akku ist leer, der Roboter schaltet gleich ab");
        }

        @Override public void onJumpProblem(int problem) {
            if (problem == SumoClient.JUMP_BLOCKED) say("Der Sprungmotor ist blockiert");
            if (problem == SumoClient.JUMP_OVERHEATED) say("Der Sprungmotor ist zu heiß. Kurz abkühlen lassen.");
        }

        @Override public void onJumpLoad(int load) {
            post(() -> spring.setText(source.springLoaded() ? "Feder entspannen" : "Feder spannen"));
        }
    }

    // ---- home Wi-Fi ----

    private void showHome() {
        String name = saved.get("home_ssid", "");
        homeName.setText(name.isEmpty() ? Wifi.currentSsid() : name);
        homePassword.setText("");
        homeHint.setText(saved.get("home_key", "").isEmpty() ? " " : "Passwort ist gespeichert, Feld kann leer bleiben");
        homeError.setText(" ");
        cards.show(root, "home");
        (homeName.getText().isEmpty() ? homeName : homePassword).requestFocusInWindow();
    }

    private void submitHome() {
        String ssid = homeName.getText().trim(), secret = new String(homePassword.getPassword());
        int bytes = ssid.getBytes(StandardCharsets.UTF_8).length;
        String oldKey = saved.get("home_key", "");
        boolean keep = secret.isEmpty() && ssid.equals(saved.get("home_ssid", "")) && !oldKey.isEmpty();
        if (bytes == 0 || bytes > 32) homeError.setText("Der WLAN-Name muss 1 bis 32 Zeichen haben");
        else if (!keep && (secret.length() < 8 || secret.length() > 63))
            homeError.setText("Das Passwort muss 8 bis 63 Zeichen haben");
        else joinHome(ssid, keep ? oldKey : null, secret);
    }

    private void joinHome(String ssid, String savedKey, String password) {
        withRobotShell(() -> {
            String key = savedKey != null ? savedKey : HomeWifi.key(ssid, password);
            HomeWifi.join(Protocol.ROBOT_HOST, null, ssid, key);
            return () -> {
                saved.put("home_ssid", ssid);
                saved.put("home_key", key);
                int mine = ++attempt;
                long deadline = now() + homeTimeoutMs;
                countDown(mine, deadline);
                wifiWork.execute(() -> {
                    wifi.leave(true);
                    SwingUtilities.invokeLater(() -> {
                        if (attempt == mine) findRobot((int) (deadline - now()), HOME_FAILED);
                    });
                });
            };
        });
    }

    /** Shows the seconds left and ends the attempt when they are over, whatever it is waiting for. */
    private void countDown(int mine, long deadline) {
        if (attempt != mine || client != null) return;
        long left = (deadline - now() + 999) / 1000;
        if (left <= 0) {
            disconnect(HOME_FAILED);
            return;
        }
        showStart("Der Roboter wechselt ins Haus-WLAN. Dieser Computer muss im selben Netz sein. Noch höchstens "
                + left + " Sekunden …", true);
        Timer t = new Timer(1000, e -> countDown(mine, deadline));
        t.setRepeats(false);
        t.start();
    }

    private void fetchReport() {
        withRobotShell(() -> {
            String text = HomeWifi.report(Protocol.ROBOT_HOST, null);
            return () -> {
                disconnect(null);
                report.setText(text);
                report.setCaretPosition(0);
                cards.show(root, "report");
            };
        });
    }

    /** Work in the robot's own Wi-Fi on a background thread; the result runs on the UI thread. */
    private interface ShellWork { Runnable run() throws IOException; }

    private void withRobotShell(ShellWork work) {
        inRobotWifi(() -> {
            showStart("Verbinde mit dem Roboter …", true);
            int mine = attempt;
            Thread t = new Thread(() -> {
                Runnable then;
                try {
                    then = work.run();
                } catch (HomeWifi.UnsupportedException e) {
                    then = () -> disconnect("Diese Roboter-Version kann nicht ins Haus-WLAN.");
                } catch (IOException e) {
                    then = () -> disconnect("Der Roboter lässt sich gerade nicht umstellen. Bitte aus- und einschalten "
                            + "und noch einmal versuchen.");
                }
                Runnable result = then;
                SwingUtilities.invokeLater(() -> {
                    if (attempt == mine) result.run();
                });
            }, "robot-shell");
            t.setDaemon(true);
            t.start();
        });
    }

    // ---- driving ----

    interface RobotAction { void run(SumoClient c); }

    private void steer(double x, double y) {
        if (x != 0 || y != 0) { // taking over the wheel
            ai.cancel();
            stopPlayback();
            stopBall();
            stopPatrol();
        }
        stickX = x;
        stickY = y;
        drive();
    }

    private void drive() {
        if (client == null || playback != null || follower != null || patrol != null || ai.moving()) return;
        int s = (int) Math.round(stickY * SPEED_LIMIT[speedLevel]), t = (int) Math.round(stickX * TURN_LIMIT[speedLevel]);
        if (taping) tape.add(new Step(now() - tapeStart, c -> c.drive(s, t)));
        client.drive(s, t);
    }

    private void setSpeedLevel(int level) {
        speedLevel = Math.floorMod(level, SPEED_LIMIT.length);
        for (int i = 0; i < speeds.length; i++) speeds[i].setForeground(i == speedLevel ? Look.CIRCUIT : Look.SHELL);
        saved.putInt("speed", speedLevel);
        drive();
    }

    /** Everything the driver does goes through here so that it can be repeated. */
    void perform(RobotAction action) {
        if (client == null) return;
        ai.cancel();
        stopPlayback();
        stopBall();
        stopPatrol();
        if (taping) tape.add(new Step(now() - tapeStart, action));
        action.run(client);
    }

    /** Says why the robot will not jump instead of letting the button do nothing. */
    private void jump(SumoClient c, int type) {
        if (c.tooWeakToJump()) video.say(LOW_BATTERY); // the robot has the final say
        if (c.jump(type) && !c.tooWeakToJump()) video.say("Geht in Sprunghaltung und springt dann");
    }

    private void toggleSpring(SumoClient c) {
        if (c.springLoaded()) {
            c.cancelJump();
            return;
        }
        if (c.tooWeakToJump()) video.say(LOW_BATTERY);
        c.loadSpring();
    }

    void letGo() {
        ai.cancel();
        stopPlayback();
        stopBall();
        stopPatrol();
        if (client != null) client.dropPlannedJump();
        releaseKeys();
    }

    private void releaseKeys() {
        held.clear();
        releasing.values().forEach(Timer::stop);
        releasing.clear();
        ramp.stop();
        keyX = keyY = 0;
        joystick.release();
    }

    void emergencyStop() {
        letGo();
        if (client != null) client.emergencyStop();
    }

    /** The user has had enough, so the AI may not go on either. */
    private void userStop() {
        emergencyStop();
        if (!ai.allowed()) return;
        ai.forbid();
        watch();
        video.say("KI-Steuerung ausgeschaltet");
    }

    // ---- for the AI, see AiControl ----

    boolean connected() { return driving && client != null; }

    boolean patrolling() { return patrol != null || preparingPatrol; }

    void robotDrive(int speed, int turn) {
        if (client != null) client.drive(speed, turn);
    }

    private void turnBy(double degrees) { perform(c -> robotTurn(degrees)); }

    void robotTurn(double degrees) {
        if (client == null) return;
        if (mapping != null) mapping.turnsBy(Math.toRadians(degrees));
        client.turnBy(degrees);
    }

    boolean tooWeakToJump() { return client == null || client.tooWeakToJump(); }

    void aiJump(int type) { perform(c -> jump(c, type)); }

    /** @return false if there is no picture yet */
    boolean startPatrolForAi() {
        if (video.picture() == null) return false;
        if (!patrolling()) togglePatrol();
        return patrolling();
    }

    /** Where it is on the map, null if unknown. */
    app.sumopilot.robot.RoomMap.Pose position() { return mapping == null ? null : mapping.position(); }

    String stateForAi() {
        String posture = postureText.getText(), said = video.hint();
        return battery.getText() + ". Haltung: " + (posture.isEmpty() ? "unbekannt" : posture) + ". Feder "
                + (client != null && client.springLoaded() ? "gespannt." : "entspannt.") + (said == null ? "" : " " + said + ".");
    }

    private void toggleAi() {
        if (ai.allowed()) {
            ai.forbid();
            watch();
            video.say("KI-Steuerung ausgeschaltet");
            return;
        }
        try {
            ai.allow();
        } catch (IOException | RuntimeException e) {
            video.say("Die KI-Steuerung geht nicht: " + e.getMessage());
            return;
        }
        video.say("Die KI darf jetzt steuern. STOPP schaltet sie wieder ab.");
        withEye(this::watch, () -> video.say("Die KI darf steuern, aber ohne Hinderniserkennung"));
    }

    /** The line that makes Claude Code know this app. */
    private static String mcpCommand() {
        String own = ProcessHandle.current().info().command().orElse("java");
        String start = own.endsWith("java") || own.endsWith("java.exe")
                ? "java -jar \"" + new File(Main.class.getProtectionDomain().getCodeSource().getLocation().getPath()) + "\"" : "\"" + own + "\"";
        return "claude mcp add --scope user sumopilot -- " + start + " --mcp";
    }

    // ---- menus ----

    private void showPostures() {
        JPopupMenu menu = new JPopupMenu();
        for (int i = 0; i < POSTURES.length; i++) {
            int p = i;
            menu.add(item(POSTURES[i], () -> perform(c -> c.posture(p))));
        }
        popUp(menu, posture);
    }

    private void showTricks() {
        JPopupMenu menu = new JPopupMenu();
        menu.add(item("Hupen (N)", this::horn));
        menu.addSeparator();
        for (int i = 0; i < TRICKS.length; i++) {
            int id = i + 1;
            menu.add(item(TRICKS[i], () -> perform(c -> c.animation(id))));
        }
        popUp(menu, tricks);
    }

    private void showMore() {
        JPopupMenu menu = new JPopupMenu();
        JMenu volume = new JMenu("Lautstärke"), voice = new JMenu("Stimme");
        for (int i = 0; i < VOLUMES.length; i++) {
            int percent = VOLUME[i];
            volume.add(item(VOLUMES[i], () -> perform(c -> c.volume(percent))));
        }
        for (int i = 0; i < VOICES.length; i++) {
            int theme = i;
            voice.add(item(VOICES[i], () -> perform(c -> c.voice(theme))));
        }
        menu.add(volume);
        menu.add(voice);
        menu.add(ownSounds());
        menu.add(eyes());
        menu.addSeparator();
        JMenu robotAi = new JMenu("KI-Steuerung");
        robotAi.add(item(ai.allowed() ? "✓ KI darf steuern" : "KI darf steuern", this::toggleAi));
        robotAi.add(item("Befehl zum Einrichten kopieren (Claude Code)", () -> {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(mcpCommand()), null);
            video.say("Kopiert. Im Terminal einfügen, einmal genügt.");
        }));
        menu.add(robotAi);
        menu.add(item(video.enhance ? "✓ Bild verbessern" : "Bild verbessern", () -> {
            video.enhance = !video.enhance;
            saved.putBoolean("enhance", video.enhance);
            video.say(video.enhance ? "Bild: schärfer, ruhiger, in dunklen Räumen heller" : "Bild: so, wie es der Roboter schickt");
        }));
        menu.add(item(numbers.isVisible() ? "✓ Messwerte (I)" : "Messwerte (I)", this::toggleNumbers));
        if (ownWifi()) {
            JMenu bands = new JMenu("WLAN-Band");
            bands.add(item((band == 1 ? "✓ " : "") + "5 GHz: weniger Störungen", () -> switchBand(SumoClient.BAND_5_GHZ)));
            bands.add(item((band == 0 ? "✓ " : "") + "2,4 GHz: mehr Reichweite", () -> switchBand(SumoClient.BAND_2_4_GHZ)));
            menu.add(bands);
        }
        menu.addSeparator();
        menu.add(item("Vollbild (F11)", this::toggleFullscreen));
        menu.add(item("Hilfe (F1)", this::openHelp));
        popUp(menu, more);
    }

    private JMenu eyes() {
        JMenu menu = new JMenu("Augen");
        Lights now = client == null ? null : client.lights();
        menu.add(item((now == null ? "✓ " : "") + "Normal (Grün)", () -> perform(c -> c.lights(null))));
        for (Lights l : Lights.values())
            menu.add(item((now == l ? "✓ " : "") + LIGHTS[l.ordinal()], () -> shine(l)));
        return menu;
    }

    void shine(Lights l) {
        onRobot("Augen: " + LIGHTS[l.ordinal()] + ". Beim Fahren leuchten sie normal.",
                "Die Augen lassen sich gerade nicht umstellen", host -> l.store(host, null), c -> c.lights(l));
    }

    private JMenu ownSounds() {
        JMenu menu = new JMenu("Eigene Töne");
        for (Sounds s : Sounds.values())
            menu.add(item(SOUNDS[s.ordinal()] + (s == Sounds.HORN ? " (N)" : "") + " …", () -> chooseSound(s)));
        menu.addSeparator();
        menu.add(item("Alle Originaltöne zurück", () -> onRobot("Alle Töne sind wieder wie ab Werk",
                "Die Töne ließen sich nicht zurücksetzen", host -> Sounds.restore(host, null), c -> { })));
        return menu;
    }

    private void chooseSound(Sounds s) {
        FileDialog dialog = new FileDialog(frame, "Ton für „" + SOUNDS[s.ordinal()] + "“ auswählen", FileDialog.LOAD);
        dialog.setVisible(true);
        if (dialog.getFile() != null) useSound(s, new File(dialog.getDirectory(), dialog.getFile()));
    }

    void useSound(Sounds s, File file) {
        String name = SOUNDS[s.ordinal()];
        onRobot("Neuer Ton für „" + name + "“ ist auf dem Roboter", "Der Ton kam nicht auf dem Roboter an", host -> {
            short[] samples;
            try {
                samples = Recording.read(file);
            } catch (javax.sound.sampled.UnsupportedAudioFileException e) {
                throw new BadSound("Diese Datei kann ich nicht lesen. WAV geht immer, MP3 und andere nur mit ffmpeg.");
            }
            if (samples == null) throw new BadSound("In dieser Datei ist nichts zu hören");
            s.replace(host, null, samples);
        }, c -> {
            if (s == Sounds.HORN) c.horn();
        });
    }

    /** Its message is meant for the user. */
    private static final class BadSound extends IOException {
        BadSound(String text) { super(text); }
    }

    private interface RobotFiles { void change(String host) throws IOException; }

    /** Changes files on the connected robot in the background, one after the other. */
    private void onRobot(String done, String failed, RobotFiles files, RobotAction then) {
        SumoClient c = client;
        if (c == null) return;
        video.say("Einen Moment …");
        fileWork.execute(() -> {
            String problem = null;
            try {
                files.change(c.host());
            } catch (BadSound e) {
                problem = e.getMessage();
            } catch (IOException e) {
                System.err.println(e);
                problem = failed;
            }
            String text = problem;
            SwingUtilities.invokeLater(() -> {
                if (client != c) return;
                video.say(text != null ? text : done);
                if (text == null) then.run(c);
            });
        });
    }

    private void horn() {
        perform(SumoClient::horn);
    }

    private void autoButton() {
        if (taping) toggleTape();
        else if (picking || follower != null || patrol != null || preparingPatrol || playback != null) letGo();
        else {
            JPopupMenu menu = new JPopupMenu();
            menu.add(item("Patrouille: umherfahren und ausweichen (U)", this::togglePatrol));
            menu.add(item("Ball verfolgen (B)", this::toggleBall));
            menu.addSeparator();
            menu.add(item(drawingMap ? "✓ Karte vom Raum zeichnen (K)" : "Karte vom Raum zeichnen (K)", this::toggleMap));
            menu.addSeparator();
            menu.add(item("Fahrt aufnehmen", this::toggleTape));
            if (!tape.isEmpty()) menu.add(item("Aufgenommene Fahrt wiederholen", this::play));
            popUp(menu, auto);
        }
    }

    /** While the robot drives by itself, the same button ends that. */
    private void showAuto() {
        boolean busy = picking || follower != null || patrol != null || preparingPatrol || playback != null;
        auto.setText(taping ? "■ Aufnahme beenden" : busy ? "■ Beenden" : "Selbst fahren ▾");
        auto.setForeground(taping ? Look.WARNING : busy ? Look.CIRCUIT : Look.SHELL);
    }

    private static JMenuItem item(String text, Runnable action) {
        JMenuItem i = new JMenuItem(text);
        i.addActionListener(e -> action.run());
        return i;
    }

    private void popUp(JPopupMenu menu, JComponent anchor) {
        letGo(); // the menu takes the keys away
        Dimension size = menu.getPreferredSize();
        menu.show(anchor, anchor.getWidth() - size.width, anchor == more || anchor == auto ? anchor.getHeight() + 4 : -size.height - 4);
    }

    private void toggleFullscreen() {
        GraphicsDevice screen = frame.getGraphicsConfiguration().getDevice();
        boolean leave = screen.getFullScreenWindow() == frame;
        letGo();
        screen.setFullScreenWindow(leave ? null : frame);
    }

    // ---- follow a ball ----

    private void toggleBall() {
        if (picking || follower != null) {
            stopBall();
            return;
        }
        if (client == null) return;
        letGo();
        if (video.picture() == null) {
            video.say("Noch kein Kamerabild da");
            return;
        }
        picking = true;
        showAuto();
        video.say(null);
        video.hint("Klicke im Bild auf den Ball");
        video.letPick(this::startBall);
    }

    private void startBall() {
        try {
            video.track(this::followBall);
        } catch (BallTracker.UnsuitableException e) {
            video.say(e.reason == BallTracker.Reason.PALE ? "Zu wenig Farbe. Nimm etwas kräftig Buntes."
                    : "Die Farbe kommt im Bild zu oft vor. Nimm etwas, das sich abhebt.");
            return; // the next click may hit
        }
        picking = false;
        video.letPick(null);
        follower = new BallFollower();
        lastPicture = now();
        blind.start();
        video.say(null);
    }

    private void followBall(BallTracker.Ball position) {
        if (follower == null || client == null) return;
        lastPicture = now();
        follower.update(position, lastPicture, speedLevel);
        client.drive(follower.speed(), follower.turn());
        if (follower.missingFor(lastPicture) > 20_000) {
            stopBall();
            video.say("Ball nicht mehr gefunden");
            return;
        }
        video.hint(switch (follower.state()) {
            case FOLLOWING -> "Folgt dem Ball. STOPP oder Lenken bricht ab";
            case NEAR -> "Ball ist nah, der Roboter wartet";
            case LOST -> "Ball nicht zu sehen, der Roboter wartet";
        });
    }

    /** Without fresh pictures the robot must not keep moving. */
    private void stopWhenBlind() {
        if (client == null) return;
        if (follower != null && now() - lastPicture > 500) client.drive(0, 0);
        if (patrol != null && now() - lastPicture > 900) {
            client.drive(0, 0);
            video.showFloor(null);
            video.hint("Kein Kamerabild, der Roboter wartet");
        }
    }

    private void stopBall() {
        if (!picking && follower == null) return;
        boolean moving = follower != null;
        picking = false;
        follower = null;
        blind.stop();
        showAuto();
        video.letPick(null);
        video.stopTracking();
        if (moving && client != null) client.drive(0, 0);
    }

    // ---- patrol ----

    private void togglePatrol() {
        if (patrol != null || preparingPatrol) {
            stopPatrol();
            return;
        }
        if (client == null) return;
        letGo();
        if (video.picture() == null) {
            video.say("Noch kein Kamerabild da");
            return;
        }
        preparingPatrol = true;
        showAuto();
        video.say(null);
        video.hint("Die Patrouille startet …");
        withEye(() -> {
            if (preparingPatrol) startPatrol();
        }, () -> {
            stopPatrol();
            video.say("Die Patrouille läuft auf diesem Computer nicht");
        });
    }

    /** Loads the network that sees distances if it is not there yet. Both run on the UI thread. */
    private void withEye(Runnable then, Runnable failed) {
        if (eye != null) {
            then.run();
            return;
        }
        waitingForEye.add(then);
        eyeFailed.add(failed);
        if (loadingEye) return;
        loadingEye = true;
        Thread t = new Thread(() -> {
            DepthEye loaded = null;
            try {
                loaded = new DepthEye(this::seen);
            } catch (Exception | LinkageError e) { // e.g. no library for this processor
                System.err.println(e);
            }
            DepthEye result = loaded;
            SwingUtilities.invokeLater(() -> {
                loadingEye = false;
                eye = result;
                List<Runnable> next = new ArrayList<>(result != null ? waitingForEye : eyeFailed);
                waitingForEye.clear();
                eyeFailed.clear();
                next.forEach(Runnable::run);
            });
        }, "eye-start");
        t.setDaemon(true);
        eyeStart = t;
        t.start();
    }

    private final List<Runnable> waitingForEye = new ArrayList<>(), eyeFailed = new ArrayList<>();

    /** Called with every analysed picture on a background thread. */
    private void seen(DepthEye.View view) {
        SwingUtilities.invokeLater(() -> {
            patrol(view); // first, it has to react fast
            ai.seen(view);
            if (needsMap() && client != null) mapping.add(view);
        });
    }

    /** The patrol needs the map to know where it has not been yet, even if it is not shown. */
    private boolean needsMap() { return patrol != null || drawingMap || ai.allowed(); }

    /** The network only works while somebody needs it. */
    private void watch() {
        if (!needsMap() || eye == null) {
            video.watch(null);
            mapCommands.stop();
            if (mapping != null) mapping.driving(0, 0);
            return;
        }
        if (mapping == null) {
            mapping = new Mapping(simulator != null ? 0 : RoomMapper.LENS, v -> SwingUtilities.invokeLater(() -> {
                map = v;
                showMap();
            }));
        }
        mapCommands.start();
        DepthEye eye = this.eye;
        Mapping mapping = this.mapping;
        video.watch(picture -> {
            long at = System.nanoTime();
            mapping.frame(picture, at);
            eye.show(picture, at);
        });
    }

    private void startPatrol() {
        preparingPatrol = false;
        patrol = new PatrolPilot(System.nanoTime());
        lastPicture = now();
        blind.start();
        if (saved.getBoolean("map", true) && !drawingMap) startMap();
        watch();
    }

    private void patrol(DepthEye.View view) {
        if (patrol == null || client == null) return;
        lastPicture = now();
        if (view.brightness() < 28) {
            client.drive(0, 0);
            video.showFloor(null);
            video.hint("Zu dunkel, der Roboter wartet");
            return;
        }
        patrol.update(view.near(), view.width(), view.height(), view.change(), lastPicture, speedLevel, mapping.wish(), mapping.wallAhead(), mapping.rate(),
                mapping.delay() + (System.nanoTime() - view.at()) / 1e9); // the picture is older by what the network took
        if (patrol.state() == PatrolPilot.State.GIVEN_UP) {
            stopPatrol();
            video.say("Kein freier Weg gefunden, die Patrouille ist beendet");
            return;
        }
        client.drive(patrol.speed(), patrol.turn());
        video.showFloor(patrol.view().floorSeen() ? patrol.view().freeUpTo().clone() : null);
        video.hint(switch (patrol.state()) {
            case TURNING -> "Patrouille: sucht einen freien Weg";
            case BACKING -> "Patrouille: fährt ein Stück zurück";
            default -> "Patrouille: freie Fahrt. STOPP oder Lenken bricht ab";
        });
    }

    private void stopPatrol() {
        if (patrol == null && !preparingPatrol) return;
        boolean moving = patrol != null;
        preparingPatrol = false;
        patrol = null;
        blind.stop();
        showAuto();
        watch();
        video.hint(null);
        if (moving && client != null) client.drive(0, 0);
    }

    // ---- map of the room ----

    private final JLabel mapText = Look.label("Karte", 13, Look.SHELL);
    private JComponent mapBox;

    private JComponent mapBox() {
        JPanel plate = Look.plate(new BorderLayout(0, 6)), buttons = clear(new GridLayout(1, 0, 6, 0));
        plate.setBorder(BorderFactory.createEmptyBorder(8, 10, 10, 10));
        JComponent picture = new JComponent() {
            private BufferedImage drawn; // painted with every camera picture, but it rarely changes
            private Mapping.View of;

            @Override protected void paintComponent(java.awt.Graphics g) {
                if (map == null) return;
                double sharp = ((java.awt.Graphics2D) g).getTransform().getScaleX();
                int w = (int) Math.ceil(getWidth() * sharp), h = (int) Math.ceil(getHeight() * sharp);
                if (of != map || drawn.getWidth() != w || drawn.getHeight() != h) {
                    of = map;
                    drawn = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
                    java.awt.Graphics2D on = drawn.createGraphics();
                    on.scale(sharp, sharp);
                    MapPicture.draw(on, map, 0, 0, getWidth(), getHeight());
                    on.dispose();
                }
                g.drawImage(drawn, 0, 0, getWidth(), getHeight(), null);
            }
        };
        buttons.add(tip(tight(Look.control("Speichern", null, e -> saveMap())), "Speichert die Karte als Bild"));
        buttons.add(tip(tight(Look.control("Neu", null, e -> newMap())), "Fängt eine neue Karte an"));
        buttons.add(tip(tight(Look.control("Zu", "K", e -> toggleMap())), "Hört auf zu zeichnen, die Karte bleibt erhalten"));
        buttons.setPreferredSize(new Dimension(300, 36));
        plate.add(mapText, BorderLayout.NORTH);
        plate.add(picture, BorderLayout.CENTER);
        plate.add(buttons, BorderLayout.SOUTH);
        mapBox = clear(new BorderLayout());
        mapBox.setBorder(BorderFactory.createEmptyBorder(6, 0, 12, 0));
        mapBox.add(plate, BorderLayout.CENTER);
        mapBox.setPreferredSize(new Dimension(330, 100));
        mapBox.setVisible(false);
        return mapBox;
    }

    /** The newest state of the map, null if there is none. */
    Mapping.View map() { return map; }

    private void toggleMap() {
        if (client == null) return;
        saved.putBoolean("map", !drawingMap);
        if (drawingMap) {
            stopMap();
            return;
        }
        letGo();
        if (eye == null) video.say("Die Karte startet …");
        withEye(this::startMap, () -> video.say("Die Karte läuft auf diesem Computer nicht"));
    }

    private void startMap() {
        if (client == null || drawingMap) return;
        drawingMap = true;
        mapBox.setVisible(true);
        showMap();
        watch();
        video.revalidate();
    }

    private void stopMap() {
        drawingMap = false;
        mapBox.setVisible(false);
        watch();
        video.revalidate();
    }

    private void showMap() {
        mapText.setText(map == null ? "Karte: fahr los, dann entsteht sie"
                : "Karte · " + MapPicture.area(map.map()) + (map.sure() ? "" : " · Standort nur geschätzt"));
        mapBox.repaint();
    }

    private void newMap() {
        map = null;
        mapping.clear();
        showMap();
    }

    private void saveMap() {
        Mapping.View now = map;
        if (now == null) {
            video.say("Noch keine Karte da");
            return;
        }
        fileWork.execute(() -> {
            String text;
            try {
                File file = target("PICTURES", "Pictures", "png");
                javax.imageio.ImageIO.write(MapPicture.paper(now), "png", file);
                text = "Karte gespeichert in " + shortName(file);
            } catch (IOException e) {
                text = "Karte konnte nicht gespeichert werden: " + e.getMessage();
            }
            String result = text;
            SwingUtilities.invokeLater(() -> video.say(result));
        });
    }

    // ---- repeat drive ----

    private void toggleTape() {
        taping = !taping;
        if (taping) {
            stopPlayback();
            tape.clear();
            tapeStart = now();
        } else {
            tape.add(new Step(now() - tapeStart, c -> c.drive(0, 0)));
        }
        showAuto();
        video.say(taping ? "Aufnahme läuft: Fahr los!" : "Fahrt aufgenommen. Wiederholen unter „Selbst fahren“");
    }

    private void play() {
        if (client == null || tape.isEmpty()) return;
        letGo();
        video.say("Fahrt läuft. STOPP oder Lenken bricht ab");
        long offset = now() - tape.get(0).at();
        int[] next = {0};
        playback = new Timer(10, e -> {
            while (next[0] < tape.size() && tape.get(next[0]).at() + offset <= now())
                tape.get(next[0]++).action().run(client);
            if (next[0] == tape.size()) stopPlayback();
        });
        playback.start();
        showAuto();
    }

    private void stopPlayback() {
        if (playback == null) return;
        playback.stop();
        playback = null;
        showAuto();
        if (client != null) client.drive(0, 0);
    }

    // ---- keyboard and gamepad ----

    private final Set<Integer> held = new HashSet<>();
    private final Map<Integer, Timer> releasing = new HashMap<>();
    private final Timer ramp = new Timer(25, e -> steerByKeys());
    private double keyX, keyY;

    private boolean onKey(KeyEvent e) {
        if (!driving || !frame.isActive() || MenuSelectionManager.defaultManager().getSelectedPath().length > 0
                || e.isControlDown() || e.isAltDown() || e.isMetaDown()) return false;
        int key = e.getKeyCode();
        if (frame.getGlassPane().isVisible()) { // any key closes the help
            if (e.getID() == KeyEvent.KEY_PRESSED) {
                closeHelp();
                if (key == KeyEvent.VK_SPACE) userStop();
            }
            return true;
        }
        if (e.getID() == KeyEvent.KEY_PRESSED) {
            // On Linux a held key sends "released" and "pressed" over and over.
            Timer pending = releasing.remove(key);
            if (pending != null) pending.stop();
            else if (held.add(key)) keyDown(key);
        } else if (e.getID() == KeyEvent.KEY_RELEASED && held.contains(key) && !releasing.containsKey(key)) {
            Timer t = new Timer(30, x -> {
                releasing.remove(key);
                held.remove(key);
            });
            t.setRepeats(false);
            releasing.put(key, t);
            t.start();
        }
        return true;
    }

    private void keyDown(int key) {
        switch (key) {
            case KeyEvent.VK_W, KeyEvent.VK_A, KeyEvent.VK_S, KeyEvent.VK_D,
                    KeyEvent.VK_UP, KeyEvent.VK_LEFT, KeyEvent.VK_DOWN, KeyEvent.VK_RIGHT -> ramp.start();
            case KeyEvent.VK_SPACE -> userStop();
            case KeyEvent.VK_Q -> turnBy(-90);
            case KeyEvent.VK_E -> turnBy(90);
            case KeyEvent.VK_R -> turnBy(180);
            case KeyEvent.VK_H -> perform(c -> jump(c, SumoClient.JUMP_HIGH));
            case KeyEvent.VK_J -> perform(c -> jump(c, SumoClient.JUMP_LONG));
            case KeyEvent.VK_F -> perform(this::toggleSpring);
            case KeyEvent.VK_1, KeyEvent.VK_2, KeyEvent.VK_3 -> setSpeedLevel(key - KeyEvent.VK_1);
            case KeyEvent.VK_B -> toggleBall();
            case KeyEvent.VK_U -> togglePatrol();
            case KeyEvent.VK_G -> showPostures();
            case KeyEvent.VK_T -> showTricks();
            case KeyEvent.VK_M -> showMore();
            case KeyEvent.VK_N -> horn();
            case KeyEvent.VK_P -> savePhoto();
            case KeyEvent.VK_V -> toggleRecording();
            case KeyEvent.VK_F11 -> toggleFullscreen();
            case KeyEvent.VK_I -> toggleNumbers();
            case KeyEvent.VK_K -> toggleMap();
            case KeyEvent.VK_F1 -> openHelp();
            case KeyEvent.VK_ESCAPE -> {
                if (frame.getGraphicsConfiguration().getDevice().getFullScreenWindow() == frame) toggleFullscreen();
                else letGo();
            }
            default -> { }
        }
    }

    /** Keys only know on and off, so the stick moves out softly, within an eighth of a second. Letting go stops at once. */
    private void steerByKeys() {
        keyX = approach(keyX, axis(KeyEvent.VK_D, KeyEvent.VK_RIGHT) - axis(KeyEvent.VK_A, KeyEvent.VK_LEFT));
        keyY = approach(keyY, axis(KeyEvent.VK_W, KeyEvent.VK_UP) - axis(KeyEvent.VK_S, KeyEvent.VK_DOWN));
        joystick.push(keyX, keyY);
        if (keyX == 0 && keyY == 0) ramp.stop();
    }

    private int axis(int key, int alternative) { return held.contains(key) || held.contains(alternative) ? 1 : 0; }

    private static double approach(double value, int target) {
        if (target == 0) return 0;
        return target * Math.min(1, Math.max(0.45, value * target) + 0.11);
    }

    /** @param name null if there is none (any more) */
    private void showPad(String name) {
        padStatus.setText(name == null ? "" : name + " verbunden. Menü-Taste oder A: Roboter verbinden");
        padStatus.setVisible(name != null);
        keyHelp.setText(name == null ? withoutPad : withPad);
        if (driving) video.say(name == null ? "Gamepad getrennt" : name + " verbunden");
    }

    private void gamepadButton(int button) {
        if (frame.getGlassPane().isVisible()) { // like the keys, any button closes the help
            closeHelp();
            if (button == Gamepad.B) userStop();
            return;
        }
        switch (button) {
            case Gamepad.A -> perform(c -> jump(c, SumoClient.JUMP_HIGH));
            case Gamepad.X -> perform(c -> jump(c, SumoClient.JUMP_LONG));
            case Gamepad.Y -> perform(this::toggleSpring);
            case Gamepad.B -> userStop();
            case Gamepad.L1 -> turnBy(-90);
            case Gamepad.R1 -> turnBy(90);
            case Gamepad.RIGHT_STICK -> turnBy(180);
            case Gamepad.LEFT_STICK -> horn();
            case Gamepad.START -> togglePatrol();
            case Gamepad.UP -> changeSpeed(1);
            case Gamepad.DOWN -> changeSpeed(-1);
            case Gamepad.LEFT -> toggleMap();
            case Gamepad.RIGHT -> savePhoto();
            case Gamepad.SELECT -> toggleRecording();
            default -> { }
        }
    }

    private void changeSpeed(int by) {
        setSpeedLevel(Math.max(0, Math.min(SPEEDS.length - 1, speedLevel + by)));
        video.say("Tempo: " + SPEEDS[speedLevel]);
    }

    // ---- pictures ----

    private void savePhoto() {
        byte[] jpeg = video.jpeg();
        if (jpeg == null) {
            video.say("Noch kein Kamerabild da");
            return;
        }
        try {
            File file = target("PICTURES", "Pictures", "jpg");
            Files.write(file.toPath(), jpeg);
            video.say("Foto gespeichert in " + shortName(file));
        } catch (IOException e) {
            video.say("Foto konnte nicht gespeichert werden: " + e.getMessage());
        }
    }

    private void toggleRecording() {
        AviWriter w = recorder;
        try {
            if (w == null) {
                if (video.picture() == null) {
                    video.say("Noch kein Kamerabild da");
                    return;
                }
                recordedFile = target("VIDEOS", "Videos", "avi");
                AviWriter begun = new AviWriter(recordedFile, video.picture().getWidth(), video.picture().getHeight());
                driveLog = new DriveLog(DriveLog.of(recordedFile));
                driveLogging.start();
                recorder = begun;
            } else {
                recorder = null;
                driveLogging.stop();
                driveLog.finish();
                driveLog = null;
                if (w.finish()) video.say("Video gespeichert in " + shortName(recordedFile));
                else { // stopped before the first picture
                    Files.delete(recordedFile.toPath());
                    Files.deleteIfExists(DriveLog.of(recordedFile).toPath());
                }
            }
        } catch (IOException e) {
            video.say("Video konnte nicht gespeichert werden: " + e.getMessage());
        }
        record.setText(recorder != null ? "● Stopp" : "Video");
        record.setForeground(recorder != null ? Look.WARNING : Look.SHELL);
    }

    /** The last two folders, such as Bilder/SumoPilot. */
    private static String shortName(File f) {
        return f.getParentFile().getParentFile().getName() + "/" + f.getParentFile().getName();
    }

    /** A new file in the user's pictures or videos folder, whatever that is called here. */
    private static File target(String kind, String fallback, String extension) throws IOException {
        File parent = new File(System.getProperty("user.home"), fallback);
        try {
            Process p = new ProcessBuilder("xdg-user-dir", kind).start();
            String path = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            if (!path.isEmpty()) parent = new File(path);
        } catch (IOException e) {
            // Windows and macOS do not have this tool
        }
        File folder = new File(parent, "SumoPilot");
        Files.createDirectories(folder.toPath());
        return new File(folder, "Sumo-" + new SimpleDateFormat("yyyy-MM-dd-HHmmss-SSS").format(new Date()) + "." + extension);
    }

    private static long now() { return System.nanoTime() / 1_000_000; }

    private static void sleep(int ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
