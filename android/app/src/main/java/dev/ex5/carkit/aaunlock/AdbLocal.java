package dev.ex5.carkit.aaunlock;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;

/**
 * A minimal ADB client, written for Carkit: it speaks to the head unit's own adbd over TCP (127.0.0.1:5566) the way
 * the laptop's adb does, so that Carkit can run a shell command (and through it /system/xbin/su) without the laptop.
 *
 * The protocol (AOSP system/core/adb, protocol.txt): 24-byte little-endian message headers (command, arg0, arg1, data
 * length, data checksum, command ^ 0xffffffff), then the data.
 *   CNXN(version, maxdata, "host::")  ->  CNXN (no key wanted)  or  AUTH(TOKEN, 0, 20 bytes)
 *   AUTH(SIGNATURE, 0, signature)     ->  CNXN (the key is in adb_keys)  or  AUTH(TOKEN) again (it is not)
 *   OPEN(local, 0, "shell:<command>") ->  OKAY(remote, local), then WRTE(remote, local, output) answered with
 *                                         OKAY(local, remote) each, then CLSE(remote, local) when the command ends.
 * Never sent: AUTH(RSAPUBLICKEY), which would make the head unit ask on its screen whether to allow this computer. A key
 * that is not authorised is an error here (AuthRefused); the laptop authorises Carkit's key instead.
 *
 * Only "shell:" (protocol v1: output only, no exit code): the scripts Carkit runs end with a line saying how they
 * ended. One command at a time; blocking; to be used on a thread of its own.
 */
public final class AdbLocal implements Closeable {
    static final int CNXN = 0x4e584e43, AUTH = 0x48545541, OPEN = 0x4e45504f, OKAY = 0x59414b4f, CLSE = 0x45534c43, WRTE = 0x45545257;
    static final int AUTH_TOKEN = 1, AUTH_SIGNATURE = 2;
    static final int VERSION = 0x01000001;
    static final int MAX_DATA = 256 * 1024;
    /** The longest output kept from one command (the scripts write a few lines). */
    static final int MAX_OUTPUT = 64 * 1024;

    /** adbd wants a key, and Carkit's key is not in its adb_keys (or there is no key). */
    public static final class AuthRefused extends IOException {
        AuthRefused(String m) { super(m); }
    }

    static final class Message {
        final int command, arg0, arg1;
        final byte[] data;
        Message(int command, int arg0, int arg1, byte[] data) { this.command = command; this.arg0 = arg0; this.arg1 = arg1; this.data = data; }
    }

    private final Socket socket;
    private final DataInputStream in;
    private final OutputStream out;
    private int nextLocalId = 1;
    private String banner = "";
    private boolean authUsed;

    private AdbLocal(Socket socket) throws IOException {
        this.socket = socket;
        this.in = new DataInputStream(socket.getInputStream());
        this.out = socket.getOutputStream();
    }

    /**
     * Connects and does the handshake. key may be null (then only an adbd that wants no key is accepted).
     * timeoutMs: for the connection and for each answer.
     */
    public static AdbLocal connect(String host, int port, AdbKey key, int timeoutMs) throws IOException {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(host, port), timeoutMs);
            s.setSoTimeout(timeoutMs);
            s.setTcpNoDelay(true);
            AdbLocal a = new AdbLocal(s);
            a.handshake(key);
            return a;
        } catch (IOException | RuntimeException e) {
            try { s.close(); } catch (IOException ignored) { }
            throw e;
        }
    }

    private void handshake(AdbKey key) throws IOException {
        write(CNXN, VERSION, MAX_DATA, "host::\0".getBytes(StandardCharsets.US_ASCII));
        boolean signed = false;
        while (true) {
            Message m = read();
            if (m.command == CNXN) {
                banner = new String(m.data, StandardCharsets.UTF_8).replace("\0", "");
                return;
            }
            if (m.command != AUTH || m.arg0 != AUTH_TOKEN) throw new IOException("unexpected answer to CNXN: " + name(m.command));
            if (key == null) throw new AuthRefused("adbd wants a key and Carkit has none");
            if (signed) throw new AuthRefused("adbd does not know Carkit's key (it is not in /data/misc/adb/adb_keys)");
            try {
                write(AUTH, AUTH_SIGNATURE, 0, key.sign(m.data));
            } catch (GeneralSecurityException e) {
                throw new IOException("signing adbd's token failed: " + e);
            }
            signed = true;
            authUsed = true;
        }
    }

    /** What adbd said about itself in its CNXN ("device::ro.product.name=...;features=..."). */
    public String banner() { return banner; }

    /** Whether the key had to be used (adbd asked for one). */
    public boolean authUsed() { return authUsed; }

    /**
     * Runs a command with "sh -c" as the shell user and returns what it wrote (stdout and stderr together).
     * maxMs: how long the whole command may take; the socket's timeout applies to each message as well.
     */
    public String shell(String command, long maxMs) throws IOException {
        int local = nextLocalId++;
        byte[] cmd = ("shell:" + command + "\0").getBytes(StandardCharsets.UTF_8);
        if (cmd.length > MAX_DATA) throw new IOException("command too long (" + cmd.length + " bytes)");
        write(OPEN, local, 0, cmd);
        long until = System.currentTimeMillis() + maxMs;
        int remote = 0;
        ByteArrayOutputStream text = new ByteArrayOutputStream();
        int timeoutWas = socket.getSoTimeout();
        while (true) {
            long left = until - System.currentTimeMillis();
            if (left <= 0) throw new SocketTimeoutException("the command did not end within " + (maxMs / 1000) + " s");
            // (a timeout in the middle of a message would leave the stream unreadable: so the whole time left is
            // given to each read, and a timeout ends the connection)
            socket.setSoTimeout((int) Math.min(Integer.MAX_VALUE, Math.max(1, left)));
            Message m = read();
            socket.setSoTimeout(timeoutWas);
            if (m.arg1 != local && m.command != CNXN) continue;     // (not for this stream)
            switch (m.command) {
                case OKAY:
                    remote = m.arg0;
                    break;
                case WRTE:
                    remote = m.arg0;
                    if (text.size() < MAX_OUTPUT) text.write(m.data, 0, Math.min(m.data.length, MAX_OUTPUT - text.size()));
                    write(OKAY, local, remote, new byte[0]);
                    break;
                case CLSE:
                    if (remote != 0) write(CLSE, local, remote, new byte[0]);
                    return new String(text.toByteArray(), StandardCharsets.UTF_8);
                default:
                    throw new IOException("unexpected message during the command: " + name(m.command));
            }
        }
    }

    @Override public void close() {
        try { socket.close(); } catch (IOException ignored) { }
    }

    // ------------------------------------------------------------------ messages

    void write(int command, int arg0, int arg1, byte[] data) throws IOException {
        ByteBuffer h = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
        h.putInt(command).putInt(arg0).putInt(arg1).putInt(data.length).putInt(checksum(data)).putInt(command ^ 0xffffffff);
        out.write(h.array());
        out.write(data);
        out.flush();
    }

    Message read() throws IOException {
        byte[] head = new byte[24];
        readFully(in, head);
        ByteBuffer h = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN);
        int command = h.getInt(), arg0 = h.getInt(), arg1 = h.getInt(), len = h.getInt();
        h.getInt();
        int magic = h.getInt();
        if (magic != (command ^ 0xffffffff)) throw new IOException("bad message from adbd (magic)");
        if (len < 0 || len > 1024 * 1024) throw new IOException("bad message from adbd (length " + len + ")");
        byte[] data = new byte[len];
        readFully(in, data);
        return new Message(command, arg0, arg1, data);
    }

    private static void readFully(InputStream in, byte[] b) throws IOException {
        int at = 0;
        while (at < b.length) {
            int n = in.read(b, at, b.length - at);
            if (n < 0) throw new EOFException("adbd closed the connection");
            at += n;
        }
    }

    static int checksum(byte[] data) {
        int sum = 0;
        for (byte b : data) sum += b & 0xff;
        return sum;
    }

    static String name(int command) {
        byte[] b = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(command).array();
        return new String(b, StandardCharsets.US_ASCII);
    }
}
