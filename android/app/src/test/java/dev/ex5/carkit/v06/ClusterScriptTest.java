package dev.ex5.carkit.v06;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;

import dev.ex5.carkit.speaker.ClusterScript;

/**
 * The commands for the instrument cluster: what they say (the strings), and what they do, run in Git for Windows'
 * bash under stand-ins for systemctl, systemd-run and aplay that keep the "cluster" in files (AVAS active or not,
 * the guard unit, its ExecStopPost). The stand-in systemd-run starts the guard in the background and runs the
 * ExecStopPost when it ends, as systemd does; a "kill" of the guard is what "systemctl stop" does.
 * The bash part is skipped where there is no Git bash (usually there on Windows).
 */
public class ClusterScriptTest {
    private final ClusterScript real = new ClusterScript();

    // ---------------------------------------------------------------- the strings

    @Test public void the_constants_are_what_custom_profiles_uses() {
        assertEquals("198.18.44.2", ClusterScript.HOST);
        assertEquals(22, ClusterScript.PORT);
        assertEquals("root", ClusterScript.USER);
        assertEquals("", ClusterScript.PASSWORD);
        assertEquals("plughw:0,11", ClusterScript.DEVICE);
        assertEquals("app_1.8.service", ClusterScript.AVAS);
    }

    @Test public void nothing_outside_its_own_folder_and_unit_is_touched() {
        ClusterScript.Options o = new ClusterScript.Options();
        String all = real.probe() + real.start(o) + real.stream(o) + real.alive() + real.stop();
        for (String never : new String[] { "/fastdata", "gcp-", "/usr/avas", "mount", "init.sh", "apply.sh", "rm -rf", "tuning_5w", "amixer -c 0 sset", "cset" }) {
            assertFalse("must never contain " + never, all.contains(never));
        }
        // every rm is of a file in /run/carkit-ls
        for (String line : all.split("\n")) {
            int at = line.indexOf("rm -f ");
            if (at < 0) continue;
            for (String f : line.substring(at + 6).split("[;\\n]")[0].trim().split(" ")) assertTrue(line, f.startsWith("$D/"));
        }
        assertTrue(real.start(o).contains("D=/run/carkit-ls\n"));
    }

    @Test public void systemd_sees_no_dollar_and_no_percent() {
        // systemd expands $VAR, ${VAR} and %x in ExecStart and ExecStopPost: the command line given to systemd-run must
        // carry none once the cluster's shell has put in $D (the only variable used on that line)
        String start = real.start(new ClusterScript.Options());
        int lines = 0;
        for (String line : start.split("\n")) {
            if (!line.trim().startsWith("if ! systemd-run") && !line.trim().startsWith("systemd-run")) continue;
            lines++;
            String expanded = line.replace("$D", ClusterScript.DIR).replace(">" + ClusterScript.DIR + "/run.out 2>&1", "").replace("; then", "");
            String args = expanded.substring(expanded.indexOf("systemd-run"));
            assertFalse(args, args.contains("$"));
            assertFalse(args, args.contains("%"));
            assertTrue(args, args.contains("--unit=carkit-loudspeaker"));
            assertTrue(args, args.contains("-p ExecStopPost=\"/bin/sh /run/carkit-ls/restore.sh\""));
            assertTrue(args, args.contains("/bin/sh /run/carkit-ls/guard.sh 125 5"));
        }
        assertEquals(2, lines);     // with RuntimeMaxSec, and once more without it
        assertTrue(start.contains("-p RuntimeMaxSec=140 "));
    }

    @Test public void the_stream_plays_like_the_custom_profiles_preview() {
        ClusterScript.Options o = new ClusterScript.Options();
        String s = real.stream(o);
        assertTrue(s, s.contains("exec aplay -q -D plughw:0,11 -t raw -f S16_LE -r 48000 -c 2 --period-size=512 --buffer-size=4800\n"));
        assertTrue(s.contains("echo $$ > $D/pid\n"));
        o.rate = 44100; o.bufferMs = 1000;
        assertTrue(real.stream(o).contains("-r 44100 -c 2 --period-size=512 --buffer-size=22050"));     // 500 ms at most
        o.bufferMs = 10;
        assertTrue(real.stream(o).contains("--buffer-size=1764"));                                      // 40 ms at least
    }

    @Test public void pause_or_leave_avas() {
        ClusterScript.Options o = new ClusterScript.Options();
        assertTrue(real.start(o).contains("if ! systemctl stop app_1.8.service; then"));
        assertTrue(real.start(o).contains("touch $D/restore-avas; MADE=1"));
        o.stopAvas = false;
        assertFalse(real.start(o).contains("systemctl stop app_1.8.service"));
        assertFalse(real.start(o).contains("touch $D/restore-avas"));
        o.maxSec = 5000; o.staleSec = 0;
        assertTrue(real.start(o).contains("guard.sh 605 2"));
    }

    @Test public void answers_are_read() {
        Map<String, String> p = ClusterScript.pairs("avasBefore=active\nguard=active\nnote=x y=z\nstarted\nsystemd-run: Running as unit\n");
        assertEquals("active", p.get("avasBefore"));
        assertEquals("x y=z", p.get("note"));
        assertEquals("started\nsystemd-run: Running as unit", p.get("lines"));
        Map<String, String> probe = ClusterScript.pairs("aplay=/usr/bin/aplay\nsystemd-run=/usr/bin/systemd-run\nsystemctl=/bin/systemctl\nstat=1\ndate=2\nrun=writable\n"
                + "avas=active\namixer=\nalsa: card 0: x [x], device 11: avas []\npcm11: owner_pid   : 812\n");
        assertEquals("", ClusterScript.probeMissing(probe));
        String sum = ClusterScript.probeSummary(probe);
        assertTrue(sum, sum.contains("ALSA device 11 listed (in use now)") && sum.contains("AVAS active") && sum.contains("mixer none"));
        assertEquals("aplay, stat, a writable /run", ClusterScript.probeMissing(ClusterScript.pairs("systemd-run=/x\nsystemctl=/y\ndate=1\nrun=no\n")));
    }

    // ---------------------------------------------------------------- run in bash, under stand-ins

    static final String BASH = "C:\\Program Files\\Git\\bin\\bash.exe";

    static final String SYSTEMCTL = "#!/bin/bash\n"
            + "S=\"$CARKIT_SIM\"\n"
            + "echo \"systemctl $*\" >> \"$S/calls\"\n"
            + "q=0; args=()\n"
            + "for a in \"$@\"; do case \"$a\" in --quiet) q=1;; --no-block) ;; *) args+=(\"$a\");; esac; done\n"
            + "verb=\"${args[0]}\"; unit=\"${args[1]}\"\n"
            + "f() { case \"$1\" in app_1.8.service) echo \"$S/avas.active\";; carkit-loudspeaker.service) echo \"$S/unit.active\";; *) echo \"$S/other.active\";; esac; }\n"
            + "case \"$verb\" in\n"
            + "  is-active) if [ -f \"$(f \"$unit\")\" ]; then [ $q = 1 ] || echo active; exit 0; else [ $q = 1 ] || echo inactive; exit 3; fi;;\n"
            + "  is-enabled) echo enabled;;\n"
            + "  --version) echo 'systemd 999 (stand-in)';;\n"
            + "  start) [ -f \"$S/avas-start-fails\" ] && exit 1; touch \"$(f \"$unit\")\"; echo \"start $unit\" >> \"$S/events\";;\n"
            + "  stop)\n"
            + "    if [ \"$unit\" = carkit-loudspeaker.service ]; then\n"
            + "      if [ -f \"$S/unit.active\" ]; then\n"
            + "        kill \"$(cat \"$S/unit.pid\")\" 2>/dev/null\n"
            + "        i=0; while [ -f \"$S/unit.active\" ] && [ $i -lt 150 ]; do sleep 0.1; i=$((i+1)); done\n"
            + "      fi\n"
            + "    else [ -f \"$S/avas-stop-fails\" ] && exit 1; rm -f \"$(f \"$unit\")\"; echo \"stop $unit\" >> \"$S/events\"; fi;;\n"
            + "esac\n"
            + "exit 0\n";

    static final String SYSTEMD_RUN = "#!/bin/bash\n"
            + "S=\"$CARKIT_SIM\"\n"
            + "printf '%s\\n' \"$@\" > \"$S/systemd-run.args\"\n"
            + "unit=''; post=''; rmax=''\n"
            + "while [ $# -gt 0 ]; do\n"
            + "  case \"$1\" in\n"
            + "    --collect) shift;;\n"
            + "    --unit=*) unit=\"${1#--unit=}\"; shift;;\n"
            + "    -p) case \"$2\" in ExecStopPost=*) post=\"${2#ExecStopPost=}\";; RuntimeMaxSec=*) rmax=\"${2#RuntimeMaxSec=}\";; esac; shift 2;;\n"
            + "    *) break;;\n"
            + "  esac\n"
            + "done\n"
            + "if [ -n \"$rmax\" ] && [ -f \"$S/no-runtimemax\" ]; then echo \"Unknown assignment: RuntimeMaxSec=$rmax\" >&2; exit 1; fi\n"
            + "if [ -f \"$S/run-fails\" ]; then echo 'Failed to start transient service unit: stand-in failure' >&2; exit 1; fi\n"
            + "rm -f \"$S/unit.pid\"\n"
            + "touch \"$S/unit.active\"\n"
            + "echo \"$post\" > \"$S/stoppost\"\n"
            + "( \"$@\" > \"$S/guard.out\" 2>&1 & gp=$!; echo $gp > \"$S/unit.pid\"\n"
            + "  if [ -n \"$rmax\" ]; then ( sleep \"$rmax\"; kill $gp 2>/dev/null ) & fi\n"
            + "  wait $gp; $post >> \"$S/restore.out\" 2>&1; rm -f \"$S/unit.active\" ) > /dev/null 2>&1 < /dev/null &\n"
            + "i=0; while [ ! -f \"$S/unit.pid\" ] && [ $i -lt 50 ]; do sleep 0.1; i=$((i+1)); done\n"
            + "echo \"Running as unit: $unit.service\" >&2\n"
            + "exit 0\n";

    static final String APLAY = "#!/bin/bash\n"
            + "S=\"$CARKIT_SIM\"\n"
            + "echo \"$*\" > \"$S/aplay.args\"\n"
            + "if [ -f \"$S/aplay-busy\" ]; then echo 'aplay: main:831: audio open error: Device or resource busy' >&2; exit 1; fi\n"
            + "cat > \"$S/aplay.bytes\"\n"
            + "echo 'aplay: input ended' >> \"$S/events\"\n";

    /** One pretend cluster in a folder of its own. */
    static final class Sim {
        final File root, sim, stubs, run;
        final ClusterScript script;
        Sim() throws IOException {
            root = Files.createTempDirectory("carkit-ls-sim").toFile();
            sim = new File(root, "sim"); stubs = new File(root, "stubs"); run = new File(root, "run");
            assertTrue(sim.mkdirs() && stubs.mkdirs());
            write(new File(stubs, "systemctl"), SYSTEMCTL);
            write(new File(stubs, "systemd-run"), SYSTEMD_RUN);
            write(new File(stubs, "aplay"), APLAY);
            script = new ClusterScript(posix(run));
            avas(true);
        }
        void avas(boolean on) throws IOException { File f = new File(sim, "avas.active"); if (on) write(f, ""); else f.delete(); }
        boolean avasActive() { return new File(sim, "avas.active").exists(); }
        boolean unitActive() { return new File(sim, "unit.active").exists(); }
        boolean marker() { return new File(run, "restore-avas").exists(); }
        void flag(String name) throws IOException { write(new File(sim, name), ""); }
        String read(String name) { try { return new String(Files.readAllBytes(new File(sim, name).toPath()), StandardCharsets.UTF_8); } catch (IOException e) { return ""; } }

        private int n;

        /**
         * The command as the cluster's sshd runs it (its shell with the command), here from a file: Windows' argument
         * quoting would mangle a many-line "-c" text. The stand-ins come first on the PATH.
         */
        ProcessBuilder bash(String command) throws IOException {
            File f = new File(root, "cmd-" + (++n) + ".sh");
            write(f, "export PATH=\"" + posix(stubs) + ":$PATH\"\n" + command);
            ProcessBuilder pb = new ProcessBuilder(BASH, posix(f));
            pb.environment().put("CARKIT_SIM", posix(sim));
            return pb;
        }

        /** Runs a command to its end; "exit N" on the last line. */
        String run(String command) throws Exception {
            Process p = bash(command).redirectErrorStream(true).start();
            p.getOutputStream().close();
            String out = readAll(p.getInputStream());
            return out + "exit " + p.waitFor();
        }

        /** Waits for a condition, up to ms. */
        boolean waitFor(java.util.function.BooleanSupplier c, long ms) throws InterruptedException {
            long end = System.currentTimeMillis() + ms;
            while (System.currentTimeMillis() < end) { if (c.getAsBoolean()) return true; Thread.sleep(100); }
            return c.getAsBoolean();
        }

        /** The head unit's heartbeat, as alive() touches it. */
        void beat() throws IOException { write(new File(run, "alive"), "1"); }

        /** Waits for a condition while the heartbeat goes on (as during a talk), so a slow computer doesn't look like a silent head unit. */
        boolean waitForBeating(java.util.function.BooleanSupplier c, long ms) throws Exception {
            long end = System.currentTimeMillis() + ms;
            while (System.currentTimeMillis() < end) { if (c.getAsBoolean()) return true; if (unitActive()) beat(); Thread.sleep(100); }
            return c.getAsBoolean();
        }
    }

    static String posix(File f) {
        String p = f.getAbsolutePath().replace('\\', '/');
        if (p.length() > 1 && p.charAt(1) == ':') p = "/" + Character.toLowerCase(p.charAt(0)) + p.substring(2);
        return p;
    }

    static void write(File f, String s) throws IOException { Files.write(f.toPath(), s.getBytes(StandardCharsets.UTF_8)); }

    static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
        return new String(b.toByteArray(), StandardCharsets.UTF_8);
    }

    static boolean haveBash() { return new File(BASH).isFile(); }

    /** A talk's stream: aplay (the stand-in) fed from this process's input. */
    static final class Stream {
        final Process p;
        final OutputStream in;
        Stream(Sim s, ClusterScript.Options o) throws IOException {
            p = s.bash(s.script.stream(o)).redirectErrorStream(true).start();
            in = p.getOutputStream();
        }
        void send(int bytes) throws IOException { in.write(new byte[bytes]); in.flush(); }
        void end() throws IOException { in.close(); }
    }

    private static ClusterScript.Options quick() {
        ClusterScript.Options o = new ClusterScript.Options();
        o.staleSec = 2;
        o.maxSec = 60;
        return o;
    }

    @Test public void bash_a_talk_from_start_to_stop_pauses_and_gives_back_avas() throws Exception {
        assumeTrue(haveBash());
        Sim s = new Sim();
        ClusterScript.Options o = quick();
        // Not about the stale time (the next test is): on Windows each command under Git's bash takes 1 to 3 s, so with
        // 2 s the guard ended the talk between two heartbeats ("inactive, exit 3"; the known failure up to 0.8.6).
        o.staleSec = 15;
        String out = s.run(s.script.start(o));
        assertTrue(out, out.contains("avasBefore=active") && out.contains("guard=active") && out.contains("avasNow=inactive") && out.trim().endsWith("started\nexit 0"));
        assertTrue(s.unitActive());
        assertFalse(s.avasActive());
        assertTrue(s.marker());
        assertTrue(new File(s.run, "guard.sh").isFile() && new File(s.run, "restore.sh").isFile());
        String args = s.read("systemd-run.args");
        assertFalse(args, args.contains("$") || args.contains("%"));
        assertTrue(args, args.contains("ExecStopPost=/bin/sh " + posix(s.run) + "/restore.sh") && args.contains("RuntimeMaxSec=80"));
        Stream st = new Stream(s, o);
        for (int i = 0; i < 6; i++) {
            st.send(19200);
            String a = s.run(s.script.alive());
            assertTrue(a, a.startsWith("active\n") && a.endsWith("exit 0"));
            Thread.sleep(500);
        }
        assertTrue(s.waitFor(() -> new File(s.run, "pid").isFile(), 20_000));
        assertTrue(s.unitActive());
        String stop = s.run(s.script.stop());
        assertTrue(stop, stop.contains("owed=1") && stop.contains("avasAfter=active") && stop.contains("unit=inactive") && stop.endsWith("exit 0"));
        assertTrue(s.avasActive());
        assertFalse(s.marker());
        assertFalse(s.unitActive());
        assertTrue(s.read("restore.out"), s.read("restore.out").contains("app_1.8.service started again"));
        assertTrue(s.read("aplay.args").contains("-D plughw:0,11 -t raw -f S16_LE -r 48000 -c 2"));
        st.end();
    }

    @Test public void bash_the_head_unit_goes_silent_and_the_guard_gives_avas_back_by_itself() throws Exception {
        assumeTrue(haveBash());
        Sim s = new Sim();
        ClusterScript.Options o = quick();
        o.staleSec = 10;
        assertTrue(s.run(s.script.start(o)).endsWith("started\nexit 0"));
        Stream st = new Stream(s, o);
        st.send(4096);
        assertTrue("the stream plays", s.waitForBeating(() -> new File(s.run, "pid").isFile(), 60_000));
        assertFalse(s.avasActive());
        s.beat();
        long t0 = System.currentTimeMillis();
        // no heartbeat, no stop: Carkit, the head unit or the network is gone (the stream's input stays open)
        assertTrue("AVAS back by itself", s.waitFor(s::avasActive, 90_000));
        long took = System.currentTimeMillis() - t0;
        assertTrue("after the stale time, not before: " + took, took >= 9000);
        assertTrue(s.waitFor(() -> !s.unitActive(), 20_000));
        assertTrue(s.read("guard.out"), s.read("guard.out").contains("no heartbeat from the head unit"));
        assertFalse(s.marker());
        assertTrue("the stream was ended by restore.sh", s.waitFor(() -> !new File(s.run, "pid").exists(), 20_000));
        st.end();
    }

    @Test public void bash_the_stream_ending_ends_the_guard() throws Exception {
        assumeTrue(haveBash());
        Sim s = new Sim();
        ClusterScript.Options o = quick();
        o.staleSec = 30;
        assertTrue(s.run(s.script.start(o)).endsWith("started\nexit 0"));
        Stream st = new Stream(s, o);
        st.send(4096);
        assertTrue(s.waitForBeating(() -> new File(s.run, "pid").isFile(), 60_000));
        st.end();    // the connection closed: aplay reads the end of its input
        assertTrue(s.waitForBeating(s::avasActive, 60_000));
        assertTrue(s.read("guard.out"), s.read("guard.out").contains("the stream ended"));
    }

    @Test public void bash_the_most_time_ends_the_guard() throws Exception {
        assumeTrue(haveBash());
        Sim s = new Sim();
        ClusterScript.Options o = quick();
        o.maxSec = 10;      // the least: the guard ends at 10 + 5 s (Carkit itself at 10)
        o.staleSec = 30;
        assertTrue(s.run(s.script.start(o)).endsWith("started\nexit 0"));
        Stream st = new Stream(s, o);
        st.send(4096);
        long t0 = System.currentTimeMillis();
        assertTrue(s.waitForBeating(s::avasActive, 90_000));
        long took = System.currentTimeMillis() - t0;
        assertTrue("took " + took, took >= 13000);
        assertTrue(s.read("guard.out"), s.read("guard.out").contains("15 s reached"));
        st.end();
    }

    @Test public void bash_avas_that_was_off_stays_off() throws Exception {
        assumeTrue(haveBash());
        Sim s = new Sim();
        s.avas(false);      // switched off by someone else (Custom Profiles can stop AVAS)
        ClusterScript.Options o = quick();
        String out = s.run(s.script.start(o));
        assertTrue(out, out.contains("avasBefore=inactive") && out.endsWith("started\nexit 0"));
        assertFalse(s.marker());
        String stop = s.run(s.script.stop());
        assertTrue(stop, stop.contains("owed=0") && stop.contains("avasAfter=inactive"));
        assertFalse(s.avasActive());
        assertTrue(s.read("restore.out").contains("left as it is"));
    }

    @Test public void bash_leave_avas_running_never_stops_it() throws Exception {
        assumeTrue(haveBash());
        Sim s = new Sim();
        ClusterScript.Options o = quick();
        o.stopAvas = false;
        String out = s.run(s.script.start(o));
        assertTrue(out, out.contains("avasNow=active") && out.endsWith("started\nexit 0"));
        assertTrue(s.avasActive());
        assertFalse(s.marker());
        assertTrue(s.run(s.script.stop()).contains("avasAfter=active"));
        assertFalse(s.read("events").contains("stop app_1.8.service"));
    }

    @Test public void bash_an_old_systemd_without_runtimemaxsec() throws Exception {
        assumeTrue(haveBash());
        Sim s = new Sim();
        s.flag("no-runtimemax");
        ClusterScript.Options o = quick();
        String out = s.run(s.script.start(o));
        assertTrue(out, out.contains("note=systemd-run does not know RuntimeMaxSec") && out.endsWith("started\nexit 0"));
        assertFalse(s.read("systemd-run.args").contains("RuntimeMaxSec"));
        assertTrue(s.run(s.script.stop()).contains("avasAfter=active"));
    }

    @Test public void bash_a_guard_that_cannot_start_leaves_avas_alone() throws Exception {
        assumeTrue(haveBash());
        Sim s = new Sim();
        s.flag("run-fails");
        String out = s.run(s.script.start(quick()));
        assertTrue(out, out.contains("guard=failed") && out.contains("stand-in failure") && out.endsWith("exit 11"));
        assertTrue("AVAS never paused", s.avasActive());
        assertFalse("no marker left", s.marker());
        assertFalse(s.read("events").contains("stop app_1.8.service"));
    }

    @Test public void bash_avas_that_cannot_be_paused_ends_the_guard() throws Exception {
        assumeTrue(haveBash());
        Sim s = new Sim();
        s.flag("avas-stop-fails");
        String out = s.run(s.script.start(quick()));
        assertTrue(out, out.contains("avasStop=failed") && out.endsWith("exit 12"));
        assertTrue(s.waitFor(() -> !s.unitActive(), 20_000));
        assertTrue(s.avasActive());
        assertFalse(s.marker());
    }

    @Test public void bash_aplay_failing_ends_the_guard_and_gives_avas_back() throws Exception {
        assumeTrue(haveBash());
        Sim s = new Sim();
        s.flag("aplay-busy");
        ClusterScript.Options o = quick();
        o.staleSec = 30;
        assertTrue(s.run(s.script.start(o)).endsWith("started\nexit 0"));
        String stream = s.run(s.script.stream(o));
        assertTrue(stream, stream.contains("Device or resource busy") && stream.endsWith("exit 1"));
        assertTrue(s.waitForBeating(s::avasActive, 60_000));
        assertTrue(s.read("guard.out"), s.read("guard.out").contains("the stream ended"));
    }

    @Test public void bash_no_stream_at_all_ends_the_guard_after_15_s() throws Exception {
        assumeTrue(haveBash());
        Sim s = new Sim();
        ClusterScript.Options o = quick();
        o.maxSec = 300;
        o.staleSec = 30;
        assertTrue(s.run(s.script.start(o)).endsWith("started\nexit 0"));
        // 16 rounds of the guard's loop; each starts sleep, date and stat, 2 to 3 s a round under Git's bash on a busy computer
        assertTrue(s.waitForBeating(s::avasActive, 180_000));
        assertTrue(s.read("guard.out"), s.read("guard.out").contains("no stream after 15 s"));
    }

    @Test public void bash_a_stream_without_the_guard_does_not_play() throws Exception {
        assumeTrue(haveBash());
        Sim s = new Sim();
        String out = s.run(s.script.stream(quick()));
        assertTrue(out, out.contains("the guard is not running") && out.endsWith("exit 20"));
        assertFalse(new File(s.sim, "aplay.args").exists());
    }

    @Test public void bash_stop_after_a_lost_guard_still_gives_avas_back() throws Exception {
        assumeTrue(haveBash());
        Sim s = new Sim();
        // left over: the marker says AVAS is owed, but the guard unit is gone and its ExecStopPost never ran
        assertTrue(s.run.mkdirs());
        write(new File(s.run, "restore.sh"), s.script.restore());
        write(new File(s.run, "restore-avas"), "");
        s.avas(false);
        assertFalse(s.unitActive());
        String stop = s.run(s.script.stop());
        assertTrue(stop, stop.contains("owed=1") && stop.contains("avasAfter=active"));
        assertFalse(s.marker());
    }

    @Test public void bash_a_new_start_ends_a_guard_left_from_before() throws Exception {
        assumeTrue(haveBash());
        Sim s = new Sim();
        ClusterScript.Options o = quick();
        o.staleSec = 30;
        assertTrue(s.run(s.script.start(o)).endsWith("started\nexit 0"));
        String first = s.read("unit.pid").trim();
        assertTrue(s.run(s.script.start(o)).endsWith("started\nexit 0"));
        assertFalse(first.equals(s.read("unit.pid").trim()));
        assertTrue(s.marker());
        assertTrue(s.run(s.script.stop()).contains("avasAfter=active"));
        assertTrue(s.avasActive());
    }

    @Test public void bash_the_probe_changes_nothing() throws Exception {
        assumeTrue(haveBash());
        Sim s = new Sim();
        String out = s.run(real.probe());
        assertTrue(out, out.contains("systemd-run=") && out.contains("avas=active") && out.endsWith("exit 0"));
        assertTrue(s.avasActive());
        assertFalse(s.unitActive());
        assertFalse(s.read("calls").contains(" stop ") || s.read("calls").contains(" start "));
    }
}
