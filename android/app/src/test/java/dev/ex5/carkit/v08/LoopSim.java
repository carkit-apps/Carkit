package dev.ex5.carkit.v08;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Random;

import dev.ex5.carkit.speaker.EchoCanceller;
import dev.ex5.carkit.speaker.EchoModel;
import dev.ex5.carkit.speaker.Fft;
import dev.ex5.carkit.speaker.Gain;
import dev.ex5.carkit.speaker.SpeechChain;
import dev.ex5.carkit.v06.EchoSim;

/**
 * The Loudspeaker's whole loop on the desk (0.8.x): a talker (EchoSim's synthetic speech) and the cabin's noise into
 * the microphone, the chain (the new SpeechChain or 0.6.8's EchoCanceller + Gain), what it sends played by a speaker
 * that distorts a little when driven hard, and heard again through the way back MEASURED on the car
 * (the impulse response in assets/speaker/echo-model-default.txt: 179.5 ms, a resonance at 260 Hz), louder by
 * `extraDb` (a window open, the car parked by a wall). The delay moves as on the car: the cluster's clock and the
 * head unit's differ (100 ppm, five times what two crystals usually differ, so the queue before the speaker grows by
 * 4.8 samples a second) and the player once runs dry (the delay jumps by 5 ms at 6 s); the chain hears of it only
 * through a once-a-second reading that is off by 1.5 ms (rms), as the heartbeat gives it.
 */
final class LoopSim {
    static final int R = 48000, BLK = SpeechChain.IN, CHUNK = BLK * 8, FFTN = 16384;
    static final double CLUSTER48 = 3888, OFFSET_MEAS = 480;

    final EchoModel model;
    final float[] ir;
    final float[] irRe, irIm;
    final Fft fft = new Fft(FFTN);
    double extraDb;
    boolean distort = true, jitter = true;
    static final double READ_NOISE_MS = Double.parseDouble(System.getenv().getOrDefault("LOOP_READ_NOISE", "1.5"));
    long seed = 7;

    LoopSim() throws IOException {
        String t = new String(Files.readAllBytes(Paths.get("src/main/assets/speaker/echo-model-default.txt")), StandardCharsets.UTF_8);
        model = EchoModel.parse(t);
        if (model == null) throw new IOException("no model");
        ir = model.ir48;
        float[] x = new float[FFTN];
        System.arraycopy(ir, 0, x, 0, ir.length);
        irRe = new float[FFTN / 2 + 1]; irIm = new float[FFTN / 2 + 1];
        fft.forward(x, irRe, irIm);
    }

    /** The result of one run: what was sent, and the echo heard (both 48 kHz). */
    static final class Run {
        float[] sent, echo;
        int voiceEnd;
        double echo16, residual16;      // the new chain: the echo at 16 kHz, and what its canceller left of it (talking)
    }

    /** Set before run(): the new chain, to measure its canceller exactly (the echo against what it left). */
    SpeechChain watch;

    interface Chain {
        /** BLK microphone samples in, BLK sent samples out (one channel). micRead: the microphone's count after this block. */
        void block(short[] mic, float[] sent, long micRead);
        void cluster(double ms);
    }

    /** The new chain, as SpeakerModule drives it. */
    static Chain chain(SpeechChain c) {
        return new Chain() {
            final byte[] out = new byte[SpeechChain.OUT_BYTES];
            final float[] o16 = new float[SpeechChain.BLOCK];
            @Override public void block(short[] mic, float[] sent, long micRead) {
                c.process(mic, out, o16);
                for (int i = 0; i < BLK; i++) sent[i] = (short) ((out[i * 4] & 255) | (out[i * 4 + 1] << 8));
                c.sent(o16, SpeechChain.BLOCK, micRead);
            }
            @Override public void cluster(double ms) { c.setClusterMs(ms); }
        };
    }

    /** 0.6.8's chain (EchoCanceller, then Gain), as its SpeakerModule drove it. */
    static Chain old(int volume, int boostDb, boolean echo, int bufferMs) {
        EchoCanceller e = new EchoCanceller(R);
        e.assumeDelay((bufferMs + 60) * R / 1000);
        e.startSession();
        e.setEnabled(true);
        e.setBypass(!echo);
        e.setMinDelay(Math.max(20, bufferMs - 20) * R / 1000);
        e.setMaxDelay(Math.min(1000, bufferMs + 400) * R / 1000);
        Gain g = new Gain(R);
        float factor = Gain.factor(volume, boostDb);
        return new Chain() {
            final short[] clean = new short[BLK];
            final byte[] out = new byte[BLK * 4];
            @Override public void block(short[] mic, float[] sent, long micRead) {
                e.process(mic, BLK, clean);
                g.setVolume(volume);
                g.process(clean, BLK, factor, out);
                e.pushReferenceStereo(out, out.length);
                for (int i = 0; i < BLK; i++) sent[i] = (short) ((out[i * 4] & 255) | (out[i * 4 + 1] << 8));
            }
            @Override public void cluster(double ms) { }
        };
    }

    /**
     * talkSec of speech at voiceDb (dBFS rms while talking) then silenceSec, the cabin's noise at noiseDb; the way back
     * louder by extraDb.
     */
    Run run(Chain c, double talkSec, double silenceSec, double voiceDb, double noiseDb) {
        int nv = (int) (talkSec * R), n = nv + (int) (silenceSec * R);
        n -= n % CHUNK;
        float[] voice = new float[n];
        float[] v = EchoSim.voice(nv, voiceDb, seed, 0.75);
        System.arraycopy(v, 0, voice, 0, nv);
        float[] noise = EchoSim.noise(n, noiseDb, seed + 1);
        float[] sent = new float[n], echo = new float[n], played = new float[n];
        double g = Math.pow(10, extraDb / 20);
        Random rnd = new Random(seed + 2);
        double cluster = CLUSTER48;
        short[] mic = new short[BLK];
        float[] s = new float[BLK];
        float[] x = new float[FFTN], re = new float[FFTN / 2 + 1], im = new float[FFTN / 2 + 1], y = new float[FFTN];
        int nextSecond = R;
        dev.ex5.carkit.speaker.Resampler3.Down dClean = new dev.ex5.carkit.speaker.Resampler3.Down(), dEcho = new dev.ex5.carkit.speaker.Resampler3.Down();
        short[] cl = new short[BLK], ec = new short[BLK];
        float[] cl16 = new float[BLK / 3], ec16 = new float[BLK / 3];
        double e16 = 0, r16 = 0;
        for (int m0 = 0; m0 < n; m0 += CHUNK) {
            // the cluster's latency: the two clocks drift apart, and a 5 ms jump at 6 s (the player ran dry)
            if (jitter) cluster += 100e-6 * CHUNK;
            if (m0 >= nextSecond) {
                nextSecond += R;
                if (jitter && m0 >= 6 * R && m0 < 7 * R) cluster += 240;
                c.cluster(cluster / 48.0 + (jitter ? rnd.nextGaussian() * READ_NOISE_MS : 0));
            }
            // here a block's output leaves as the block is read: the head unit's offset (counted after the block, as
            // the measurement does) is 0, against the measurement's OFFSET_MEAS
            int delta = (int) Math.round(0 - OFFSET_MEAS + cluster - CLUSTER48);
            // the echo for this chunk: sum ir[i] * played[m - irStart - delta - i]
            long sStart = (long) m0 - model.irStart48 - delta - (ir.length - 1);
            for (int j = 0; j < FFTN; j++) {
                long i = sStart + j;
                x[j] = (j < CHUNK + ir.length - 1 && i >= 0 && i < n) ? played[(int) i] : 0f;
            }
            fft.forward(x, re, im);
            for (int k = 0; k <= FFTN / 2; k++) {
                float a = re[k] * irRe[k] - im[k] * irIm[k], b = re[k] * irIm[k] + im[k] * irRe[k];
                re[k] = a; im[k] = b;
            }
            fft.inverse(re, im, y);
            for (int j = 0; j < CHUNK; j++) echo[m0 + j] = (float) (g * y[ir.length - 1 + j]);
            for (int b = 0; b < CHUNK; b += BLK) {
                for (int j = 0; j < BLK; j++) {
                    int m = m0 + b + j;
                    float val = voice[m] + noise[m] + echo[m];
                    mic[j] = (short) Math.max(-32768, Math.min(32767, Math.round(val)));
                }
                c.block(mic, s, m0 + b + BLK);
                if (watch != null) {
                    for (int j = 0; j < BLK; j++) {
                        int m = m0 + b + j;
                        cl[j] = (short) Math.max(-32768, Math.min(32767, Math.round(voice[m] + noise[m])));
                        ec[j] = (short) Math.max(-32768, Math.min(32767, Math.round(echo[m])));
                    }
                    dClean.process(cl, BLK, cl16);
                    dEcho.process(ec, BLK, ec16);
                    float[] e = watch.lastCancelled16();
                    if (m0 + b > R && m0 + b < nv) {
                        for (int j = 0; j < BLK / 3; j++) { e16 += ec16[j] * (double) ec16[j]; double d = e[j] - cl16[j]; r16 += d * d; }
                    }
                }
                for (int j = 0; j < BLK; j++) {
                    int m = m0 + b + j;
                    sent[m] = s[j];
                    played[m] = distort ? EchoSim.speaker(s[j]) : s[j];
                }
            }
        }
        Run r = new Run();
        r.sent = sent;
        r.echo = echo;
        r.voiceEnd = nv;
        r.echo16 = e16;
        r.residual16 = r16;
        return r;
    }

    static double powerDb(float[] x, int from, int to) {
        double e = 0;
        from = Math.max(0, from); to = Math.min(x.length, to);
        for (int i = from; i < to; i++) e += x[i] * (double) x[i];
        return 10 * Math.log10(e / Math.max(1, to - from) / (32768.0 * 32768) + 1e-15);
    }

    /** The loudest 100 ms (dBFS rms) in [from, to). */
    static double maxWindowDb(float[] x, int from, int to) {
        double best = -150;
        for (int i = from; i + R / 10 <= to; i += R / 20) best = Math.max(best, powerDb(x, i, i + R / 10));
        return best;
    }
}
