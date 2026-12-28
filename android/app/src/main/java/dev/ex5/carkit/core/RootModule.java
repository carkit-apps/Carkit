package dev.ex5.carkit.core;

import android.content.Context;
import android.content.Intent;
import android.os.Handler;

import java.io.IOException;
import java.util.List;

import dev.ex5.carkit.aa.AaModule;
import dev.ex5.carkit.aaunlock.AaUnlockModule;
import dev.ex5.carkit.adb.AdbKeepModule;
import dev.ex5.carkit.adb.AdbLoans;
import dev.ex5.carkit.look.LookModule;
import dev.ex5.carkit.look.LookSettings;
import dev.ex5.carkit.profiles.ProfilesModule;
import dev.ex5.carkit.speaker.InsideLink;
import dev.ex5.carkit.vhal.Proto;

/** 0.11.6: asks the car whether it gives root ({@link Root}) when a page is opened and that is not known, or at "Check again"; tells the parts that go by it. */
public final class RootModule implements Module {
    public static final String ACTION_CHECK = "dev.ex5.carkit.root.CHECK";
    public static final String EXTRA_AGAIN = "again";

    private final Context context;
    private final Handler handler;
    private final AdbKeepModule adb;
    private boolean running, tried;
    private volatile boolean busy;
    private int was = Root.UNKNOWN;
    private AdbLoans.Loan loan;

    public RootModule(Context context, Handler handler, AdbKeepModule adb) { this.context = context; this.handler = handler; this.adb = adb; }

    @Override public void start() {
        running = true;
        was = Root.state();
        Root.listen(() -> handler.post(this::changed));
    }

    @Override public void stop() {
        running = false;
        Root.listen(null);
        if (loan != null) { adb.giveBackAdb(loan, "asking for root (Carkit stopping)"); loan = null; }
    }

    @Override public void onVhalConnected() { }
    @Override public void onVhalDisconnected(String why) { }
    @Override public void onValues(List<Proto.PropValue> values) { }

    public boolean busy() { return busy; }

    @Override public boolean onCommand(Intent intent) {
        if (!ACTION_CHECK.equals(intent.getAction())) return false;
        boolean again = intent.getBooleanExtra(EXTRA_AGAIN, false);
        if (busy || !again && (tried || Root.state() == Root.YES)) return true;
        tried = true;
        Root.askAgain();
        loan = adb.borrowAdb("asking whether the car gives root");
        if (loan == null) return true;       // (its permission is missing: the Overview says so)
        busy = true;
        String test = new LookSettings(context).testAdb();
        final int colon = test.lastIndexOf(':');
        final String host = colon > 0 ? test.substring(0, colon) : "127.0.0.1";
        final int port = colon > 0 ? Integer.parseInt(test.substring(colon + 1)) : adb.adbdPort();
        Thread t = new Thread(() -> {
            try { InsideLink.shell(context, host, port, "true"); }      // (asks first)
            catch (Root.Refused ignored) { }
            catch (IOException | RuntimeException e) { AppLog.write("root", "could not be asked: " + e.getMessage()); }
            handler.post(() -> {
                busy = false;
                if (loan != null) { adb.giveBackAdb(loan, "asking for root"); loan = null; }
            });
        }, "carkit-root");
        t.setDaemon(true);
        t.start();
        return true;
    }

    private void changed() {
        int now = Root.state();
        if (!running || now == Root.UNKNOWN || now == was) return;
        boolean back = was == Root.NO;
        was = now;
        CoreService.start(context, new Intent(AaModule.ACTION_SETTINGS));
        if (!back) return;
        // root is there after all: what waited goes on
        CoreService.start(context, new Intent(AaUnlockModule.ACTION_SETTINGS).putExtra(AaUnlockModule.EXTRA_TRY_AGAIN, true));
        CoreService.start(context, new Intent(ProfilesModule.ACTION_LOOK));
        CoreService.start(context, new Intent(LookModule.ACTION_SETTINGS));
    }
}
