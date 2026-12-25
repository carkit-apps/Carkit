package dev.ex5.carkit.aaunlock;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.nio.file.Files;

import dev.ex5.carkit.aaunlock.AaUnlockRules.Action;
import dev.ex5.carkit.aaunlock.AaUnlockRules.Decision;

/**
 * 0.6.6, "Android Auto: passenger can type while driving": the rules (when to mount, when to restart the receiver,
 * forced at a head-unit start and when confirmed on the screen, at most one forced restart in 10 min otherwise,
 * re-applying by itself, trying again for ever) and the module's small readers (the script, mountinfo, /proc/net/tcp,
 * the script's answers, which code the receiver runs).
 */
public class AaUnlockRulesTest {
    long now = 1_800_000_000_000L;
    final AaUnlockRules r = new AaUnlockRules();

    static AaUnlockRules.Result result(boolean ok, boolean restarted, boolean forced, boolean refused, boolean original, boolean mountedAfter) {
        AaUnlockRules.Result x = new AaUnlockRules.Result();
        x.ok = ok; x.restarted = restarted; x.forced = forced; x.refusedSession = refused; x.runsOriginal = original; x.mountedAfter = mountedAfter;
        x.error = ok || refused ? "" : "adbd: refused";
        return x;
    }
    /** APPLY found the original running and restarted the receiver: now patched. */
    void appliedAndRestarted(boolean forced) { r.onResult(Action.APPLY, result(true, true, forced, false, false, true), now); }

    Decision look(boolean on, boolean mounted, Boolean session) {
        AaUnlockRules.Facts f = new AaUnlockRules.Facts();
        f.on = on; f.mounted = mounted; f.aaSession = session;
        return r.decide(f, now);
    }

    @Test public void off_doesNothing() {
        Decision d = look(false, false, false);
        assertEquals(Action.NONE, d.action);
        assertEquals(AaUnlockRules.OFF, r.state());
        assertEquals(0, d.lookAgainMs);
    }

    @Test public void headUnitStart_noSession_appliesAndRestarts_thenActive() {
        Decision d = look(true, false, false);
        assertEquals(Action.APPLY, d.action);
        assertTrue(d.restart);
        appliedAndRestarted(d.force);
        assertTrue(r.loaded());
        d = look(true, true, false);
        assertEquals(Action.NONE, d.action);
        assertEquals(AaUnlockRules.ACTIVE, r.state());
        // a session coming later changes nothing
        assertEquals(Action.NONE, look(true, true, true).action);
        assertEquals(AaUnlockRules.ACTIVE, r.state());
    }

    @Test public void headUnitStart_sessionAlreadyRuns_restartsAnyway() {
        Decision d = look(true, false, true);
        assertEquals(Action.APPLY, d.action);
        assertTrue("the first drive must not stay unpatched", d.restart);
        assertTrue("also during the session", d.force);
        appliedAndRestarted(true);
        assertTrue(r.loaded());
        assertEquals(now, r.lastForcedAt());
        assertEquals(Action.NONE, look(true, true, true).action);
        assertEquals(AaUnlockRules.ACTIVE, r.state());
    }

    @Test public void receiverAlreadyPatched_noRestart() {
        Decision d = look(true, false, true);
        assertEquals(Action.APPLY, d.action);
        // the script: mounted, and the receiver already runs the copy (e.g. the mount came back while it kept it mapped)
        r.onResult(Action.APPLY, result(true, false, false, false, false, true), now);
        assertTrue(r.loaded());
        assertEquals("no forced restart happened", 0, r.lastForcedAt());
        assertEquals(Action.NONE, look(true, true, true).action);
        assertEquals(AaUnlockRules.ACTIVE, r.state());
    }

    @Test public void mountGone_appliesAgainByItself() {
        look(true, false, false);
        appliedAndRestarted(true);
        now += 60_000;
        Decision d = look(true, false, true);         // the mount is gone, during a session
        assertEquals(Action.APPLY, d.action);
        assertFalse(r.loaded());
        assertFalse("a forced restart only a minute ago: not again during the session", d.force);
        assertFalse(d.restart);
        // the running receiver still has the copy mapped: patched, nothing more to do
        r.onResult(Action.APPLY, result(true, false, false, false, false, true), now);
        assertTrue(r.loaded());
        assertEquals(Action.NONE, look(true, true, true).action);
        assertEquals(AaUnlockRules.ACTIVE, r.state());
    }

    @Test public void foundRunningTheOriginal_restartsByItself_atMostOnceIn10MinDuringSessions() {
        look(true, false, false);
        appliedAndRestarted(true);                     // forced at the head unit's start
        long forced = now;
        now += 60_000;
        Decision d = look(true, false, true);         // the mount is gone, a session runs
        assertEquals(Action.APPLY, d.action);
        assertFalse(d.restart);
        // the receiver had restarted meanwhile: it runs the original now; it may not be restarted yet
        r.onResult(Action.APPLY, result(true, false, false, false, true, true), now);
        assertFalse(r.loaded());
        d = look(true, true, true);
        assertEquals(Action.NONE, d.action);
        assertEquals(AaUnlockRules.WAITING_AA, r.state());
        assertTrue(d.lookAgainMs <= AaUnlockRules.POLL_MS);
        // 10 minutes after the last forced restart: forced again, also during the session
        now = forced + AaUnlockRules.FORCE_GAP_MS;
        d = look(true, true, true);
        assertEquals(Action.APPLY, d.action);
        assertTrue(d.restart);
        assertTrue(d.force);
        appliedAndRestarted(true);
        assertTrue(r.loaded());
        assertEquals(AaUnlockRules.ACTIVE, look(true, true, true).action == Action.NONE ? r.state() : "");
    }

    @Test public void foundRunningTheOriginal_noSession_restartsAtOnce() {
        look(true, false, false);
        appliedAndRestarted(true);
        now += 60_000;
        Decision d = look(true, false, false);
        assertEquals(Action.APPLY, d.action);
        assertTrue("no session: a restart is always allowed", d.restart);
        assertFalse(d.force);
    }

    @Test public void confirmedOnTheScreen_forcesAtOnce_evenRightAfterAForcedRestart() {
        look(true, false, false);
        appliedAndRestarted(true);
        // off, confirmed, during a session
        r.confirmed();
        Decision d = look(false, true, true);
        assertEquals(Action.REMOVE, d.action);
        assertTrue(d.restart);
        assertTrue(d.force);
        r.onResult(Action.REMOVE, result(true, true, true, false, false, false), now);
        assertFalse(r.loaded());
        assertFalse(r.unloadOwed());
        assertFalse(r.forceOwed());
        assertEquals(Action.NONE, look(false, false, true).action);
        assertEquals(AaUnlockRules.OFF, r.state());
        // on again a minute later, confirmed, still during a session
        now += 60_000;
        r.confirmed();
        d = look(true, false, true);
        assertEquals(Action.APPLY, d.action);
        assertTrue(d.restart);
        assertTrue(d.force);
        appliedAndRestarted(true);
        assertTrue(r.loaded());
        assertFalse(r.forceOwed());
    }

    @Test public void forcedRestartThatDidNotHelp_isNotRepeatedDuringSessions() {
        Decision d = look(true, false, true);
        assertTrue(d.force);
        // restarted by force, but the new process still runs the original code
        r.onResult(Action.APPLY, result(false, true, true, false, true, true), now);
        assertTrue(r.forcedFutile());
        assertEquals(1, r.failures());
        now += AaUnlockRules.FORCE_GAP_MS + AaUnlockRules.backoff(1);
        d = look(true, true, true);
        assertEquals("no more forced restarts during sessions", Action.NONE, d.action);
        assertEquals(AaUnlockRules.WAITING_AA, r.state());
        d = look(true, true, false);
        assertEquals("without a session it tries again", Action.APPLY, d.action);
        assertTrue(d.restart);
        assertFalse(d.force);
        appliedAndRestarted(false);
        assertFalse(r.forcedFutile());
        assertTrue(r.loaded());
    }

    @Test public void unknownSession_isTreatedAsNone_theScriptStillGuards() {
        look(true, false, false);
        appliedAndRestarted(true);
        now += 60_000;
        Decision d = look(true, true, null);
        assertEquals(Action.NONE, d.action);           // active
        // Carkit restarted in the same start of the head unit: one look; the receiver runs the original
        r.reset(true, false, now - 60_000);
        d = look(true, true, null);
        assertEquals(Action.APPLY, d.action);
        assertTrue(d.restart);
        assertFalse("a forced restart a minute ago", d.force);
        // the script saw a session (TCP 40203): the restart refused
        r.onResult(Action.APPLY, result(true, false, false, true, true, true), now);
        assertEquals(0, r.failures());
        assertFalse(r.loaded());
        long[] waits = AaUnlockRules.REFUSED_MS;
        for (int i = 0; i < 3; i++) {
            long w = waits[Math.min(i, waits.length - 1)];
            d = look(true, true, null);
            assertEquals(Action.NONE, d.action);
            assertEquals(AaUnlockRules.WAITING_AA, r.state());
            assertEquals(w, d.lookAgainMs);
            now += w;
            d = look(true, true, null);
            assertEquals("refusal " + (i + 1), Action.APPLY, d.action);
            r.onResult(Action.APPLY, result(true, false, false, true, true, true), now);
        }
        assertEquals(4, r.refusals());
        // 10 min after the last forced restart: forced, whatever the script sees
        now = Math.max(now, r.lastForcedAt() + AaUnlockRules.FORCE_GAP_MS);
        d = look(true, true, null);
        assertEquals(Action.APPLY, d.action);
        assertTrue(d.force);
        appliedAndRestarted(true);
        assertEquals(0, r.refusals());
        assertTrue(r.loaded());
    }

    @Test public void switchedOff_unconfirmed_duringSession_removesNow_restartsAfter() {
        look(true, false, false);
        appliedAndRestarted(true);
        Decision d = look(false, true, true);
        assertEquals(Action.REMOVE, d.action);
        assertFalse(d.restart);
        r.onResult(Action.REMOVE, result(true, false, false, false, false, false), now);
        assertTrue("the receiver still runs the patched code", r.unloadOwed());
        d = look(false, false, true);
        assertEquals(Action.NONE, d.action);
        assertEquals(AaUnlockRules.OFF_PENDING, r.state());
        d = look(false, false, false);
        assertEquals(Action.RESTART, d.action);
        r.onResult(Action.RESTART, result(true, true, false, false, false, false), now);
        assertFalse(r.unloadOwed());
        assertEquals(Action.NONE, look(false, false, false).action);
        assertEquals(AaUnlockRules.OFF, r.state());
    }

    @Test public void switchedOff_scriptSawASession_removesWithoutRestart_restartsLater() {
        look(true, false, false);
        appliedAndRestarted(true);
        look(false, true, null);
        r.onResult(Action.REMOVE, result(true, false, false, true, false, false), now);   // the restart refused
        assertTrue(r.unloadOwed());
        Decision d = look(false, false, null);
        assertEquals(Action.NONE, d.action);
        assertEquals(AaUnlockRules.OFF_PENDING, r.state());
        now += d.lookAgainMs;
        assertEquals(Action.RESTART, look(false, false, null).action);
    }

    @Test public void switchedOff_removedButRestartFailed_stillOwed() {
        look(true, false, false);
        appliedAndRestarted(true);
        look(false, true, false);
        r.onResult(Action.REMOVE, result(false, false, false, false, false, false), now);
        assertTrue(r.unloadOwed());
        now += AaUnlockRules.backoff(1);
        assertEquals(Action.RESTART, look(false, false, false).action);
    }

    @Test public void failures_backOff_andNeverGiveUp() {
        for (int i = 0; i < 30; i++) {
            Decision d = look(true, false, false);
            assertEquals("try " + (i + 1), Action.APPLY, d.action);
            r.onResult(Action.APPLY, result(false, false, false, false, false, false), now);
            assertEquals(i + 1, r.failures());
            long w = AaUnlockRules.BACKOFF_MS[Math.min(i, AaUnlockRules.BACKOFF_MS.length - 1)];
            assertEquals(w, AaUnlockRules.backoff(i + 1));
            d = look(true, false, false);
            assertEquals(Action.NONE, d.action);
            assertEquals(AaUnlockRules.RETRY, r.state());
            assertEquals(w, d.lookAgainMs);
            assertTrue("capped at 5 min", d.lookAgainMs <= 300_000);
            now += w;
        }
        assertEquals("adbd: refused", r.lastError());
        assertEquals(Action.APPLY, look(true, false, false).action);
        appliedAndRestarted(true);
        assertEquals(0, r.failures());
        assertEquals(AaUnlockRules.ACTIVE, look(true, true, false).action == Action.NONE ? r.state() : "");
    }

    @Test public void tryAgain_forgetsTheWait() {
        look(true, false, false);
        r.onResult(Action.APPLY, result(false, false, false, false, false, false), now);
        assertEquals(Action.NONE, look(true, false, false).action);
        r.forgive();
        assertEquals(Action.APPLY, look(true, false, false).action);
    }

    @Test public void newStartOfTheHeadUnit_appliesAgain_forced() {
        look(true, false, false);
        appliedAndRestarted(true);
        now += 60_000;
        r.reset(false, false, 0);     // a new boot id: the mount is gone, nothing remembered
        Decision d = look(true, false, true);
        assertEquals(Action.APPLY, d.action);
        assertTrue(d.force);
    }

    @Test public void carkitRestarted_sameBoot_looksOnce() {
        r.reset(true, false, now - 3_600_000L);
        Decision d = look(true, true, false);
        assertEquals("one look at what the receiver runs", Action.APPLY, d.action);
        r.onResult(Action.APPLY, result(true, false, false, false, false, true), now);
        assertEquals(Action.NONE, look(true, true, false).action);
        assertEquals(AaUnlockRules.ACTIVE, r.state());
        AaUnlockRules r2 = new AaUnlockRules();
        r2.reset(false, false, 0);
        AaUnlockRules.Facts f = new AaUnlockRules.Facts();
        f.on = true; f.mounted = true; f.aaSession = false;
        assertEquals("mounted but not known to be loaded: look and restart", Action.APPLY, r2.decide(f, now).action);
    }

    @Test public void busy_waits() {
        AaUnlockRules.Facts f = new AaUnlockRules.Facts();
        f.on = true; f.busy = true;
        assertEquals(Action.NONE, r.decide(f, now).action);
    }

    // ------------------------------------------------------------------ the module's readers

    static byte[] asset() throws Exception {
        File f = new File("src/main/assets/aa-unlock/aa-unlock.sh");
        if (!f.isFile()) f = new File("app/src/main/assets/aa-unlock/aa-unlock.sh");
        return Files.readAllBytes(f.toPath());
    }

    @Test public void theScriptInTheApp_isTheReceiversAndParses() throws Exception {
        AaUnlockModule.Script s = AaUnlockModule.parseScript(asset());
        assertEquals("", s.error);
        assertEquals("/system_ext/app/XCAndroidAuto/XCAndroidAuto.apk", s.target);
        assertEquals("com.ecarx.android.auto", s.pkg);
        assertEquals(40203, s.aaPort);
        assertTrue(s.variant, s.variant.startsWith("receiver"));
        assertEquals(64, s.sha256.length());
        String text = new String(asset(), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(text.contains("ORIG_SHA=9ed9deebdcd9d84bad2bbf7d583c07125bd4f671d96d137b00d8e6002d38bc47"));
        assertTrue(text.contains("PATCHED_SHA=7e329d6750aa99e95f615397833ee775146661609ae27aed4f1fc660404dd48a"));
        assertTrue("the phone is told P (aa-park)", s.variant.contains("gear P"));
        assertTrue("0.6.6/0.6.7's patch, if still mounted, is replaced",
                text.contains("2f279ba5756ad772eae7dcc3d0e802ec3d348248be03095b3b6bfec5aa016664") && text.contains("replaced-earlier-patch"));
        assertFalse("the once-a-second resend is off (not shipped)", s.variant.contains("resend"));
        assertTrue("the script says which code the receiver runs", text.contains("code_of()"));
        assertFalse("LF only (sh on the car)", text.contains("\r"));
    }

    @Test public void notAScript_isRefused() {
        assertFalse(AaUnlockModule.parseScript("hello".getBytes()).error.isEmpty());
        assertFalse(AaUnlockModule.parseScript("#!/system/bin/sh\nP=\"x\"\n".getBytes()).error.isEmpty());
    }

    @Test public void mountinfo_mountPoint() {
        String t = "/system_ext/app/XCAndroidAuto/XCAndroidAuto.apk";
        assertTrue(AaUnlockModule.mountPointIs("1234 25 253:5 /local/tmp/aa-unlock/XCAndroidAuto.apk " + t + " rw,relatime master:28 - ext4 /dev/block/dm-5 rw", t));
        assertFalse(AaUnlockModule.mountPointIs("25 1 253:0 / /system_ext ro,relatime shared:3 - ext4 /dev/block/dm-0 ro", t));
        assertFalse(AaUnlockModule.mountPointIs("1234 25 253:5 " + t + " /other rw - ext4 x rw", t));
    }

    @Test public void procNetTcp_established() {
        String est = "   3: 0F02000A:9D0B 1402000A:C350 01 00000000:00000000 00:00000000 00000000  1000        0 12345 1 0000000000000000 20 4 30 10 -1";
        String listen = "   0: 00000000:9D0B 00000000:0000 0A 00000000:00000000 00:00000000 00000000  1000        0 12340 1 0000000000000000 100 0 0 10 0";
        String other = "   4: 0F02000A:1234 1402000A:9D0B 01 00000000:00000000 00:00000000 00000000  1000        0 12346 1 0000000000000000 20 4 30 10 -1";
        String v6 = "   1: 0000000000000000FFFF00000F02000A:9D0B 0000000000000000FFFF00001402000A:D431 01 00000000:00000000 00:00000000 00000000  1000 0 1 1";
        assertTrue(AaUnlockModule.tcpLineEstablished(est, 40203));
        assertFalse(AaUnlockModule.tcpLineEstablished(listen, 40203));
        assertFalse("the receiver's port is the local one", AaUnlockModule.tcpLineEstablished(other, 40203));
        assertTrue(AaUnlockModule.tcpLineEstablished(v6, 40203));
        assertFalse(AaUnlockModule.tcpLineEstablished("  sl  local_address rem_address   st tx_queue rx_queue", 40203));
    }

    @Test public void scriptAnswers() {
        String ok = "aa-unlock: applied /x label u:object_r:system_file:s0\naa-unlock: done apply ok\n";
        String bad = "aa-unlock: error receiver-changed sha256 abc (made for def): not applied\naa-unlock: done apply failed\n";
        assertTrue(AaUnlockModule.endedOk(ok, "apply"));
        assertFalse(AaUnlockModule.endedOk(ok, "remove"));
        assertFalse(AaUnlockModule.endedOk(bad, "apply"));
        assertEquals("receiver-changed sha256 abc (made for def): not applied", AaUnlockModule.lastError(bad));
        assertEquals("no answer", AaUnlockModule.lastError(""));
        assertEquals("su: not found", AaUnlockModule.lastError("su: not found\n"));
        assertEquals("applied /x label u:object_r:system_file:s0\ndone apply ok\n", AaUnlockModule.lines("junk\n" + ok));
    }

    @Test public void whichCodeTheReceiverRuns() {
        assertEquals("patched", AaUnlockModule.codeOf("aa-unlock: mounted yes\naa-unlock: process 123 code patched\naa-unlock: done status ok\n"));
        assertEquals("original", AaUnlockModule.codeOf("aa-unlock: process 123 code patched\naa-unlock: process 456 code original\n"));
        assertEquals("none", AaUnlockModule.codeOf("aa-unlock: process 123 code none\n"));
        assertEquals("patched", AaUnlockModule.codeOf("aa-unlock: process 1 code none\naa-unlock: process 2 code patched\n"));
        assertEquals("not-running", AaUnlockModule.codeOf("aa-unlock: not-running\naa-unlock: done status ok\n"));
        assertEquals("not-running", AaUnlockModule.codeOf("aa-unlock: not-running (it loads what is mounted when it starts)\n"));
        assertEquals("", AaUnlockModule.codeOf("aa-unlock: done status ok\n"));
    }
}
