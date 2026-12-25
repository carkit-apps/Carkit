package dev.ex5.carkit.speaker;

/**
 * A real FFT of a power-of-two size n (through one complex FFT of n/2), for the echo canceller. No Android in here.
 * forward(): n real samples into n/2 + 1 complex bins (re, im), not scaled. inverse(): back, scaled by 1/n, so that
 * inverse(forward(x)) == x. Not thread-safe (it keeps its work arrays).
 */
public final class Fft {
    public final int n;
    final int h;
    private final float[] cr, ci;      // the complex FFT's twiddles e^(-2 pi i k / h), k < h / 2
    private final float[] wr, wi;      // the real split's twiddles e^(-2 pi i k / n), k <= h
    private final int[] rev;
    private final float[] zr, zi;

    public Fft(int n) {
        if (n < 4 || Integer.bitCount(n) != 1) throw new IllegalArgumentException("n must be a power of two: " + n);
        this.n = n;
        h = n / 2;
        cr = new float[h / 2 + 1]; ci = new float[h / 2 + 1];
        for (int k = 0; k <= h / 2; k++) { cr[k] = (float) Math.cos(2 * Math.PI * k / h); ci[k] = (float) -Math.sin(2 * Math.PI * k / h); }
        wr = new float[h + 1]; wi = new float[h + 1];
        for (int k = 0; k <= h; k++) { wr[k] = (float) Math.cos(2 * Math.PI * k / n); wi[k] = (float) -Math.sin(2 * Math.PI * k / n); }
        rev = new int[h];
        int bits = Integer.numberOfTrailingZeros(h);
        for (int i = 0; i < h; i++) rev[i] = bits == 0 ? 0 : Integer.reverse(i) >>> (32 - bits);
        zr = new float[h]; zi = new float[h];
    }

    /** The number of bins: n / 2 + 1. */
    public int bins() { return h + 1; }

    /** x (n samples) into re, im (n / 2 + 1 bins each). */
    public void forward(float[] x, float[] re, float[] im) {
        for (int i = 0; i < h; i++) { int r = rev[i]; zr[r] = x[2 * i]; zi[r] = x[2 * i + 1]; }
        complex(false);
        for (int k = 0; k <= h; k++) {
            int a = k == h ? 0 : k, b = k == 0 ? 0 : h - k;
            float ar = zr[a], ai = zi[a], br = zr[b], bi = -zi[b];     // Z[k], conj(Z[h - k])
            float er = 0.5f * (ar + br), ei = 0.5f * (ai + bi);           // the even samples' spectrum
            float dr = 0.5f * (ar - br), di = 0.5f * (ai - bi);           // (Z - conj Z) / 2 = i * odd
            float or = di, oi = -dr;                                     // the odd samples' spectrum: divided by i
            re[k] = er + wr[k] * or - wi[k] * oi;
            im[k] = ei + wr[k] * oi + wi[k] * or;
        }
    }

    /** re, im (n / 2 + 1 bins) into x (n samples), scaled by 1 / n. */
    public void inverse(float[] re, float[] im, float[] x) {
        for (int k = 0; k < h; k++) {
            float ar = re[k], ai = im[k], br = re[h - k], bi = -im[h - k];   // X[k], conj(X[h - k])
            float er = 0.5f * (ar + br), ei = 0.5f * (ai + bi);
            float dr = 0.5f * (ar - br), di = 0.5f * (ai - bi);
            // the odd part: (X - conj X) / 2 times e^(+2 pi i k / n)
            float or = dr * wr[k] + di * wi[k], oi = di * wr[k] - dr * wi[k];
            int r = rev[k];
            zr[r] = er - oi; zi[r] = ei + or;                               // Z = E + i * O
        }
        complex(true);
        float s = 1f / h;
        for (int i = 0; i < h; i++) { x[2 * i] = zr[i] * s; x[2 * i + 1] = zi[i] * s; }
    }

    /** In place on zr, zi (already in bit-reversed order); inverse = the conjugate twiddles, not scaled. */
    private void complex(boolean inverse) {
        for (int size = 2; size <= h; size <<= 1) {
            int half = size >> 1, step = h / size;
            for (int start = 0; start < h; start += size) {
                for (int j = 0; j < half; j++) {
                    int t = j * step;
                    float tr, ti;
                    if (t <= h / 2) { tr = cr[t]; ti = ci[t]; } else { tr = -cr[t - h / 2]; ti = -ci[t - h / 2]; }
                    if (inverse) ti = -ti;
                    int a = start + j, b = a + half;
                    float xr = zr[b] * tr - zi[b] * ti, xi = zr[b] * ti + zi[b] * tr;
                    zr[b] = zr[a] - xr; zi[b] = zi[a] - xi;
                    zr[a] += xr; zi[a] += xi;
                }
            }
        }
    }
}
