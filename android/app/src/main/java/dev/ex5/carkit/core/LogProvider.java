package dev.ex5.carkit.core;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * The app's log files over ADB, without root (the manifest lets only the shell and the system read it):
 *
 *   content read --uri content://dev.ex5.carkit.logs/carkit.log        the current file
 *   content read --uri content://dev.ex5.carkit.logs/carkit.1.log      the one before (up to carkit.4.log)
 *   content read --uri content://dev.ex5.carkit.logs/carkit-ha.log     the Home Assistant bridge's (carkit-ha.1.log ...)
 *   content read --uri content://dev.ex5.carkit.logs/battery-health.csv  the battery health record
 *   content query --uri content://dev.ex5.carkit.logs                  the files there are, with their sizes
 *
 * On the car add --user 10 after "read" or "query". Read-only: nothing can be written through it.
 */
public final class LogProvider extends ContentProvider {
    @Override public boolean onCreate() { return true; }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) throw new FileNotFoundException("read-only");
        String name = uri.getLastPathSegment();
        if (dev.ex5.carkit.charge.BatteryLog.NAME.equals(name)) {
            File h = new dev.ex5.carkit.charge.BatteryLog(getContext().getFilesDir()).file();
            if (!h.isFile()) throw new FileNotFoundException(name + " does not exist (no entry yet)");
            return ParcelFileDescriptor.open(h, ParcelFileDescriptor.MODE_READ_ONLY);
        }
        if (name == null || !name.matches("carkit(-ha)?(\\.[1-9])?\\.log")) throw new FileNotFoundException("no such log: " + name);
        AppLog.init(getContext());
        File f = new File(AppLog.directory(), name);
        if (!f.isFile()) throw new FileNotFoundException(name + " does not exist");
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        AppLog.init(getContext());
        MatrixCursor c = new MatrixCursor(new String[] { "name", "bytes", "modified" });
        File[] files = AppLog.directory().listFiles();
        if (files != null) {
            java.util.Arrays.sort(files);
            for (File f : files) if (f.getName().matches("carkit(-ha)?(\\.[1-9])?\\.log")) c.addRow(new Object[] { f.getName(), f.length(), f.lastModified() });
        }
        return c;
    }

    @Override public String getType(Uri uri) { return "text/plain"; }
    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String selection, String[] selectionArgs) { return 0; }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) { return 0; }
}
