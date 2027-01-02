package dev.ex5.carkit.aa;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.os.ParcelUuid;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** 0.11.4: the phones paired with the car, by their Bluetooth address. */
final class Phones {
    private Phones() { }

    /** 0.11.7: with Bluetooth off Android lists no paired phone at all: that says nothing about any of them. */
    static boolean bluetoothOn() {
        try {
            BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
            return a != null && a.isEnabled();
        } catch (RuntimeException e) { return false; }
    }

    static BluetoothDevice find(String address) {
        if (address.isEmpty()) return null;
        try {
            for (BluetoothDevice d : BluetoothAdapter.getDefaultAdapter().getBondedDevices()) if (address.equalsIgnoreCase(d.getAddress())) return d;
        } catch (RuntimeException ignored) { }
        return null;
    }

    static List<BluetoothDevice> paired() {
        List<BluetoothDevice> out = new ArrayList<>();
        try {
            for (BluetoothDevice d : BluetoothAdapter.getDefaultAdapter().getBondedDevices())
                if (d.getBluetoothClass() == null || d.getBluetoothClass().getMajorDeviceClass() == BluetoothClass.Device.Major.PHONE) out.add(d);
        } catch (RuntimeException ignored) { }
        return out;
    }

    static boolean connected(BluetoothDevice d) {
        try { return (Boolean) d.getClass().getMethod("isConnected").invoke(d); } catch (Exception e) { return false; }
    }

    /** Its name; with the end of its address when another paired phone has the same name. */
    static String name(String address) {
        BluetoothDevice d = find(address);
        String n = d == null ? null : d.getName();
        if (n == null || n.isEmpty()) return end(address);
        int same = 0;
        for (BluetoothDevice o : paired()) if (n.equals(o.getName())) same++;
        return same > 1 ? n + " (" + end(address) + ")" : n;
    }

    /** 0.13.1, without driver profiles: the phone connected now is the right one, whichever it is; the last one among several, or with none connected. */
    static String inUse(String last, java.util.Collection<String> connected) {
        return connected.isEmpty() || connected.contains(last) ? last : connected.iterator().next();
    }

    static String end(String address) { return address.length() < 5 ? address : address.substring(address.length() - 5); }

    static boolean iphone(String address) {
        BluetoothDevice d = find(address);
        if (d == null) return false;
        List<String> services = new ArrayList<>();
        try {
            ParcelUuid[] u = d.getUuids();
            if (u != null) for (ParcelUuid x : u) services.add(x.toString());
        } catch (RuntimeException ignored) { }
        return apple(d.getName(), services);
    }

    /** An iPhone offers Apple's own accessory services over Bluetooth. */
    static boolean apple(String name, List<String> services) {
        for (String s : services) {
            String u = s.toLowerCase(Locale.ROOT);
            if (u.startsWith("00000000-deca-fade-deca-deafdecaca") || u.equals("02030302-1d19-415f-86f2-22a2106a0a77")) return true;
        }
        return name != null && name.toLowerCase(Locale.ROOT).contains("iphone");
    }
}
