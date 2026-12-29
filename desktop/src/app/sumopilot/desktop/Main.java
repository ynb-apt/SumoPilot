package app.sumopilot.desktop;

import static app.sumopilot.desktop.Text.t;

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
    private static final String[] SPEEDS = {t("Slow"), t("Medium"), t("Fast")},
            VOLUMES = {t("Mute"), t("Quiet"), t("Medium"), t("Loud")},
            // The order of these matches the numbers of the robot.
            VOICES = {t("Normal"), t("Robot"), t("Insect"), t("Monster")},
            // In the order of Lights and Sounds.
            LIGHTS = {t("Brightest (green and red)"), t("Dimmed"), t("Off"), t("Red"), t("Blinking"), t("Alternating"), t("Pulsing")},
            SOUNDS = {t("Horn"), t("Jump"), t("Load spring"), t("Falling"), t("Turning"), t("Battery low")},
            POSTURES = {t("Balancing"), t("Jumping"), t("Kicking")},
            TRICKS = {t("Spin"), t("Tap"), t("Shake head"), t("Metronome"), t("Waves"), t("Spin jump"),
                    t("Spin and stand up"), t("Spiral"), t("Slalom")};
    private static final String UNREACHABLE = t("No Jumping Sumo answers in this network."),
            LOST = t("Connection lost. Is the robot too far away or its battery empty?"),
            HOME_FAILED = t("The robot did not reach your home Wi-Fi. Wait until its eyes stay lit again "
                    + "(otherwise switch it off and on). Then “Home Wi-Fi” → “Error report” shows the reason."),
            LOW_BATTERY = t("Battery low: the robot will not jump again until it is charged.");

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
    private int signal = -1, band = -1, channel, charge = -1, stance = -1; // -1: unknown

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

    private void rememberSize() {
        if (frame.getGraphicsConfiguration().getDevice().getFullScreenWindow() == frame || frame.getExtendedState() != JFrame.NORMAL) return;
        saved.putInt("width", frame.getWidth());
        saved.putInt("height", frame.getHeight());
    }

    private void quit() {
        rememberSize();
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
    private final JComponent search = Look.primary(t("Connect"), null, e -> search());
    private final JComponent homeWifi = Look.control(t("Drive all over the house: set up home Wi-Fi"), null, e -> showHome());
    private final Look.Button language = Look.control(t("Language: English"), null, e -> showLanguages());
    private final JComponent cancel = Look.control(t("Cancel"), null, e -> disconnect(null));

    private JPanel startPage() {
        String third = canSwitch
                ? t("3.&nbsp; Click “Connect”. The app takes care of the Wi-Fi. Until you disconnect, there is no "
                        + "internet over Wi-Fi.")
                : t("3.&nbsp; Connect the computer to the Wi-Fi “JumpingSumo-…”, then click “Connect”.");
        JPanel column = column(
                Look.label("SumoPilot", 34, Look.SHELL),
                Look.label(t("Control for the Parrot Jumping Sumo"), 16, Look.DIM), gap(18),
                Look.label(html(t("1.&nbsp; Insert the battery and switch the robot on.") + "<br><br>"
                        + t("2.&nbsp; Wait until both eyes stay lit.") + "<br><br>" + third), 15, Look.SHELL), gap(14),
                padStatus, status, gap(14), search, gap(8), homeWifi, cancel);
        JPanel page = page();
        JPanel left = clear(new BorderLayout(0, 24)), below = clear(new FlowLayout(FlowLayout.CENTER, 0, 0));
        below.add(language);
        left.add(Look.robotPicture(170), BorderLayout.CENTER);
        left.add(below, BorderLayout.SOUTH);
        page.add(left, at(0, 48));
        page.add(column, at(1, 0));
        return page;
    }

    private void showLanguages() {
        JPopupMenu menu = new JPopupMenu();
        for (String[] l : Text.LANGUAGES)
            menu.add(item((l[0].equals(Text.LANGUAGE) ? "✓ " : "") + l[1], () -> speak(l[0])));
        popUp(menu, language);
    }

    /** Every text is read when the app starts, so it starts anew. */
    private void speak(String code) {
        if (code.equals(Text.LANGUAGE)) return;
        saved.put("language", code);
        rememberSize();
        try {
            saved.flush();
            List<String> command = new ArrayList<>(ownCommand());
            if (simulator != null) command.addAll(List.of("--host", simulator));
            new ProcessBuilder(command).inheritIO().start();
            quit();
        } catch (IOException | java.util.prefs.BackingStoreException e) {
            showStart(t("Please close the app and open it again to change the language."), false);
        }
    }

    /** What starts this app. */
    private static List<String> ownCommand() {
        String own = ProcessHandle.current().info().command().orElse("java");
        if (!own.endsWith("java") && !own.endsWith("java.exe")) return List.of(own);
        String classes = System.getProperty("java.class.path");
        return classes.endsWith(".jar") && !classes.contains(File.pathSeparator) ? List.of(own, "-jar", new File(classes).getAbsolutePath())
                : List.of(own, "-cp", classes, Main.class.getName());
    }

    private final JTextField homeName = field(new JTextField());
    private final JPasswordField homePassword = field(new JPasswordField());
    private final JLabel homeError = Look.label(" ", 14, Look.WARNING);
    private final JLabel homeHint = Look.label("", 14, Look.DIM);

    private JPanel homePage() {
        JPanel page = page();
        page.add(column(
                Look.label(t("Home Wi-Fi"), 26, Look.SHELL), gap(12),
                Look.label(html(t("The robot changes from its own Wi-Fi to your home Wi-Fi (WPA2). Switching it off and on "
                        + "undoes this.") + "<br><br>" + t("The robot has no password: anyone in the same Wi-Fi can control it and "
                        + "read the Wi-Fi key. The key is also sent unencrypted during setup.")), 14, Look.SHELL), gap(16),
                Look.label(t("Wi-Fi name"), 14, Look.DIM), gap(4), homeName, gap(10),
                Look.label(t("Wi-Fi password"), 14, Look.DIM), gap(4), homePassword, gap(4), homeHint, homeError, gap(8),
                Look.primary(t("Join"), null, e -> submitHome()), gap(8),
                Look.control(t("Get the error report from the robot"), null, e -> fetchReport()), gap(8),
                Look.control(t("Back"), null, e -> showStart(null, false))), at(0, 0));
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
        page.add(Look.label(t("Error report"), 26, Look.SHELL), BorderLayout.NORTH);
        page.add(new JScrollPane(report), BorderLayout.CENTER);
        JPanel buttons = clear(new FlowLayout(FlowLayout.LEFT, 8, 0));
        buttons.add(Look.primary(t("Copy"), null, e -> Toolkit.getDefaultToolkit().getSystemClipboard()
                .setContents(new StringSelection(report.getText()), null)));
        buttons.add(Look.control(t("Back"), null, e -> showStart(null, false)));
        page.add(buttons, BorderLayout.SOUTH);
        return page;
    }

    private final JLabel battery = Look.label("", 14, Look.SHELL), link = Look.label("", 14, Look.SHELL),
            postureText = Look.label("", 14, Look.SHELL);
    private final Look.Button[] speeds = new Look.Button[SPEEDS.length];
    private final Look.Button auto = Look.control(t("Self-drive ▾"), null, e -> autoButton());
    private final JLabel numberText = Look.label(" ", 13, Look.SHELL);
    private final JPanel numbers = Look.plate(new FlowLayout(FlowLayout.LEFT, 12, 5));
    private final Timer health = new Timer(500, e -> showHealth());
    private final Look.Button record = Look.control(t("Video"), "V", e -> toggleRecording());
    private final Look.Button spring = Look.control("", "F", e -> perform(this::toggleSpring));
    private final Look.Button longJump = Look.primary("", "J", e -> perform(c -> jump(c, SumoClient.JUMP_LONG)));
    private final Look.Button posture = Look.control(t("Posture"), "G", e -> showPostures());
    private final Look.Button tricks = Look.control(t("Tricks"), "T", e -> showTricks());
    private final Look.Button more = Look.control(t("More"), "M", e -> showMore());

    private JPanel drivePage() {
        JPanel left = Look.plate(new FlowLayout(FlowLayout.LEFT, 14, 11)), right = clear(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        for (JLabel l : new JLabel[] {battery, link, postureText}) left.add(l);
        JPanel tempo = clear(new GridLayout(1, 0, 3, 0));
        for (int i = 0; i < SPEEDS.length; i++) {
            int level = i;
            tempo.add(speeds[i] = tip(tight(Look.control(SPEEDS[i], String.valueOf(i + 1), e -> setSpeedLevel(level))),
                    t("The robot will not drive faster than this")));
        }
        tempo.setPreferredSize(new Dimension(234, 42));
        for (JComponent c : new JComponent[] {tempo, tip(auto, t("Patrol, map of the room, follow a ball or repeat a drive")),
                tip(Look.control(t("Photo"), "P", e -> savePhoto()), t("Saves the camera picture")),
                tip(record, t("Records the camera picture")), tip(more, t("Sound, picture, Wi-Fi, full screen and help")),
                tip(Look.control(t("Disconnect"), null, e -> disconnect(null)), t("Ends the connection"))}) right.add(c);
        JPanel top = clear(new BorderLayout());
        top.add(left, BorderLayout.WEST);
        top.add(right, BorderLayout.EAST);
        numbers.add(numberText);
        JPanel below = clear(new FlowLayout(FlowLayout.LEFT, 0, 8));
        below.add(numbers);
        top.add(below, BorderLayout.SOUTH);

        JPanel choices = clear(new GridLayout(1, 0, 8, 0)), turns = clear(new GridLayout(1, 0, 8, 0)),
                jumps = clear(new GridLayout(1, 0, 8, 0));
        choices.add(tip(posture, t("Balancing, jumping or kicking")));
        choices.add(tip(tricks, t("Built-in tricks")));
        turns.add(tight(Look.control("↶ 90°", "Q", e -> turnBy(-90))));
        turns.add(tight(Look.control("180°", "R", e -> turnBy(180))));
        turns.add(tight(Look.control("90° ↷", "E", e -> turnBy(90))));
        jumps.add(tight(longJump));
        jumps.add(tight(Look.primary(jumpText("High"), "H", e -> perform(c -> jump(c, SumoClient.JUMP_HIGH)))));
        JPanel actions = clear(new GridBagLayout());
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = 0;
        c.weightx = 1;
        c.fill = GridBagConstraints.BOTH;
        c.insets.top = 8;
        int row = 0;
        tip(spring, t("Loads the jumping spring in advance, so that the jump starts at once"));
        for (JComponent part : new JComponent[] {choices, turns, spring, jumps}) {
            part.setPreferredSize(new Dimension(256, part == jumps ? 76 : 42));
            c.gridy = row++;
            actions.add(part, c);
        }

        JPanel stick = clear(new BorderLayout(0, 6));
        stick.add(joystick, BorderLayout.CENTER);
        stick.add(hint(t("W A S D or arrow keys")), BorderLayout.SOUTH);
        Look.Button stop = new Look.Button(t("STOP"), null, Look.STOP, Color.WHITE, 18, e -> userStop());
        stop.setPreferredSize(new Dimension(150, 58));
        JPanel stopBox = clear(new BorderLayout(0, 6)), middle = clear(new GridBagLayout());
        stopBox.add(stop, BorderLayout.CENTER);
        stopBox.add(hint(t("Space bar")), BorderLayout.SOUTH);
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
        String[][] keys = {{t("W A S D, arrow keys"), t("drive and steer, also with mouse or gamepad")},
                {t("Space bar"), t("<b>STOP</b>, halts everything")}, {"1 &nbsp;2 &nbsp;3", t("slow, medium, fast")},
                {"H / J", t("high jump / long jump")}, {"Q / E / R", t("90° left / 90° right / turn around")},
                {"G / T / N", t("posture / tricks / horn")}, {"U / B", t("patrol / follow a ball")},
                {"K", t("draw a map of the room")},
                {"P / V", t("photo / start and end a video")}, {"F11 / Esc", t("full screen on / off")},
                {"I", t("figures about picture and connection")}, {"F1", t("this help")}};
        String[][] pad = {{"<b>Gamepad</b>", ""}, {t("Left stick"), t("drive and steer")}, {"RT / LT", t("throttle / reverse")},
                {t("Right stick"), t("steer, pressed: turn around")}, {"B", t("<b>STOP</b>, halts everything")},
                {"A / X", t("high jump / long jump")}, {"Y", t("load or release the spring")},
                {"LB / RB", t("90° left / 90° right")}, {t("Menu (☰)"), t("start and end the patrol")},
                {t("D-pad up / down"), t("faster / slower")}, {t("D-pad left / right"), t("map / photo")},
                {t("Left stick pressed"), t("horn")}};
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
        shade.add(column(Look.label(t("How to drive"), 26, Look.SHELL), gap(8),
                keyHelp, gap(8),
                Look.label(html(t("Clicking into another window stops the robot.")), 14, Look.DIM), gap(14),
                Look.primary(t("Let’s go"), null, e -> closeHelp())), at(0, 0));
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
        boolean bad = false, good = false;
        if (client.silentFor() > 1200 || started && pictures == 0) {
            bad = true;
            link.setText(t("Connection stuttering"));
        } else if (!started) link.setText(t("Connection …"));
        else if (signal >= 0 && signal <= 1 || delay > 150 || pictures < 6) {
            bad = true;
            link.setText(t("Connection weak"));
        } else if (signal >= 0 && signal <= 2 || delay > 60 || pictures < 10) link.setText(t("Connection fair"));
        else {
            good = true;
            link.setText(t("Connection good"));
        }
        link.setForeground(bad ? Look.WARNING : Look.SHELL);

        // Much signal but few pictures: perhaps other Wi-Fi is in the way. Must not hide another message.
        poor = good || !started && !bad || signal < 3 ? 0 : poor + 1;
        if (poor >= 16 && !advised && video.message() == null && video.hint() == null && ownWifi() && band == SumoClient.BAND_2_4_GHZ) {
            advised = true;
            video.say(t("The picture is stuttering. “More” → “Wi-Fi band” → “5 GHz” may help"));
        }
        int all = client.pictures() + client.missedPictures();
        numberText.setText((signal < 0 ? "" : t("Signal {0}/6", signal) + "  ·  ") + (delay < 0 ? "" : t("Answer {0} ms", delay) + "  ·  ")
                + t("{0} pictures/s", pictures) + "  ·  " + t("{0} % lost", all == 0 ? 0 : Math.round(100.0 * client.missedPictures() / all))
                + "  ·  " + t("App {0} ms", video.ownDelay())
                + (band < 0 || !ownWifi() ? "" : "  ·  " + (band == 0 ? t("2.4 GHz, channel {0}", channel) : t("5 GHz, channel {0}", channel))));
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
        video.say(t("The robot is changing the Wi-Fi band. The app will reconnect in a moment."));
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

    private static String jumpText(String how) {
        return "<html><center>" + (how.equals("High") ? t("High<br>jump") : t("Long<br>jump")) + "</center></html>";
    }

    /** @param message may be null */
    private void showStart(String message, boolean busy) {
        if (busy && reconnectUntil != 0) message = t("Connection lost. The app is reconnecting …");
        MenuSelectionManager.defaultManager().clearSelectedPath();
        frame.getGlassPane().setVisible(false);
        driving = false;
        status.setText(message == null ? "" : html(message));
        status.setForeground(busy ? Look.CIRCUIT : Look.WARNING);
        search.setVisible(!busy);
        homeWifi.setVisible(!busy && canSwitch);
        language.setVisible(!busy);
        cancel.setVisible(busy);
        cards.show(root, "start");
        (busy ? cancel : search).requestFocusInWindow();
    }

    private void showDrive() {
        driving = true;
        postureText.setText("");
        longJump.setText(jumpText("Long"));
        spring.setText(t("Load spring"));
        battery.setText(t("Battery –"));
        battery.setForeground(Look.SHELL);
        link.setText(t("Connection …"));
        signal = band = charge = stance = -1;
        poor = 0;
        video.reset();
        showAuto();
        cards.show(root, "drive");
        frame.requestFocusInWindow();
        client.requestStates(); // the first answers may have arrived before this page was shown
        if (reconnectUntil != 0) video.say(t("Connected again"));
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
        showStart(t("Looking for the robot …"), true);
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
            showStart(t("Looking for the robot …"), true);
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
        showStart(t("Looking for the robot …"), true);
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
            SwingUtilities.invokeAndWait(() -> choice[0] = JOptionPane.showInputDialog(frame, t("Which robot?"),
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
        showStart(t("Connecting to the robot …"), true);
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
                case REFUSED -> t("The robot is already connected to another device.");
                case SILENT -> t("The robot is there, but its data does not arrive. Probably the firewall blocks it. "
                        + "It must allow UDP port {0}.", UDP_PORT)
                        + (canSwitch ? " " + t("With ufw, in a terminal:") + "<br><b>sudo ufw allow " + UDP_PORT + "/udp</b>" : "");
                default -> canSwitch ? UNREACHABLE
                        : UNREACHABLE + " " + t("Is the computer connected to the Wi-Fi “JumpingSumo-…”?");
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
                    video.say(t("Recording ended early: {0}", e.getMessage()));
                });
            }
        }

        @Override public void onBattery(int percent) {
            post(() -> {
                charge = percent;
                battery.setText(t("Battery {0} %", percent));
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

        @Override public void onLightsRefused() { say(t("This robot does not know the light program")); }

        @Override public void onPosture(int p) {
            if (p == SumoClient.POSTURE_STUCK) say(t("The robot is stuck"));
            post(() -> {
                if (p == SumoClient.POSTURE_STUCK) {
                    stopBall();
                    if (patrol != null) patrol.stuck(now());
                }
                stance = p;
                postureText.setText(p >= 0 && p < POSTURES.length ? POSTURES[p] : "");
                longJump.setText(p == SumoClient.POSTURE_KICKER ? t("Kick") : jumpText("Long"));
            });
        }

        @Override public void onAlert(int alert) {
            if (alert == SumoClient.ALERT_LOW_BATTERY) say(t("The battery is almost empty"));
            if (alert == SumoClient.ALERT_CRITICAL_BATTERY) say(t("The battery is empty, the robot is about to switch off"));
        }

        @Override public void onJumpProblem(int problem) {
            if (problem == SumoClient.JUMP_BLOCKED) say(t("The jump motor is blocked"));
            if (problem == SumoClient.JUMP_OVERHEATED) say(t("The jump motor is too hot. Let it cool down for a moment."));
        }

        @Override public void onJumpLoad(int load) {
            post(() -> spring.setText(source.springLoaded() ? t("Release spring") : t("Load spring")));
        }
    }

    // ---- home Wi-Fi ----

    private void showHome() {
        String name = saved.get("home_ssid", "");
        homeName.setText(name.isEmpty() ? Wifi.currentSsid() : name);
        homePassword.setText("");
        homeHint.setText(saved.get("home_key", "").isEmpty() ? " " : t("Password is saved, you can leave this empty"));
        homeError.setText(" ");
        cards.show(root, "home");
        (homeName.getText().isEmpty() ? homeName : homePassword).requestFocusInWindow();
    }

    private void submitHome() {
        String ssid = homeName.getText().trim(), secret = new String(homePassword.getPassword());
        int bytes = ssid.getBytes(StandardCharsets.UTF_8).length;
        String oldKey = saved.get("home_key", "");
        boolean keep = secret.isEmpty() && ssid.equals(saved.get("home_ssid", "")) && !oldKey.isEmpty();
        if (bytes == 0 || bytes > 32) homeError.setText(t("The Wi-Fi name must have 1 to 32 characters"));
        else if (!keep && (secret.length() < 8 || secret.length() > 63))
            homeError.setText(t("The password must have 8 to 63 characters"));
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
        showStart(t("The robot is changing to your home Wi-Fi. This computer must be in the same network. At most {0} more seconds …",
                left), true);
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
            showStart(t("Connecting to the robot …"), true);
            int mine = attempt;
            Thread t = new Thread(() -> {
                Runnable then;
                try {
                    then = work.run();
                } catch (HomeWifi.UnsupportedException e) {
                    then = () -> disconnect(t("This version of the robot cannot join a home Wi-Fi."));
                } catch (IOException e) {
                    then = () -> disconnect(t("The robot cannot be changed right now. Please switch it off and on and "
                            + "try again."));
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
        if (c.jump(type) && !c.tooWeakToJump()) video.say(t("Changes to the jumping posture, then jumps"));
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
        video.say(t("AI control switched off"));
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
        String said = video.hint();
        return "Battery " + (charge < 0 ? "unknown" : charge + " %") + ". Posture: "
                + (stance < 0 || stance >= AiControl.POSTURES.size() ? "unknown" : AiControl.POSTURES.get(stance)) + ". Spring "
                + (client != null && client.springLoaded() ? "loaded." : "released.") + (said == null ? "" : " The window says: “" + said + "”.");
    }

    private void toggleAi() {
        if (ai.allowed()) {
            ai.forbid();
            watch();
            video.say(t("AI control switched off"));
            return;
        }
        try {
            ai.allow();
        } catch (IOException | RuntimeException e) {
            video.say(t("AI control does not work: {0}", e.getMessage()));
            return;
        }
        video.say(t("The AI may drive now. STOP locks it out again."));
        withEye(this::watch, () -> video.say(t("The AI may drive, but without obstacle detection")));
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
        menu.add(item(t("Horn (N)"), this::horn));
        menu.addSeparator();
        for (int i = 0; i < TRICKS.length; i++) {
            int id = i + 1;
            menu.add(item(TRICKS[i], () -> perform(c -> c.animation(id))));
        }
        popUp(menu, tricks);
    }

    private void showMore() {
        JPopupMenu menu = new JPopupMenu();
        JMenu volume = new JMenu(t("Volume")), voice = new JMenu(t("Voice"));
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
        JMenu robotAi = new JMenu(t("AI control"));
        robotAi.add(item((ai.allowed() ? "✓ " : "") + t("The AI may drive"), this::toggleAi));
        robotAi.add(item(t("Copy the setup command (Claude Code)"), () -> {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(mcpCommand()), null);
            video.say(t("Copied. Paste it into a terminal, once is enough."));
        }));
        menu.add(robotAi);
        menu.add(item((video.enhance ? "✓ " : "") + t("Improve the picture"), () -> {
            video.enhance = !video.enhance;
            saved.putBoolean("enhance", video.enhance);
            video.say(video.enhance ? t("Picture: sharper, calmer, brighter in dark rooms") : t("Picture: just as the robot sends it"));
        }));
        menu.add(item((numbers.isVisible() ? "✓ " : "") + t("Figures (I)"), this::toggleNumbers));
        if (ownWifi()) {
            JMenu bands = new JMenu(t("Wi-Fi band"));
            bands.add(item((band == 1 ? "✓ " : "") + t("5 GHz: less interference"), () -> switchBand(SumoClient.BAND_5_GHZ)));
            bands.add(item((band == 0 ? "✓ " : "") + t("2.4 GHz: more range"), () -> switchBand(SumoClient.BAND_2_4_GHZ)));
            menu.add(bands);
        }
        menu.addSeparator();
        menu.add(item(t("Full screen (F11)"), this::toggleFullscreen));
        menu.add(item(t("Help (F1)"), this::openHelp));
        popUp(menu, more);
    }

    private JMenu eyes() {
        JMenu menu = new JMenu(t("Eyes"));
        Lights now = client == null ? null : client.lights();
        menu.add(item((now == null ? "✓ " : "") + t("Normal (green)"), () -> perform(c -> c.lights(null))));
        for (Lights l : Lights.values())
            menu.add(item((now == l ? "✓ " : "") + LIGHTS[l.ordinal()], () -> shine(l)));
        return menu;
    }

    void shine(Lights l) {
        onRobot(t("Eyes: {0}. While driving they shine as usual.", LIGHTS[l.ordinal()]),
                t("The eyes cannot be changed right now"), host -> l.store(host, null), c -> c.lights(l));
    }

    private JMenu ownSounds() {
        JMenu menu = new JMenu(t("Own sounds"));
        for (Sounds s : Sounds.values())
            menu.add(item(SOUNDS[s.ordinal()] + (s == Sounds.HORN ? " (N)" : "") + " …", () -> chooseSound(s)));
        menu.addSeparator();
        menu.add(item(t("Restore all original sounds"), () -> onRobot(t("All sounds are as they were when new"),
                t("The sounds could not be restored"), host -> Sounds.restore(host, null), c -> { })));
        return menu;
    }

    private void chooseSound(Sounds s) {
        FileDialog dialog = new FileDialog(frame, t("Choose a sound for “{0}”", SOUNDS[s.ordinal()]), FileDialog.LOAD);
        dialog.setVisible(true);
        if (dialog.getFile() != null) useSound(s, new File(dialog.getDirectory(), dialog.getFile()));
    }

    void useSound(Sounds s, File file) {
        String name = SOUNDS[s.ordinal()];
        onRobot(t("The new sound for “{0}” is on the robot", name), t("The sound did not reach the robot"), host -> {
            short[] samples;
            try {
                samples = Recording.read(file);
            } catch (javax.sound.sampled.UnsupportedAudioFileException e) {
                throw new BadSound(t("This file cannot be read. WAV always works, MP3 and others only with ffmpeg."));
            }
            if (samples == null) throw new BadSound(t("There is nothing to hear in this file"));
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
        video.say(t("One moment …"));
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
            menu.add(item(t("Patrol: drive around and avoid obstacles (U)"), this::togglePatrol));
            menu.add(item(t("Follow a ball (B)"), this::toggleBall));
            menu.addSeparator();
            menu.add(item((drawingMap ? "✓ " : "") + t("Draw a map of the room (K)"), this::toggleMap));
            menu.addSeparator();
            menu.add(item(t("Record a drive"), this::toggleTape));
            if (!tape.isEmpty()) menu.add(item(t("Repeat the recorded drive"), this::play));
            popUp(menu, auto);
        }
    }

    /** While the robot drives by itself, the same button ends that. */
    private void showAuto() {
        boolean busy = picking || follower != null || patrol != null || preparingPatrol || playback != null;
        auto.setText(taping ? t("■ End recording") : busy ? t("■ End") : t("Self-drive ▾"));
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
            video.say(t("No camera picture yet"));
            return;
        }
        picking = true;
        showAuto();
        video.say(null);
        video.hint(t("Click on the ball in the picture"));
        video.letPick(this::startBall);
    }

    private void startBall() {
        try {
            video.track(this::followBall);
        } catch (BallTracker.UnsuitableException e) {
            video.say(e.reason == BallTracker.Reason.PALE ? t("Not enough colour. Take something bright.")
                    : t("There is too much of this colour in the picture. Take something that stands out."));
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
            video.say(t("The ball was not found again"));
            return;
        }
        video.hint(switch (follower.state()) {
            case FOLLOWING -> t("Following the ball. STOP or steering ends it");
            case NEAR -> t("The ball is near, the robot is waiting");
            case LOST -> t("The ball is out of sight, the robot is waiting");
        });
    }

    /** Without fresh pictures the robot must not keep moving. */
    private void stopWhenBlind() {
        if (client == null) return;
        if (follower != null && now() - lastPicture > 500) client.drive(0, 0);
        if (patrol != null && now() - lastPicture > 900) {
            client.drive(0, 0);
            video.showFloor(null);
            video.hint(t("No camera picture, the robot is waiting"));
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
            video.say(t("No camera picture yet"));
            return;
        }
        preparingPatrol = true;
        showAuto();
        video.say(null);
        video.hint(t("The patrol is starting …"));
        withEye(() -> {
            if (preparingPatrol) startPatrol();
        }, () -> {
            stopPatrol();
            video.say(t("The patrol does not work on this computer"));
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
            video.hint(t("Too dark, the robot is waiting"));
            return;
        }
        patrol.update(view.near(), view.width(), view.height(), view.change(), lastPicture, speedLevel, mapping.wish(), mapping.wallAhead(), mapping.rate(),
                mapping.delay() + (System.nanoTime() - view.at()) / 1e9); // the picture is older by what the network took
        if (patrol.state() == PatrolPilot.State.GIVEN_UP) {
            stopPatrol();
            video.say(t("No free way found, the patrol has ended"));
            return;
        }
        client.drive(patrol.speed(), patrol.turn());
        video.showFloor(patrol.view().floorSeen() ? patrol.view().freeUpTo().clone() : null);
        video.hint(switch (patrol.state()) {
            case TURNING -> t("Patrol: looking for a free way");
            case BACKING -> t("Patrol: backing up a little");
            default -> t("Patrol: the way is free. STOP or steering ends it");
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

    private final JLabel mapText = Look.label(t("Map"), 13, Look.SHELL);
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
        buttons.add(tip(tight(Look.control(t("Save"), null, e -> saveMap())), t("Saves the map as a picture")));
        buttons.add(tip(tight(Look.control(t("New"), null, e -> newMap())), t("Begins a new map")));
        buttons.add(tip(tight(Look.control(t("Close"), "K", e -> toggleMap())), t("Stops drawing, the map is kept")));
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
        if (eye == null) video.say(t("The map is starting …"));
        withEye(this::startMap, () -> video.say(t("The map does not work on this computer")));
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
        mapText.setText(map == null ? t("Map: drive off and it will appear")
                : t("Map") + " · " + MapPicture.area(map.map()) + (map.sure() ? "" : " · " + t("position only estimated")));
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
            video.say(t("There is no map yet"));
            return;
        }
        fileWork.execute(() -> {
            String text;
            try {
                File file = target("PICTURES", "Pictures", "png");
                javax.imageio.ImageIO.write(MapPicture.paper(now), "png", file);
                text = t("Map saved in {0}", shortName(file));
            } catch (IOException e) {
                text = t("The map could not be saved: {0}", e.getMessage());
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
        video.say(taping ? t("Recording: drive off!") : t("Drive recorded. Repeat it under “Self-drive”"));
    }

    private void play() {
        if (client == null || tape.isEmpty()) return;
        letGo();
        video.say(t("Repeating the drive. STOP or steering ends it"));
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
        padStatus.setText(name == null ? "" : t("{0} connected. Menu button or A: connect to the robot", name));
        padStatus.setVisible(name != null);
        keyHelp.setText(name == null ? withoutPad : withPad);
        if (driving) video.say(name == null ? t("Gamepad disconnected") : t("{0} connected", name));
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
        video.say(t("Speed: {0}", SPEEDS[speedLevel]));
    }

    // ---- pictures ----

    private void savePhoto() {
        byte[] jpeg = video.jpeg();
        if (jpeg == null) {
            video.say(t("No camera picture yet"));
            return;
        }
        try {
            File file = target("PICTURES", "Pictures", "jpg");
            Files.write(file.toPath(), jpeg);
            video.say(t("Photo saved in {0}", shortName(file)));
        } catch (IOException e) {
            video.say(t("The photo could not be saved: {0}", e.getMessage()));
        }
    }

    private void toggleRecording() {
        AviWriter w = recorder;
        try {
            if (w == null) {
                if (video.picture() == null) {
                    video.say(t("No camera picture yet"));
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
                if (w.finish()) video.say(t("Video saved in {0}", shortName(recordedFile)));
                else { // stopped before the first picture
                    Files.delete(recordedFile.toPath());
                    Files.deleteIfExists(DriveLog.of(recordedFile).toPath());
                }
            }
        } catch (IOException e) {
            video.say(t("The video could not be saved: {0}", e.getMessage()));
        }
        record.setText(recorder != null ? t("● Stop") : t("Video"));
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
