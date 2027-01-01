package dev.ex5.carkit;

import android.app.Application;
import android.os.UserManager;

import dev.ex5.carkit.core.AppLog;

public final class App extends Application {
    @Override public void onCreate() {
        super.onCreate();
        // (the process may be started for LOCKED_BOOT_COMPLETED before the user's storage is unlocked: then the log
        // waits; BootReceiver and every later start set it up)
        UserManager um = getSystemService(UserManager.class);
        if (um == null || um.isUserUnlocked()) {
            dev.ex5.carkit.core.Consent.look(this);     // 0.10.1: before anything writes a setting
            AppLog.init(this);
            dev.ex5.carkit.core.Root.init(this);
        }
    }
}
