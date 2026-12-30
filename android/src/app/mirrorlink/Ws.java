package app.mirrorlink;

import java.io.*;
import java.net.*;
import java.security.SecureRandom;
import javax.net.ssl.*;

/** Small WebSocket client (RFC 6455), so the app needs no extra library. */
final class Ws {
    interface Listener { void open(Ws ws); void text(Ws ws, String s); void closed(Ws ws); }

    private final Listener listener;
    private Socket socket;
    private OutputStream out;
    private volatile boolean done;
    private final SecureRandom random = new SecureRandom();

    Ws(final String site, Listener l) {
        listener = l;
        new Thread("ws") { public void run() {
            try { read(URI.create(site)); } catch (Exception e) { /* reported below */ }
            close();
            listener.closed(Ws.this);
        } }.start();
    }

    private void read(URI u) throws Exception {
        boolean tls = "https".equals(u.getScheme());
        int port = u.getPort() > 0 ? u.getPort() : tls ? 443 : 80;
        Socket s = new Socket();
        s.connect(new InetSocketAddress(u.getHost(), port), 20000);
        if (tls) {
            SSLSocket ssl = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault()).createSocket(s, u.getHost(), port, true);
            SSLParameters p = ssl.getSSLParameters();
            // check the certificate belongs to this site (the method is newer than the build tools, so it is called by name)
            SSLParameters.class.getMethod("setEndpointIdentificationAlgorithm", String.class).invoke(p, "HTTPS");
            ssl.setSSLParameters(p);
            ssl.startHandshake();
            s = ssl;
        }
        synchronized (this) { if (done) { s.close(); return; } socket = s; }
        s.setSoTimeout(90000); // the server pings every 15 s
        DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream()));
        out = s.getOutputStream();
        byte[] key = new byte[16];
        random.nextBytes(key);
        String host = u.getHost() + (u.getPort() > 0 ? ":" + port : "");
        out.write(("GET /ws HTTP/1.1\r\nHost: " + host + "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: "
                + Crypto.base64(key) + "\r\nSec-WebSocket-Version: 13\r\n\r\n").getBytes("US-ASCII"));
        out.flush();
        String status = line(in);
        if (!status.contains(" 101 ")) throw new IOException(status);
        while (!line(in).isEmpty()) { }
        listener.open(this);
        ByteArrayOutputStream message = new ByteArrayOutputStream();
        while (!done) {
            int first = in.readUnsignedByte(), second = in.readUnsignedByte();
            long n = second & 127;
            if (n == 126) n = in.readUnsignedShort(); else if (n == 127) n = in.readLong();
            if (n < 0 || n > 1 << 20) throw new IOException("frame too large");
            byte[] data = new byte[(int) n];
            in.readFully(data);
            int op = first & 15;
            if (op == 8) return;
            if (op == 9) { frame(10, data); continue; }
            if (op > 2) continue;
            message.write(data);
            if (message.size() > 1 << 20) throw new IOException("message too large");
            if ((first & 128) != 0) { listener.text(this, message.toString("UTF-8")); message.reset(); }
        }
    }

    private static String line(InputStream in) throws IOException {
        StringBuilder b = new StringBuilder();
        for (int c; (c = in.read()) != '\n'; ) {
            if (c < 0 || b.length() > 4000) throw new EOFException();
            if (c != '\r') b.append((char) c);
        }
        return b.toString();
    }

    private synchronized void frame(int op, byte[] data) throws IOException {
        if (out == null || done) return;
        ByteArrayOutputStream f = new ByteArrayOutputStream();
        f.write(128 | op);
        if (data.length < 126) f.write(128 | data.length);
        else if (data.length < 65536) { f.write(128 | 126); f.write(data.length >> 8); f.write(data.length); }
        else { f.write(128 | 127); for (int i = 56; i >= 0; i -= 8) f.write((int) ((long) data.length >> i)); }
        byte[] mask = new byte[4];
        random.nextBytes(mask);
        f.write(mask);
        for (int i = 0; i < data.length; i++) f.write(data[i] ^ mask[i % 4]);
        out.write(f.toByteArray());
        out.flush();
    }

    void send(String s) {
        try { frame(1, s.getBytes("UTF-8")); } catch (IOException e) { close(); }
    }

    synchronized void close() {
        done = true;
        try { if (socket != null) socket.close(); } catch (IOException ignored) { }
    }
}
