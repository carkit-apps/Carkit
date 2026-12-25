package dev.ex5.carkit.speaker;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * The shell commands the Loudspeaker runs on the instrument cluster over SSH (no Android in here: desk-tested, and
 * the scripts are run under stand-ins for systemctl, systemd-run and aplay by the desk test).
 *
 * What it relies on:
 *   - the cluster is root@198.18.44.2:22 with the empty password, as the car comes;
 *   - the outside (AVAS) speaker is the ALSA device plughw:0,11;
 *   - the car's own AVAS player is the systemd unit app_1.8.service, and the device is played only after
 *     "systemctl stop app_1.8.service": app_1.8 holds the speaker while it runs;
 *   - a transient unit from systemd-run with an ExecStopPost that starts app_1.8 again only if it was running before
 *     (marker file in /run) gives AVAS back, whatever ends it;
 *   - aplay with --period-size=512 --buffer-size=2048 frames on that device, 16-bit stereo at 48 kHz.
 *
 * What Carkit adds, and what it never does:
 *   - everything of its own is in /run/carkit-ls (a RAM disk: gone at the cluster's next start) and in the transient
 *     unit carkit-loudspeaker.service. No file outside /run/carkit-ls is written, nothing is mounted, Custom
 *     Profiles' /fastdata/gcp-sounds, its apply.sh, /fastdata/init.sh, /usr/avas and its gcp-* units are never
 *     touched;
 *   - the guard unit (guard.sh) runs for as long as the talk lasts and ends by itself when the head unit's heartbeat
 *     stops for STALE seconds, when the stream ends, when asked, or after MAX seconds (twice: its own clock and
 *     systemd's RuntimeMaxSec). Its ExecStopPost (restore.sh) ends the stream and starts app_1.8 again if it was
 *     running before. So AVAS comes back even if Carkit, the head unit or the connection dies mid-talk;
 *   - nothing that systemd parses contains "$" or "%" (systemd expands those in ExecStart and ExecStopPost): the
 *     logic is in script files, and the command lines only name them.
 */
public final class ClusterScript {
    public static final String HOST = "198.18.44.2";
    public static final int PORT = 22;
    public static final String USER = "root";
    /** The cluster has an empty password as it comes. Not a secret. */
    public static final String PASSWORD = "";
    public static final String DEVICE = "plughw:0,11";
    public static final String AVAS = "app_1.8.service";
    public static final String UNIT = "carkit-loudspeaker";
    public static final String DIR = "/run/carkit-ls";

    public static final int RATE = 48000, CHANNELS = 2, PERIOD_FRAMES = 512;
    /** The guard ends a talk this much after the most time (Carkit ends it at the most time itself). */
    public static final int GUARD_MARGIN_SEC = 5;
    public static final int STALE_SEC = 5;
    public static final int MUSIC_MAX_SEC = 12 * 3600;

    /** What a talk is started with. */
    public static final class Options {
        public int rate = RATE;
        public int channels = CHANNELS;
        public int bufferMs = 100;
        public int maxSec = 120;
        /** 0.11.0, the car's sound: no most time but this (the heartbeat still ends it within staleSec). */
        public boolean music;
        public int staleSec = STALE_SEC;
        public boolean stopAvas = true;
        public String device = DEVICE;

        public int bufferFrames() { return Math.max(PERIOD_FRAMES * 2, rate * clamp(bufferMs, 40, 500) / 1000); }
    }

    private final String dir;

    public ClusterScript() { this(DIR); }

    /** Another folder: for the desk test only (the scripts are run on this computer). */
    public ClusterScript(String dir) { this.dir = dir; }

    public String dir() { return dir; }

    static int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }

    // ---------------------------------------------------------------- the two files

    /** The guard: the main process of carkit-loudspeaker.service. Arguments: MAX seconds, STALE seconds. */
    public String guard() {
        return "# Carkit Loudspeaker: the guard. It runs as the transient unit " + UNIT + ".service while the head unit\n"
                + "# talks through the outside speaker, and ends when the head unit's heartbeat stops, when the stream ends,\n"
                + "# when asked, or after MAX seconds. Its ExecStopPost (restore.sh) then gives AVAS back.\n"
                + "D=" + dir + "\n"
                + "MAX=$1\n"
                + "STALE=$2\n"
                + "T0=$(date +%s)\n"
                + "I=0\n"
                + "W=0\n"
                + "while :; do\n"
                + "  sleep 1\n"
                + "  I=$((I + 1))\n"
                + "  NOW=$(date +%s)\n"
                + "  if [ -f $D/stop ]; then echo \"carkit-ls guard: asked to stop\"; break; fi\n"
                + "  if [ $I -ge $MAX ] || [ $((NOW - T0)) -ge $MAX ]; then echo \"carkit-ls guard: $MAX s reached\"; break; fi\n"
                + "  SEEN=$(stat -c %Y $D/alive 2>/dev/null || echo 0)\n"
                + "  if [ $((NOW - SEEN)) -gt $STALE ]; then echo \"carkit-ls guard: no heartbeat from the head unit for $((NOW - SEEN)) s\"; break; fi\n"
                + "  if [ -f $D/pid ]; then\n"
                + "    P=$(cat $D/pid)\n"
                + "    if ! kill -0 \"$P\" 2>/dev/null; then echo \"carkit-ls guard: the stream ended\"; break; fi\n"
                + "  else\n"
                + "    W=$((W + 1))\n"
                + "    if [ $W -gt 15 ]; then echo \"carkit-ls guard: no stream after 15 s\"; break; fi\n"
                + "  fi\n"
                + "done\n"
                + "exit 0\n";
    }

    /** Runs when the guard unit stops, whatever the reason (ExecStopPost): ends the stream, gives AVAS back. */
    public String restore() {
        return "# Carkit Loudspeaker: runs when " + UNIT + ".service stops (ExecStopPost), whatever the reason. It ends the\n"
                + "# stream and starts AVAS (" + AVAS + ") again if it was running before the talk. Nothing else.\n"
                + "D=" + dir + "\n"
                + "if [ -f $D/pid ]; then\n"
                + "  P=$(cat $D/pid)\n"
                + "  if grep -q aplay /proc/$P/cmdline 2>/dev/null; then\n"
                + "    kill $P 2>/dev/null\n"
                + "    I=0\n"
                + "    while kill -0 $P 2>/dev/null && [ $I -lt 3 ]; do sleep 1; I=$((I + 1)); done\n"
                + "    if kill -0 $P 2>/dev/null; then kill -9 $P 2>/dev/null; fi\n"
                + "  fi\n"
                + "fi\n"
                + "rm -f $D/pid $D/stop\n"
                + "if [ -f $D/restore-avas ]; then\n"
                + "  rm -f $D/restore-avas\n"
                + "  systemctl --no-block start " + AVAS + "\n"
                + "  echo \"carkit-ls restore: " + AVAS + " started again\"\n"
                + "else\n"
                + "  echo \"carkit-ls restore: AVAS was not running before the talk: left as it is\"\n"
                + "fi\n"
                + "exit 0\n";
    }

    // ---------------------------------------------------------------- the commands

    /** Looks only: what the cluster has, and the state of AVAS and of the speaker's device. Changes nothing. */
    public String probe() {
        return "# carkit-ls:probe\n"
                + "echo \"aplay=$(command -v aplay)\"\n"
                + "echo \"systemd-run=$(command -v systemd-run)\"\n"
                + "echo \"systemctl=$(command -v systemctl)\"\n"
                + "echo \"amixer=$(command -v amixer)\"\n"
                + "echo \"stat=$(stat -c %Y / 2>/dev/null)\"\n"
                + "echo \"date=$(date +%s 2>/dev/null)\"\n"
                + "echo \"run=$([ -d /run ] && [ -w /run ] && echo writable || echo no)\"\n"
                + "echo \"avas=$(systemctl is-active " + AVAS + " 2>/dev/null)\"\n"
                + "echo \"avasEnabled=$(systemctl is-enabled " + AVAS + " 2>/dev/null)\"\n"
                + "echo \"unit=$(systemctl is-active " + UNIT + ".service 2>/dev/null)\"\n"
                + "echo \"marker=$([ -f " + dir + "/restore-avas ] && echo yes || echo no)\"\n"
                + "echo \"systemd=$(systemctl --version 2>/dev/null | head -n 1)\"\n"
                + "echo \"uname=$(uname -a 2>/dev/null)\"\n"
                + "aplay -l 2>&1 | head -n 40 | sed 's/^/alsa: /'\n"
                + "for f in /proc/asound/card0/pcm11p/info /proc/asound/card0/pcm11p/sub0/status /proc/asound/card0/pcm11p/sub0/hw_params; do\n"
                + "  [ -r $f ] && sed \"s|^|pcm11: |\" $f\n"
                + "done\n"
                + "if command -v amixer >/dev/null 2>&1; then amixer -c 0 scontrols 2>&1 | head -n 80 | sed 's/^/mixer: /'; fi\n"
                + "systemctl show " + AVAS + " -p ExecStart -p Restart -p ActiveState -p SubState 2>/dev/null | sed 's/^/avasunit: /'\n"
                + "exit 0\n";
    }

    /** Installs the two files, starts the guard unit, then stops AVAS (when asked). Prints "started" at the end. */
    public String start(Options o) {
        // the guard's own limit is a little later than Carkit's, so that Carkit ends a talk first and cleanly
        int max = o.music ? MUSIC_MAX_SEC : clamp(o.maxSec, 10, 600) + GUARD_MARGIN_SEC;
        int stale = clamp(o.staleSec, 2, 30);
        String unitArgs = "--collect --unit=" + UNIT + " -p ExecStopPost=\"/bin/sh $D/restore.sh\"";
        String guardCmd = "/bin/sh $D/guard.sh " + max + " " + stale;
        StringBuilder b = new StringBuilder();
        b.append("# carkit-ls:start\n")
                .append("D=").append(dir).append("\n")
                .append("U=").append(UNIT).append("\n")
                .append("for t in systemd-run systemctl aplay; do command -v $t >/dev/null 2>&1 || { echo \"missing=$t\"; exit 10; }; done\n")
                .append("mkdir -p $D || exit 10\n")
                .append("cat > $D/guard.sh <<'CARKIT_EOF'\n").append(guard()).append("CARKIT_EOF\n")
                .append("cat > $D/restore.sh <<'CARKIT_EOF'\n").append(restore()).append("CARKIT_EOF\n")
                // a guard left from before is ended first (its restore.sh gives AVAS back if it still owed it)
                .append("systemctl stop $U.service 2>/dev/null\n")
                .append("systemctl reset-failed $U.service 2>/dev/null\n")
                .append("rm -f $D/stop $D/pid\n")
                .append("touch $D/alive\n")
                .append("echo \"avasBefore=$(systemctl is-active ").append(AVAS).append(")\"\n")
                .append("MADE=0\n");
        if (o.stopAvas) {
            b.append("if [ ! -f $D/restore-avas ] && systemctl is-active --quiet ").append(AVAS).append("; then touch $D/restore-avas; MADE=1; fi\n");
        }
        b.append("if ! systemd-run ").append(unitArgs).append(" -p RuntimeMaxSec=").append(max + 15).append(" ").append(guardCmd).append(" >$D/run.out 2>&1; then\n")
                .append("  if grep -q RuntimeMaxSec $D/run.out; then\n")
                .append("    echo \"note=systemd-run does not know RuntimeMaxSec: the guard's own limit only\"\n")
                .append("    systemctl reset-failed $U.service 2>/dev/null\n")
                .append("    systemd-run ").append(unitArgs).append(" ").append(guardCmd).append(" >$D/run.out 2>&1\n")
                .append("  fi\n")
                .append("fi\n")
                .append("if ! systemctl is-active --quiet $U.service; then\n")
                .append("  echo \"guard=failed\"\n")
                .append("  sed 's/^/systemd-run: /' $D/run.out\n")
                .append("  if [ $MADE = 1 ]; then rm -f $D/restore-avas; fi\n")
                .append("  exit 11\n")
                .append("fi\n")
                .append("echo \"guard=active\"\n");
        if (o.stopAvas) {
            b.append("if ! systemctl stop ").append(AVAS).append("; then\n")
                    .append("  echo \"avasStop=failed\"\n")
                    .append("  systemctl stop $U.service\n")
                    .append("  exit 12\n")
                    .append("fi\n");
        }
        b.append("echo \"avasNow=$(systemctl is-active ").append(AVAS).append(")\"\n")
                .append("echo started\n");
        return b.toString();
    }

    /** The stream: aplay reads the head unit's PCM from this command's input. Ends when the input ends. */
    public String stream(Options o) {
        return "# carkit-ls:stream\n"
                + "D=" + dir + "\n"
                + "systemctl is-active --quiet " + UNIT + ".service || { echo \"the guard is not running: not started\" >&2; exit 20; }\n"
                + "echo $$ > $D/pid\n"
                + "exec aplay -q -D " + o.device + " -t raw -f S16_LE -r " + o.rate + " -c " + o.channels
                + " --period-size=" + PERIOD_FRAMES + " --buffer-size=" + o.bufferFrames() + "\n";
    }

    /** The sound card's state of the outside speaker's device while it plays (only read, never written). */
    public static final String PCM_STATUS = "/proc/asound/card0/pcm11p/sub0/status";

    /**
     * The heartbeat, once a second while talking: prints "active" while the guard runs (first line). Then (0.8.x) the
     * device's state as "pcm: hw_ptr : N" lines (only read): how far the speaker has played, so that the head unit
     * can tell how late what it sends comes out (the network, the cluster's buffers and the device's).
     */
    public String alive() {
        return "# carkit-ls:alive\ntouch " + dir + "/alive && systemctl is-active " + UNIT + ".service\nS=$?\n"
                + "sed 's/^/pcm: /' " + PCM_STATUS + " 2>/dev/null\nexit $S\n";
    }

    /**
     * Ends a talk (also "Give AVAS back now"): stops the guard unit (its restore.sh ends the stream and starts AVAS
     * if it owed it), runs restore.sh itself if the unit is already gone but AVAS is still owed, then waits up to 8 s
     * for AVAS to be active again. Prints "avasAfter=...".
     */
    public String stop() {
        return "# carkit-ls:stop\n"
                + "D=" + dir + "\n"
                + "OWED=0\n"
                + "[ -f $D/restore-avas ] && OWED=1\n"
                + "touch $D/stop 2>/dev/null\n"
                + "systemctl stop " + UNIT + ".service 2>/dev/null\n"
                + "if [ -f $D/restore-avas ] && [ -f $D/restore.sh ]; then /bin/sh $D/restore.sh; fi\n"
                + "rm -f $D/stop\n"
                + "if [ $OWED = 1 ]; then\n"
                + "  I=0\n"
                + "  while ! systemctl is-active --quiet " + AVAS + " && [ $I -lt 8 ]; do sleep 1; I=$((I + 1)); done\n"
                + "fi\n"
                + "echo \"owed=$OWED\"\n"
                + "echo \"avasAfter=$(systemctl is-active " + AVAS + ")\"\n"
                + "echo \"unit=$(systemctl is-active " + UNIT + ".service)\"\n";
    }

    // ---------------------------------------------------------------- reading the answers

    /** The heartbeat's first line ("active" while the guard runs). */
    public static String aliveState(String out) {
        String o = out == null ? "" : out.trim();
        int nl = o.indexOf('\n');
        return (nl < 0 ? o : o.substring(0, nl)).trim();
    }

    /** A number of the device's state in the heartbeat's answer ("pcm: hw_ptr : 1234"), or -1; "state" is text. */
    public static long pcmField(String out, String key) {
        String t = pcmText(out, key);
        if (t.isEmpty()) return -1;
        try { return Long.parseLong(t); } catch (NumberFormatException e) { return -1; }
    }

    public static String pcmText(String out, String key) {
        for (String line : (out == null ? "" : out).split("\n")) {
            String l = line.trim();
            if (!l.startsWith("pcm:")) continue;
            l = l.substring(4).trim();
            int c = l.indexOf(':');
            if (c > 0 && l.substring(0, c).trim().equals(key)) return l.substring(c + 1).trim();
        }
        return "";
    }

    /** "key=value" lines of an answer (the first of each key; other lines under "lines"). */
    public static Map<String, String> pairs(String out) {
        Map<String, String> m = new LinkedHashMap<>();
        StringBuilder rest = new StringBuilder();
        for (String line : (out == null ? "" : out).split("\n")) {
            String l = line.trim();
            int eq = l.indexOf('=');
            if (eq > 0 && l.substring(0, eq).matches("[A-Za-z][A-Za-z0-9-]*")) {
                String k = l.substring(0, eq);
                if (!m.containsKey(k)) m.put(k, l.substring(eq + 1).trim());
            } else if (!l.isEmpty()) {
                if (rest.length() > 0) rest.append('\n');
                rest.append(l);
            }
        }
        if (rest.length() > 0) m.put("lines", rest.toString());
        return m;
    }

    /** The probe in one line for the log and the screen: what is there and what is missing. */
    public static String probeSummary(Map<String, String> p) {
        StringBuilder b = new StringBuilder();
        b.append("aplay ").append(empty(p.get("aplay")) ? "MISSING" : "ok");
        b.append(", systemd-run ").append(empty(p.get("systemd-run")) ? "MISSING" : "ok");
        b.append(", stat ").append(empty(p.get("stat")) ? "MISSING" : "ok");
        b.append(", date ").append(empty(p.get("date")) ? "MISSING" : "ok");
        b.append(", /run ").append(String.valueOf(p.get("run")));
        b.append(", AVAS ").append(String.valueOf(p.get("avas")));
        String lines = p.get("lines");
        boolean dev11 = lines != null && lines.toLowerCase(Locale.US).matches("(?s).*card 0:.*device 11:.*");
        b.append(", ALSA device 11 ").append(dev11 ? "listed" : "not listed");
        if (lines != null && lines.contains("pcm11: owner_pid")) b.append(" (in use now)");
        b.append(", mixer ").append(empty(p.get("amixer")) ? "none" : "amixer");
        return b.toString();
    }

    /** Whatever the cluster lacks for a talk, or "" when it has all. */
    public static String probeMissing(Map<String, String> p) {
        StringBuilder b = new StringBuilder();
        for (String k : new String[] { "aplay", "systemd-run", "systemctl", "stat", "date" }) {
            if (empty(p.get(k))) b.append(b.length() == 0 ? "" : ", ").append(k);
        }
        if (!"writable".equals(p.get("run"))) b.append(b.length() == 0 ? "" : ", ").append("a writable /run");
        return b.toString();
    }

    static boolean empty(String s) { return s == null || s.trim().isEmpty(); }
}
