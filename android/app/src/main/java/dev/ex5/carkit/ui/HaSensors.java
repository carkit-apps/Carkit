package dev.ex5.carkit.ui;

import android.content.SharedPreferences;

import org.json.JSONObject;

import java.util.Locale;

import dev.ex5.carkit.ambient.AmbientModule;
import dev.ex5.carkit.ambient.AmbientRules;
import dev.ex5.carkit.ambient.AmbientSettings;
import dev.ex5.carkit.charge.ChargeLimiter;
import dev.ex5.carkit.night.NightSettings;
import dev.ex5.carkit.wifi.WifiRules;
import dev.ex5.carkit.wifi.WifiSettings;

/**
 * The Home Assistant bridge's entities as the screen lists them, grouped, each with its on/off preference in "ha"
 * (Contract.haSensorKey) and its value now when the main process knows it (the bridge itself runs in ":ha").
 * The same keys as the bridge's entity list (ha/Bridge.java).
 */
public final class HaSensors {
    private HaSensors() {}

    public static final String[] GROUPS = { "Battery", "Charging", "Car", "Lights", "Home Wi-Fi" };

    /** key, name, group index. */
    public static final Object[][] ALL = {
            { "soc", "Battery", 0 },
            { "battery_energy", "Battery energy", 0 },
            { "battery_capacity", "Battery capacity (once a day)", 0 },
            { "range", "Range", 0 },
            { "plugged", "Charging cable", 1 },
            { "charging", "Charging", 1 },
            { "charge_power", "Charging power", 1 },
            { "charge_voltage", "Charging voltage", 1 },
            { "charge_current", "Charging current", 1 },
            { "charge_limit", "Charge limit", 1 },
            { "charge_send_stop", "Charge limit test mode", 1 },
            { "charging_switch", "Charging switch (stop and resume from Home Assistant)", 1 },
            { "charge_status", "Charge status (why it is not charging)", 1 },
            { "next_full_charge", "Next full charge (the 100 % day)", 1 },
            { "charge_current_limit", "Charge current setting (5 to 32 A)", 1 },
            { "outside_temperature", "Outside temperature", 2 },
            { "cabin_temperature", "Cabin temperature", 2 },
            { "gear", "Gear", 2 },
            { "doors", "Doors", 2 },
            { "locks", "Locks", 2 },
            { "windows", "Windows", 2 },
            { "climate", "Climate (on and off from Home Assistant)", 2 },
            { "climate_temperature", "Climate temperature (set from Home Assistant)", 2 },
            { "rapid_cooling", "Rapid Cooling (on and off from Home Assistant)", 2 },
            { "door_lock", "Door lock (lock and unlock from Home Assistant, only in P)", 2 },
            { "close_windows", "Close the windows (from Home Assistant, only in P)", 2 },
            { "trip", "Trip summary", 2 },
            { "headlights", "Headlights", 3 },
            { "ambient_light", "Ambient light", 3 },
            { "night_mode", "Night mode", 3 },
            { "ambient_window", "Ambient light by the sun", 3 },
            { "ambient_headlamps", "Ambient light with the headlights", 3 },
            { "night_rule", "Night mode by the sun", 3 },
            { "wifi_home_charging", "Keep Wi-Fi on at home", 4 },
            { "wifi_home_always", "Keep Wi-Fi on when unplugged", 4 },
            { "car_kept_awake", "Car kept awake", 4 },
    };

    public static boolean enabled(SharedPreferences ha, String key) { return Snap.getBool(ha, Contract.haSensorKey(key), Contract.haSensorDefault(key)); }

    /** The value now, or "" when not known here. The status JSON's "ha" object may carry the bridge's own values. */
    public static String value(Snap s, String key) {
        JSONObject ha = s.obj("ha");
        JSONObject values = ha == null ? null : ha.optJSONObject("values");
        if (values != null && values.has(key) && !values.isNull(key)) return values.optString(key);
        ChargeLimiter.Status c = s.status;
        switch (key) {
            case "soc": return c.connected ? num(c.soc, "%.0f\u202F%%") : "";
            case "battery_energy": return c.connected ? (Float.isNaN(c.batteryWh) ? "" : String.format(Locale.US, "%.1f\u202FkWh", c.batteryWh / 1000f)) : "";
            case "plugged": return c.connected ? (c.plugged ? "connected" : "not connected") : "";
            case "charging": return c.connected ? (c.charging ? "yes" : "no") : "";
            // 0.8.7: 0 while not charging, as Home Assistant gets it (the car leaves its last values standing at a stop)
            case "charge_power": return c.connected ? num(c.charging ? c.powerKw : 0, "%.1f kW") : "";
            case "charge_voltage": return c.connected ? num(c.charging ? c.voltage : 0, "%.0f V") : "";
            case "charge_current": return c.connected ? num(c.charging ? c.currentA : 0, "%.1f A") : "";
            case "battery_capacity": { String v = new dev.ex5.carkit.charge.ChargeSettings(s.ctx).healthLast(); return v.isEmpty() ? "" : v + "\u202FkWh"; }
            case "charge_limit": return Kit.pct(s.charge.limitPct);
            case "charge_send_stop": return s.charge.sendStop ? "off" : "on";
            case "charging_switch": return c.connected ? (c.charging ? "on" : "off") : "";
            case "charge_status": { String v = dev.ex5.carkit.ha.ChargeStatus.of(c); return v == null ? "" : v; }
            case "next_full_charge": { String v = dev.ex5.carkit.ha.ChargeStatus.nextFull(c, s.charge.fullNext, System.currentTimeMillis(), java.util.TimeZone.getDefault()); return v == null ? "none planned" : v; }
            case "ambient_window": return new AmbientSettings(s.ctx).config().window ? "on" : "off";
            case "ambient_headlamps": return new AmbientSettings(s.ctx).config().headlamps ? "on" : "off";
            case "night_rule": return new NightSettings(s.ctx).config().on ? "on" : "off";
            case "wifi_home_charging": { WifiRules.Config w = new WifiSettings(s.ctx).config(); return w.on ? "on" : "off"; }
            case "wifi_home_always": { WifiRules.Config w = new WifiSettings(s.ctx).config(); return w.always ? "on" : "off"; }
            case "car_kept_awake": return new dev.ex5.carkit.awake.AwakeSettings(s.ctx).holdingNow() ? "yes" : "no";
            default: break;
        }
        if ("cabin_temperature".equals(key)) return s.service == null || s.service.comfort() == null ? "" : num(s.service.comfort().cabin(), "%.1f\u202F°C");
        AmbientModule a = s.service != null ? s.service.ambient() : null;
        if (a == null) return "";
        AmbientRules.Status m = a.status();
        switch (key) {
            case "headlights": return m.headlights == AmbientRules.UNKNOWN ? "" : AmbientRules.headlightText(m.headlights);
            case "ambient_light": return m.lamp == AmbientRules.UNKNOWN ? "" : AmbientRules.onOff(m.lamp);
            case "night_mode": { int n = a.nightMode(); return n == AmbientRules.UNKNOWN ? "" : n != 0 ? "night" : "day"; }
            default: return "";
        }
    }

    private static String num(float f, String format) { return Float.isNaN(f) ? "" : String.format(Locale.US, format, f); }
}
