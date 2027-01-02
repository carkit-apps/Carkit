package dev.ex5.carkit.ha;

import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.Process;
import android.os.RemoteException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;


import dev.ex5.carkit.core.AppLog;
import dev.ex5.carkit.wifi.HomeCheck;
import dev.ex5.carkit.wifi.WifiNow;

/**
 * The Home Assistant bridge, in its own process (android:process=":ha"), so that whatever goes wrong here (the
 * network, TLS, a broker that misbehaves, a bug) cannot stop "Keep ADB open" or the charge limit in the main process.
 *
 * It exists only while the bridge is switched on: the main process (HaLink) binds to it then, and only then. Not
 * exported, no intent filter, not started at boot by itself, no alarm, no wake lock. When the main process unbinds
 * (switched off), this service ends and ends its process too.
 *
 * Why a bound service with Messengers: the main process has to hand over a stream of small updates, in order, and
 * get commands back. A binding gives both directions and the order, delivers at once (ordinary broadcasts wait in
 * Android's broadcast queue, which on this head unit can be far behind right after a start), needs no exported
 * component, ties this process's life to the switch, and tells the main process when this process dies (it then
 * just carries on; Android starts this service again for the binding). A Messenger is the lightest form of it: one-way
 * calls, no AIDL.
 *
 * Its own threads: "carkit-ha" (the rules: Bridge) and one "carkit-ha-mqtt" per connection (MqttClient). The home
 * check is made here, the same way as "Keep ADB open" makes it (HomeCheck, WifiNow): Android's network callbacks for
 * Wi-Fi, and a scan only when the home name's protection is not known yet. The socket goes over the Wi-Fi network.
 *
 * 0.13.0, "Also away from home" (Away has the rules): while it sends, one more network callback (the network the car's apps
 * use) and one thread "carkit-ha-away" per message, which ends with it; otherwise neither.
 */
public final class HaService extends Service {
    // main process -> here
    public static final int MSG_CONFIG = 1, MSG_VALUES = 2, MSG_SETTINGS = 3, MSG_FORGET = 4, MSG_STOP = 5, MSG_TEST_CRASH = 6;
    // here -> main process
    public static final int MSG_STATUS = 10, MSG_COMMAND = 11, MSG_STOPPED = 12;

    private static final String PART = "ha";
    private static final int KEEPALIVE_SEC = 60;
    /** While whether this is home cannot be told, the car's values (which come anyway) are a reason to look again, at most this often. */
    private static final long UNKNOWN_LOOK_MS = 30_000;

    private HandlerThread thread;
    private Handler handler;
    private Messenger messenger;
    private volatile Messenger reply;
    private Bridge bridge;
    private MqttClient client;
    private ConnectivityManager connectivity;
    private WifiManager wifi;
    private ConnectivityManager.NetworkCallback networkCallback;
    private BroadcastReceiver scans;
    private ConnectivityManager.NetworkCallback defaultNetwork;
    private Webhook posting;
    private final java.util.Map<String, Runnable> timers = new java.util.HashMap<>();
    private final Random random = new Random();
    private Bundle config;
    private HomeCheck.Rules home = new HomeCheck.Rules();
    private String lastHomeText = "";
    private int lastHomeState = -1;
    private boolean scanAsked;
    private long lastLookAt;
    private boolean stopped;

    @Override public void onCreate() {
        super.onCreate();
        AppLog.init(this);
        thread = new HandlerThread("carkit-ha");
        thread.start();
        handler = new Handler(thread.getLooper()) {
            @Override public void handleMessage(Message m) { incoming(m); }
        };
        messenger = new Messenger(handler);
        connectivity = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        wifi = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        client = new MqttClient(handler::post, new MqttClient.Listener() {
            @Override public void onConnected() { bridge.onConnected(); }
            @Override public void onFailed(String why, boolean refused) { bridge.onFailed(why, refused); }
            @Override public void onLost(String why) { bridge.onLost(why); }
            @Override public void onMessage(String topic, byte[] payload, boolean retained) { bridge.onMessage(topic, payload, retained); }
            @Override public void onNote(String text) { log(text); }
        });
        bridge = new Bridge(bridgeHost);
        log("the bridge's process started (pid " + Process.myPid() + ")");
    }

    @Override public IBinder onBind(Intent intent) { return messenger.getBinder(); }

    @Override public boolean onUnbind(Intent intent) { return false; }

    @Override public void onDestroy() {
        // Unbound: switched off (MSG_STOP came first and has cleaned up), or the main process went away. Either way
        // the connection ends politely ("offline" first, if still connected), then this process ends: nothing of the
        // bridge stays behind.
        final CountDownLatch done = new CountDownLatch(1);
        handler.post(() -> {
            try {
                if (!stopped && client.connected() && config != null) client.publish(config.getString("prefix", HaSettings.PREFIX_DEFAULT) + "/status", "offline".getBytes(StandardCharsets.UTF_8), 1, true);
                client.disconnect();
                unwatch();
                bridgeHost.cancelPost();
                bridgeHost.watchNetwork(false);
                for (Runnable r : timers.values()) handler.removeCallbacks(r);
                timers.clear();
                log("the bridge's process ends");
            } finally {
                done.countDown();
            }
        });
        try { done.await(3, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
        thread.quitSafely();
        super.onDestroy();
        new Handler(Looper.getMainLooper()).post(() -> Process.killProcess(Process.myPid()));
    }

    // ------------------------------------------------------------------ from the main process

    private void incoming(Message m) {
        if (m.replyTo != null) reply = m.replyTo;
        Bundle b = m.getData();
        switch (m.what) {
            case MSG_CONFIG: config(b); break;
            case MSG_VALUES: {
                int[] props = b.getIntArray("props"), areas = b.getIntArray("areas"), status = b.getIntArray("status");
                double[] values = b.getDoubleArray("values");
                if (props != null && areas != null && status != null && values != null) {
                    for (int i = 0; i < props.length; i++) bridge.onValue(props[i], areas[i], values[i], status[i]);
                }
                if (b.containsKey("plugged")) bridge.onDerived("plugged", b.getBoolean("plugged"));
                if (b.containsKey("charging")) bridge.onDerived("charging", b.getBoolean("charging"));
                // No network event follows when background location is given (or location switched on): with the
                // name hidden, look again now and then as the car's values come in. No timer of its own.
                if (lastHomeState == Bridge.UNKNOWN && android.os.SystemClock.elapsedRealtime() - lastLookAt >= UNKNOWN_LOOK_MS) checkHome("a look again (the Wi-Fi's name was hidden)");
                break;
            }
            case MSG_SETTINGS: {
                String[] keys = b.getStringArray("keys"), values = b.getStringArray("values");
                if (keys != null && values != null) for (int i = 0; i < keys.length; i++) bridge.onSetting(keys[i], values[i]);
                break;
            }
            case MSG_FORGET: bridge.onForgetVehicle(); break;
            case MSG_STOP:
                log("switched off in Carkit");
                bridge.stop();
                break;
            case MSG_TEST_CRASH:
                log("test: the bridge's process crashes now on purpose");
                throw new IllegalStateException("test: a crash of the Home Assistant bridge's process, asked for over ADB");
            default:
        }
    }

    private void config(Bundle b) {
        boolean first = config == null;
        config = b;
        home = new HomeCheck.Rules();
        home.home = b.getString("home", "");
        home.allowOpenForTest = b.getBoolean("allowOpenForTest", false);
        Bridge.Config c = new Bridge.Config();
        c.enabled = b.getBoolean("enabled", false);
        c.host = b.getString("host", "");
        c.port = b.getInt("port", HaSettings.PORT_DEFAULT);
        c.prefix = b.getString("prefix", HaSettings.PREFIX_DEFAULT);
        c.discovery = b.getString("discovery", HaSettings.DISCOVERY_DEFAULT);
        c.deviceName = b.getString("deviceName", "Geely EX5");
        c.version = b.getString("version", "");
        String[] off = b.getStringArray("disabled");
        if (off != null) c.disabled = new java.util.HashSet<>(java.util.Arrays.asList(off));
        c.away = b.getBoolean("away", false);
        String url = b.getString("awayUrl", "");
        c.awayKey = Away.problem(url) == null ? digest(url) : "";
        c.connectionKey = digest(c.host + "\n" + c.port + "\n" + b.getBoolean("tls") + "\n" + b.getString("pin", "") + "\n" + b.getString("ca", "") + "\n" + b.getString("user", "") + "\n" + b.getString("password", ""));
        if (first) {
            watch();
            bridge.start(c, getSharedPreferences("ha-trip", MODE_PRIVATE).getString("trip", null));
            lastHomeState = -1;
        } else {
            bridge.setConfig(c);
        }
        checkHome(first ? "the bridge started" : "the settings changed");
    }

    // ------------------------------------------------------------------ the home check

    private void watch() {
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network n) { checkHome("a Wi-Fi network came"); }
            @Override public void onLost(Network n) { checkHome("a Wi-Fi network went"); }
            @Override public void onCapabilitiesChanged(Network n, NetworkCapabilities c) { checkHome("a Wi-Fi network changed"); }
        };
        try {
            NetworkRequest request = new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build();
            connectivity.registerNetworkCallback(request, networkCallback, handler);
        } catch (RuntimeException e) {
            networkCallback = null;
            log("Wi-Fi networks cannot be watched: " + e);
        }
        scans = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) { checkHome("scan results"); }
        };
        try {
            registerReceiver(scans, new IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION), null, handler);
        } catch (RuntimeException e) {
            scans = null;
        }
    }

    private void unwatch() {
        if (networkCallback != null) { try { connectivity.unregisterNetworkCallback(networkCallback); } catch (RuntimeException ignored) { } networkCallback = null; }
        if (scans != null) { try { unregisterReceiver(scans); } catch (RuntimeException ignored) { } scans = null; }
    }

    private void checkHome(String why) {
        if (config == null || stopped) return;
        lastLookAt = android.os.SystemClock.elapsedRealtime();
        HomeCheck.Result r = HomeCheck.check(home, WifiNow.read(wifi, connectivity));
        int state = r.home() ? Bridge.HOME : r.unknown() ? Bridge.UNKNOWN : Bridge.NOT_HOME;
        if (r.verdict == HomeCheck.SECURITY_UNKNOWN && !scanAsked) {
            scanAsked = true;
            try { //noinspection deprecation
                wifi.startScan();
            } catch (RuntimeException ignored) { }
        }
        if (r.verdict != HomeCheck.SECURITY_UNKNOWN) scanAsked = false;
        if (state == lastHomeState && r.text.equals(lastHomeText)) return;
        lastHomeState = state;
        lastHomeText = r.text;
        bridge.setHome(state, r.text);
    }

    // ------------------------------------------------------------------ Bridge.Host

    private final Bridge.Host bridgeHost = new Bridge.Host() {
        @Override public long wall() { return System.currentTimeMillis(); }
        @Override public double random() { return random.nextDouble(); }

        @Override public void connect() {
            MqttClient.Options o = new MqttClient.Options();
            o.host = config.getString("host", "");
            o.port = config.getInt("port", HaSettings.PORT_DEFAULT);
            o.tls = config.getBoolean("tls", false);
            String user = config.getString("user", "");
            o.user = user.isEmpty() ? null : user;
            String pass = config.getString("password", "");
            o.password = user.isEmpty() || pass.isEmpty() ? null : pass.getBytes(StandardCharsets.UTF_8);
            o.clientId = "carkit-ex5";
            o.keepAliveSec = KEEPALIVE_SEC;
            o.willTopic = config.getString("prefix", HaSettings.PREFIX_DEFAULT) + "/status";
            o.willPayload = "offline".getBytes(StandardCharsets.UTF_8);
            Network net = WifiNow.wifiNetwork(connectivity);
            if (net != null) { o.sockets = net.getSocketFactory(); o.dns = net::getAllByName; }     // over the home Wi-Fi, whatever the default network is
            if (o.tls) {
                try {
                    o.trust = Tls.of(config.getString("pin", ""), config.getString("ca", ""));
                } catch (Exception e) {
                    String why = "the server certificate chosen cannot be used: " + e.getMessage();
                    handler.post(() -> bridge.onFailed(why, true));
                    return;
                }
            }
            client.connect(o);
        }

        @Override public void disconnect(boolean polite) { if (polite) client.disconnect(); else client.close(); }

        @Override public boolean publish(String topic, String payload, int qos, boolean retain) {
            return client.publish(topic, payload.getBytes(StandardCharsets.UTF_8), qos, retain);
        }

        @Override public boolean subscribe(String[] topics) { return client.subscribe(topics, 1); }

        @Override public void command(String key, String value) {
            Message m = Message.obtain(null, MSG_COMMAND);
            m.getData().putString("key", key);
            m.getData().putString("value", value);
            send(m);
        }

        @Override public void later(String timer, long delayMs) {
            cancel(timer);
            Runnable r = new Runnable() {
                @Override public void run() {
                    if (timers.get(timer) != this) return;
                    timers.remove(timer);
                    bridge.onTimer(timer);
                }
            };
            timers.put(timer, r);
            handler.postDelayed(r, delayMs);
        }

        @Override public void cancel(String timer) {
            Runnable r = timers.remove(timer);
            if (r != null) handler.removeCallbacks(r);
        }

        @Override public void log(String line) { HaService.this.log(line); }

        @Override public long elapsed() { return android.os.SystemClock.elapsedRealtime(); }

        @Override public void post(int id, String json) {
            final Webhook w = new Webhook();
            final String url = config.getString("awayUrl", ""), version = config.getString("version", "");
            posting = w;
            Thread t = new Thread(() -> {
                final String error = w.post(url, json, version);
                handler.post(() -> {
                    if (posting == w) posting = null;
                    bridge.onPosted(id, error);
                });
            }, "carkit-ha-away");
            t.setDaemon(true);
            t.start();
        }

        @Override public void cancelPost() {
            Webhook w = posting;
            posting = null;
            if (w != null) new Thread(w::cancel, "carkit-ha-away").start();      // (closing a TLS connection may write to it: not on this thread)
        }

        @Override public void watchNetwork(boolean on) {
            if (!on) {
                if (defaultNetwork != null) { try { connectivity.unregisterNetworkCallback(defaultNetwork); } catch (RuntimeException ignored) { } }
                defaultNetwork = null;
                return;
            }
            if (defaultNetwork != null) return;
            // Only a network on which Android found the internet to work counts: on a Wi-Fi without internet (the phone's for
            // Android Auto, a router without a line) nothing is tried. (After onAvailable, onCapabilitiesChanged always follows.)
            defaultNetwork = new ConnectivityManager.NetworkCallback() {
                private Network on;
                @Override public void onCapabilitiesChanged(Network n, NetworkCapabilities c) {
                    if (defaultNetwork != this) return;
                    Network now = c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) ? n : null;
                    if (java.util.Objects.equals(now, on)) return;
                    on = now;
                    bridge.onNetwork(now != null);
                }
                @Override public void onLost(Network n) {
                    on = null;
                    if (defaultNetwork == this) bridge.onNetwork(false);
                }
            };
            try {
                connectivity.registerDefaultNetworkCallback(defaultNetwork, handler);
            } catch (RuntimeException e) {
                defaultNetwork = null;
                log("the network cannot be watched: " + e.getClass().getSimpleName());
            }
        }

        @Override public void saveTrip(String record) {
            getSharedPreferences("ha-trip", MODE_PRIVATE).edit().putString("trip", record).apply();
        }

        @Override public void stopped(boolean cleaned, String why) {
            stopped = true;
            unwatch();
            Message m = Message.obtain(null, MSG_STOPPED);
            m.getData().putBoolean("cleaned", cleaned);
            m.getData().putString("why", why);
            send(m);
        }

        @Override public void status(Bridge.Status s) {
            Message m = Message.obtain(null, MSG_STATUS);
            Bundle b = m.getData();
            b.putString("state", s.state);
            b.putString("home", s.home);
            b.putString("lastError", s.lastError);
            b.putString("lastConnectedAt", s.lastConnectedAt);
            b.putBoolean("connected", s.connected);
            b.putInt("published", s.published);
            b.putInt("commands", s.commands);
            b.putInt("rejected", s.rejected);
            b.putInt("attempts", s.attempts);
            b.putLong("connectedSince", s.connectedSince);
            b.putLong("retryAt", s.retryAt);
            b.putBoolean("tripPending", s.tripPending);
            b.putInt("pid", Process.myPid());
            b.putString("away", s.away);
            b.putString("awayError", s.awayError);
            b.putLong("awaySentAt", s.awaySentAt);
            b.putLong("awayRetryAt", s.awayRetryAt);
            b.putInt("awayCount", s.awayCount);
            send(m);
        }
    };

    private void send(Message m) {
        Messenger r = reply;
        if (r == null) return;
        try { r.send(m); } catch (RemoteException ignored) { }   // the main process is gone: nothing to tell
    }

    private void log(String line) { AppLog.write(PART, line); }

    private static String digest(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < 8; i++) b.append(String.format("%02x", d[i]));
            return b.toString();
        } catch (Exception e) {
            return String.valueOf(s.hashCode());
        }
    }
}
