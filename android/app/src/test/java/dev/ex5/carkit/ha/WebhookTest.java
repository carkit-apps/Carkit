package dev.ex5.carkit.ha;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.Test;

/** One message to the webhook, against a small server on this computer: what goes out, what counts as taken, and that the address stays secret. */
public class WebhookTest {
    private static final String SECRET = "5ecret5ecret5ecret";

    /** Answers every request with the same text; null = never. */
    private static final class Server implements AutoCloseable {
        final ServerSocket socket = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
        final List<String> requests = Collections.synchronizedList(new ArrayList<>());
        Server(String answer) throws IOException {
            Thread t = new Thread(() -> {
                try {
                    for (;;) {
                        Socket s = socket.accept();
                        requests.add(read(s.getInputStream()));
                        if (answer == null) continue;
                        s.getOutputStream().write(answer.getBytes(StandardCharsets.ISO_8859_1));
                        s.close();
                    }
                } catch (IOException ended) { }
            });
            t.setDaemon(true);
            t.start();
        }
        static String read(InputStream in) throws IOException {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            int c;
            while ((c = in.read()) >= 0) {
                b.write(c);
                String s = b.toString("UTF-8");
                int end = s.indexOf("\r\n\r\n");
                if (end < 0) continue;
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?i)content-length: (\\d+)").matcher(s);
                if (!m.find() || b.size() >= s.substring(0, end + 4).getBytes(StandardCharsets.UTF_8).length + Integer.parseInt(m.group(1))) break;
            }
            return b.toString("UTF-8");
        }
        HttpURLConnection open() throws IOException { return (HttpURLConnection) new URL("http://127.0.0.1:" + socket.getLocalPort() + "/api/webhook/" + SECRET).openConnection(); }
        @Override public void close() throws IOException { socket.close(); }
    }

    private static String send(Server s) throws IOException { return new Webhook().send(s.open(), "{\"v\":1}", "0.13.0", 1_000); }

    @Test public void what_goes_out() throws Exception {
        try (Server s = new Server("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n")) {
            assertNull(send(s));
            assertEquals(1, s.requests.size());
            String r = s.requests.get(0);
            assertTrue(r, r.startsWith("POST /api/webhook/" + SECRET + " HTTP/1.1\r\n"));
            assertTrue(r, r.contains("Content-Type: application/json\r\n"));
            assertTrue("nothing about the car or its Android", r.contains("User-Agent: Carkit/0.13.0\r\n"));
            assertTrue(r, r.endsWith("\r\n\r\n{\"v\":1}"));
        }
    }

    @Test public void a_redirect_is_not_followed() throws Exception {
        try (Server other = new Server("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n")) {
            for (int code : new int[] { 301, 302, 303, 307, 308 }) {
                try (Server s = new Server("HTTP/1.1 " + code + " Elsewhere\r\nLocation: http://127.0.0.1:" + other.socket.getLocalPort() + "/x\r\nContent-Length: 0\r\n\r\n")) {
                    assertEquals("the server answered " + code + " (go to another address), which Carkit doesn't follow", send(s));
                }
            }
            assertEquals(0, other.requests.size());
        }
    }

    @Test public void other_answers_are_failures_and_the_body_counts_for_nothing() throws Exception {
        for (int code : new int[] { 400, 401, 403, 404, 405, 500, 502 }) {
            try (Server s = new Server("HTTP/1.1 " + code + " No\r\nContent-Length: 40\r\n\r\n{\"command\":\"door_lock\",\"value\":\"UNLOCK\"}")) {
                assertEquals("the server answered " + code, send(s));
            }
        }
        try (Server s = new Server("HTTP/1.1 200 OK\r\nContent-Length: 40\r\n\r\n{\"command\":\"door_lock\",\"value\":\"UNLOCK\"}")) { assertNull(send(s)); }
    }

    /** Else Android keeps the connection's record and a thread for it, though the socket is closed. */
    @Test public void the_answer_is_closed_unread_and_only_once_there_is_one() throws Exception {
        for (int code : new int[] { 200, 302, 404, 500, 0 }) {          // 0 = no answer
            int[] seen = new int[3];                                     // closed, read, streams asked for
            InputStream body = new InputStream() {
                @Override public int read() { seen[1]++; return 'x'; }
                @Override public void close() { seen[0]++; }
            };
            String why = new Webhook().send(new HttpURLConnection(new URL("http://127.0.0.1/")) {
                @Override public void connect() { }
                @Override public void disconnect() { }
                @Override public boolean usingProxy() { return false; }
                @Override public java.io.OutputStream getOutputStream() { return new ByteArrayOutputStream(); }
                @Override public int getResponseCode() throws IOException { if (code == 0) throw new java.net.SocketTimeoutException(); return code; }
                @Override public InputStream getErrorStream() { seen[2]++; return code >= 400 ? body : null; }
                @Override public InputStream getInputStream() throws IOException { seen[2]++; if (code >= 400) throw new IOException(); return body; }
            }, "{}", "0.13.0", 1_000);
            assertEquals(code == 200, why == null);
            assertEquals("closed after " + code, code == 0 ? 0 : 1, seen[0]);
            assertEquals("read after " + code, 0, seen[1]);
            if (code == 0) assertEquals("nothing asked for without an answer", 0, seen[2]);
        }
    }

    @Test(timeout = 20_000) public void a_server_that_never_answers() throws Exception {
        try (Server s = new Server(null)) { assertEquals("no answer in time", send(s)); }
    }

    @Test public void plain_http_is_never_sent() throws Exception {
        try (Server s = new Server("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n")) {
            assertEquals("the address can't be used", new Webhook().post("http://127.0.0.1:" + s.socket.getLocalPort() + "/api/webhook/" + SECRET, "{}", "0.13.0"));
            Thread.sleep(100);
            assertEquals(0, s.requests.size());
        }
    }

    @Test public void a_certificate_the_system_does_not_know_is_refused() throws Exception {
        for (String cert : new String[] { "self", "name" }) {
            try (TlsCerts.Server s = new TlsCerts.Server(TlsCerts.Kind.TLS, cert)) {
                assertEquals("the server's certificate isn't trusted", new Webhook().post("https://localhost:" + s.port + "/api/webhook/" + SECRET, "{}", "0.13.0"));
                assertEquals(0, s.bytes().length);
            }
        }
    }

    @Test public void no_reason_holds_the_address() {
        String a = "https://home.example.com/api/webhook/" + SECRET;
        Exception[] all = { new java.net.UnknownHostException("home.example.com"), new java.net.MalformedURLException(a), new java.io.FileNotFoundException(a), new IOException(a),
                new java.net.ConnectException(a), new java.net.SocketTimeoutException(a), new javax.net.ssl.SSLException(a), new javax.net.ssl.SSLPeerUnverifiedException("Hostname home.example.com not verified"),
                new IllegalArgumentException(a), new SecurityException(a) };
        for (Exception e : all) {
            String w = Webhook.why(e);
            assertFalse(w, w.isEmpty() || w.contains("example") || w.contains(SECRET) || w.contains("http"));
        }
    }

    /** The address is read in as few places as the password, and in none that writes it down. */
    @Test public void the_address_is_used_only_to_send() throws Exception {
        File root = new File("src/main/java");
        assertTrue(root.getAbsolutePath(), root.isDirectory());
        List<String> found = new ArrayList<>();
        try (Stream<java.nio.file.Path> files = Files.walk(root.toPath())) {
            for (java.nio.file.Path p : files.filter(x -> x.toString().endsWith(".java")).collect(Collectors.toList())) {
                for (String line : Files.readAllLines(p)) {
                    if (!line.contains("awayUrl()") && !line.contains("\"awayUrl\"")) continue;
                    found.add(p.getFileName() + ": " + line.trim());
                    assertFalse(line, line.contains("log(") || line.contains("AppLog") || line.contains("f.put("));
                }
            }
        }
        List<String> where = found.stream().map(x -> x.substring(0, x.indexOf(':'))).distinct().sorted().collect(Collectors.toList());
        assertEquals("[HaLink.java, HaService.java, HaSettings.java]", where.toString());
    }
}
