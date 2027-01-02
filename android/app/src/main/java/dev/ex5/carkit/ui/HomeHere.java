package dev.ex5.carkit.ui;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.Button;
import android.widget.TextView;

import dev.ex5.carkit.R;
import dev.ex5.carkit.aa.AaModule;
import dev.ex5.carkit.aa.HomePlace;
import dev.ex5.carkit.core.CoreService;

/**
 * "Set to here" (0.8.7): asks the satellites for the position while this dialog is open, shows how accurate it is, and sets the
 * home only to a position of 25 m or better (HomePlace). Closed, set or given up: no more positions are asked for.
 */
final class HomeHere implements LocationListener {
    private final Activity act;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final LocationManager lm;
    private final Kit k;
    private final Kit.Box box;
    private final TextView live;
    private final Button set, again;
    private HomePlace.Search search;
    private boolean asking;

    static void open(Activity act, Kit k) { new HomeHere(act, k); }

    private HomeHere(Activity act, Kit k) {
        this.act = act;
        this.k = k;
        lm = (LocationManager) act.getSystemService(Context.LOCATION_SERVICE);
        box = k.box(act.getString(R.string.aa_here_title), false);
        box.paragraph(act.getString(R.string.aa_here_body));
        live = box.paragraph("");
        live.setTypeface(live.getTypeface(), android.graphics.Typeface.BOLD);
        box.button(act.getString(R.string.cancel), 0, box.dialog::dismiss);
        again = box.button(act.getString(R.string.aa_here_again), 0, this::start);
        set = box.button(act.getString(R.string.aa_here_set), 1, this::save);
        box.dialog.setOnDismissListener(d -> stop());
        start();
        box.show();
    }

    private void start() {
        search = new HomePlace.Search(System.currentTimeMillis());
        Kit.shown(again, false);
        try {
            if (lm == null || !lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) { fail(act.getString(R.string.aa_here_off)); return; }
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1_000, 0, this, Looper.getMainLooper());
            asking = true;
        } catch (SecurityException | IllegalArgumentException e) { fail(act.getString(R.string.aa_here_permission)); return; }
        tick.run();
    }

    private void fail(String why) {
        Kit.put(live, why);
        k.tint(live, R.color.warn);
        Kit.usable(set, false);
        Kit.shown(again, true);
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            handler.removeCallbacks(this);
            long now = System.currentTimeMillis();
            int state = search.state(now);
            Kit.put(live, search.text(now));
            k.tint(live, state == HomePlace.Search.GOOD ? R.color.good : state == HomePlace.Search.GAVE_UP ? R.color.warn : R.color.text);
            Kit.usable(set, state == HomePlace.Search.GOOD);
            if (state == HomePlace.Search.GAVE_UP) { stop(); Kit.shown(again, true); return; }
            handler.postDelayed(this, 500);
        }
    };

    private void save() {
        if (search.state(System.currentTimeMillis()) != HomePlace.Search.GOOD) return;
        CoreService.start(act, new Intent(AaModule.ACTION_HOME_HERE).putExtra(AaModule.EXTRA_LAT, search.lat).putExtra(AaModule.EXTRA_LON, search.lon)
                .putExtra(AaModule.EXTRA_ACCURACY, search.accuracy));
        box.dialog.dismiss();
    }

    private void stop() {
        handler.removeCallbacks(tick);
        if (!asking) return;
        asking = false;
        try { lm.removeUpdates(this); } catch (RuntimeException ignored) { }
    }

    @Override public void onLocationChanged(Location l) {
        if (!asking) return;
        search.fix(l.getLatitude(), l.getLongitude(), l.hasAccuracy() ? l.getAccuracy() : Float.NaN, System.currentTimeMillis());
        tick.run();
    }
    @Override public void onStatusChanged(String p, int s, Bundle b) { }
    @Override public void onProviderEnabled(String p) { }
    @Override public void onProviderDisabled(String p) { }
}
