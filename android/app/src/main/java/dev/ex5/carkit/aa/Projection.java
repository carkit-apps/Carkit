package dev.ex5.carkit.aa;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.ResolveInfo;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.os.ResultReceiver;

import java.util.ArrayList;
import java.util.List;

import dev.ex5.carkit.core.AppLog;

/**
 * The car's projection service (com.ecarx.connectivityservice, the system app that turns the one Wi-Fi radio into a
 * hotspot for wireless Android Auto), as an ordinary app can reach it.
 * It works on the car both ways: to Wi-Fi, connected 4 s later; to Android Auto, the hotspot up 1 s later, without a prompt.
 *
 * What was found:
 *   - its provider ecarx.projection.ProjectionCenterProvider (EcarxProjectionContentProvider, with the methods
 *     "setWifiEnabled" and "startSoftAp") needs ecarx.permissions.ACCESS_PROJECTION_CENTER, signatureOrSystem, and
 *     checks the caller's signature: closed to Carkit;
 *   - its service projection.ProjectionManagementService is exported with no permission. Bound with the action
 *     ecarx.projection.PROJECTION_CONTROLLER_SERVICE it speaks ecarx.projection.IProjectionManager: transaction 1
 *     connect(packageName, callback) (the only check: the package is the caller's), and the service calls the
 *     callback (IProjectionManagerCallback, code 1) with the IProjectionController binder. On that:
 *       23 setWifiEnabled(int)   -> the state machine "Projection.SM" message 101, the same as the car's own Wi-Fi
 *                                   switch (it sets Settings.Global use_for_projection to 0, so the next start has no
 *                                   Android Auto hotspot unless the setting is put back: AaRules does that): with the projection hotspot up and no phone projecting it stops the
 *                                   hotspot and switches Wi-Fi on as the system (no prompt); with a phone projecting it
 *                                   shows the "open Wi-Fi" prompt (the answer is 0) and waits;
 *       9  the current device, 11 the device list (ProjectionDevice: int type (2 = Android Auto), int transport
 *          (2 = wireless), displayName, address, serialNumber, tag);
 *       3  startProjection(device, ResultReceiver) -> message 7: from station Wi-Fi it shows the "close Wi-Fi" prompt;
 *   - the prompts are answered by starting the same service with ecarx.projection.ACTION_ENABLE_WLAN or
 *     ACTION_DISABLE_WLAN (onStartCommand reads only the action): what the prompt's own buttons do.
 *       17 stopProjection(device, reason) -> message 10: the projection stops with no prompt (reason 2 is what the
 *          service itself uses before it switches to Wi-Fi).
 * Avoided on purpose: 19 (rewrites the hotspot's configuration) and 20 (starts the user hotspot, not Android Auto's).
 *
 * 0.5.1, the car: answering a prompt by starting the service with its action does what the button
 * does, but the prompt itself (ConnectivityUIActivity, not exported) closes only when someone taps it: it stayed on the
 * screen for 25 minutes after the switch had worked. So the prompts are no longer raised:
 *   - to Wi-Fi with a phone projecting: the projection is stopped first (17, reason 2), and setWifiEnabled(1) is asked
 *     once the service no longer has a current device (no prompt in that state);
 *   - to Android Auto from station Wi-Fi: station Wi-Fi is switched off first (WifiManager; Carkit targets Android 9,
 *     and no hotspot runs then), then startProjection (with Wi-Fi off the service starts its hotspot with no prompt).
 * Only if that does not work in time is the old way taken (call, then the prompt's answer), and the log says that the
 * car's prompt may stay on the screen.
 *
 * What the icon tap in the car's Bluetooth/phone panel does: the
 * panel (com.flyme.auto.connectivitysettings, BluetoothPanelView.onClickCp -> LinkCpAaManager.connectDevice, running
 * as the system uid in user 10) calls the provider ecarx.projection.ProjectionCenterProvider, method "device/connect",
 * extras device = {"displayName":"<phone>","type":2,"transport":3,"address":"<BT MAC>","serialNumber":"...",
 * "tag":"<BT MAC>"}, from_hmi = true, result_receiver. The provider sends the state machine message 7 (arg1 1 = from
 * the screen, arg2 1, the device). With station Wi-Fi on the service then shows its "close Wi-Fi?" prompt
 * (startDisableWifiDialog); the driver's OK is startService(ACTION_DISABLE_WLAN) -> message 26, and the
 * projection hotspot came up. Transaction 3 on the controller sends the very same message 7 (arg1 1; arg2 -1, which
 * only adds the check that Android Auto's session is registered), so toAa() is the panel's tap through the door an
 * ordinary app may use, followed by the prompt's own OK.
 *
 * All calls are made on the service's worker thread (the handler given). A binder call is synchronous and short.
 */
public final class Projection {
    public static final String PKG = "com.ecarx.connectivityservice";
    public static final String SERVICE = PKG + ".projection.ProjectionManagementService";
    public static final String ACTION_BIND = "ecarx.projection.PROJECTION_CONTROLLER_SERVICE";
    public static final String ACTION_ENABLE_WLAN = "ecarx.projection.ACTION_ENABLE_WLAN";
    public static final String ACTION_DISABLE_WLAN = "ecarx.projection.ACTION_DISABLE_WLAN";
    static final String MANAGER = "ecarx.projection.IProjectionManager";
    static final String CALLBACK = "ecarx.projection.IProjectionManagerCallback";
    static final String CONTROLLER = "ecarx.projection.IProjectionController";
    static final int TX_CONNECT = 1, TX_DISCONNECT = 2;
    static final int TX_START_PROJECTION = 3, TX_CURRENT_DEVICE = 9, TX_DEVICES = 11, TX_STOP_PROJECTION = 17, TX_SET_WIFI = 23;
    /** The stop reason the service gives itself before switching to Wi-Fi. */
    static final int STOP_FOR_WIFI = 2;
    /** How long to wait for the projection to stop, or for station Wi-Fi to go off, before the old way is taken. */
    static final long QUIET_WAIT_MS = 10_000, QUIET_POLL_MS = 500;
    public static final int TYPE_ANDROID_AUTO = 2, TRANSPORT_WIRELESS = 2;
    /** How long a request waits for the binding and the controller. */
    static final long BIND_WAIT_MS = 10_000;
    /** Before a prompt is answered: the service shows it first. */
    static final long PROMPT_MS = 1_500;

    /** A ProjectionDevice as the service writes it. */
    public static final class Device {
        public int type, transport;
        public String displayName, address, serialNumber, tag;
        @Override public String toString() {
            return (type == TYPE_ANDROID_AUTO ? "Android Auto" : "type " + type) + (transport == TRANSPORT_WIRELESS ? ", wireless" : ", transport " + transport)
                    + (displayName != null ? ", \"" + displayName + "\"" : "");
        }
        void write(Parcel p) {
            p.writeInt(type); p.writeInt(transport); p.writeString(displayName); p.writeString(address); p.writeString(serialNumber); p.writeString(tag);
        }
        static Device read(Parcel p) {
            Device d = new Device();
            d.type = p.readInt(); d.transport = p.readInt(); d.displayName = p.readString(); d.address = p.readString(); d.serialNumber = p.readString(); d.tag = p.readString();
            return d;
        }
    }

    private final Context context;
    private final Handler handler;
    private final android.net.wifi.WifiManager wifi;
    private IBinder manager, controller;
    private boolean binding;
    private final List<Runnable> waiting = new ArrayList<>();
    private volatile String state = "not-connected";
    private volatile String last = "";

    private final Binder callback = new Binder() {
        @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
            if (code == 1) {
                data.enforceInterface(CALLBACK);
                final IBinder c = data.readStrongBinder();
                data.readInt();
                if (reply != null) reply.writeNoException();
                handler.post(() -> gotController(c));
                return true;
            }
            return super.onTransact(code, data, reply, flags);
        }
    };

    private final ServiceConnection connection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder service) {
            handler.post(() -> {
                manager = service;
                Parcel d = Parcel.obtain(), r = Parcel.obtain();
                try {
                    d.writeInterfaceToken(MANAGER);
                    d.writeString(context.getPackageName());
                    d.writeStrongBinder(callback);
                    service.transact(TX_CONNECT, d, r, 0);
                    r.readException();
                    log("connected to the car's projection service; waiting for its controller");
                } catch (RemoteException | RuntimeException e) {
                    fail("connect: " + e);
                } finally {
                    d.recycle(); r.recycle();
                }
            });
        }
        @Override public void onServiceDisconnected(ComponentName name) {
            handler.post(() -> { manager = null; controller = null; state = "not-connected"; log("the projection service went away"); });
        }
    };

    public Projection(Context context, Handler handler) {
        this.context = context.getApplicationContext();
        this.handler = handler;
        this.wifi = (android.net.wifi.WifiManager) this.context.getSystemService(Context.WIFI_SERVICE);
    }

    /** connected, not-found (no such service on this device, as on the emulator), not-connected, or "error: ...". */
    public String state() { return state; }
    /** The last thing done, for the status. */
    public String last() { return last; }

    public boolean present() {
        try {
            Intent i = new Intent(ACTION_BIND).setComponent(new ComponentName(PKG, SERVICE));
            List<ResolveInfo> r = context.getPackageManager().queryIntentServices(i, 0);
            return r != null && !r.isEmpty();
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * Asks for the radio as Wi-Fi (station): setWifiEnabled(1); when the service answers with its prompt (a phone is
     * projecting), the prompt is confirmed. done gets true when the request went through.
     */
    public void toWifi(final String why, final Callback done) {
        withController(why, () -> {
            Device cur = currentDevice();
            if (cur != null && stopProjection(cur)) {
                note("asked for Wi-Fi (" + why + "): a phone is projecting (" + cur + "): its projection is stopped first, so the car shows no prompt");
                waitForNoSession(why, done, System.currentTimeMillis() + QUIET_WAIT_MS);
                return;
            }
            wifiTheOldWay(why, done);
        });
    }

    private void waitForNoSession(final String why, final Callback done, final long until) {
        handler.postDelayed(() -> {
            if (controller == null || !controller.isBinderAlive()) { fail("the controller went away while waiting for the projection to stop"); done(done, false); return; }
            Boolean s = aaSession();
            if (s != null && !s) {
                int r = setWifi(true);
                if (r < 0) { done(done, false); return; }
                if (r == 1) {
                    note("asked for Wi-Fi (" + why + "): the projection stopped; the car stops its hotspot and switches Wi-Fi on (no prompt)");
                    done(done, true);
                    return;
                }
                note("asked for Wi-Fi (" + why + "): the service still went the prompt way after the projection stopped; confirming it in " + PROMPT_MS + " ms (the car's prompt may stay on the screen: tap either button, Wi-Fi is already on)");
                handler.postDelayed(() -> done(done, startAction(ACTION_ENABLE_WLAN)), PROMPT_MS);
                return;
            }
            if (System.currentTimeMillis() < until) { waitForNoSession(why, done, until); return; }
            note("asked for Wi-Fi (" + why + "): the projection did not stop within " + (QUIET_WAIT_MS / 1000) + " s: the old way (the car's prompt may stay on the screen)");
            wifiTheOldWay(why, done);
        }, QUIET_POLL_MS);
    }

    private void wifiTheOldWay(final String why, final Callback done) {
        {
            int r = setWifi(true);
            if (r < 0) { done(done, false); return; }
            if (r == 1) {
                note("asked for Wi-Fi (" + why + "): accepted (the hotspot is stopped and Wi-Fi switched on by the car)");
                done(done, true);
                return;
            }
            note("asked for Wi-Fi (" + why + "): the service shows its prompt (a phone is projecting); confirming it in " + PROMPT_MS + " ms (the car's prompt may stay on the screen: tap either button)");
            handler.postDelayed(() -> done(done, startAction(ACTION_ENABLE_WLAN)), PROMPT_MS);
        }
    }

    /**
     * Starts Android Auto's hotspot through the service: startProjection on a wireless Android Auto device the service
     * knows (message 7; in the Idle state the service then starts its own projection hotspot). The caller has
     * already set use_for_projection to 1. done gets false when there is no such device or the call failed: the caller
     * then tries again later (AaRules, up to 3 times). (setWifiEnabled(0) is NOT used: in the Idle state it only switches station
     * Wi-Fi off and starts no hotspot.)
     */
    public void toAa(final String why, final String phone, final Callback done) {
        withController(why, () -> {
            Device d = androidAuto(phone);
            if (d == null) {
                note("Android Auto's hotspot (" + why + "): " + (!Phones.bluetoothOn() ? "the car's Bluetooth is off, so no phone can be reached" : phone.isEmpty() ? "no Android Auto device, and no phone connected by Bluetooth" : "the phone is not paired with the car any more"));
                done(done, false);
                return;
            }
            if (!stationWifiOn()) { startAa(d, why, done, false); return; }
            boolean off = false;
            try { off = wifi != null && wifi.setWifiEnabled(false); } catch (RuntimeException e) { log("switching station Wi-Fi off: " + e); }
            if (!off) {
                note("Android Auto's hotspot (" + why + "): station Wi-Fi could not be switched off first: the old way (the car's prompt may stay on the screen)");
                startAa(d, why, done, true);
                return;
            }
            note("Android Auto's hotspot (" + why + "): station Wi-Fi switched off first, so the car shows no prompt");
            waitForWifiOff(d, why, done, System.currentTimeMillis() + QUIET_WAIT_MS);
        });
    }

    private void waitForWifiOff(final Device d, final String why, final Callback done, final long until) {
        handler.postDelayed(() -> {
            if (controller == null || !controller.isBinderAlive()) { fail("the controller went away while waiting for Wi-Fi to go off"); done(done, false); return; }
            if (!stationWifiOn()) { startAa(d, why, done, false); return; }
            if (System.currentTimeMillis() < until) { waitForWifiOff(d, why, done, until); return; }
            note("Android Auto's hotspot (" + why + "): station Wi-Fi was still on after " + (QUIET_WAIT_MS / 1000) + " s: the old way (the car's prompt may stay on the screen)");
            startAa(d, why, done, true);
        }, QUIET_POLL_MS);
    }

    /** startProjection; answer = the "close Wi-Fi" prompt is expected (station Wi-Fi on) and is confirmed. */
    private void startAa(Device d, String why, Callback done, boolean answer) {
        if (!startProjection(d)) { done(done, false); return; }
        if (!answer) {
            note("Android Auto's hotspot (" + why + "): projection started on " + d + " with station Wi-Fi off (no prompt)");
            done(done, true);
            return;
        }
        note("Android Auto's hotspot (" + why + "): projection started on " + d + "; confirming a \"close Wi-Fi\" prompt in " + PROMPT_MS + " ms");
        handler.postDelayed(() -> done(done, startAction(ACTION_DISABLE_WLAN)), PROMPT_MS);
    }

    private boolean stationWifiOn() {
        try {
            int st = wifi != null ? wifi.getWifiState() : android.net.wifi.WifiManager.WIFI_STATE_UNKNOWN;
            return st == android.net.wifi.WifiManager.WIFI_STATE_ENABLED || st == android.net.wifi.WifiManager.WIFI_STATE_ENABLING;
        } catch (RuntimeException e) { return false; }
    }

    public interface Callback { void done(boolean ok); }

    /**
     * Is a phone's Android Auto session up? Read as the projection service's current device (controller transaction 9)
     * being an Android Auto one. Null when the controller is not bound yet or the call fails. That
     * the current device is set only while a session runs is an assumption.
     */
    /** The service's current device (set while a session connects or runs), or null. */
    private Device currentDevice() {
        if (controller == null || !controller.isBinderAlive()) return null;
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            d.writeInterfaceToken(CONTROLLER);
            controller.transact(TX_CURRENT_DEVICE, d, r, 0);
            r.readException();
            return r.readInt() == 0 ? null : Device.read(r);
        } catch (RemoteException | RuntimeException e) {
            return null;
        } finally { d.recycle(); r.recycle(); }
    }

    /** stopProjection(device, STOP_FOR_WIFI): message 10, the projection stops with no prompt. */
    private boolean stopProjection(Device device) {
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            d.writeInterfaceToken(CONTROLLER);
            d.writeInt(1);
            device.write(d);
            d.writeInt(STOP_FOR_WIFI);
            controller.transact(TX_STOP_PROJECTION, d, r, 0);
            r.readException();
            return r.readInt() != 0;
        } catch (RemoteException | RuntimeException e) {
            log("stopProjection: " + e);
            return false;
        } finally { d.recycle(); r.recycle(); }
    }

    /** 0.11.4: any phone projecting now, Android Auto or another kind; null = cannot be told. */
    public Boolean projecting() {
        if (aaSession() == null) return null;
        return currentDevice() != null;
    }

    public boolean byCable() {
        Device d = currentDevice();
        return d != null && (d.transport & TRANSPORT_WIRELESS) == 0;
    }

    public Boolean aaSession() {
        if (controller == null || !controller.isBinderAlive()) return null;
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            d.writeInterfaceToken(CONTROLLER);
            controller.transact(TX_CURRENT_DEVICE, d, r, 0);
            r.readException();
            if (r.readInt() == 0) return false;
            Device x = Device.read(r);
            return x.type == TYPE_ANDROID_AUTO;
        } catch (RemoteException | RuntimeException e) {
            return null;
        } finally { d.recycle(); r.recycle(); }
    }

    public void release() {
        if (manager != null) {
            Parcel d = Parcel.obtain(), r = Parcel.obtain();
            try {
                d.writeInterfaceToken(MANAGER);
                d.writeStrongBinder(callback);
                manager.transact(TX_DISCONNECT, d, r, 0);
            } catch (RemoteException | RuntimeException ignored) {
            } finally { d.recycle(); r.recycle(); }
        }
        if (manager != null || binding) { try { context.unbindService(connection); } catch (RuntimeException ignored) { } }
        manager = null; controller = null; binding = false;
        waiting.clear();
    }

    // ------------------------------------------------------------------ inside

    private void withController(String why, Runnable action) {
        if (controller != null && controller.isBinderAlive()) { action.run(); return; }
        if (!present()) {
            state = "not-found";
            note("the car's projection service (" + PKG + ") is not on this device: nothing asked (" + why + ")");
            return;
        }
        waiting.add(action);
        if (binding) return;
        binding = true;
        try {
            Intent i = new Intent(ACTION_BIND).setComponent(new ComponentName(PKG, SERVICE));
            if (!context.bindService(i, connection, Context.BIND_AUTO_CREATE)) {
                binding = false;
                fail("bindService refused");
                return;
            }
        } catch (RuntimeException e) {
            binding = false;
            fail("bindService: " + e);
            return;
        }
        handler.postDelayed(() -> {
            if (controller == null && !waiting.isEmpty()) fail("no controller from the projection service within " + (BIND_WAIT_MS / 1000) + " s");
        }, BIND_WAIT_MS);
    }

    private void gotController(IBinder c) {
        controller = c;
        state = c != null ? "connected" : "error: the service gave no controller";
        if (c == null) { fail("the service gave no controller"); return; }
        List<Runnable> run = new ArrayList<>(waiting);
        waiting.clear();
        for (Runnable r : run) r.run();
    }

    private void fail(String why) {
        state = "error: " + why;
        waiting.clear();
        note("projection service: " + why);
    }

    /** 1 accepted, 0 the service went the prompt way, -1 the call failed. */
    private int setWifi(boolean on) {
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            d.writeInterfaceToken(CONTROLLER);
            d.writeInt(on ? 1 : 0);
            controller.transact(TX_SET_WIFI, d, r, 0);
            r.readException();
            return r.readInt() != 0 ? 1 : 0;
        } catch (RemoteException | RuntimeException e) {
            fail("setWifiEnabled(" + on + "): " + e);
            return -1;
        } finally { d.recycle(); r.recycle(); }
    }

    /** The wireless Android Auto device the service knows for this phone (0.11.4), else the phone as the panel builds it; "" = the current one, else the first in its list. */
    private Device androidAuto(String phone) {
        List<Device> all = new ArrayList<>();
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            d.writeInterfaceToken(CONTROLLER);
            controller.transact(TX_CURRENT_DEVICE, d, r, 0);
            r.readException();
            if (r.readInt() != 0) all.add(Device.read(r));
        } catch (RemoteException | RuntimeException e) {
            log("current device: " + e);
        } finally { d.recycle(); r.recycle(); }
        d = Parcel.obtain(); r = Parcel.obtain();
        try {
            d.writeInterfaceToken(CONTROLLER);
            controller.transact(TX_DEVICES, d, r, 0);
            r.readException();
            int n = r.readInt();
            for (int i = 0; i < n && i < 32; i++) if (r.readInt() != 0) all.add(Device.read(r));
        } catch (RemoteException | RuntimeException e) {
            log("device list: " + e);
        } finally { d.recycle(); r.recycle(); }
        // the panel sends transport 3 (Bluetooth + wireless); 2 = wireless only
        for (Device x : all) if (x.type == TYPE_ANDROID_AUTO && (x.transport & TRANSPORT_WIRELESS) != 0 && (phone.isEmpty() ? !Phones.iphone(String.valueOf(x.address)) : phone.equalsIgnoreCase(x.address))) return x;
        return phoneDevice(phone);
    }

    /** As the panel builds it: this phone ("" = the one connected by Bluetooth), type 2 (Android Auto), transport 3. Null if none. */
    private Device phoneDevice(String phone) {
        try {
            android.bluetooth.BluetoothAdapter a = android.bluetooth.BluetoothAdapter.getDefaultAdapter();
            if (a == null || !a.isEnabled()) return null;
            for (android.bluetooth.BluetoothDevice b : a.getBondedDevices()) {
                if (phone.isEmpty() ? !Phones.connected(b) || Phones.iphone(b.getAddress()) : !phone.equalsIgnoreCase(b.getAddress())) continue;
                Device d = new Device();
                d.type = TYPE_ANDROID_AUTO;
                d.transport = 3;
                d.displayName = b.getName();
                d.address = b.getAddress();
                d.serialNumber = "";
                d.tag = b.getAddress();
                log("the service knows no Android Auto device: using the phone itself, as the panel does (" + d.displayName + ")");
                return d;
            }
        } catch (RuntimeException e) {
            log("the phone connected by Bluetooth could not be read: " + e);
        }
        return null;
    }

    private boolean startProjection(Device device) {
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            d.writeInterfaceToken(CONTROLLER);
            d.writeInt(1);
            device.write(d);
            d.writeInt(1);
            new ResultReceiver(handler) {
                @Override protected void onReceiveResult(int code, android.os.Bundle data) { log("startProjection answered " + code); }
            }.writeToParcel(d, 0);
            controller.transact(TX_START_PROJECTION, d, r, 0);
            r.readException();
            return r.readInt() != 0;
        } catch (RemoteException | RuntimeException e) {
            log("startProjection: " + e);
            return false;
        } finally { d.recycle(); r.recycle(); }
    }

    private boolean startAction(String action) {
        try {
            context.startService(new Intent(action).setComponent(new ComponentName(PKG, SERVICE)));
            note("answered the projection service's prompt: " + action.substring(action.lastIndexOf('.') + 1));
            return true;
        } catch (RuntimeException e) {
            note("could not answer the projection service's prompt (" + action + "): " + e);
            return false;
        }
    }

    private void done(Callback c, boolean ok) { if (c != null) c.done(ok); }

    private void note(String text) { last = text; log(text); }
    private void log(String text) { AppLog.write("aa", text); }
}
