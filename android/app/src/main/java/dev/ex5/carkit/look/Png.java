package dev.ex5.carkit.look;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.Inflater;

/**
 * A small PNG reader and writer in plain Java: 8-bit greyscale, RGB, palette, grey+alpha and RGBA, not interlaced.
 * Android's own decoder is not used on purpose: it may convert colours by a gamma or colour-profile chunk, and the
 * car's files must come out with exactly the bytes the textures are made from (the desk tests check that the
 * sleigh's PNG gives Carstick's .pvr byte for byte).
 */
public final class Png {
    public final int width, height;
    /** RGBA, 4 bytes a pixel, not premultiplied. */
    public final byte[] rgba;

    private Png(int w, int h, byte[] rgba) { this.width = w; this.height = h; this.rgba = rgba; }

    private static final byte[] SIGNATURE = { (byte) 137, 'P', 'N', 'G', 13, 10, 26, 10 };

    public static Png read(InputStream input) throws IOException {
        DataInputStream in = new DataInputStream(input);
        byte[] sig = new byte[8];
        in.readFully(sig);
        for (int i = 0; i < 8; i++) if (sig[i] != SIGNATURE[i]) throw new IOException("not a PNG");
        int w = 0, h = 0, depth = 0, type = -1, interlace = 0;
        byte[] palette = null, trns = null;
        ByteArrayOutputStream idat = new ByteArrayOutputStream();
        while (true) {
            int len;
            try { len = in.readInt(); } catch (EOFException e) { break; }
            byte[] t = new byte[4];
            in.readFully(t);
            String type4 = new String(t, "ISO-8859-1");
            if (len < 0) throw new IOException("bad PNG chunk");
            byte[] data = new byte[len];
            in.readFully(data);
            in.readInt();   // (CRC: the inflater finds a damaged picture)
            if (type4.equals("IHDR")) {
                w = be32(data, 0); h = be32(data, 4); depth = data[8] & 255; type = data[9] & 255; interlace = data[12] & 255;
            } else if (type4.equals("PLTE")) palette = data;
            else if (type4.equals("tRNS")) trns = data;
            else if (type4.equals("IDAT")) idat.write(data);
            else if (type4.equals("IEND")) break;
        }
        if (w <= 0 || h <= 0 || w > 16384 || h > 16384) throw new IOException("PNG without a believable size");
        if (depth != 8 || interlace != 0) throw new IOException("PNG not 8-bit or interlaced (" + depth + ", " + interlace + ")");
        int ch;
        switch (type) {
            case 0: ch = 1; break;
            case 2: ch = 3; break;
            case 3: ch = 1; if (palette == null) throw new IOException("PNG palette missing"); break;
            case 4: ch = 2; break;
            case 6: ch = 4; break;
            default: throw new IOException("PNG colour type " + type);
        }
        int stride = w * ch;
        byte[] raw = new byte[(stride + 1) * h];
        Inflater inf = new Inflater();
        try {
            inf.setInput(idat.toByteArray());
            int n = 0;
            while (n < raw.length) {
                int k = inf.inflate(raw, n, raw.length - n);
                if (k == 0 && (inf.finished() || inf.needsInput() || inf.needsDictionary())) break;
                n += k;
            }
            if (n < raw.length) throw new IOException("PNG cut short");
        } catch (DataFormatException e) {
            throw new IOException("PNG damaged: " + e.getMessage());
        } finally {
            inf.end();
        }
        byte[] px = new byte[stride * h];
        unfilter(raw, px, stride, h, ch);
        byte[] out = new byte[w * h * 4];
        for (int i = 0, p = 0; i < w * h; i++, p += ch) {
            int o = i * 4;
            switch (type) {
                case 0: out[o] = out[o + 1] = out[o + 2] = px[p]; out[o + 3] = (byte) 255; break;
                case 2: out[o] = px[p]; out[o + 1] = px[p + 1]; out[o + 2] = px[p + 2]; out[o + 3] = (byte) 255; break;
                case 3: {
                    int k = px[p] & 255;
                    if (k * 3 + 2 < palette.length) { out[o] = palette[k * 3]; out[o + 1] = palette[k * 3 + 1]; out[o + 2] = palette[k * 3 + 2]; }
                    out[o + 3] = trns != null && k < trns.length ? trns[k] : (byte) 255;
                    break;
                }
                case 4: out[o] = out[o + 1] = out[o + 2] = px[p]; out[o + 3] = px[p + 1]; break;
                default: out[o] = px[p]; out[o + 1] = px[p + 1]; out[o + 2] = px[p + 2]; out[o + 3] = px[p + 3]; break;
            }
        }
        return new Png(w, h, out);
    }

    private static void unfilter(byte[] raw, byte[] px, int stride, int h, int bpp) throws IOException {
        for (int y = 0; y < h; y++) {
            int f = raw[y * (stride + 1)] & 255, s = y * (stride + 1) + 1, d = y * stride, up = d - stride;
            for (int x = 0; x < stride; x++) {
                int a = x >= bpp ? px[d + x - bpp] & 255 : 0;
                int b = y > 0 ? px[up + x] & 255 : 0;
                int c = x >= bpp && y > 0 ? px[up + x - bpp] & 255 : 0;
                int v = raw[s + x] & 255;
                switch (f) {
                    case 0: break;
                    case 1: v += a; break;
                    case 2: v += b; break;
                    case 3: v += (a + b) >> 1; break;
                    case 4: {
                        int p = a + b - c, pa = Math.abs(p - a), pb = Math.abs(p - b), pc = Math.abs(p - c);
                        v += pa <= pb && pa <= pc ? a : pb <= pc ? b : c;
                        break;
                    }
                    default: throw new IOException("PNG filter " + f);
                }
                px[d + x] = (byte) v;
            }
        }
    }

    static int be32(byte[] b, int o) { return (b[o] & 255) << 24 | (b[o + 1] & 255) << 16 | (b[o + 2] & 255) << 8 | (b[o + 3] & 255); }

    /** The RGB bytes (3 a pixel) of this picture. */
    public byte[] rgb() {
        byte[] out = new byte[width * height * 3];
        for (int i = 0, j = 0; i < rgba.length; i += 4, j += 3) { out[j] = rgba[i]; out[j + 1] = rgba[i + 1]; out[j + 2] = rgba[i + 2]; }
        return out;
    }

    /**
     * Writes a PNG of 3 (RGB) or 4 (RGBA) bytes a pixel. Each row filtered with "Sub", fast deflate: the car loads
     * the .pvr next to it, so the PNG's size matters little.
     */
    public static void write(OutputStream out, byte[] px, int w, int h, int channels) throws IOException {
        if (channels != 3 && channels != 4) throw new IllegalArgumentException("channels");
        out.write(SIGNATURE);
        byte[] ihdr = new byte[13];
        put32(ihdr, 0, w); put32(ihdr, 4, h);
        ihdr[8] = 8; ihdr[9] = (byte) (channels == 4 ? 6 : 2);
        chunk(out, "IHDR", ihdr, ihdr.length);
        ByteArrayOutputStream z = new ByteArrayOutputStream(w * h * channels / 2 + 1024);
        Deflater def = new Deflater(3);
        try (DeflaterOutputStream dz = new DeflaterOutputStream(z, def, 64 * 1024)) {
            int stride = w * channels;
            byte[] row = new byte[stride + 1];
            row[0] = 1;   // Sub
            for (int y = 0; y < h; y++) {
                int s = y * stride;
                for (int x = 0; x < stride; x++) row[x + 1] = (byte) (px[s + x] - (x >= channels ? px[s + x - channels] : 0));
                dz.write(row);
            }
        } finally {
            def.end();
        }
        byte[] data = z.toByteArray();
        chunk(out, "IDAT", data, data.length);
        chunk(out, "IEND", new byte[0], 0);
    }

    public static byte[] encode(byte[] px, int w, int h, int channels) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try { write(b, px, w, h, channels); } catch (IOException e) { throw new IllegalStateException(e); }
        return b.toByteArray();
    }

    private static void chunk(OutputStream out, String type, byte[] data, int len) throws IOException {
        byte[] head = new byte[8];
        put32(head, 0, len);
        byte[] t = type.getBytes("ISO-8859-1");
        System.arraycopy(t, 0, head, 4, 4);
        out.write(head);
        Pvr.write(out, data, 0, len);
        CRC32 crc = new CRC32();
        crc.update(t);
        crc.update(data, 0, len);
        byte[] c = new byte[4];
        put32(c, 0, (int) crc.getValue());
        out.write(c);
    }

    private static void put32(byte[] b, int o, int v) { b[o] = (byte) (v >>> 24); b[o + 1] = (byte) (v >>> 16); b[o + 2] = (byte) (v >>> 8); b[o + 3] = (byte) v; }
}
