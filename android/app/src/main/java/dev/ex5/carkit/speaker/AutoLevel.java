package dev.ex5.carkit.speaker;

/**
 * 0.11.1: the car's sound comes from behind the car's volume (SoundTap), so it can be 20 to 90 dB too quiet: this brings
 * music to one loudness for the speaker outside, whatever the volume inside is (no Android in here: desk-tested).
 *
 * It follows the loudest 0.4 s of the last 8 s, so that a quiet passage of a song stays quiet; the first sound is
 * matched at once, a sudden loud one too, and what comes after a turn of the volume inside (again()); silence changes
 * nothing. Samples are in 16-bit units, with fractions.
 */
final class AutoLevel {
    static final float TARGET = 7300f;            // -13 dBFS, as loud as most music is mastered
    private static final float SILENT = 0.004f, MOST = 200000f, LEAST = 0.1f;
    private static final int SHORT = 19200, LONG = 20;
    private final float[] tops = new float[LONG];
    private int filled, at;
    private double sum;
    private int count;
    private boolean known, first = true;
    private float gain = 1f, applied = 1f;

    /** x[0..n) at the right loudness, in place. */
    void run(float[] x, int n) {
        double e = 0;
        for (int i = 0; i < n; i++) e += (double) x[i] * x[i];
        float now = (float) Math.sqrt(e / n);
        if (now > SILENT) {
            sum += e; count += n;
            float soFar = (float) Math.sqrt(sum / count);
            // (the very first sound at once; after again() only once 50 ms of it are there, so that music does not pump)
            if (!known) { if (first || count >= 2400) gain = limit(TARGET / soFar); if (count >= 4800) { known = true; first = false; } }
            // much too loud (the volume inside was turned up, another song): at once
            else if (count >= 1920 && soFar * gain > 2f * TARGET) { gain = limit(TARGET / soFar); filled = 0; at = 0; }
            if (count >= SHORT) {
                tops[at] = soFar; at = (at + 1) % LONG; filled = Math.min(LONG, filled + 1);
                sum = 0; count = 0;
            }
            float top = soFar;
            for (int i = 0; i < filled; i++) top = Math.max(top, tops[i]);
            if (filled > 0) {
                float want = limit(TARGET / top), s = n / 48000f;
                float up = (float) Math.pow(10, 9 * s / 20), down = (float) Math.pow(10, -20 * s / 20);
                gain = want > gain ? Math.min(want, gain * up) : Math.max(want, gain * down);
            }
        }
        if (applied == 1f && gain != 1f) applied = gain;
        float step = (gain - applied) / n;
        for (int i = 0; i < n; i++) x[i] *= applied + step * (i + 1);
        applied = gain;
    }

    /** The volume inside was changed: what comes now is matched like the first sound. */
    void again() { known = false; filled = 0; at = 0; sum = 0; count = 0; }

    private static float limit(float g) { return Math.max(LEAST, Math.min(MOST, g)); }
    float gainDb() { return (float) (20 * Math.log10(gain)); }
}
