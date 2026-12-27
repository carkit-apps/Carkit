package dev.ex5.carkit.speaker;

import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * 0.11.1: the car's sound, read in the root helper from where the head unit's sound processor gives back what it plays
 * (ALSA card 0, device 3: 12 channels, 32 bit, 48 kHz; 0 and 1 everything in front, 2 and 3 the media alone, left and
 * right, behind the volume). The car's audio program does not use this device, and is not involved.
 *
 * 0.11.0 used Android's playback capture. In the car that stops Android's audio service (it waits for itself while it
 * opens the copy), and all sound with it for some seconds: not to be used there again.
 */
final class SoundTap {
    static final int CHANNELS = 12, LEFT = 2, RIGHT = 3, FRAMES = 256;
    private static final String[] TINYCAP = { "/system/bin/tinycap", "/proc/self/fd/1", "-D", "0", "-d", "3", "-c", "" + CHANNELS, "-r", "48000", "-b", "32", "-p", "" + FRAMES, "-n", "4" };

    private SoundTap() { }

    /** Reads until the reader (or the connection) ends; returns why. script: "-", or for the emulator tests a script that writes the same. */
    static String run(String script, OutputStream to) {
        Process p = null;
        long got = 0;
        try {
            p = new ProcessBuilder("-".equals(script) ? TINYCAP : new String[] { "/system/bin/sh", script }).start();
            final Process q = p;
            Runtime.getRuntime().addShutdownHook(new Thread(q::destroy));
            OutputStream out = new BufferedOutputStream(to, FRAMES * 8);
            DataInputStream in = new DataInputStream(p.getInputStream());
            byte[] b = new byte[FRAMES * CHANNELS * 4], o = new byte[FRAMES * 8];
            while (true) {
                in.readFully(b);
                pick(b, FRAMES, o);
                out.write(o);
                out.flush();
                got += FRAMES;
            }
        } catch (EOFException e) {
            return got > 0 ? "the car's sound ended" : "the head unit does not give its sound here" + said(p.getErrorStream());
        } catch (IOException e) { return got > 0 ? "" : "the car's sound could not be read: " + e.getMessage(); }
        finally { if (p != null) p.destroy(); }
    }

    /** Media left and right out of the 12 channels. */
    static void pick(byte[] in, int frames, byte[] out) {
        for (int i = 0; i < frames; i++) System.arraycopy(in, (i * CHANNELS + LEFT) * 4, out, i * 8, 8);
    }

    private static String said(InputStream err) {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(err, StandardCharsets.UTF_8))) {
            String l = r.readLine();
            return l == null || l.trim().isEmpty() ? "" : ": " + l.trim();
        } catch (IOException e) { return ""; }
    }
}
