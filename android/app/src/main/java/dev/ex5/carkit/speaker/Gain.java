package dev.ex5.carkit.speaker;

/**
 * The microphone's sound on its way to the outside speaker: a high-pass at about 150 Hz (rumble the small speaker
 * cannot play, and the cabin's low hum), the volume, and a peak limiter so that nothing ever clips. Mono in, the
 * same sample on both channels out (16-bit little-endian stereo, what Custom Profiles' preview plays on that
 * device). No Android in here: desk-tested.
 *
 * Volume: the slider's 0..100 % is a curve, not a straight line (half the slider is about -12 dB), on top of the
 * boost (dB, an advanced setting, 12 dB by default: a car's microphone is quiet). 0 % is silence.
 *
 * 0.6.1, louder: the slider goes to 300 %. 100 % is 0.6.0's loudest. Above it
 * the sound is driven up to 18 dB harder (at 300 %) into a compressor, so the quiet parts of speech come up while the
 * peaks stay under the ceiling: louder on average, not clipped. With it, for a small outdoor speaker: the speech band
 * is emphasised (a peak of up to +6 dB around 2.5 kHz, a cut of up to -6 dB below 300 Hz, both reached at 200 %), which
 * makes speech carry and leaves the speaker's power for what it plays well. The ceiling stays where it was: the
 * cluster's device has no volume control of its own (its mixer has only the I2S loopback switches, seen on the car),
 * so the samples are the level. 0..100 % sounds exactly as in 0.6.0. Default 200 % (SpeakerSettings).
 *
 * Limiter: the gain drops at once to what keeps a sample at the ceiling (no overshoot, no look-ahead needed) and
 * comes back with a time constant of 80 ms (fully within about 0.4 s). Ceiling 28000 of 32767 (-1.4 dBFS), the same as Custom Profiles' soft knee.
 */
public final class Gain {
    public static final int CEILING = 28000;
    /** 0.6.1: above 100 % the ceiling is 32000 (-0.2 dBFS): 1.2 dB more, still never a clipped sample. */
    public static final int CEILING_LOUD = 32000;
    public static final float DEFAULT_BOOST_DB = 12f;
    /** 0.6.1: the slider's top, and the drive at the top (dB above 100 %). */
    public static final int VOLUME_MAX = 300;
    public static final float MAX_DRIVE_DB = 18f;
    /** The compressor: threshold below the ceiling, attack and release. */
    public static final float COMP_THRESHOLD_DB = -14f;
    private final int rate;
    private int loudPct = -1;
    private float loud;              // 0 (100 % and below: 0.6.0's chain) .. 1 (300 %)
    private final Biquad presence = new Biquad(), lowCut = new Biquad();
    private float env;               // the compressor's envelope (absolute sample)
    private final float compAttack, compRelease;
    private float minComp = 1f;
    private final double hpR;
    private final float release;
    private float limit = 1f;
    private double hpX, hpY;
    // the last block, for the screen and the log
    private int peakIn, peakOut;
    private float minLimit = 1f;
    private long limitedSamples;

    public Gain(int rate) {
        this.rate = Math.max(8000, rate);
        compAttack = (float) (1 - Math.exp(-1.0 / (0.002 * this.rate)));
        compRelease = (float) (1 - Math.exp(-1.0 / (0.150 * this.rate)));
        // back to 1 in about 80 ms
        release = (float) (1 - Math.exp(-1.0 / (0.080 * Math.max(8000, rate))));
        hpR = Math.exp(-2 * Math.PI * 150 / Math.max(8000, rate));
    }

    /** The factor for the slider's percent and the boost in dB: 0 % gives 0; above 100 % the drive (0.6.1). */
    public static float factor(int volumePct, float boostDb) {
        if (volumePct <= 0) return 0f;
        int v = Math.min(100, volumePct);
        double db = boostDb + 40 * Math.log10(v / 100.0) + driveDb(volumePct);
        return (float) Math.pow(10, db / 20);
    }

    /** dB above 100 %: 0 up to 100 %, MAX_DRIVE_DB at VOLUME_MAX. */
    public static float driveDb(int volumePct) {
        if (volumePct <= 100) return 0f;
        return MAX_DRIVE_DB * (Math.min(VOLUME_MAX, volumePct) - 100) / (float) (VOLUME_MAX - 100);
    }

    /** 0.6.1: tells the chain the slider's percent (the emphasis and the compressor above 100 %). Cheap when unchanged. */
    public void setVolume(int volumePct) {
        if (volumePct == loudPct) return;
        loudPct = volumePct;
        loud = volumePct <= 100 ? 0f : Math.min(1f, (volumePct - 100) / (float) (VOLUME_MAX - 100));
        float eq = Math.min(1f, loud * 2f);       // the emphasis is full from 200 %
        presence.peaking(rate, 2500, 0.9, 6.0 * eq);
        lowCut.lowShelf(rate, 300, -6.0 * eq);
    }

    /** Above 100 %: the slider is a stronger compressor too (ratio 2:1 at 101 % to 6:1 at 300 %). */
    float ratio() { return 2f + 4f * loud; }

    /**
     * Processes n mono samples into 4 * n bytes of stereo (left = right), little-endian, and returns 4 * n.
     * The high-pass and the limiter keep their state from one block to the next.
     */
    public int process(short[] in, int n, float factor, byte[] out) {
        int pIn = 0, pOut = 0;
        float least = 1f;
        for (int i = 0; i < n; i++) {
            int x = in[i];
            pIn = Math.max(pIn, Math.abs(x));
            // one-pole high-pass (DC blocker at about 150 Hz)
            double hp = x - hpX + hpR * hpY;
            hpX = x;
            hpY = hp;
            float y;
            if (loud > 0f) {
                double e = lowCut.run(presence.run(hp));
                y = (float) e * factor;
                // compressor: a fast peak envelope, the gain above the threshold reduced by the ratio
                float ay = Math.abs(y);
                env += (ay > env ? compAttack : compRelease) * (ay - env);
                float thr = (float) (CEILING_LOUD * Math.pow(10, COMP_THRESHOLD_DB / 20));
                float g = 1f;
                if (env > thr) g = (float) Math.pow(env / thr, 1.0 / ratio() - 1.0);
                minComp = Math.min(minComp, g);
                // make-up, growing with the slider: at 300 % a sound at the ceiling stays at the ceiling and everything
                // below it comes up; in between, part of that, so that each step of the slider is louder
                y *= g * (float) Math.pow(CEILING_LOUD / thr, (1.0 - 1.0 / ratio()) * loud);
            } else {
                y = (float) hp * factor;
            }
            float a = Math.abs(y);
            float ceiling = loud > 0f ? CEILING_LOUD : CEILING;
            if (a * limit > ceiling) {
                limit = ceiling / a;
                limitedSamples++;
            } else if (limit < 1f) {
                limit = Math.min(1f, limit + (1f - limit) * release + 1e-6f);
                if (a * limit > ceiling) limit = ceiling / a;
            }
            least = Math.min(least, limit);
            int s = Math.round(y * limit);
            if (s > 32767) s = 32767; else if (s < -32768) s = -32768;
            pOut = Math.max(pOut, Math.abs(s));
            int at = i * 4;
            out[at] = (byte) s; out[at + 1] = (byte) (s >> 8);
            out[at + 2] = (byte) s; out[at + 3] = (byte) (s >> 8);
        }
        peakIn = pIn; peakOut = pOut; minLimit = least;
        return n * 4;
    }

    /** dB below full scale of the last block's input (the microphone), -90 for silence. */
    public float inputDb() { return db(peakIn); }
    public float outputDb() { return db(peakOut); }
    /** How far the limiter pulled the last block down, in dB (0 = not at all). */
    public float limitingDb() { return (float) (-20 * Math.log10(Math.max(1e-5, minLimit))); }
    public long limitedSamples() { return limitedSamples; }
    /** How far the compressor pulled down at most so far, in dB (0 = not at all, or 100 % and below). */
    public float compressionDb() { return (float) (-20 * Math.log10(Math.max(1e-5, minComp))); }

    /** One RBJ biquad (Direct Form I), for the emphasis. Neutral until set. */
    static final class Biquad {
        double b0 = 1, b1, b2, a1, a2, x1, x2, y1, y2;

        double run(double x) {
            double y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2;
            x2 = x1; x1 = x; y2 = y1; y1 = y;
            return y;
        }

        void peaking(int rate, double f, double q, double db) {
            double A = Math.pow(10, db / 40), w = 2 * Math.PI * f / rate, al = Math.sin(w) / (2 * q), c = Math.cos(w);
            set(1 + al * A, -2 * c, 1 - al * A, 1 + al / A, -2 * c, 1 - al / A);
        }

        void lowShelf(int rate, double f, double db) {
            double A = Math.pow(10, db / 40), w = 2 * Math.PI * f / rate, c = Math.cos(w), al = Math.sin(w) / 2 * Math.sqrt(2), s = 2 * Math.sqrt(A) * al;
            set(A * ((A + 1) - (A - 1) * c + s), 2 * A * ((A - 1) - (A + 1) * c), A * ((A + 1) - (A - 1) * c - s),
                    (A + 1) + (A - 1) * c + s, -2 * ((A - 1) + (A + 1) * c), (A + 1) + (A - 1) * c - s);
        }

        private void set(double nb0, double nb1, double nb2, double na0, double na1, double na2) {
            b0 = nb0 / na0; b1 = nb1 / na0; b2 = nb2 / na0; a1 = na1 / na0; a2 = na2 / na0;
        }
    }

    static float db(int peak) { return peak <= 0 ? -90f : (float) (20 * Math.log10(peak / 32768.0)); }
}
