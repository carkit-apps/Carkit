package dev.ex5.carkit.adb;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Binder;
import android.os.ParcelFileDescriptor;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

import dev.ex5.carkit.core.AppLog;

/**
 * The secret of "ADB on request", for the laptop only:
 *
 *   adb shell content read --user 10 --uri content://dev.ex5.carkit.secrets/adb      ->  ADB_SECRET=<64 hex>
 *
 * It answers only callers whose uid is root (0) or the ADB shell (2000), in any Android user: whoever can run that
 * already controls the head unit. Every other caller, every other path and every write is refused (and logged). The
 * manifest also asks for DUMP, which the shell has and no ordinary app can get. Each fetch is recorded (Secrets).
 */
public final class SecretsProvider extends ContentProvider {
    @Override public boolean onCreate() { return true; }

    /** May this uid read the secret? Root or the ADB shell only (the app id, so in any Android user). */
    public static boolean allowed(int uid) {
        int app = uid % 100000;
        return app == 0 || app == 2000;
    }

    private String check(Uri uri) throws FileNotFoundException {
        AppLog.init(getContext());
        int uid = Binder.getCallingUid();
        if (!allowed(uid)) {
            AppLog.write("adb", "the secret was asked for by uid " + uid + ", which is neither root nor the ADB shell: REFUSED");
            throw new SecurityException("only root or the ADB shell may read this");
        }
        if (!"adb".equals(uri.getLastPathSegment())) throw new FileNotFoundException("no such secret");
        Secrets s = new Secrets(getContext());
        String line = "ADB_SECRET=" + s.hex() + "\n";
        s.recordFetch("uid " + uid);
        return line;
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) throw new FileNotFoundException("read-only");
        final byte[] data = check(uri).getBytes(StandardCharsets.US_ASCII);
        try {
            ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
            final ParcelFileDescriptor write = pipe[1];
            new Thread(() -> {
                try (OutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(write)) {
                    out.write(data);
                } catch (IOException ignored) { }
            }, "carkit-secret").start();
            return pipe[0];
        } catch (IOException e) {
            throw new FileNotFoundException(e.toString());
        }
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        String line;
        try { line = check(uri); } catch (FileNotFoundException e) { return null; }
        MatrixCursor c = new MatrixCursor(new String[] { "line" });
        c.addRow(new Object[] { line.trim() });
        return c;
    }

    @Override public String getType(Uri uri) { return "text/plain"; }
    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String selection, String[] selectionArgs) { return 0; }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) { return 0; }
}
