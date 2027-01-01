package dev.ex5.carkit.speaker;

/**
 * The level of the Loudspeaker's voice (0.8.x), at 16 kHz: a gate, a slow level control, a compressor and a limiter.
 * No Android in here.
 *
 * - Gate (downward expander): open while someone speaks (the cleaner's speech presence), closed 250 ms after the last
 *   word: -20 dB, closing over 100 ms, opening in 2 ms. Between words nothing goes out: no hiss, and what comes back
 *   from the outside speaker is not sent round again.
 * - Level control (AGC): learns how loud the talker is at the microphone (only while speaking) and sets the gain that
 *   brings the talker to the volume's level, at most `cap` (what the loop through the outside speaker allows, SpeechChain):
 *   up 6 dB/s, down 20 dB/s, held between words (so the pauses are not turned up). The same talker, near or far from
 *   the microphone, comes out about as loud.
 * - Compressor: above the target plus 4 dB, 4:1 (attack 3 ms, release 120 ms): the loud syllables down.
 * - Limiter: nothing above the ceiling (-0.6 dBFS), instant, back in 50 ms.
 */
public final class Dynamics {
    public static final int RATE = 16000;
    public static final float CEILING = 30500f, GATE_DB = -20f;
    private final float gateOpen, gateClose, compAtt, compRel, limRel;
    private float gate = 1f, env = 0f, lim = 1f;
    private int hold;
    private float levelDb = Float.NaN, agcDb, targetDb = -18f, capDb = 40f;
    private float compDbMin, limDbMin, gateShare;
    private volatile float nowDb;
    private long gateClosed, speechBlocks, totalBlocks;
    private boolean gateOn = true;

    public Dynamics(float startGainDb) {
        gateOpen = (float) (1 - Math.exp(-1.0 / (0.002 * RATE)));
        gateClose = (float) (1 - Math.exp(-1.0 / (0.100 * RATE)));
        compAtt = (float) (1 - Math.exp(-1.0 / (0.003 * RATE)));
        compRel = (float) (1 - Math.exp(-1.0 / (0.120 * RATE)));
        limRel = (float) (1 - Math.exp(-1.0 / (0.050 * RATE)));
        agcDb = startGainDb;
    }

    /** The speech level wanted at the output (dBFS rms), from the volume. */
    public void setTarget(float db) { targetDb = db; }
    /** The most gain the loop allows (dB). */
    public void setCap(float db) { capDb = db; }
    public void setGate(boolean on) { gateOn = on; }

    /**
     * n samples in place. speech: the cleaner's speech presence for this block (0..1); frameDb: the cleaned
     * microphone's level (dBFS rms) in it.
     */
    public void process(float[] x, int n, float speech, float frameDb) {
        totalBlocks++;
        boolean talking = speech > 0.5f;
        if (talking) { hold = (int) (0.25 * RATE / n); speechBlocks++; }
        else if (hold > 0) hold--;
        boolean open = !gateOn || talking || hold > 0;
        if (!open) gateClosed++;
        // the talker's level and the gain, only while speaking
        if (speech > 0.6f && frameDb > -80f) {
            levelDb = Float.isNaN(levelDb) ? frameDb : levelDb + 0.05f * (frameDb - levelDb);
        }
        float want = Float.isNaN(levelDb) ? agcDb : Math.max(0f, targetDb - levelDb);
        if (talking) {
            float step = want > agcDb ? 6f * n / RATE : 20f * n / RATE;
            agcDb += Math.max(-step, Math.min(step, want - agcDb));
        }
        if (agcDb > capDb) agcDb = Math.max(capDb, agcDb - 40f * n / RATE);       // a lower cap: down within 0.25 s
        float g = (float) Math.pow(10, agcDb / 20);
        float gateTarget = open ? 1f : (float) Math.pow(10, GATE_DB / 20);
        float thr = (float) (32768 * Math.pow(10, (targetDb + 4) / 20));
        float cmin = 1f, lmin = 1f;
        for (int i = 0; i < n; i++) {
            gate += (gateTarget > gate ? gateOpen : gateClose) * (gateTarget - gate);
            float y = x[i] * g * gate;
            float a2 = y * y;
            env += (a2 > env ? compAtt : compRel) * (a2 - env);
            float cg = 1f;
            float rms = (float) Math.sqrt(env);
            if (rms > thr) cg = (float) Math.pow(rms / thr, 1.0 / 4 - 1.0);
            cmin = Math.min(cmin, cg);
            y *= cg;
            float ay = Math.abs(y);
            if (ay * lim > CEILING) lim = CEILING / ay;
            else if (lim < 1f) { lim = Math.min(1f, lim + (1f - lim) * limRel + 1e-6f); if (ay * lim > CEILING) lim = CEILING / ay; }
            lmin = Math.min(lmin, lim);
            x[i] = y * lim;
        }
        nowDb = (float) (-20 * Math.log10(cmin * lmin));
        compDbMin = Math.min(compDbMin, (float) (20 * Math.log10(cmin)));
        limDbMin = Math.min(limDbMin, (float) (20 * Math.log10(lmin)));
    }

    public float gainDb() { return agcDb; }
    public float capDb() { return capDb; }
    /** The gain the loop sees between words (the gate's floor applied when closed). */
    public float loopGainDb() { return agcDb + 20f * (float) Math.log10(Math.max(1e-4f, gate)); }
    public float levelDb() { return Float.isNaN(levelDb) ? -100f : levelDb; }
    public float targetDb() { return targetDb; }
    public boolean gateOpenNow() { return gate > 0.5f; }
    /** The most the compressor and the limiter pulled down since the last call (dB, as a positive number), then reset. */
    /** What the compressor and the limiter took off in the last block (dB, 0 or more). */
    public float reductionNowDb() { return nowDb; }
    public float takeCompDb() { float v = -compDbMin; compDbMin = 0; return v; }
    public float takeLimDb() { float v = -limDbMin; limDbMin = 0; return v; }
    /** The share of blocks with the gate closed / with speech since the start (0..1). */
    public float closedShare() { return totalBlocks == 0 ? 0 : gateClosed / (float) totalBlocks; }
    public float speechShare() { return totalBlocks == 0 ? 0 : speechBlocks / (float) totalBlocks; }
}
