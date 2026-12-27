package dev.ex5.carkit.speaker;

/** 0.11.0: the car's sound (stereo) made ready for the one speaker outside, and a voice added (no Android in here: desk-tested). */
final class MusicMix {
    private static final float TOP = 32000f;
    private final float[] z = new float[2];
    private final float b0, b1, b2, a1, a2;
    private float gain, hold = 1f;

    MusicMix() {
        // what is under 100 Hz only makes a speaker this small rattle: a 2nd-order high-pass
        double w = 2 * Math.PI * 100 / 48000, c = Math.cos(w), al = Math.sin(w) / Math.sqrt(2), a0 = 1 + al;
        b0 = (float) ((1 + c) / 2 / a0); b1 = (float) (-(1 + c) / a0); b2 = b0;
        a1 = (float) (-2 * c / a0); a2 = (float) ((1 - al) / a0);
    }

    /** A volume in % as a factor: squared, so that the middle of the slider sounds like the middle. */
    static float factor(int pct) { float v = Math.max(0, Math.min(100, pct)) / 100f; return v * v; }

    /** Left and right to one, without the deepest bass. Returns the loudest input sample. */
    float mono(float[] stereo, int frames, float[] out) {
        float peak = 0;
        for (int i = 0; i < frames; i++) {
            float l = stereo[2 * i], r = stereo[2 * i + 1];
            peak = Math.max(peak, Math.max(Math.abs(l), Math.abs(r)));
            float x = (l + r) * 0.5f, y = b0 * x + z[0];
            z[0] = b1 * x - a1 * y + z[1];
            z[1] = b2 * x - a2 * y;
            out[i] = y;
        }
        return peak;
    }

    /**
     * music[at..at+n) times the volume (reached without a click), plus the voice (16-bit stereo, or null), as 16-bit
     * stereo; turned down where the two together would be too much. ref16 (or null): the same at 16 kHz.
     */
    void mix(float[] music, int at, int n, float volume, byte[] voice, byte[] out, float[] ref16) {
        float g0 = gain, step = (volume - g0) / n, top = 0;
        float[] m = new float[n];
        for (int i = 0; i < n; i++) {
            float v = music[at + i] * (g0 + step * (i + 1));
            if (voice != null) v += (short) ((voice[4 * i] & 255) | (voice[4 * i + 1] << 8));
            m[i] = v;
            top = Math.max(top, Math.abs(v));
        }
        gain = volume;
        float was = hold, want = top > TOP ? TOP / top : 1f;
        hold = want < was ? want : Math.min(want, was + 0.01f);       // down at once, up again within a second
        for (int i = 0; i < n; i++) {
            float k = hold < was ? hold : was + (hold - was) * i / n;
            int s = Math.round(m[i] * k);
            m[i] = s;
            out[4 * i] = out[4 * i + 2] = (byte) s;
            out[4 * i + 1] = out[4 * i + 3] = (byte) (s >> 8);
        }
        if (ref16 != null) for (int i = 0; i < ref16.length; i++) ref16[i] = (m[3 * i] + m[3 * i + 1] + m[3 * i + 2]) / 3f;
    }
}
