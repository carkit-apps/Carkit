package dev.ex5.carkit.aa;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.Context;
import android.os.Process;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import dev.ex5.carkit.speaker.InsideLink;

/**
 * 0.11.2: asks the car's Bluetooth to connect a paired phone, as a tap on it in the car's phone panel does. The car looks
 * for its phones only for about 3 minutes after it wakes: a phone that comes later (the car was loaded first) stays
 * unconnected for the whole drive, and Android Auto with it. Android gives the call to the system alone
 * (BLUETOOTH_PRIVILEGED), so it runs as the car's system user through the head unit's own ADB, for some seconds.
 */
public final class PhoneDialer {
    private PhoneDialer() { }

    private static final long EACH_MS = 20_000;      // (it can take 10 s)

    /** Carkit's side; blocking. last: the address of the phone connected last ("" = not known). The answer: "connected", or why not. */
    static String dial(Context c, String host, int port, String last) throws IOException {
        return InsideLink.shell(c, host, port, command(c.getPackageCodePath(), Process.myUid() / 100_000, last), 100_000);
    }

    static String command(String apk, int user, String last) {
        String a = last.matches("([0-9A-F]{2}:){5}[0-9A-F]{2}") ? last : "-";
        return "/system/xbin/su " + (user * 100_000 + 1000) + " sh -c 'CLASSPATH=" + apk + " app_process /system/bin --nice-name=carkit-dial " + PhoneDialer.class.getName() + " " + a + "' 2>&1 | tail -n 1";
    }

    /** The last phone first; the others in Android's order. */
    static List<String> order(List<String> paired, String last) {
        List<String> out = new ArrayList<>();
        if (paired.contains(last)) out.add(last);
        for (String p : paired) if (!out.contains(p)) out.add(p);
        return out;
    }

    /** As the car's system user (app_process). */
    public static void main(String[] args) {
        String said;
        try { said = run(args.length > 0 ? args[0] : "-"); } catch (Throwable e) { said = String.valueOf(e); }
        System.out.println(said);
        System.exit(0);
    }

    private static String run(String last) throws Exception {
        BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        if (a == null || !a.isEnabled()) return "Bluetooth is off";
        if (handsFree(a)) return "connected already";
        List<String> phones = new ArrayList<>();
        for (BluetoothDevice d : a.getBondedDevices()) {
            if (d.getBluetoothClass() != null && d.getBluetoothClass().getMajorDeviceClass() != android.bluetooth.BluetoothClass.Device.Major.PHONE) continue;
            phones.add(d.getAddress());
        }
        if (phones.isEmpty()) return "no phone is paired";
        int n = 0;
        for (String p : order(phones, last)) {
            BluetoothDevice d = a.getRemoteDevice(p);
            n++;
            Object ok = BluetoothAdapter.class.getMethod("connectAllEnabledProfiles", BluetoothDevice.class).invoke(a, d);
            if (!Boolean.TRUE.equals(ok)) continue;
            long from = System.currentTimeMillis();
            for (long t = 0; t < EACH_MS; t = System.currentTimeMillis() - from) {
                if (handsFree(a)) return "connected";
                if (t > 3_000 && a.getProfileConnectionState(16) == BluetoothAdapter.STATE_DISCONNECTED) break;     // it did not answer
                Thread.sleep(300);
            }
        }
        return "no answer from " + (n == 1 ? "the paired phone" : "any of the " + n + " paired phones");
    }

    /** Hands-free (16 = HEADSET_CLIENT) counts, as Android Auto starts from it: an app may hold a Bluetooth link of its own to the phone. */
    private static boolean handsFree(BluetoothAdapter a) { return a.getProfileConnectionState(16) == BluetoothAdapter.STATE_CONNECTED; }
}
