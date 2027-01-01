import java.io.*;
/** Pretends to be the head unit's sound device (0.11.1): 12 channels, 32 bit, 48 kHz, in real time; 1000 Hz on 2 and 3 at the level (dBFS) in level.txt, 440 Hz on 0 and 1. */
public class Cap {
    public static void main(String[] a) throws Exception {
        File f = new File("/data/local/tmp/level.txt");
        OutputStream out = new FileOutputStream(FileDescriptor.out);
        byte[] b = new byte[256 * 48];
        double amp = 0; long n = 0, t0 = System.nanoTime();
        while (true) {
            if (n % 12288 == 0) try (BufferedReader r = new BufferedReader(new FileReader(f))) { double db = Double.parseDouble(r.readLine().trim()); amp = db < -170 ? 0 : Math.pow(10, db / 20) * 2147483000.0; } catch (Exception e) { amp = 0; }
            for (int i = 0; i < 256; i++, n++) {
                int m = (int) (amp * Math.sin(2 * Math.PI * 1000 * n / 48000)), o = (int) (1e9 * Math.sin(2 * Math.PI * 440 * n / 48000));
                for (int c = 0; c < 12; c++) { int v = c < 2 ? o : c < 4 ? m : 0, p = (i * 12 + c) * 4; b[p] = (byte) v; b[p + 1] = (byte) (v >> 8); b[p + 2] = (byte) (v >> 16); b[p + 3] = (byte) (v >> 24); }
            }
            out.write(b);
            long wait = t0 + n * 1000000000L / 48000 - System.nanoTime();
            if (wait < -21000000) t0 -= wait;       // (as the real one with its 4 x 256 samples: what nobody fetched in time is lost, not brought later)
            if (wait > 0) Thread.sleep(wait / 1000000, (int) (wait % 1000000));
        }
    }
}
