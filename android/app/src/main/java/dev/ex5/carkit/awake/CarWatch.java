package dev.ex5.carkit.awake;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 0.8.6: what "Keep the car awake at home" must know before it switches the car off with the car's own power-off: is
 * the car locked, and has a door been opened. No Android in it (AwakeModule feeds it), so it is tested on the desk
 * (CarWatchTest).
 *
 * The lock: the vehicle MCU's log (MCU_LOG 0x2110801F) writes a line at every change of a power input, with the central
 * lock state LockSts (the CAN signal LockgCenStsLockSt: 1 unlocked, 3 locked; 2 is the boot alone unlocked, 0 not
 * known), e.g. on the car:
 *
 *   01-09 00:56:14 1612782:PWR:DBG:[InputMsgChange_0]UM=2,CM=0,HvBatt=0,Disp=910,DrvrPf=0,Door=2,Chrg=1,...,LockSts=3,LockTrig=9,...
 *
 * Each value of MCU_LOG is a window of recent lines (lines repeat, can come out of order): the newest line by its own
 * time stamp, then the MCU's tick, wins. The MCU's tick starts again when the MCU restarts (65571488 at
 * 14:07, 63924 at 19:26), so the time stamp comes first. Locked means LockSts 3 and nothing else. When the link to the
 * vehicle service goes, the lock is "not known" again until the next such line (a change missed meanwhile must not
 * leave a stale "locked").
 *
 * The doors: CAR_STATE (0x214174A3, index 0 to 5: the four doors, the bonnet, the boot; 1 open, 2 closed, 0 not known)
 * and the boot's TRUNK_STATUS (0x214073BC: 1 closed, 2 to 9 open or moving, 0 not known). All six 2 (and the boot not
 * open) = closed; any 1 (or the boot open) = open, remembered with the time it was seen. watchedFrom is when the doors
 * were first read in this connection: a door opened before that is not known, so a request made before it is not
 * covered.
 */
public final class CarWatch {
    public static final int YES = AwakeRules.YES, NO = AwakeRules.NO, UNKNOWN = AwakeRules.UNKNOWN;
    public static final int LOCK_UNKNOWN = Integer.MIN_VALUE;
    /** LockSts (LockgCenStsLockSt) 3 = locked; 1 unlocked, 2 the boot alone unlocked. */
    public static final int LOCKED = 3;

    private static final Pattern PWR = Pattern.compile("\\[InputMsgChange_0\\]");
    private static final Pattern LOCK_STS = Pattern.compile("LockSts=(-?\\d+)");
    private static final Pattern STAMP = Pattern.compile("(\\d{2})-(\\d{2}) (\\d{2}):(\\d{2}):(\\d{2}) (\\d+):");
    private static final int SEEN_MAX = 400;

    private final Map<String, Boolean> seen = new LinkedHashMap<String, Boolean>(64, 0.75f, false) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Boolean> e) { return size() > SEEN_MAX; }
    };
    private int lockSts = LOCK_UNKNOWN;
    private long lockKey = Long.MIN_VALUE, lockTick = -1;
    private String lockLine = "";

    private int carState = UNKNOWN, trunk = UNKNOWN;
    private long doorOpenedAt;
    private long watchedFrom;
    private String openWhat = "";

    // ------------------------------------------------------------------ the lock

    /** One value of MCU_LOG. True when the lock state changed. */
    public boolean feedMcu(String text) {
        if (text == null || text.isEmpty()) return false;
        int was = lockSts;
        for (String raw : text.split("[\\r\\n]+")) {
            String line = raw.trim();
            if (line.isEmpty() || !PWR.matcher(line).find()) continue;
            Matcher m = LOCK_STS.matcher(line);
            if (!m.find()) continue;
            if (seen.containsKey(line)) continue;
            seen.put(line, Boolean.TRUE);
            int sts;
            try { sts = Integer.parseInt(m.group(1)); } catch (NumberFormatException e) { continue; }
            long key = Long.MIN_VALUE + 1, tick = -1;
            Matcher t = STAMP.matcher(line);
            if (t.find()) {
                key = ((Long.parseLong(t.group(1)) * 31 + Long.parseLong(t.group(2))) * 24 + Long.parseLong(t.group(3))) * 3600
                        + Long.parseLong(t.group(4)) * 60 + Long.parseLong(t.group(5));
                tick = Long.parseLong(t.group(6));
            }
            boolean newer = lockSts == LOCK_UNKNOWN || key > lockKey || (key == lockKey && tick >= lockTick)
                    || lockKey - key > 300L * 86400;          // December's line, January's line: the new year
            if (!newer) continue;
            lockSts = sts;
            lockKey = key;
            lockTick = tick;
            lockLine = line;
        }
        return lockSts != was;
    }

    /** LockSts of the newest line, LOCK_UNKNOWN if none since the link came up. */
    public int lockSts() { return lockSts; }
    public String lockLine() { return lockLine; }

    // ------------------------------------------------------------------ the doors

    /** CAR_STATE, the int vector (status AVAILABLE only). */
    public void onCarState(List<Integer> v, long now) {
        if (v == null || v.size() < 6) return;
        boolean open = false, unknown = false;
        StringBuilder what = new StringBuilder();
        String[] names = { "driver's door", "front passenger door", "rear left door", "rear right door", "bonnet", "boot" };
        for (int i = 0; i < 6; i++) {
            int x = v.get(i);
            if (x == 1) { open = true; if (what.length() > 0) what.append(", "); what.append(names[i]); }
            else if (x != 2) unknown = true;
        }
        carState = open ? NO : unknown ? UNKNOWN : YES;
        if (open) openWhat = what.toString();
        seenDoors(now);
    }

    /** TRUNK_STATUS (status AVAILABLE only): 1 closed, 2 to 9 open or moving, 0 not known. */
    public void onTrunk(int v, long now) {
        trunk = v == 1 ? YES : v >= 2 && v <= 9 ? NO : UNKNOWN;
        if (trunk == NO) openWhat = "boot";
        seenDoors(now);
    }

    private void seenDoors(long now) {
        if (watchedFrom == 0 && carState != UNKNOWN) watchedFrom = now;
        if (doors() == NO) doorOpenedAt = now;
    }

    /** All closed (YES), one open (NO), not known (UNKNOWN). The boot's own signal only adds "open". */
    public int doors() {
        if (carState == NO || trunk == NO) return NO;
        return carState;
    }

    /** The last time a door was seen open (wall ms; 0 = not since the start). */
    public long doorOpenedAt() { return doorOpenedAt; }
    /** When the doors were first read in this connection (wall ms; 0 = not yet). */
    public long watchedFrom() { return watchedFrom; }
    public String openWhat() { return openWhat; }

    /** The link to the vehicle service went: lock and doors not known again (doorOpenedAt is kept). */
    public void onDisconnected() {
        lockSts = LOCK_UNKNOWN;
        lockKey = Long.MIN_VALUE;
        lockTick = -1;
        lockLine = "";
        seen.clear();
        carState = UNKNOWN;
        trunk = UNKNOWN;
        watchedFrom = 0;
    }

    public static String lockText(int sts) {
        switch (sts) {
            case LOCK_UNKNOWN: return "not known";
            case 1: return "1 (unlocked)";
            case 2: return "2 (the boot unlocked)";
            case LOCKED: return "3 (locked)";
            default: return sts + " (?)";
        }
    }
}
