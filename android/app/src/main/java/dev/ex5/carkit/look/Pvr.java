package dev.ex5.carkit.look;

import java.io.DataInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;

/**
 * An uncompressed PVR v3 texture as the car has it (Carstick's Pvr): the header and its metadata kept byte for byte,
 * the first level's pixels, and writers that make a new texture with the same header. The writers stream: the
 * normal map is 33 MB, more than an app should hold at once.
 */
public final class Pvr {
    public byte[] header;   // 52 bytes + metadata
    public int width, height, mips, bytesPerPixel;
    public long size;
    public byte[] level0;   // the first level's pixels (null when not read)

    public static Pvr read(File f, boolean withLevel0) throws IOException {
        try (InputStream in = new FileInputStream(f)) { return read(in, f.length(), f.getName(), withLevel0); }
    }

    public static Pvr read(InputStream in, long length, String name, boolean withLevel0) throws IOException {
        DataInputStream d = new DataInputStream(in);
        byte[] h = new byte[52];
        try { d.readFully(h); } catch (EOFException e) { throw new IOException(name + " is not a PVR v3 texture."); }
        if (le32(h, 0) != 0x03525650) throw new IOException(name + " is not a PVR v3 texture.");
        int meta = le32(h, 48);
        if (meta < 0 || meta > 1 << 20) throw new IOException(name + ": its metadata size is not believable.");
        Pvr p = new Pvr();
        p.header = new byte[52 + meta];
        System.arraycopy(h, 0, p.header, 0, 52);
        try { d.readFully(p.header, 52, meta); } catch (EOFException e) { throw new IOException(name + " is cut short."); }
        p.size = length;
        p.height = le32(h, 24);
        p.width = le32(h, 28);
        p.mips = le32(h, 44);
        int high = le32(h, 12);
        int bits = (h[12] & 255) + (h[13] & 255) + (h[14] & 255) + (h[15] & 255);
        if (high == 0 || bits % 8 != 0) throw new IOException(name + ": not an uncompressed PVR.");
        p.bytesPerPixel = bits / 8;
        if (p.width <= 0 || p.height <= 0 || p.width > 8192 || p.height > 8192 || p.mips < 1 || p.mips > 16) throw new IOException(name + ": its size is not believable.");
        long expect = p.header.length;
        for (int i = 0; i < p.mips; i++) expect += (long) Math.max(1, p.width >> i) * Math.max(1, p.height >> i) * p.bytesPerPixel;
        if (expect != length) throw new IOException(name + ": " + length + " bytes where its header says " + expect + ".");
        if (withLevel0) {
            p.level0 = new byte[p.width * p.height * p.bytesPerPixel];
            try { d.readFully(p.level0); } catch (EOFException e) { throw new IOException(name + " is cut short."); }
        }
        return p;
    }

    /** The size the header (with its metadata) says the whole file has. */
    public static long expectedSize(byte[] header) {
        int w = le32(header, 28), h = le32(header, 24), mips = le32(header, 44);
        int bits = (header[12] & 255) + (header[13] & 255) + (header[14] & 255) + (header[15] & 255);
        long n = header.length;
        for (int i = 0; i < mips && i < 16; i++) n += (long) Math.max(1, w >> i) * Math.max(1, h >> i) * (bits / 8);
        return n;
    }

    /** A texture known by its header only (kept from the car's file): enough to write a new one like it. */
    public static Pvr fromHeader(byte[] header, String name) throws IOException {
        if (header.length < 52) throw new IOException(name + ": header cut short");
        int meta = le32(header, 48);
        if (meta < 0 || header.length != 52 + meta) throw new IOException(name + ": header has the wrong length");
        return read(new java.io.ByteArrayInputStream(header), expectedSize(header), name, false);
    }

    static int le32(byte[] b, int o) { return (b[o] & 255) | (b[o + 1] & 255) << 8 | (b[o + 2] & 255) << 16 | (b[o + 3] & 255) << 24; }

    /**
     * A new texture with this one's header: the given RGB888 first level, then each mip level box-filtered from the
     * one above it (as the car's own files are made). Rows are shared out over the pool when one is given.
     */
    public void writeRgb(byte[] rgb, OutputStream out, ExecutorService pool) throws IOException {
        if (bytesPerPixel != 3) throw new IOException("Only RGB888 textures are written.");
        if (rgb.length != width * height * 3) throw new IOException("The picture is not " + width + "x" + height + ".");
        long written = 0;
        write(out, header, 0, header.length); written += header.length;
        int w = width, h = height;
        byte[] cur = rgb;
        write(out, cur, 0, w * h * 3); written += (long) w * h * 3;
        for (int m = 1; m < mips; m++) {
            final int nw = Math.max(1, w >> 1), nh = Math.max(1, h >> 1), cw = w, ch = h;
            final byte[] next = new byte[nw * nh * 3], src = cur;
            Rows.run(pool, nh, y -> {
                int y0 = Math.min(ch - 1, y * 2), y1 = Math.min(ch - 1, y * 2 + 1);
                for (int x = 0; x < nw; x++) {
                    int x0 = Math.min(cw - 1, x * 2), x1 = Math.min(cw - 1, x * 2 + 1);
                    for (int c = 0; c < 3; c++)
                        next[(y * nw + x) * 3 + c] = (byte) (((src[(y0 * cw + x0) * 3 + c] & 255) + (src[(y0 * cw + x1) * 3 + c] & 255)
                                + (src[(y1 * cw + x0) * 3 + c] & 255) + (src[(y1 * cw + x1) * 3 + c] & 255) + 2) >> 2);
                }
            });
            write(out, next, 0, next.length); written += next.length;
            cur = next; w = nw; h = nh;
        }
        if (written != size) throw new IOException("The new texture has " + written + " bytes, the car's has " + size + ".");
    }

    /** Big arrays in pieces: a stream asked to write 12 MB at once may want a native buffer that large. */
    static void write(OutputStream out, byte[] b, int off, int len) throws IOException {
        while (len > 0) {
            int n = Math.min(len, 256 * 1024);
            out.write(b, off, n);
            off += n; len -= n;
        }
    }

    /** A texture with this one's header where every pixel of every level is the same bytes. */
    public void writeSolid(byte[] pixel, OutputStream out) throws IOException {
        if (pixel.length != bytesPerPixel) throw new IllegalArgumentException("pixel");
        out.write(header);
        long body = size - header.length;
        int per = 64 * 1024 / bytesPerPixel;
        byte[] chunk = new byte[per * bytesPerPixel];
        for (int i = 0; i < chunk.length; i += bytesPerPixel) System.arraycopy(pixel, 0, chunk, i, bytesPerPixel);
        long left = body - body % bytesPerPixel;
        while (left > 0) {
            int n = (int) Math.min(chunk.length, left);
            out.write(chunk, 0, n);
            left -= n;
        }
        // (a body that is not whole pixels: the last bytes stay zero, as Carstick's array leaves them)
        for (long i = body % bytesPerPixel; i > 0; i--) out.write(0);
    }
}
