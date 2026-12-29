package app.sumopilot;

import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.input.InputManager;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.net.wifi.WifiNetworkSpecifier;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.PatternMatcher;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.provider.Settings;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import app.sumopilot.robot.Finder;
import app.sumopilot.robot.HomeWifi;
import app.sumopilot.robot.Protocol;
import app.sumopilot.robot.SumoClient;

import java.io.IOException;
import java.io.OutputStream;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

public final class MainActivity extends Activity {
    private static final int SEARCH_TIMEOUT_MS = 60_000;
    private static final int WIFI_TIMEOUT_MS = 10_000;
    /** How long the robot and the phone together may take to show up in the home Wi-Fi. */
    private static final int HOME_TIMEOUT_MS = 100_000;
    private static final float FULL_TILT = 0.55f; // sine of about 33 degrees
    private static final int[] SPEED_LIMIT = {35, 65, 100};
    private static final int[] TURN_LIMIT = {30, 45, 70};
    private static final int[] VOLUME = {0, 30, 60, 100};

    private final Handler ui = new Handler(Looper.getMainLooper());
    private ConnectivityManager connectivity;
    private ConnectivityManager.NetworkCallback networkCallback;
    private WifiManager.WifiLock fastWifi;
    private SumoClient client;
    private volatile Network network;
    private volatile int attempt; // grows whenever a connection attempt ends, so late results are ignored

    private View start, controls, noVideo, search, manual, cancel, homeWifi;
    private TextView status, battery, link, postureText;
    private Button speed, spring, longJump, record;
    private VideoView video;
    private PopupMenu openMenu;
    private JoystickView joystick;
    private int speedLevel;
    private float stickX, stickY, tilt;
    private boolean tiltSteering, recording;

    private boolean vr;
    private float vrEyes, vrSize;
    private int vrCurve, hatX, hatY;
    private Object vrBack; // an OnBackInvokedCallback, which Android 12 and older do not know

    // "Repeat drive": everything done between start and end, with its time.
    private record Step(long at, RobotAction action) {}
    private final List<Step> tape = new ArrayList<>();
    private final Object playback = new Object();
    private long tapeStart;
    private boolean taping, playing;

    private static final String[] LANGUAGES = {"en", "de"};

    /** The language chosen in the app; without a choice, that of the phone. */
    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        String chosen = base.getSharedPreferences("MainActivity", MODE_PRIVATE) // as getPreferences(), too early for that
                .getString("language", null);
        if (chosen == null) return;
        Configuration c = new Configuration();
        c.setLocale(Locale.forLanguageTag(chosen));
        applyOverrideConfiguration(c);
    }

    private void showLanguages(View anchor) {
        PopupMenu popup = new PopupMenu(this, anchor);
        String[] names = getResources().getStringArray(R.array.languages);
        for (int i = 0; i < names.length; i++) popup.getMenu().add(0, i, i, names[i]);
        popup.setOnMenuItemClickListener(item -> {
            getPreferences(MODE_PRIVATE).edit().putString("language", LANGUAGES[item.getItemId()]).apply();
            recreate();
            return true;
        });
        popup.show();
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.main);
        connectivity = getSystemService(ConnectivityManager.class);
        start = findViewById(R.id.start);
        controls = findViewById(R.id.controls);
        noVideo = findViewById(R.id.no_video);
        search = findViewById(R.id.search);
        manual = findViewById(R.id.manual);
        cancel = findViewById(R.id.cancel);
        homeWifi = findViewById(R.id.home_wifi);
        status = findViewById(R.id.status);
        battery = findViewById(R.id.battery);
        link = findViewById(R.id.link);
        postureText = findViewById(R.id.posture_text);
        speed = findViewById(R.id.speed);
        spring = findViewById(R.id.spring);
        longJump = findViewById(R.id.long_jump);
        record = findViewById(R.id.record);
        video = findViewById(R.id.video);
        joystick = findViewById(R.id.joystick);

        search.setOnClickListener(v -> search());
        manual.setOnClickListener(v -> searchCurrentWifi());
        cancel.setOnClickListener(v -> disconnect(0));
        homeWifi.setOnClickListener(v -> showHomeWifi());
        findViewById(R.id.language).setOnClickListener(this::showLanguages);
        findViewById(R.id.disconnect).setOnClickListener(v -> disconnect(0));

        joystick.setOnMove((x, y) -> {
            if (x != 0 || y != 0) stopPlayback(); // taking over the wheel
            stickX = x;
            stickY = y;
            drive();
        });
        setSpeedLevel(getPreferences(MODE_PRIVATE).getInt("speed", 0));
        speed.setOnClickListener(v -> setSpeedLevel((speedLevel + 1) % SPEED_LIMIT.length));

        findViewById(R.id.stop).setOnClickListener(v -> emergencyStop());
        onRobot(R.id.long_jump, c -> jump(c, SumoClient.JUMP_LONG));
        onRobot(R.id.high_jump, c -> jump(c, SumoClient.JUMP_HIGH));
        onRobot(R.id.spring, this::toggleSpring);
        onRobot(R.id.turn_left, c -> c.turnBy(-90));
        onRobot(R.id.turn_around, c -> c.turnBy(180));
        onRobot(R.id.turn_right, c -> c.turnBy(90));
        menu(R.id.posture, R.array.postures, SumoClient::posture);
        menu(R.id.tricks, R.array.trick_names, (c, i) -> c.animation(i + 1));
        findViewById(R.id.more).setOnClickListener(this::showMore);
        record.setOnClickListener(v -> toggleRecording());
        findViewById(R.id.photo).setOnClickListener(v -> savePhoto());

        tiltSteering = getPreferences(MODE_PRIVATE).getBoolean("tilt", false);
        getSystemService(InputManager.class).registerInputDeviceListener(gamepadWatcher, ui);

        int pad = Math.round(12 * getResources().getDisplayMetrics().density);
        findViewById(android.R.id.content).setOnApplyWindowInsetsListener((v, insets) -> {
            var cutout = insets.getDisplayCutout();
            int left = pad, top = pad, right = pad, bottom = pad;
            if (cutout != null) {
                left += cutout.getSafeInsetLeft();
                top += cutout.getSafeInsetTop();
                right += cutout.getSafeInsetRight();
                bottom += cutout.getSafeInsetBottom();
            }
            controls.setPadding(left, top, right, bottom);
            start.setPadding(left, top, right, bottom);
            return insets;
        });
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) hideSystemBars();
        else { // never keep driving while something covers the app
            joystick.release();
            stopPlayback();
        }
    }

    @SuppressWarnings("deprecation") // the old flags are the only way on Android 10
    private void hideSystemBars() {
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            WindowInsetsController c = getWindow().getInsetsController();
            if (c == null) return;
            c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            c.hide(WindowInsets.Type.systemBars());
        } else {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
    }

    @Override protected void onStop() {
        super.onStop();
        // The Wi-Fi picker is a dialog and does not stop us, so this really means "left the app".
        if (cancel.getVisibility() == View.VISIBLE || client != null) disconnect(0);
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        getSystemService(InputManager.class).unregisterInputDeviceListener(gamepadWatcher);
        video.shutdown();
    }

    // ---- connecting ----

    /** Address of the simulator; only honoured in debug builds. */
    private String simulatorHost() {
        boolean debug = (getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0;
        return debug ? getIntent().getStringExtra("host") : null;
    }

    private void search() {
        if (simulatorHost() != null) {
            connect(events -> new SumoClient(simulatorHost(), null, events));
            return;
        }
        if (!wifiReady()) return;
        requestNetwork(robotWifi(), SEARCH_TIMEOUT_MS, R.string.status_searching,
                () -> connect(events -> new SumoClient(Protocol.ROBOT_HOST, binder(network), events)));
    }

    /** Android shows its own dialog listing every robot in range. */
    private static NetworkRequest robotWifi() {
        return new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .setNetworkSpecifier(new WifiNetworkSpecifier.Builder()
                        .setSsidPattern(new PatternMatcher("JumpingSumo", PatternMatcher.PATTERN_PREFIX))
                        .build())
                .build();
    }

    /** Whatever Wi-Fi the phone is connected to. */
    private static NetworkRequest anyWifi() {
        return new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build();
    }

    /** For a robot in the home Wi-Fi, or one with a changed Wi-Fi name. */
    private void searchCurrentWifi() {
        if (!wifiReady()) return;
        requestNetwork(anyWifi(), WIFI_TIMEOUT_MS, R.string.status_searching,
                () -> findRobot(0, R.string.err_unreachable));
    }

    /** Looks for the robot among all devices in the Wi-Fi, again and again until the time is up. */
    private void findRobot(int timeoutMs, int failure) {
        int mine = attempt;
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        new Thread(() -> {
            do {
                Network n = network; // changes when the phone moves to another Wi-Fi
                LinkProperties lp = n == null ? null : connectivity.getLinkProperties(n);
                if (lp != null) for (LinkAddress a : lp.getLinkAddresses()) {
                    InetAddress own = a.getAddress();
                    Socket found = Finder.find(own, a.getPrefixLength(), binder(n));
                    if (found == null) continue;
                    ui.post(() -> {
                        if (attempt == mine && client == null)
                            connect(events -> new SumoClient(found, binder(n), events));
                        else Finder.close(found);
                    });
                    return;
                }
                SystemClock.sleep(1000);
            } while (attempt == mine && SystemClock.elapsedRealtime() < deadline);
            ui.post(() -> {
                if (attempt == mine) disconnect(failure);
            });
        }, "finder").start();
    }

    // ---- home Wi-Fi ----

    private void showHomeWifi() {
        View form = getLayoutInflater().inflate(R.layout.home_wifi, null);
        EditText name = form.findViewById(R.id.wifi_name), password = form.findViewById(R.id.wifi_password);
        SharedPreferences saved = getPreferences(MODE_PRIVATE);
        String oldName = saved.getString("home_ssid", ""), oldKey = saved.getString("home_key", "");
        name.setText(oldName);
        if (!oldKey.isEmpty()) password.setHint(R.string.home_password_saved);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.home_wifi)
                .setView(form)
                .setPositiveButton(R.string.home_join, null)
                .setNeutralButton(R.string.home_report, (d, w) -> fetchReport())
                .setNegativeButton(R.string.cancel, null)
                .create();
        dialog.show();
        // Set here so that a wrong entry does not close the dialog.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String ssid = name.getText().toString().trim(), secret = password.getText().toString();
            int bytes = ssid.getBytes(StandardCharsets.UTF_8).length;
            boolean keep = secret.isEmpty() && ssid.equals(oldName) && !oldKey.isEmpty();
            if (bytes == 0 || bytes > 32) name.setError(getString(R.string.home_name_wrong));
            else if (!keep && (secret.length() < 8 || secret.length() > 63))
                password.setError(getString(R.string.home_password_wrong));
            else {
                dialog.dismiss();
                joinHome(ssid, keep ? oldKey : null, secret);
            }
        });
    }

    private void joinHome(String ssid, String savedKey, String password) {
        withRobotShell(() -> {
            String key = savedKey != null ? savedKey : HomeWifi.key(ssid, password);
            HomeWifi.join(Protocol.ROBOT_HOST, binder(network), ssid, key);
            return () -> {
                getPreferences(MODE_PRIVATE).edit()
                        .putString("home_ssid", ssid).putString("home_key", key).apply();
                releaseNetwork();
                int mine = ++attempt;
                long deadline = SystemClock.elapsedRealtime() + HOME_TIMEOUT_MS;
                countDown(mine, deadline);
                // First let go of the robot's own Wi-Fi, so that the phone returns home as well.
                ui.postDelayed(() -> {
                    if (attempt == mine) requestNetwork(anyWifi(), HOME_TIMEOUT_MS, 0,
                            () -> findRobot((int) (deadline - SystemClock.elapsedRealtime()), R.string.err_home));
                }, 2000);
            };
        });
    }

    /** Shows the seconds left and ends the attempt when they are over, whatever it is waiting for. */
    private void countDown(int mine, long deadline) {
        if (attempt != mine || client != null) return;
        long left = (deadline - SystemClock.elapsedRealtime() + 999) / 1000;
        if (left <= 0) {
            disconnect(R.string.err_home);
            return;
        }
        showStart(R.string.status_joining, true);
        status.setText(getString(R.string.status_joining, left));
        ui.postDelayed(() -> countDown(mine, deadline), 1000);
    }

    private void fetchReport() {
        withRobotShell(() -> {
            String report = HomeWifi.report(Protocol.ROBOT_HOST, binder(network));
            return () -> {
                disconnect(0);
                new AlertDialog.Builder(this)
                        .setTitle(R.string.home_report)
                        .setMessage(report)
                        .setPositiveButton(R.string.share, (d, w) -> startActivity(Intent.createChooser(
                                new Intent(Intent.ACTION_SEND).setType("text/plain")
                                        .putExtra(Intent.EXTRA_TEXT, report), null)))
                        .setNegativeButton(R.string.close, null)
                        .show();
            };
        });
    }

    /** Work in the robot's own Wi-Fi on a background thread; the result runs on the UI thread. */
    private interface ShellWork { Runnable run() throws IOException; }

    private void withRobotShell(ShellWork work) {
        if (!wifiReady()) return;
        requestNetwork(robotWifi(), SEARCH_TIMEOUT_MS, R.string.status_searching, () -> {
            showStart(R.string.status_connecting, true);
            int mine = attempt;
            new Thread(() -> {
                Runnable then;
                try {
                    then = work.run();
                } catch (HomeWifi.UnsupportedException e) {
                    then = () -> disconnect(R.string.err_home_unsupported);
                } catch (IOException e) {
                    then = () -> disconnect(R.string.err_shell);
                }
                Runnable result = then;
                ui.post(() -> {
                    if (attempt == mine) result.run();
                });
            }, "robot-shell").start();
        });
    }

    private boolean wifiReady() {
        WifiManager wifi = getApplicationContext().getSystemService(WifiManager.class);
        if (wifi != null && wifi.isWifiEnabled()) return true;
        showStart(R.string.err_wifi_off, false);
        startActivity(new Intent(Settings.Panel.ACTION_WIFI));
        return false;
    }

    /**
     * @param message 0 to keep the current one
     * @param use runs once, as soon as {@link #network} is available
     */
    private void requestNetwork(NetworkRequest request, int timeoutMs, int message, Runnable use) {
        releaseNetwork();
        if (message != 0) showStart(message, true);
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network n) {
                if (networkCallback != this) return;
                boolean first = network == null;
                network = n;
                if (first) use.run();
            }
            @Override public void onUnavailable() {
                if (networkCallback == this) disconnect(R.string.err_not_found);
            }
        };
        connectivity.requestNetwork(request, networkCallback, ui, timeoutMs);
    }

    private void releaseNetwork() {
        network = null;
        if (networkCallback == null) return;
        // Give the client a moment to send its last "stop" before the Wi-Fi goes away.
        ConnectivityManager.NetworkCallback old = networkCallback;
        networkCallback = null;
        ui.postDelayed(() -> connectivity.unregisterNetworkCallback(old), 300);
    }

    private static SumoClient.Binder binder(Network n) {
        return n == null ? null : new SumoClient.Binder() {
            @Override public void bind(Socket s) throws IOException { n.bindSocket(s); }
            @Override public void bind(DatagramSocket s) throws IOException { n.bindSocket(s); }
        };
    }

    private void connect(Function<SumoClient.Listener, SumoClient> create) {
        showStart(R.string.status_connecting, true);
        RobotEvents events = new RobotEvents();
        client = events.source = create.apply(events);
        client.connect();
    }

    /** Ends whatever is going on and shows the start screen, with a message unless 0. */
    private void disconnect(int message) {
        if (client != null) client.close();
        client = null;
        attempt++;
        setVr(false);
        releaseNetwork();
        stayAwake(false);
        if (recording) toggleRecording();
        stopPlayback();
        tape.clear();
        taping = false;
        joystick.release();
        showStart(message, false);
    }

    private void showStart(int message, boolean busy) {
        if (openMenu != null) openMenu.dismiss();
        openMenu = null;
        controls.setVisibility(View.GONE);
        video.setVisibility(View.GONE);
        start.setVisibility(View.VISIBLE);
        status.setVisibility(message == 0 ? View.GONE : View.VISIBLE);
        if (message != 0) status.setText(message);
        status.setTextColor(getColor(busy ? R.color.circuit : R.color.warning));
        search.setVisibility(busy ? View.GONE : View.VISIBLE);
        manual.setVisibility(busy ? View.GONE : View.VISIBLE);
        homeWifi.setVisibility(busy ? View.GONE : View.VISIBLE);
        findViewById(R.id.language).setVisibility(busy ? View.INVISIBLE : View.VISIBLE);
        cancel.setVisibility(busy ? View.VISIBLE : View.GONE);
        if (busy) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    /** Without it the phone's Wi-Fi naps between two pictures, which delays them. */
    private void stayAwake(boolean on) {
        if (fastWifi == null) {
            fastWifi = getApplicationContext().getSystemService(WifiManager.class)
                    .createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "SumoPilot");
            fastWifi.setReferenceCounted(false);
        }
        if (on) fastWifi.acquire();
        else fastWifi.release();
    }

    private void showControls() {
        stayAwake(true);
        start.setVisibility(View.GONE);
        noVideo.setVisibility(View.VISIBLE);
        postureText.setText("");
        longJump.setText(R.string.long_jump);
        spring.setText(R.string.spring_load);
        battery.setText(R.string.battery_unknown);
        link.setText(R.string.link_unknown);
        client.requestStates(); // the first answers may have arrived before this screen existed
        video.reset(() -> noVideo.setVisibility(View.GONE));
        video.setVisibility(View.VISIBLE);
        controls.setVisibility(View.VISIBLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    /** Forwards events to the UI thread and ignores connections we already gave up on. */
    private final class RobotEvents implements SumoClient.Listener {
        SumoClient source;

        private void post(Runnable r) {
            ui.post(() -> {
                if (client == source) r.run();
            });
        }

        @Override public void onConnected() { post(MainActivity.this::showControls); }

        @Override public void onDisconnected(SumoClient.End reason) {
            post(() -> disconnect(reason == SumoClient.End.LOST ? R.string.err_lost
                    : reason == SumoClient.End.REFUSED ? R.string.err_refused
                    : R.string.err_unreachable));
        }

        @Override public void onVideoFrame(byte[] jpeg) { video.show(jpeg); }

        @Override public void onBattery(int percent) {
            post(() -> {
                battery.setText(getString(R.string.battery, percent));
                battery.setTextColor(getColor(percent <= 15 ? R.color.warning : R.color.shell));
                showReadout();
            });
        }

        @Override public void onLinkQuality(int q) {
            post(() -> {
                link.setText(getString(R.string.link, q));
                showReadout();
            });
        }

        @Override public void onPosture(int posture) {
            if (posture == SumoClient.POSTURE_STUCK) message(R.string.stuck);
            post(() -> {
                String[] names = getResources().getStringArray(R.array.postures);
                postureText.setText(posture >= 0 && posture < names.length ? names[posture] : "");
                longJump.setText(posture == SumoClient.POSTURE_KICKER
                        ? R.string.kick : R.string.long_jump);
            });
        }

        @Override public void onAlert(int alert) {
            if (alert == SumoClient.ALERT_LOW_BATTERY) message(R.string.alert_low);
            if (alert == SumoClient.ALERT_CRITICAL_BATTERY) message(R.string.alert_critical);
        }

        @Override public void onJumpProblem(int problem) {
            if (problem == SumoClient.JUMP_BLOCKED) message(R.string.jump_blocked);
            if (problem == SumoClient.JUMP_OVERHEATED) message(R.string.jump_overheated);
        }

        @Override public void onJumpLoad(int load) {
            post(() -> spring.setText(source.springLoaded()
                    ? R.string.spring_release : R.string.spring_load));
        }

        private void message(int text) { post(() -> toast(text)); }
    }

    // ---- driving ----

    private interface RobotAction { void run(SumoClient c); }

    private interface RobotChoice { void run(SumoClient c, int index); }

    private void onRobot(int button, RobotAction action) {
        findViewById(button).setOnClickListener(v -> {
            perform(action);
        });
    }

    private void menu(int button, int items, RobotChoice choice) {
        View anchor = findViewById(button);
        anchor.setOnClickListener(v -> {
            PopupMenu popup = new PopupMenu(this, anchor);
            String[] names = getResources().getStringArray(items);
            for (int i = 0; i < names.length; i++) popup.getMenu().add(0, i, i, names[i]);
            popup.setOnMenuItemClickListener(item -> {
                perform(c -> choice.run(c, item.getItemId()));
                return true;
            });
            openMenu = popup;
            popup.show();
        });
    }

    /** Says why the robot will not jump instead of letting the button do nothing. */
    private void jump(SumoClient c, int type) {
        if (c.tooWeakToJump()) toast(R.string.jump_low_battery); // the robot has the final say
        if (c.jump(type) && !c.tooWeakToJump()) toast(R.string.jump_posture);
    }

    private void setSpeedLevel(int level) {
        speedLevel = Math.floorMod(level, SPEED_LIMIT.length);
        speed.setText(getResources().getStringArray(R.array.speeds)[speedLevel]);
        showReadout();
        getPreferences(MODE_PRIVATE).edit().putInt("speed", speedLevel).apply();
        drive();
    }

    private void drive() {
        if (client == null || playing) return;
        // Tilting only steers while a finger is on the stick: letting go always stops the robot.
        // In a headset the phone tilts with every nod.
        float x = tiltSteering && !vr && stickY != 0 ? tilt : stickX;
        int s = Math.round(stickY * SPEED_LIMIT[speedLevel]), t = Math.round(x * TURN_LIMIT[speedLevel]);
        if (taping) tape.add(new Step(SystemClock.uptimeMillis() - tapeStart, c -> c.drive(s, t)));
        client.drive(s, t);
    }

    /** Everything the driver does goes through here so that it can be repeated. */
    private void perform(RobotAction action) {
        if (client == null) return;
        stopPlayback();
        if (taping) tape.add(new Step(SystemClock.uptimeMillis() - tapeStart, action));
        action.run(client);
    }

    private void emergencyStop() {
        stopPlayback();
        joystick.release();
        if (client != null) client.emergencyStop();
    }

    private void toggleSpring(SumoClient c) {
        if (c.springLoaded()) {
            c.cancelJump();
            return;
        }
        if (c.tooWeakToJump()) toast(R.string.jump_low_battery);
        c.loadSpring();
    }

    // ---- more ----

    private void showMore(View anchor) {
        PopupMenu popup = new PopupMenu(this, anchor);
        Menu menu = popup.getMenu();
        String[] volumes = getResources().getStringArray(R.array.volumes);
        Menu sub = menu.addSubMenu(R.string.sound);
        for (int i = 0; i < volumes.length; i++) {
            int percent = VOLUME[i];
            onChoose(sub, volumes[i], () -> perform(c -> c.volume(percent)));
        }
        String[] voices = getResources().getStringArray(R.array.voices);
        sub = menu.addSubMenu(R.string.voice);
        for (int i = 0; i < voices.length; i++) {
            int voice = i;
            onChoose(sub, voices[i], () -> perform(c -> c.voice(voice)));
        }
        onChoose(menu, getString(R.string.vr), () -> setVr(true));
        onChoose(menu, getString(tiltSteering ? R.string.tilt_off : R.string.tilt_on), this::toggleTilt);
        onChoose(menu, getString(taping ? R.string.tape_end : R.string.tape_start), this::toggleTape);
        if (!taping && !tape.isEmpty()) onChoose(menu, getString(R.string.tape_play), this::play);
        openMenu = popup;
        popup.show();
    }

    private static void onChoose(Menu menu, String title, Runnable action) {
        menu.add(title).setOnMenuItemClickListener(item -> {
            action.run();
            return true;
        });
    }

    private void toggleTape() {
        taping = !taping;
        if (taping) {
            stopPlayback();
            tape.clear();
            tapeStart = SystemClock.uptimeMillis();
        } else {
            tape.add(new Step(SystemClock.uptimeMillis() - tapeStart, c -> c.drive(0, 0)));
        }
        toast(taping ? R.string.tape_started : R.string.tape_ended);
    }

    private void play() {
        if (client == null) return;
        stopPlayback();
        joystick.release();
        playing = true;
        toast(R.string.tape_playing);
        long now = SystemClock.uptimeMillis(), begin = tape.get(0).at();
        for (Step step : tape) ui.postAtTime(() -> {
            if (client != null) step.action().run(client);
        }, playback, now + step.at() - begin);
        ui.postAtTime(this::stopPlayback, playback, now + tape.get(tape.size() - 1).at() - begin + 1);
    }

    private void stopPlayback() {
        if (!playing) return;
        playing = false;
        ui.removeCallbacksAndMessages(playback);
        if (client != null) client.drive(0, 0);
    }

    // ---- steering by tilting the phone like a steering wheel ----

    private final SensorEventListener tiltSensor = new SensorEventListener() {
        @Override public void onSensorChanged(SensorEvent e) {
            // How far the phone's long side leans to the right, whichever way round it is held.
            boolean flipped = getDisplayRotation() == Surface.ROTATION_270;
            float lean = (flipped ? -e.values[1] : e.values[1]) / SensorManager.GRAVITY_EARTH;
            float x = Math.max(-1, Math.min(1, lean / FULL_TILT));
            x = Math.abs(x) < 0.1f ? 0 : x;
            if (x == tilt) return;
            tilt = x;
            if (stickY != 0 && !vr) drive();
        }
        @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {}
    };

    @SuppressWarnings("deprecation") // Activity.getDisplay() needs Android 11
    private int getDisplayRotation() { return getWindowManager().getDefaultDisplay().getRotation(); }

    private void toggleTilt() {
        tiltSteering = !tiltSteering;
        getPreferences(MODE_PRIVATE).edit().putBoolean("tilt", tiltSteering).apply();
        watchTilt(true);
        toast(tiltSteering ? R.string.tilt_started : R.string.tilt_ended);
    }

    private void watchTilt(boolean visible) {
        SensorManager sensors = getSystemService(SensorManager.class);
        sensors.unregisterListener(tiltSensor);
        tilt = 0;
        if (!visible || !tiltSteering) return;
        Sensor s = sensors.getDefaultSensor(Sensor.TYPE_GRAVITY);
        if (s == null) s = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        if (s != null) sensors.registerListener(tiltSensor, s, SensorManager.SENSOR_DELAY_GAME);
    }

    @Override protected void onResume() {
        super.onResume();
        watchTilt(true);
    }

    @Override protected void onPause() {
        super.onPause();
        watchTilt(false);
    }

    // ---- gamepad ----

    private final InputManager.InputDeviceListener gamepadWatcher = new InputManager.InputDeviceListener() {
        @Override public void onInputDeviceAdded(int id) {}
        @Override public void onInputDeviceChanged(int id) {}
        // A pad that runs out of battery cannot report "stick released" any more.
        @Override public void onInputDeviceRemoved(int id) {
            joystick.release();
            if (vr && !gamepadConnected()) toast(R.string.vr_no_pad);
        }
    };

    @Override public boolean dispatchGenericMotionEvent(MotionEvent e) {
        if (client == null || !e.isFromSource(InputDevice.SOURCE_JOYSTICK)
                || e.getAction() != MotionEvent.ACTION_MOVE) return super.dispatchGenericMotionEvent(e);
        float gas = Math.max(e.getAxisValue(MotionEvent.AXIS_RTRIGGER), e.getAxisValue(MotionEvent.AXIS_GAS));
        float brake = Math.max(e.getAxisValue(MotionEvent.AXIS_LTRIGGER), e.getAxisValue(MotionEvent.AXIS_BRAKE));
        float y = -e.getAxisValue(MotionEvent.AXIS_Y) + gas - brake;
        joystick.push(e.getAxisValue(MotionEvent.AXIS_X), Math.max(-1, Math.min(1, y)));
        // Many controllers report their direction pad as an axis instead of as buttons.
        int x = Math.round(e.getAxisValue(MotionEvent.AXIS_HAT_X)), up = -Math.round(e.getAxisValue(MotionEvent.AXIS_HAT_Y));
        if (vr && x != hatX) adjustVr(x, 0);
        if (vr && up != hatY) adjustVr(0, up);
        hatX = x;
        hatY = up;
        return true;
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        if (onVrKey(e)) return true;
        RobotAction action = client == null ? null : gamepadAction(e.getKeyCode());
        if (action == null) return super.dispatchKeyEvent(e);
        if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) {
            if (e.getKeyCode() == KeyEvent.KEYCODE_BUTTON_B) emergencyStop();
            else perform(action);
        }
        return true;
    }

    private RobotAction gamepadAction(int key) {
        switch (key) {
            case KeyEvent.KEYCODE_BUTTON_A: return c -> jump(c, SumoClient.JUMP_HIGH);
            case KeyEvent.KEYCODE_BUTTON_X: return c -> jump(c, SumoClient.JUMP_LONG);
            case KeyEvent.KEYCODE_BUTTON_Y: return this::toggleSpring;
            case KeyEvent.KEYCODE_BUTTON_B: return SumoClient::emergencyStop;
            case KeyEvent.KEYCODE_BUTTON_L1: return c -> c.turnBy(-90);
            case KeyEvent.KEYCODE_BUTTON_R1: return c -> c.turnBy(90);
            default: return null;
        }
    }

    // ---- VR: the phone in a headset, driven with a controller ----

    /** The robot has one camera, so both eyes see the same picture. */
    private void setVr(boolean on) {
        if (on == vr || on && (client == null || controls.getVisibility() != View.VISIBLE)) return;
        vr = on;
        joystick.release();
        controls.setVisibility(on ? View.GONE : View.VISIBLE);
        // Otherwise the picture would turn over when looking up or down.
        setRequestedOrientation(on ? ActivityInfo.SCREEN_ORIENTATION_LOCKED
                : ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        WindowManager.LayoutParams window = getWindow().getAttributes();
        window.screenBrightness = on ? WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL
                : WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
        getWindow().setAttributes(window);
        if (Build.VERSION.SDK_INT >= 33) catchBack(on);
        video.setVr(on ? () -> setVr(false) : null);
        if (!on) return;
        SharedPreferences saved = getPreferences(MODE_PRIVATE);
        vrEyes = saved.getFloat("vr_eyes", 63);
        vrSize = saved.getFloat("vr_size", 1);
        vrCurve = saved.getInt("vr_curve", 1);
        video.setOptics(vrEyes, vrSize, vrCurve);
        showReadout();
        toast(gamepadConnected() ? R.string.vr_started : R.string.vr_no_pad);
    }

    /** Going back leaves VR, not the robot. */
    @TargetApi(33) private void catchBack(boolean on) {
        OnBackInvokedDispatcher back = getOnBackInvokedDispatcher();
        if (vrBack != null) back.unregisterOnBackInvokedCallback((OnBackInvokedCallback) vrBack);
        vrBack = null;
        if (!on) return;
        OnBackInvokedCallback leave = () -> setVr(false);
        back.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, leave);
        vrBack = leave;
    }

    /** Android 12 and older; newer versions call what {@link #catchBack} registers. */
    @SuppressLint("GestureBackNavigation") @SuppressWarnings("deprecation")
    @Override public void onBackPressed() {
        if (vr) setVr(false);
        else super.onBackPressed();
    }

    private static boolean gamepadConnected() {
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice d = InputDevice.getDevice(id);
            if (d != null && d.supportsSource(InputDevice.SOURCE_JOYSTICK)) return true;
        }
        return false;
    }

    /** Buttons that change the view or the speed, not the robot; no one can reach the screen in a headset. */
    private boolean onVrKey(KeyEvent e) {
        if (client == null) return false;
        Runnable action = null;
        switch (e.getKeyCode()) {
            case KeyEvent.KEYCODE_BUTTON_START: action = () -> setVr(!vr); break;
            case KeyEvent.KEYCODE_BUTTON_SELECT: action = () -> setSpeedLevel(speedLevel + 1); break;
            case KeyEvent.KEYCODE_BUTTON_THUMBL: if (vr) action = this::nextCurve; break;
            case KeyEvent.KEYCODE_DPAD_LEFT: if (vr) action = () -> adjustVr(-1, 0); break;
            case KeyEvent.KEYCODE_DPAD_RIGHT: if (vr) action = () -> adjustVr(1, 0); break;
            case KeyEvent.KEYCODE_DPAD_UP: if (vr) action = () -> adjustVr(0, 1); break;
            case KeyEvent.KEYCODE_DPAD_DOWN: if (vr) action = () -> adjustVr(0, -1); break;
            default:
        }
        if (action == null) return false;
        if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) action.run();
        return true;
    }

    /** One step: the two pictures further apart (1) or closer (-1), larger (1) or smaller (-1). */
    private void adjustVr(int apart, int larger) {
        if (apart == 0 && larger == 0) return;
        vrEyes = Math.max(VrOptics.MIN_EYES, Math.min(VrOptics.MAX_EYES, vrEyes + apart));
        vrSize = Math.max(VrOptics.MIN_SIZE, Math.min(VrOptics.MAX_SIZE, vrSize + larger * 0.05f));
        applyVr(apart != 0 ? getString(R.string.vr_eyes, Math.round(vrEyes))
                : getString(R.string.vr_size, Math.round(vrSize * 100)));
    }

    private void nextCurve() {
        vrCurve = (vrCurve + 1) % VrOptics.CURVES;
        applyVr(getResources().getStringArray(R.array.vr_curves)[vrCurve]);
    }

    private void applyVr(String notice) {
        getPreferences(MODE_PRIVATE).edit().putFloat("vr_eyes", vrEyes).putFloat("vr_size", vrSize)
                .putInt("vr_curve", vrCurve).apply();
        video.setOptics(vrEyes, vrSize, vrCurve);
        video.showNotice(notice);
    }

    private void showReadout() {
        if (vr) video.setReadout(battery.getText() + "   " + link.getText() + "\n" + speed.getText());
    }

    // ---- pictures ----

    private void toggleRecording() {
        recording = !recording;
        record.setText(recording ? R.string.record_stop : R.string.record);
        record.setTextColor(getColor(recording ? R.color.warning : R.color.shell));
        if (!recording) {
            video.stopRecording();
            return;
        }
        video.startRecording(saved -> {
            if (recording) { // ended by itself because of an error
                recording = false;
                record.setText(R.string.record);
                record.setTextColor(getColor(R.color.shell));
            }
            toast(saved ? R.string.record_saved : R.string.record_failed);
        });
    }

    private void savePhoto() {
        Bitmap picture = video.picture();
        if (picture == null) {
            toast(R.string.photo_none);
            return;
        }
        new Thread(() -> {
            int result = R.string.photo_saved;
            ContentValues v = new ContentValues();
            v.put(MediaStore.Images.Media.DISPLAY_NAME, "Sumo-" + System.currentTimeMillis() + ".jpg");
            v.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
            v.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/SumoPilot");
            Uri uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
            try (OutputStream out = uri == null ? null : getContentResolver().openOutputStream(uri)) {
                if (out == null || !picture.compress(Bitmap.CompressFormat.JPEG, 95, out))
                    result = R.string.photo_failed;
            } catch (IOException e) {
                result = R.string.photo_failed;
            }
            int message = result;
            ui.post(() -> toast(message));
        }, "photo").start();
    }

    private void toast(int text) {
        if (vr) video.showNotice(getString(text));
        else Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
    }
}
