package dev.ex5.carkit.speaker;

/**
 * A frequency shifter (0.8.x): every frequency of the voice a few hertz up (5 Hz by default), the oldest trick
 * against howling in public address (Schroeder 1964, still in karaoke amplifiers): what comes round the loop is a
 * little higher each time, so it cannot build up at one frequency. Worth about 2 to 6 dB more gain before howling,
 * and it makes the feedback canceller's reference less like the talker. Inaudible on speech at a few hertz.
 *
 * Single-sideband: an analytic signal from two chains of allpass filters 90 degrees apart (Olli Niemitalo's 8th-order
 * design: within 0.7 degrees from 0.0005 to 0.4995 of the sample rate), times a complex oscillator. No Android in here.
 */
public final class FreqShifter {
    private static final double[] A1 = { 0.6923878, 0.9360654322959, 0.9882295226860, 0.9987488452737 };
    private static final double[] A2 = { 0.4021921162426, 0.8561710882420, 0.9722909545651, 0.9952884791278 };
    private final double[] c1 = new double[4], c2 = new double[4];
    private final double[][] s1 = new double[4][4], s2 = new double[4][4];     // x1, x2, y1, y2 per section
    private double delayed;
    private final int rate;
    private double hz, phase, cosD, sinD, cosP = 1, sinP;

    public FreqShifter(int rate, double hz) {
        this.rate = rate;
        for (int i = 0; i < 4; i++) { c1[i] = A1[i] * A1[i]; c2[i] = A2[i] * A2[i]; }
        setShift(hz);
    }

    public void setShift(double h) {
        hz = h;
        cosD = Math.cos(2 * Math.PI * h / rate);
        sinD = Math.sin(2 * Math.PI * h / rate);
    }

    public double shift() { return hz; }

    private static double chain(double x, double[] c, double[][] s) {
        for (int i = 0; i < 4; i++) {
            double[] st = s[i];
            // y[n] = c (x[n] + y[n-2]) - x[n-2]
            double y = c[i] * (x + st[3]) - st[1];
            st[1] = st[0]; st[0] = x; st[3] = st[2]; st[2] = y;
            x = y;
        }
        return x;
    }

    public void process(float[] x, int n) {
        for (int i = 0; i < n; i++) {
            // the first chain, one sample late, lags the second by 90 degrees (Niemitalo): re + j im is analytic
            double re = chain(x[i], c2, s2);
            double im = delayed;
            delayed = chain(x[i], c1, s1);
            // (re + j im) e^{j w t}: the real part
            x[i] = (float) (re * cosP - im * sinP);
            double c = cosP * cosD - sinP * sinD, s = sinP * cosD + cosP * sinD;
            cosP = c; sinP = s;
        }
        // keep the oscillator on the unit circle
        double m = Math.sqrt(cosP * cosP + sinP * sinP);
        cosP /= m; sinP /= m;
    }
}
