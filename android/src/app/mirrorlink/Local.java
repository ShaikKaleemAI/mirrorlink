package app.mirrorlink;

import java.io.*;
import java.net.*;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/**
 * "Nearby" mode, no internet: the sharing phone is its own relay for devices on the same Wi-Fi or hotspot, and a
 * viewing phone gets the viewer page from itself. Plain Java, so it can be tested on a computer.
 */
final class Local {
    static final int PORT = 47800, FIND = 47801, MAX = 6;

    interface Pages { byte[] get(String name) throws IOException; }

    private static Local running;
    final int port;
    private final Pages pages;
    private final String id = Crypto.randomHex(6);
    /** host:port of the nearby device this app's viewer is looking at */
    volatile String target = "";
    /** other devices are only let in while this phone is sharing */
    volatile boolean sharing;
    volatile String name = "Phone";
    private DatagramSocket finder;

    static synchronized Local start(Pages pages) throws IOException {
        if (running == null) running = new Local(pages, PORT);
        return running;
    }

    static synchronized void stopSharing() { if (running != null) running.sharing = false; }

    Local(Pages p, int port) throws IOException {
        pages = p;
        this.port = port;
        final ServerSocket server = new ServerSocket();
        server.setReuseAddress(true);
        server.bind(new InetSocketAddress(port));
        thread("local", new Runnable() { public void run() {
            while (true) {
                try {
                    final Socket s = server.accept();
                    thread("client", new Runnable() { public void run() {
                        try { serve(s); } catch (Exception ignored) { }
                        close(s);
                    } });
                } catch (IOException e) { return; }
            }
        } });
        try {
            finder = new DatagramSocket(null);
            finder.setReuseAddress(true);
            finder.bind(new InetSocketAddress(FIND));
            thread("announce", new Runnable() { public void run() { announce(); } });
        } catch (IOException e) { finder = null; } // others can still type the address
    }

    private static void thread(String name, Runnable r) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        t.start();
    }

    private static void close(Closeable c) { try { if (c != null) c.close(); } catch (IOException ignored) { } }

    private static boolean nearby(InetAddress a) { return a.isSiteLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress(); }

    /* ---- finding each other ---- */
    private void announce() {
        byte[] buf = new byte[64];
        while (true) {
            try {
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                finder.receive(p);
                String m = new String(p.getData(), 0, p.getLength(), "UTF-8");
                if (!sharing || !m.startsWith("MLQ1 ") || m.substring(5).equals(id) || !nearby(p.getAddress())) continue;
                byte[] a = ("MLA1 " + port + " " + name).getBytes("UTF-8");
                finder.send(new DatagramPacket(a, a.length, p.getSocketAddress()));
            } catch (IOException e) { return; }
        }
    }

    /** nearby devices that are sharing, as {name, host:port} */
    List<String[]> discover(int wait) {
        List<String[]> out = new ArrayList<>();
        DatagramSocket s = null;
        try {
            s = new DatagramSocket();
            s.setBroadcast(true);
            byte[] q = ("MLQ1 " + id).getBytes("UTF-8");
            Set<InetAddress> everyone = new HashSet<>();
            everyone.add(InetAddress.getByName("255.255.255.255"));
            for (NetworkInterface i : Collections.list(NetworkInterface.getNetworkInterfaces()))
                if (i.isUp() && !i.isLoopback()) for (InterfaceAddress a : i.getInterfaceAddresses())
                    if (a.getBroadcast() != null && a.getAddress().isSiteLocalAddress()) everyone.add(a.getBroadcast());
            for (InetAddress to : everyone)
                try { s.send(new DatagramPacket(q, q.length, to, FIND)); } catch (IOException ignored) { }
            long end = System.currentTimeMillis() + wait;
            Set<String> seen = new HashSet<>();
            byte[] buf = new byte[300];
            for (long left; out.size() < 20 && (left = end - System.currentTimeMillis()) > 0; ) {
                s.setSoTimeout((int) left);
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                s.receive(p);
                String[] m = new String(p.getData(), 0, p.getLength(), "UTF-8").split(" ", 3);
                if (m.length != 3 || !m[0].equals("MLA1") || !m[1].matches("\\d{1,5}") || !nearby(p.getAddress())) continue;
                String at = p.getAddress().getHostAddress() + ":" + m[1];
                if (seen.add(m[2])) out.add(new String[] { m[2], at });
            }
        } catch (IOException ignored) { // the wait is over
        } finally { if (s != null) s.close(); }
        return out;
    }

    /** this device's addresses on Wi-Fi or its own hotspot, not mobile data or a VPN */
    static List<String> addresses() {
        List<String> first = new ArrayList<>(), rest = new ArrayList<>();
        try {
            for (NetworkInterface i : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                String n = i.getName();
                if (!i.isUp() || i.isLoopback() || n.matches("(rmnet|ccmni|tun|ppp|clat|dummy|v4-|docker|veth|br-).*")) continue;
                for (InetAddress a : Collections.list(i.getInetAddresses()))
                    if (a instanceof Inet4Address && a.isSiteLocalAddress())
                        (n.matches("(wlan|ap|swlan|softap).*") ? first : rest).add(a.getHostAddress());
            }
        } catch (SocketException ignored) { }
        first.addAll(rest);
        return first;
    }

    /** what a typed code unlocks on the device that shows it: "room.kid.key", or null if the code is not there */
    static String lookup(String at, String code) throws Exception {
        final String[] c = Crypto.fromCode(code);
        final String[] link = new String[1];
        final CountDownLatch done = new CountDownLatch(1);
        Ws ws = new Ws("http://" + at, new Ws.Listener() {
            public void open(Ws s) { s.send("{\"type\":\"lookup\",\"id\":\"" + c[0] + "\"}"); }
            public void text(Ws s, String text) {
                try {
                    JSONObject m = new JSONObject(text);
                    link[0] = m.getString("type").equals("found") ? Crypto.unseal(c[1], "c", m.getJSONObject("box")).getString("link") : "";
                } catch (Exception e) { link[0] = ""; }
                done.countDown();
            }
            public void closed(Ws s) { done.countDown(); }
        });
        done.await(8, TimeUnit.SECONDS);
        ws.close();
        if (link[0] == null) throw new IOException("that device cannot be reached");
        return link[0].matches("[a-f0-9]{32}\\.[a-f0-9]{16}\\.[a-f0-9]{64}") ? link[0] : null;
    }

    /* ---- the web side ---- */
    private void serve(Socket s) throws Exception {
        s.setSoTimeout(50000);
        s.setTcpNoDelay(true);
        DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream()));
        OutputStream out = s.getOutputStream();
        String[] first = line(in).split(" ");
        Map<String, String> head = new HashMap<>();
        for (String l; !(l = line(in)).isEmpty(); ) {
            int c = l.indexOf(':');
            if (c > 0) head.put(l.substring(0, c).toLowerCase(Locale.ROOT), l.substring(c + 1).trim());
            if (head.size() > 60) return;
        }
        if (first.length < 2 || !first[0].equals("GET")) return;
        boolean own = s.getInetAddress().isLoopbackAddress();
        String path = first[1].split("\\?")[0], origin = head.get("origin"), key = head.get("sec-websocket-key");
        if (path.equals("/ws") && key != null) {
            // our viewer page sends an origin; the other app's connections do not
            if (origin != null && (!own || !origin.equals("http://127.0.0.1:" + port))) { reply(out, "403 Forbidden", "text/plain", new byte[0]); return; }
            if (origin != null && !target.isEmpty()) { splice(s, in, out, key, target); return; }
            if (!own && !sharing) return;
            String accept = Crypto.base64(MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes("US-ASCII")));
            out.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: " + accept + "\r\n\r\n").getBytes("US-ASCII"));
            out.flush();
            relay(s, in, out);
            return;
        }
        // pages are only for this phone's own screen
        if (!own || !("127.0.0.1:" + port).equals(head.get("host"))) { reply(out, "404 Not Found", "text/plain", new byte[0]); return; }
        if (path.equals("/config")) reply(out, "200 OK", "application/json", ("{\"ice\":[],\"turn\":\"ready\",\"max\":" + MAX + "}").getBytes("UTF-8"));
        else if (path.equals("/view")) reply(out, "200 OK", "text/html; charset=utf-8", pages.get("view.html"));
        else if (path.equals("/style.css")) reply(out, "200 OK", "text/css", pages.get("style.css"));
        else if (path.equals("/secure.js")) reply(out, "200 OK", "text/javascript", pages.get("secure.js"));
        else if (path.equals("/files")) reply(out, "200 OK", "text/html; charset=utf-8", pages.get("files.html"));
        else if (path.equals("/qr.js")) reply(out, "200 OK", "text/javascript", pages.get("qr.js"));
        else if (path.equals("/jsqr.js")) reply(out, "200 OK", "text/javascript", pages.get("jsqr.js"));
        else reply(out, "404 Not Found", "text/plain", new byte[0]);
    }

    private static void reply(OutputStream out, String status, String type, byte[] body) throws IOException {
        out.write(("HTTP/1.1 " + status + "\r\nContent-Type: " + type + "\r\nContent-Length: " + body.length
                + "\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n").getBytes("US-ASCII"));
        out.write(body);
        out.flush();
    }

    private static String line(InputStream in) throws IOException {
        StringBuilder b = new StringBuilder();
        for (int c; (c = in.read()) != '\n'; ) {
            if (c < 0 || b.length() > 8000) throw new EOFException();
            if (c != '\r') b.append((char) c);
        }
        return b.toString();
    }

    // passes the viewer page's connection on to the nearby device, byte for byte
    private void splice(final Socket near, final InputStream nearIn, OutputStream nearOut, String key, String to) throws IOException {
        int colon = to.lastIndexOf(':');
        final Socket far = new Socket();
        try {
            far.connect(new InetSocketAddress(to.substring(0, colon), Integer.parseInt(to.substring(colon + 1))), 6000);
            far.setTcpNoDelay(true);
            far.setSoTimeout(50000);
            near.setSoTimeout(0);
            final OutputStream farOut = far.getOutputStream();
            farOut.write(("GET /ws HTTP/1.1\r\nHost: " + to + "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: " + key
                    + "\r\nSec-WebSocket-Version: 13\r\n\r\n").getBytes("US-ASCII"));
            farOut.flush();
            thread("up", new Runnable() { public void run() {
                try { pipe(nearIn, farOut); } catch (IOException ignored) { }
                close(far);
            } });
            pipe(far.getInputStream(), nearOut);
        } finally { close(far); }
    }

    private static void pipe(InputStream from, OutputStream into) throws IOException {
        byte[] buf = new byte[8192];
        for (int n; (n = from.read(buf)) > 0; ) { into.write(buf, 0, n); into.flush(); }
    }

    /* ---- the same blind relay as server.js: it passes encrypted boxes between two ends and keeps nothing ---- */
    private static final class Peer {
        final Socket socket;
        final OutputStream out;
        Peer(Socket s, OutputStream o) { socket = s; out = o; }

        synchronized void frame(int op, byte[] data) {
            try {
                ByteArrayOutputStream f = new ByteArrayOutputStream();
                f.write(128 | op);
                if (data.length < 126) f.write(data.length);
                else if (data.length < 65536) { f.write(126); f.write(data.length >> 8); f.write(data.length); }
                else { f.write(127); for (int i = 56; i >= 0; i -= 8) f.write((int) ((long) data.length >> i)); }
                f.write(data);
                out.write(f.toByteArray());
                out.flush();
            } catch (IOException e) { Local.close(socket); }
        }

        void send(JSONObject m) {
            try { frame(1, m.toString().getBytes("UTF-8")); } catch (UnsupportedEncodingException ignored) { }
        }

        void bye(String type) {
            send(json("type", type));
            Local.close(socket);
        }
    }

    private static JSONObject json(Object... pairs) {
        JSONObject o = new JSONObject();
        try { for (int i = 0; i < pairs.length; i += 2) o.put((String) pairs[i], pairs[i + 1]); } catch (org.json.JSONException ignored) { }
        return o;
    }

    private static final class Room {
        Peer host;
        String owner;
        final Map<String, Peer> viewers = new HashMap<>();
        final List<String> codes = new ArrayList<>();
    }

    private final Map<String, Room> rooms = new HashMap<>();
    private final Map<String, JSONObject> codes = new HashMap<>();
    private final Map<String, Integer> lookups = new HashMap<>();
    private long lookupsFrom;
    private final SecureRandom random = new SecureRandom();
    private final Timer pings = new Timer("ping", true);

    private static boolean hex(String s) { return s.matches("[a-f0-9]{32}"); }

    private void relay(Socket s, DataInputStream in, OutputStream out) throws Exception {
        final Peer p = new Peer(s, out);
        TimerTask ping = new TimerTask() { public void run() { p.frame(9, new byte[0]); } };
        pings.schedule(ping, 15000, 15000);
        String role = "", room = "", me = "";
        long window = 0;
        int count = 0;
        try {
            ByteArrayOutputStream message = new ByteArrayOutputStream();
            while (true) {
                int first = in.readUnsignedByte(), second = in.readUnsignedByte();
                long n = second & 127;
                if (n == 126) n = in.readUnsignedShort(); else if (n == 127) n = in.readLong();
                if (n < 0 || n > 128 * 1024 || (second & 128) == 0) return;
                byte[] mask = new byte[4];
                in.readFully(mask);
                byte[] data = new byte[(int) n];
                in.readFully(data);
                for (int i = 0; i < data.length; i++) data[i] ^= mask[i % 4];
                int op = first & 15;
                if (op == 8) return;
                if (op == 9) { p.frame(10, data); continue; }
                if (op > 2) continue;
                message.write(data);
                if (message.size() > 128 * 1024) return;
                if ((first & 128) == 0) continue;
                String text = message.toString("UTF-8");
                message.reset();
                if (System.currentTimeMillis() - window > 1000) { window = System.currentTimeMillis(); count = 0; }
                if (++count > 200) return;
                JSONObject m;
                try { m = new JSONObject(text); } catch (org.json.JSONException e) { continue; }
                String type = m.optString("type"), id = m.optString("id");
                if (role.isEmpty()) {
                    if (type.equals("lookup")) {
                        JSONObject box;
                        boolean slow;
                        synchronized (rooms) {
                            if (System.currentTimeMillis() - lookupsFrom > 60000) { lookupsFrom = System.currentTimeMillis(); lookups.clear(); }
                            String who = s.getInetAddress().getHostAddress();
                            int tries = lookups.containsKey(who) ? lookups.get(who) + 1 : 1;
                            lookups.put(who, tries);
                            slow = tries > 30;
                            box = codes.get(id);
                        }
                        p.send(slow ? json("type", "slow") : box != null ? json("type", "found", "box", box) : json("type", "unknown"));
                        return;
                    }
                    String name = m.optString("room");
                    if (!hex(name)) return;
                    if (type.equals("host") && hex(m.optString("owner"))) {
                        List<Peer> gone = new ArrayList<>();
                        synchronized (rooms) {
                            Room old = rooms.get(name);
                            if (old != null && !old.owner.equals(m.optString("owner"))) return;
                            if (old != null) { gone.addAll(old.viewers.values()); gone.add(old.host); codes.keySet().removeAll(old.codes); }
                            Room r = new Room();
                            r.host = p;
                            r.owner = m.optString("owner");
                            rooms.put(name, r);
                        }
                        for (Peer g : gone) g.bye("away");
                        role = "host";
                        room = name;
                        p.send(json("type", "ready"));
                        continue;
                    }
                    if (type.equals("join")) {
                        Peer host = null;
                        boolean full = false;
                        synchronized (rooms) {
                            Room r = rooms.get(name);
                            if (r != null && !(full = r.viewers.size() >= MAX * 2)) {
                                me = Crypto.randomHex(8);
                                r.viewers.put(me, p);
                                host = r.host;
                            }
                        }
                        if (host == null) { p.bye(full ? "full" : "away"); return; }
                        role = "viewer";
                        room = name;
                        host.send(json("type", "join", "id", me, "box", m.opt("box")));
                        continue;
                    }
                    return;
                }
                Peer host, viewer;
                synchronized (rooms) {
                    Room r = rooms.get(room);
                    if (r == null) continue;
                    host = r.host;
                    viewer = r.viewers.get(id);
                    if (role.equals("host") && type.equals("code")) {
                        JSONObject box = m.optJSONObject("box");
                        if (hex(id) && box != null && box.toString().length() <= 1000 && !codes.containsKey(id)) {
                            codes.put(id, box);
                            r.codes.add(id);
                            while (r.codes.size() > 2) codes.remove(r.codes.remove(0));
                        }
                        continue;
                    }
                }
                if (role.equals("viewer") && type.equals("signal")) host.send(json("type", "signal", "id", me, "box", m.opt("box")));
                if (role.equals("host") && viewer != null) {
                    if (type.equals("signal")) viewer.send(json("type", "signal", "box", m.opt("box")));
                    else if (type.equals("close")) close(viewer.socket);
                    else if (type.equals("unknown") || type.equals("full")) viewer.bye(type);
                }
            }
        } finally {
            ping.cancel();
            List<Peer> away = new ArrayList<>();
            Peer host = null;
            synchronized (rooms) {
                Room r = rooms.get(room);
                if (r != null && role.equals("host") && r.host == p) {
                    away.addAll(r.viewers.values());
                    codes.keySet().removeAll(r.codes);
                    rooms.remove(room);
                }
                if (r != null && role.equals("viewer") && r.viewers.get(me) == p) { r.viewers.remove(me); host = r.host; }
            }
            for (Peer v : away) v.bye("away");
            if (host != null) host.send(json("type", "left", "id", me));
        }
    }
}
