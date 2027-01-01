package dev.ex5.carkit.ha;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * "Also away from home" (0.13.0): the rules of sending the car's state to a webhook of Home Assistant over the internet,
 * with no Android in them. A part of Bridge, which says when the car is away and what the values are; Webhook sends.
 *
 *   - Off unless switched on. Off, no address, on the home Wi-Fi, whether this is home not known, or connected to the MQTT
 *     server: nothing at all, not even a look at the network.
 *   - What goes out is what the bridge would publish: the same values, rounded the same way, of the entities switched on.
 *     No commands, no trip. Nothing that comes back is looked at but the status code.
 *   - The first message holds everything; later ones only what changed. Everything again after a failure, and with the
 *     next message once FULL_MS have passed.
 *   - A change of the gear, the cable or the charging goes at once, but never two messages within MIN_GAP_MS. Anything else is
 *     collected: one message per COLLECT_MS at most. Nothing changed: a small sign of life every KEEPALIVE_MS (Home Assistant
 *     takes the car for gone after 25 minutes of silence).
 *   - No queue: each message is made from the values at that moment.
 *   - After a failure it waits as the MQTT connection does (Bridge.retryDelay). Without internet nothing is tried: it waits for it.
 *   - The MQTT server says "offline" for a car that drove out of the Wi-Fi up to 90 s after it left (the last will), so over
 *     what was sent here by then: everything goes out once more WILL_MS after the connection ended.
 *   - The address is a secret, like the password: it never gets into a text made here.
 */
final class Away {
    static final long SETTLE_MS = 3_000, GATHER_MS = 500, MIN_GAP_MS = 5_000, COLLECT_MS = 60_000, KEEPALIVE_MS = 10 * 60_000,
            FULL_MS = 15 * 60_000, GIVE_UP_MS = 30_000, WILL_MS = 2 * 60_000;
    static final String T_NEXT = "ha-away", T_GIVE_UP = "ha-away-give-up";
    static final Set<String> AT_ONCE = new HashSet<>(Arrays.asList("gear", "plugged", "charging", "charging_switch", "charge_status"));
    static final int URL_MAX = 512;

    interface Host {
        long wall();
        /** Milliseconds that only go forward, sleep included. */
        long elapsed();
        double random();
        /** Sends the message to the address; onResult with this id follows. */
        void post(int id, String json);
        void cancelPost();
        /** Whether to be told about the network the car's apps use (onNetwork). */
        void watchNetwork(boolean on);
        void later(String timer, long delayMs);
        void cancel(String timer);
        void log(String line);
        /** The values to send now, by entity. */
        Map<String, String> values();
        /** The state changed: the page shows it. */
        void changed();
    }

    private final Host host;
    private String prefix = "";
    private boolean active, network, inFlight, inFlightFull, needFull = true, said;
    private int id, attempts, sentCount;
    private Map<String, String> going = new LinkedHashMap<>();
    /** What the last messages that arrived held. */
    private final Map<String, String> sent = new LinkedHashMap<>();
    private long startedAt, lastPost = Long.MIN_VALUE / 2, lastFull, retryAt, urgentSince = -1, willAt, scheduled = -1;
    private long lastSentWall, retryWall;
    private String lastError = "";

    Away(Host host) { this.host = host; }

    // ------------------------------------------------------------------ the address

    static final String NOT_HTTPS = "not-https", NOT_AN_ADDRESS = "not-an-address";

    /** null when the address can be used, else NOT_HTTPS or NOT_AN_ADDRESS. */
    static String problem(String url) {
        String u = url == null ? "" : url.trim();
        if (u.toLowerCase(Locale.US).startsWith("http://")) return NOT_HTTPS;
        if (u.isEmpty() || u.length() > URL_MAX) return NOT_AN_ADDRESS;
        try {
            URI i = new URI(u);
            if (!"https".equalsIgnoreCase(i.getScheme()) || i.getHost() == null || i.getHost().isEmpty() || i.getRawUserInfo() != null || i.getRawFragment() != null
                    || i.getRawPath() == null || i.getRawPath().length() < 2 || i.getPort() == 0 || i.getPort() > 65535) return NOT_AN_ADDRESS;
            return null;
        } catch (URISyntaxException e) {
            return NOT_AN_ADDRESS;          // (its message holds the address: not passed on)
        }
    }

    // ------------------------------------------------------------------ inputs

    /** Everything that may matter changed: a value, home, the settings, the MQTT connection. */
    void look(boolean wanted, String topicPrefix) {
        if (!topicPrefix.equals(prefix)) {
            prefix = topicPrefix;
            needFull = true;
        }
        if (!wanted) {
            if (active) end();
            return;
        }
        if (!active) {
            active = true;
            network = false;
            needFull = true;
            said = false;
            attempts = 0;
            startedAt = host.elapsed();
            host.log("away from home: the car's state goes to the webhook (the address is not written here)");
            host.watchNetwork(true);
            host.changed();
        }
        next();
    }

    /** Another address: everything goes there. */
    void addressChanged() {
        if (active) end();
        lastError = "";
        lastSentWall = 0;
    }

    /** The MQTT connection ended; its last will may still come. */
    void mqttEnded() { willAt = host.elapsed() + WILL_MS; }
    void mqttConnected() { willAt = 0; }

    /** The internet came, by the network the car's apps use (or this became another one), or it went. */
    void onNetwork(boolean up) {
        if (!active) return;
        network = up;
        if (up) {                   // no need to wait out an old back-off
            retryAt = 0;
            attempts = 0;
        }
        next();
        host.changed();
    }

    /** True when the timer was one of these. */
    boolean onTimer(String timer) {
        if (T_NEXT.equals(timer)) {
            scheduled = -1;
            next();
            return true;
        }
        if (T_GIVE_UP.equals(timer)) {
            if (inFlight) {
                int was = id;
                host.cancelPost();
                onResult(was, "no answer within " + GIVE_UP_MS / 1000 + " s");
            }
            return true;
        }
        return false;
    }

    /** How a message went: null = it arrived, else why not. */
    void onResult(int which, String error) {
        if (!inFlight || which != id) return;       // an old one
        inFlight = false;
        host.cancel(T_GIVE_UP);
        long now = host.elapsed();
        if (error == null) {
            if (inFlightFull) {
                sent.clear();
                lastFull = lastPost;
                needFull = false;
            }
            sent.putAll(going);
            if (!said || attempts > 0) host.log("away from home: sent" + (said ? " again" : "") + " (" + going.size() + " values)");
            said = true;
            attempts = 0;
            retryAt = 0;
            lastError = "";
            sentCount++;
            lastSentWall = host.wall();
        } else {
            needFull = true;
            attempts++;
            long d = Math.max(Bridge.retryDelay(attempts, host.random()), lastPost + MIN_GAP_MS - now);
            retryAt = now + d;
            retryWall = host.wall() + d;
            lastError = error;
            host.log("away from home: could not send: " + error + (network ? "; trying again in " + Math.max(1, d / 1000) + " s (try " + attempts + ")" : "; no network now"));
        }
        going = new LinkedHashMap<>();
        next();
        host.changed();
    }

    // ------------------------------------------------------------------ when, and what

    private void end() {
        active = false;
        unschedule();
        host.cancel(T_GIVE_UP);
        if (inFlight) host.cancelPost();
        inFlight = false;
        host.watchNetwork(false);
        network = false;
        needFull = true;
        attempts = 0;
        retryAt = 0;
        urgentSince = -1;
        sent.clear();
        going = new LinkedHashMap<>();
        host.log("away from home: sending ended (" + sentCount + " messages so far)");
        host.changed();
    }

    private void next() {
        if (!active || inFlight || !network) { unschedule(); return; }
        Map<String, String> values = host.values();
        sent.keySet().retainAll(values.keySet());
        List<String> changed = new ArrayList<>();
        boolean urgent = false;
        for (Map.Entry<String, String> e : values.entrySet()) {
            if (e.getValue().equals(sent.get(e.getKey()))) continue;
            changed.add(e.getKey());
            urgent |= AT_ONCE.contains(e.getKey());
        }
        long now = host.elapsed();
        if (!urgent) urgentSince = -1;
        else if (urgentSince < 0) urgentSince = now;
        long due = due(!changed.isEmpty());
        if (due > now) {
            if (due == scheduled) return;
            scheduled = due;
            host.later(T_NEXT, due - now);
            return;
        }
        unschedule();
        inFlightFull = needFull || now - lastFull >= FULL_MS || (willAt > 0 && now >= willAt);
        if (willAt > 0 && now >= willAt) willAt = 0;
        going = new LinkedHashMap<>();
        if (inFlightFull) going.putAll(values);
        else for (String k : changed) going.put(k, values.get(k));
        inFlight = true;
        lastPost = now;
        urgentSince = -1;
        id++;
        host.later(T_GIVE_UP, GIVE_UP_MS);
        host.post(id, json(prefix, going));
    }

    private long due(boolean changed) {
        long earliest = lastPost + MIN_GAP_MS;
        if (attempts > 0) return Math.max(earliest, retryAt);
        if (needFull) return Math.max(earliest, startedAt + SETTLE_MS);
        long due = lastPost + (changed ? COLLECT_MS : KEEPALIVE_MS);
        if (willAt > 0) due = Math.min(due, Math.max(earliest, willAt));
        if (urgentSince >= 0) due = Math.min(due, Math.max(earliest, urgentSince + GATHER_MS));
        return due;
    }

    private void unschedule() {
        if (scheduled < 0) return;
        scheduled = -1;
        host.cancel(T_NEXT);
    }

    static String json(String prefix, Map<String, String> states) {
        StringBuilder b = new StringBuilder("{\"v\":1,\"prefix\":\"").append(Bridge.escape(prefix)).append("\",\"states\":{");
        boolean first = true;
        for (Map.Entry<String, String> e : states.entrySet()) {
            b.append(first ? "\"" : ",\"").append(Bridge.escape(e.getKey())).append("\":\"").append(Bridge.escape(e.getValue())).append('"');
            first = false;
        }
        return b.append("}}").toString();
    }

    // ------------------------------------------------------------------ for the page

    /** "" (not sending now: Bridge says why), "no-network", "waiting" (after a failure), "starting", "sending". */
    String state() { return !active ? "" : !network ? "no-network" : attempts > 0 ? "waiting" : said ? "sending" : "starting"; }
    long lastSentAt() { return lastSentWall; }
    long retryAt() { return active && attempts > 0 ? retryWall : 0; }
    String lastError() { return lastError; }
    int count() { return sentCount; }
}
