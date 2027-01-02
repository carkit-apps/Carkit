package dev.ex5.carkit.charge;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The battery health record: one CSV line a day (BatteryHealth.Entry), in the app's own files
 * (/data/data/dev.ex5.carkit/files/battery-health.csv, or the second user's copy on the car). Android keeps that folder
 * across app updates; only an uninstall removes it. Read over ADB with
 *   content read --user 10 --uri content://dev.ex5.carkit.logs/battery-health.csv
 * No Android in it, so the desk tests use it with a folder of their own.
 */
public final class BatteryLog {
    public static final String NAME = "battery-health.csv";

    private final File file;

    public BatteryLog(File dir) { this.file = new File(dir, NAME); }

    public File file() { return file; }

    /** Every entry, oldest first; lines that are not entries are skipped. Empty when there is no file. */
    public synchronized List<BatteryHealth.Entry> read() {
        if (!file.isFile()) return Collections.emptyList();
        List<BatteryHealth.Entry> out = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                BatteryHealth.Entry e = BatteryHealth.Entry.parse(line);
                if (e != null) out.add(e);
            }
        } catch (IOException e) {
            return out;
        }
        return out;
    }

    /** Adds one entry at the end (the header first when the file is new), written through to the disk. */
    public synchronized void append(BatteryHealth.Entry e) throws IOException {
        boolean fresh = !file.isFile() || file.length() == 0;
        File dir = file.getParentFile();
        if (dir != null && !dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
        try (FileOutputStream out = new FileOutputStream(file, true)) {
            String text = (fresh ? BatteryHealth.CSV_HEADER + "\n" : "") + e.csv() + "\n";
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        }
    }
}
