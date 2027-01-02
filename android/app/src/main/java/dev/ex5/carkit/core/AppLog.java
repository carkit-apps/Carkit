package dev.ex5.carkit.core;

import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * The app's own record of what it saw and did, kept in files so that a run on the car can be read afterwards:
 * carkit.log in the app's folder on shared storage (Android/data/dev.ex5.carkit/files/logs), or in its private
 * folder when shared storage is not there. At 512 KB the file becomes carkit.1.log (up to carkit.4.log).
 * The Home Assistant bridge's own process (":ha") writes carkit-ha.log next to it, the same way: two processes never
 * write into one file.
 *
 * Each line: date and time, seconds since the head unit started (counting sleep), seconds of that spent asleep,
 * the part of the app, the text.
 */
public final class AppLog {
    private AppLog() {}

    private static final String TAG = "Carkit";
    private static final long MAX_BYTES = 512 * 1024;
    private static final int KEEP = 4;
    private static final int MEMORY = 300;

    private static final Object LOCK = new Object();
    private static final ArrayDeque<String> RECENT = new ArrayDeque<>();
    private static final SimpleDateFormat STAMP = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US);
    private static File dir;
    private static File file;
    private static Writer out;
    private static long size;
    private static String base = "carkit";

    public static void init(Context context) {
        synchronized (LOCK) {
            if (dir != null) return;
            File d = null;
            try { d = context.getExternalFilesDir("logs"); } catch (RuntimeException ignored) { }
            if (d == null || !(d.isDirectory() || d.mkdirs())) d = new File(context.getFilesDir(), "logs");
            //noinspection ResultOfMethodCallIgnored
            d.mkdirs();
            dir = d;
            String process = null;
            try { process = android.app.Application.getProcessName(); } catch (RuntimeException | LinkageError ignored) { }
            if (process != null && process.endsWith(":ha")) base = "carkit-ha";
            file = new File(d, base + ".log");
            // The screen shows the last lines also after a restart.
            for (String line : readTail(file, 120)) remember(line);
        }
    }

    public static File directory() { synchronized (LOCK) { return dir; } }

    public static void write(String part, String text) {
        long elapsed = SystemClock.elapsedRealtime();
        long asleep = elapsed - SystemClock.uptimeMillis();
        String line;
        synchronized (LOCK) {
            line = STAMP.format(new Date()) + " up " + (elapsed / 1000) + "s asleep " + (asleep / 1000) + "s | " + part + ": " + text;
            remember(line);
            if (file != null) {
                try {
                    if (out == null) {
                        size = file.length();
                        out = new OutputStreamWriter(new FileOutputStream(file, true), StandardCharsets.UTF_8);
                    }
                    out.write(line);
                    out.write('\n');
                    out.flush();
                    size += line.length() + 1;
                    if (size >= MAX_BYTES) rotate();
                } catch (java.io.IOException e) {
                    Log.w(TAG, "log file: " + e);
                    closeQuietly();
                }
            }
        }
        Log.i(TAG, part + ": " + text);
    }

    /** The last lines, oldest first. */
    public static List<String> recent(int count) {
        synchronized (LOCK) {
            List<String> all = new ArrayList<>(RECENT);
            return all.size() <= count ? all : new ArrayList<>(all.subList(all.size() - count, all.size()));
        }
    }

    private static void remember(String line) {
        RECENT.addLast(line);
        while (RECENT.size() > MEMORY) RECENT.removeFirst();
    }

    private static void rotate() {
        closeQuietly();
        //noinspection ResultOfMethodCallIgnored
        new File(dir, base + "." + KEEP + ".log").delete();
        for (int i = KEEP - 1; i >= 1; i--) {
            File f = new File(dir, base + "." + i + ".log");
            //noinspection ResultOfMethodCallIgnored
            if (f.exists()) f.renameTo(new File(dir, base + "." + (i + 1) + ".log"));
        }
        //noinspection ResultOfMethodCallIgnored
        file.renameTo(new File(dir, base + ".1.log"));
        size = 0;
    }

    private static void closeQuietly() {
        if (out != null) { try { out.close(); } catch (java.io.IOException ignored) { } out = null; }
    }

    private static List<String> readTail(File f, int count) {
        List<String> lines = new ArrayList<>();
        if (!f.isFile()) return lines;
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r")) {
            long len = raf.length();
            long from = Math.max(0, len - 32 * 1024);
            raf.seek(from);
            byte[] buf = new byte[(int) (len - from)];
            raf.readFully(buf);
            String[] parts = new String(buf, StandardCharsets.UTF_8).split("\n");
            int start = Math.max(from > 0 ? 1 : 0, parts.length - count);
            for (int i = start; i < parts.length; i++) if (!parts[i].isEmpty()) lines.add(parts[i]);
        } catch (java.io.IOException ignored) { }
        return lines;
    }
}
