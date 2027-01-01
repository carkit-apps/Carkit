package dev.ex5.carkit.rescue;

import android.content.Context;
import android.content.SharedPreferences;

/** "ADB rescue": the Dealer visit switch (off by default) and whether "back to USB sticks" is still owed, in the preferences ("rescue"). */
public final class DealerSettings {
    private final SharedPreferences prefs;

    public DealerSettings(Context context) {
        prefs = context.getApplicationContext().getSharedPreferences("rescue", Context.MODE_PRIVATE);
    }

    public boolean dealerVisit() { return prefs.getBoolean("dealerVisit", false); }
    public boolean backOwed() { return prefs.getBoolean("backOwed", false); }

    public void setDealerVisit(boolean on) { prefs.edit().putBoolean("dealerVisit", on).commit(); }
    public void setBackOwed(boolean owed) { prefs.edit().putBoolean("backOwed", owed).commit(); }
}
