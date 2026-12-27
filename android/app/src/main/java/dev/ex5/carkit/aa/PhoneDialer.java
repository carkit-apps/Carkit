package dev.ex5.carkit.aa;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.IBinder;
import android.os.Process;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import dev.ex5.carkit.core.Root;
import dev.ex5.carkit.speaker.InsideLink;

/**
 * 0.11.2: asks the car's Bluetooth to connect a paired phone, as a tap on it in the car's phone panel does. The car looks
 * for its phones only for about 3 minutes after it wakes: a phone that comes later (the car was loaded first) stays
 * unconnected for the whole drive, and Android Auto with it. Android gives the call to the system alone
 * (BLUETOOTH_PRIVILEGED), so it runs as the car's system user through the head unit's own ADB, for some seconds.
 * 0.11.4: only the one phone named is ever called. With "swap" the phones connected now are disconnected first, but only
 * when the car's hands-free service says that none of them is in a call.
 */
public final class PhoneDialer {
    private PhoneDialer() { }

    /** The answer starts with this when the other phone is in a call: nothing was done. */
    static final String IN_CALL = "in a call";
    private static final long CALL_MS = 20_000, DROP_MS = 8_000;      // (connecting can take 10 s)
    private static final long BIND_MS = 3_000;
    private static final ComponentName HANDS_FREE = new ComponentName("com.android.bluetooth", "com.android.bluetooth.hfpclient.HeadsetClientService");
    private static final String ADDRESS = "([0-9A-F]{2}:){5}[0-9A-F]{2}";

    /** Carkit's side; blocking. The answer: "connected", or why not. */
    static String dial(Context c, String host, int port, String phone, boolean swap) throws IOException {
        if (!phone.matches(ADDRESS)) return "no phone to call";
        // 0.11.5: Android hands a service to the car's system user (peekService) only while somebody is bound to it by its
        // name alone; the car's own programs bind to the hands-free service with an action. Bound here for these seconds.
        CountDownLatch there = new CountDownLatch(1);
        ServiceConnection hold = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName n, IBinder b) { there.countDown(); }
            @Override public void onServiceDisconnected(ComponentName n) { }
        };
        boolean held = false;
        try {
            held = c.bindService(new Intent().setComponent(HANDS_FREE), hold, 0);
            if (held) there.await(BIND_MS, TimeUnit.MILLISECONDS);
        } catch (SecurityException ignored) {      // then only "is any phone connected" is known
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        try {
            return InsideLink.shell(c, host, port, command(c.getPackageCodePath(), Process.myUid() / 100_000, phone, swap), 60_000);
        } finally {
            if (held) c.unbindService(hold);
        }
    }

    static String command(String apk, int user, String phone, boolean swap) {
        return Root.as(user * 100_000 + 1000, "sh -c 'CLASSPATH=" + apk + " app_process /system/bin --nice-name=carkit-dial " + PhoneDialer.class.getName()
                + " " + phone + (swap ? " swap" : " call") + "' 2>&1 | tail -n 1");
    }

    /** As the car's system user (app_process). */
    public static void main(String[] args) {
        String said;
        try { said = run(args[0], args.length > 1 && "swap".equals(args[1])); } catch (Throwable e) { said = String.valueOf(e); }
        System.out.println(said);
        System.exit(0);
    }

    private static String run(String address, boolean swap) throws Exception {
        BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        if (a == null || !a.isEnabled()) return "the car's Bluetooth is off";
        BluetoothDevice phone = null;
        for (BluetoothDevice d : a.getBondedDevices()) if (address.equals(d.getAddress())) phone = d;
        if (phone == null) return "it is not paired with the car";
        Object handsFree = null;
        String unknown = "";
        try { handsFree = handsFree(); } catch (Exception e) { unknown = String.valueOf(e); }
        if (handsFree == null) {
            if (Boolean.TRUE.equals(BluetoothDevice.class.getMethod("isConnected").invoke(phone))) return "connected already";
            if (swap) return "the car's hands-free service could not be asked, so the other phone is left connected " + unknown;
            if (a.getProfileConnectionState(16) == BluetoothAdapter.STATE_CONNECTED) return "another phone is connected";
        } else {
            List<BluetoothDevice> now = connected(handsFree);
            if (now.contains(phone)) return "connected already" + (inCall(handsFree, phone) ? ", in a call" : ", no call");
            if (!now.isEmpty() && !swap) return "another phone is connected";
            for (BluetoothDevice d : now) if (inCall(handsFree, d)) return IN_CALL;
            for (BluetoothDevice d : now) BluetoothAdapter.class.getMethod("disconnectAllEnabledProfiles", BluetoothDevice.class).invoke(a, d);
            for (long until = System.currentTimeMillis() + DROP_MS; !connected(handsFree).isEmpty(); Thread.sleep(300))
                if (System.currentTimeMillis() > until) return "the other phone did not let go";
        }
        if (!Boolean.TRUE.equals(BluetoothAdapter.class.getMethod("connectAllEnabledProfiles", BluetoothDevice.class).invoke(a, phone))) return "the car's Bluetooth refused";
        long from = System.currentTimeMillis();
        for (long t = 0; t < CALL_MS; t = System.currentTimeMillis() - from) {
            if (handsFree != null ? connected(handsFree).contains(phone) : a.getProfileConnectionState(16) == BluetoothAdapter.STATE_CONNECTED) return "connected";
            if (t > 3_000 && a.getProfileConnectionState(16) == BluetoothAdapter.STATE_DISCONNECTED) break;     // it did not answer
            Thread.sleep(300);
        }
        return "no answer from it";
    }

    /** The car's hands-free service (the car is the headset), which knows each phone and its calls; null = not running. */
    private static Object handsFree() throws Exception {
        Object am = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null);
        Intent i = new Intent().setComponent(HANDS_FREE);
        IBinder b = (IBinder) Class.forName("android.app.IActivityManager").getMethod("peekService", Intent.class, String.class, String.class).invoke(am, i, null, "android");
        return b == null ? null : Class.forName("android.bluetooth.IBluetoothHeadsetClient$Stub").getMethod("asInterface", IBinder.class).invoke(null, b);
    }

    private static Object ask(Object service, String method, Object... args) throws Exception {
        Class<?> c = Class.forName("android.bluetooth.IBluetoothHeadsetClient");
        return (args.length == 0 ? c.getMethod(method) : c.getMethod(method, BluetoothDevice.class)).invoke(service, args);
    }

    @SuppressWarnings("unchecked")
    private static List<BluetoothDevice> connected(Object service) throws Exception {
        List<BluetoothDevice> l = (List<BluetoothDevice>) ask(service, "getConnectedDevices");
        return l == null ? new ArrayList<>() : l;
    }

    /** A call in any state but ended (7), or its sound open (also calls of other apps). Not readable = an exception: nothing is disconnected then. */
    private static boolean inCall(Object service, BluetoothDevice d) throws Exception {
        if ((Integer) ask(service, "getAudioState", d) != 0) return true;
        List<?> calls = (List<?>) ask(service, "getCurrentCalls", d);
        if (calls == null) throw new IllegalStateException("its calls are not known, so it is left connected");
        for (Object c : calls) if ((Integer) c.getClass().getMethod("getState").invoke(c) != 7) return true;
        return false;
    }
}
