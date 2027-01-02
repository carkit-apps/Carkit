package dev.ex5.carkit.ui;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONException;
import org.json.JSONObject;

import dev.ex5.carkit.charge.ChargeLimiter;
import dev.ex5.carkit.charge.ChargeSettings;
import dev.ex5.carkit.core.CoreService;

/**
 * What the screen shows, read once per refresh: the service (null while it starts), the charge limit's settings and
 * status, and the service's status JSON for the parts the screen reads only from there (the 0.5.0 objects "aa",
 * "adbRequest"). Every JSON read is defensive: a key that is not there gives the default.
 */
public final class Snap {
    public final Context ctx;
    public final CoreService service;
    public final ChargeLimiter.Config charge;
    public final ChargeLimiter.Status status;
    public final String eta;
    private final JSONObject json;

    private Snap(Context ctx, CoreService service, ChargeLimiter.Config charge, ChargeLimiter.Status status, String eta, JSONObject json) {
        this.ctx = ctx; this.service = service; this.charge = charge; this.status = status; this.eta = eta; this.json = json;
    }

    public static Snap take(Context ctx, boolean withJson) {
        CoreService s = CoreService.get();
        ChargeLimiter.Config c = new ChargeSettings(ctx).config();
        boolean up = s != null && s.charge() != null;
        ChargeLimiter.Status st = up ? s.charge().status() : new ChargeLimiter.Status();
        String eta = up ? s.charge().etaText() : "";
        JSONObject j = null;
        if (withJson && s != null) {
            try { j = new JSONObject(s.statusJson()); } catch (JSONException | RuntimeException ignored) { }
        }
        return new Snap(ctx.getApplicationContext(), s, c, st, eta == null ? "" : eta, j);
    }

    /** An object of the status JSON ("aa", "adbRequest"), or null when the logic does not report it (yet). */
    public JSONObject obj(String key) { return json == null ? null : json.optJSONObject(key); }

    public static String str(JSONObject o, String key, String fallback) {
        if (o == null || !o.has(key) || o.isNull(key)) return fallback;
        return o.optString(key, fallback);
    }

    public static boolean bool(JSONObject o, String key, boolean fallback) { return o == null || !o.has(key) ? fallback : o.optBoolean(key, fallback); }
    public static long num(JSONObject o, String key, long fallback) { return o == null || !o.has(key) || o.isNull(key) ? fallback : o.optLong(key, fallback); }

    /** "key value · key value", for an "About": the keys named are left out (never a secret on the screen). */
    public static String pairs(JSONObject o, String... hide) {
        StringBuilder b = new StringBuilder();
        java.util.Iterator<String> it = o.keys();
        outer:
        while (it.hasNext()) {
            String key = it.next();
            for (String h : hide) if (h.equalsIgnoreCase(key)) continue outer;
            if (b.length() > 0) b.append(" · ");
            b.append(key).append(' ').append(o.opt(key));
        }
        return b.toString();
    }

    // ---- preferences, read and written defensively (the logic may store a number as int, long or float)

    public static SharedPreferences prefs(Context ctx, String file) { return ctx.getApplicationContext().getSharedPreferences(file, Context.MODE_PRIVATE); }

    public static int getInt(SharedPreferences p, String key, int fallback) {
        Object v = p.getAll().get(key);
        if (v instanceof Number) return ((Number) v).intValue();
        if (v instanceof String) { try { return Integer.parseInt(((String) v).trim()); } catch (NumberFormatException ignored) { } }
        return fallback;
    }

    public static float getFloat(SharedPreferences p, String key, float fallback) {
        Object v = p.getAll().get(key);
        if (v instanceof Number) return ((Number) v).floatValue();
        if (v instanceof String) { try { return Float.parseFloat(((String) v).trim()); } catch (NumberFormatException ignored) { } }
        return fallback;
    }

    public static boolean getBool(SharedPreferences p, String key, boolean fallback) {
        Object v = p.getAll().get(key);
        return v instanceof Boolean ? (Boolean) v : fallback;
    }

    public static String getString(SharedPreferences p, String key, String fallback) {
        Object v = p.getAll().get(key);
        return v instanceof String ? (String) v : fallback;
    }
}
