package dev.ex5.carkit;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

import dev.ex5.carkit.charge.ChargeLimitModule;
import dev.ex5.carkit.core.AppLog;
import dev.ex5.carkit.core.CoreService;

/**
 * 0.7.4: the charging button, with no screen. It hands the tap to the service, which reads the car's state at that
 * moment and acts on it (ChargeLimiter.button): charging, it stops; stopped by hand below the limit, it starts again;
 * otherwise nothing is sent. A short message says what happened ("Charging stopped at 76 %", "Charging started",
 * "Already at the 98 % limit", "Not plugged in").
 *
 * Reached by Carkit's own entry in the Apps list (the ChargingButton* aliases, whose icon and label show the state),
 * by DzB Patch's "Charging" tile (ACTION_BUTTON, extra "who"), and by a pinned shortcut (where the launcher takes
 * them), which asks for a stop only (ACTION_STOP_ONLY). 0.7.5: the small apps that also sent these are gone.
 */
public final class StopChargingActivity extends Activity {
    /** Up to 0.7.3 (toggled); an old pinned shortcut lands here (explicit) and is taken as the button. */
    public static final String ACTION = "dev.ex5.carkit.STOP_CHARGING";
    /** A stop only, never a start (the pinned shortcut; up to 0.7.4 also the 1.0 small "Stop charging" app). */
    public static final String ACTION_STOP_ONLY = "dev.ex5.carkit.STOP_CHARGING_ONLY";
    /** 0.7.4: the charging button's tap from outside Carkit (DzB Patch's "Charging" tile, extra "who"). */
    public static final String ACTION_BUTTON = "dev.ex5.carkit.CHARGE_BUTTON";

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        AppLog.init(this);
        if (!dev.ex5.carkit.core.Consent.mayRun(this)) {     // 0.10.1: the terms first
            ConsentActivity.ask(getApplicationContext(), null);
            finish();
            return;
        }
        Intent in = getIntent();
        String action = in == null ? null : in.getAction();
        boolean stopOnly = ACTION_STOP_ONLY.equals(action);
        String said = in == null ? null : in.getStringExtra("who");     // DzB Patch's tile says who it is
        if (said != null) said = said.replaceAll("[\\p{Cntrl}]", " ").trim();
        if (said != null && said.length() > 60) said = said.substring(0, 60);
        String who = stopOnly ? "the \"Stop charging\" icon on the DzB desktop"
                : ACTION_BUTTON.equals(action) && said != null && !said.isEmpty() ? said
                : ACTION_BUTTON.equals(action) ? "the Charging tile on the DzB desktop"
                : Intent.ACTION_MAIN.equals(action) ? "Carkit's Charging entry in the Apps list"
                : "Carkit's charging shortcut";
        AppLog.write("charge", (stopOnly ? "\"Stop charging\"" : "the charging button") + " tapped (" + who + ")");
        CoreService.start(this, new Intent(stopOnly ? ChargeLimitModule.ACTION_MANUAL_STOP : ChargeLimitModule.ACTION_BUTTON)
                .putExtra(ChargeLimitModule.EXTRA_WHO, who));
        finish();
    }
}
