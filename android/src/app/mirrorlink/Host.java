package app.mirrorlink;

import java.util.*;
import java.util.concurrent.*;
import org.json.*;

/**
 * The sharing side of MirrorLink, speaking the same protocol as public/index.html.
 * Plain Java (no Android classes) so it can be tested on a computer. Everything runs on one thread.
 */
final class Host implements Ws.Listener {
    /** true in the edition of the app that is able to control the phone */
    static volatile boolean controlEdition;

    interface Peer { void offer(); void answer(String sdp); void ice(JSONObject candidate); void send(String s); void quality(String q); void close(); }
    interface PeerEvents { void sdp(String sdp); void ice(JSONObject candidate); void open(); void message(String s); void state(String state); }
    interface Device {
        Peer newPeer(PeerEvents events) throws Exception;
        /** true if remote control is switched on in the phone's settings */
        boolean canControl();
        /** true if the phone's sound is being shared */
        boolean sound();
        void input(JSONObject m);
        void releaseInput();
        String load(String key);
        void save(String key, String value);
        void changed();
        void asks(Request r);
    }

    static final class Request { String id, sid, name, code, kid, key; }

    static final class View {
        String link, shortCode;
        boolean online;
        final List<String[]> peers = new ArrayList<>(), saved = new ArrayList<>(); // {id|kid, name, control}
        Request request;
    }

    private static final class Known { String key; boolean control, trusted; String name; long seen; }

    private static final class Live {
        Request r; String devKid; Peer peer; boolean control, want, open;
        double atX, atY; long n, an;
        ScheduledFuture<?> gone;
    }

    private final String site, room, owner;
    private final Device device;
    private final ScheduledExecutorService thread = Executors.newSingleThreadScheduledExecutor();
    private final Map<String, Live> peers = new LinkedHashMap<>();
    private final Map<String, Known> known = new HashMap<>();
    private final List<String[]> qrKeys = new ArrayList<>(); // {kid, key}
    private final List<Request> queue = new ArrayList<>();
    private final Set<String> seen = new HashSet<>();
    private Ws ws;
    private boolean online, stopped;
    private String link = "", shortCode = "";
    private long made;
    private int attempt;
    private volatile View view = new View();
    /** set when links must show another address than the one this side connects to */
    volatile String base;

    Host(String siteUrl, Device d) {
        site = siteUrl.replaceAll("/+$", "");
        device = d;
        room = stored("room"); owner = stored("owner");
        try {
            JSONArray list = trusted();
            for (int i = 0; i < list.length(); i++) {
                JSONObject t = list.getJSONObject(i);
                Known k = new Known();
                k.key = t.getString("raw"); k.name = t.getString("name"); k.control = t.getBoolean("control"); k.trusted = true;
                known.put(t.getString("kid"), k);
            }
        } catch (JSONException ignored) { }
        post(new Task() { void go() throws Exception { connect(); publish(); } });
        thread.scheduleWithFixedDelay(new Task() { void go() throws Exception {
            if (online && System.currentTimeMillis() - made > 120000) newQr();
        } }, 5, 5, TimeUnit.SECONDS);
        thread.scheduleWithFixedDelay(new Task() { void go() throws Exception { put(new JSONObject().put("type", "ping")); } }, 240, 240, TimeUnit.SECONDS);
    }

    View view() { return view; }

    private String stored(String k) {
        String v = device.load(k);
        if (v == null) device.save(k, v = Crypto.randomHex(16));
        return v;
    }

    private JSONArray trusted() {
        try { String s = device.load("trusted"); return new JSONArray(s == null ? "[]" : s); } catch (JSONException e) { return new JSONArray(); }
    }

    private abstract static class Task implements Runnable {
        abstract void go() throws Exception;
        public void run() { try { go(); } catch (Exception e) { e.printStackTrace(); } }
    }

    private void post(Task t) { if (!thread.isShutdown()) thread.execute(t); }

    /* ---- server link ---- */
    private void connect() { if (!stopped) ws = new Ws(site, this); }

    public void open(final Ws s) {
        post(new Task() { void go() throws Exception { if (s == ws) put(new JSONObject().put("type", "host").put("room", room).put("owner", owner)); } });
    }

    public void closed(final Ws s) {
        post(new Task() { void go() {
            if (s != ws || stopped) return;
            online = false; queue.clear();
            for (String id : new ArrayList<>(peers.keySet())) if (!peers.get(id).open) drop(id);
            publish();
            thread.schedule(new Task() { void go() { connect(); } }, Math.min(10000, 500L << Math.min(5, attempt++)), TimeUnit.MILLISECONDS);
        } });
    }

    public void text(final Ws s, final String text) {
        post(new Task() { void go() throws Exception { if (s == ws) server(new JSONObject(text)); } });
    }

    private void put(JSONObject o) { if (ws != null) ws.send(o.toString()); }

    private void server(JSONObject m) throws Exception {
        String type = m.optString("type"), id = m.optString("id");
        if (type.equals("ready")) { online = true; attempt = 0; newQr(); }
        else if (type.equals("join")) join(id, m.getJSONObject("box"));
        else if (type.equals("left")) {
            Live p = peers.get(id);
            if (p != null && !p.open) drop(id); // losing the server link does not end a working stream
            for (Iterator<Request> i = queue.iterator(); i.hasNext(); ) if (i.next().id.equals(id)) i.remove();
            publish();
        } else if (type.equals("signal")) {
            Live p = peers.get(id);
            if (p == null) return;
            JSONObject d = Crypto.unseal(p.r.key, "v", m.getJSONObject("box"));
            if (!d.optString("sid").equals(p.r.sid)) return;
            if (d.has("sdp")) p.peer.answer(d.getJSONObject("sdp").getString("sdp"));
            if (d.has("ice")) p.peer.ice(d.getJSONObject("ice"));
        }
    }

    private void say(Request r, JSONObject o) throws Exception {
        put(new JSONObject().put("type", "signal").put("id", r.id).put("box", Crypto.seal(r.key, r.kid, "h", o.put("sid", r.sid))));
    }

    private void refuse(Request r, String reason, boolean forget) throws Exception {
        say(r, new JSONObject().put("bye", reason).put("forget", forget));
        put(new JSONObject().put("type", "close").put("id", r.id));
    }

    private void newQr() throws Exception {
        String kid = Crypto.randomHex(8), raw = Crypto.randomHex(32);
        qrKeys.add(0, new String[] { kid, raw });
        while (qrKeys.size() > 2) qrKeys.remove(2);
        made = System.currentTimeMillis();
        link = (base != null ? base : site) + "/view#" + room + "." + kid + "." + raw;
        shortCode = "";
        publish();
        final String typed = Crypto.shortCode(), target = kid, secret = raw;
        new Thread("code") { public void run() { // deliberately slow to compute, so it must not hold up touches
            try {
                final String[] c = Crypto.fromCode(typed);
                post(new Task() { void go() throws Exception {
                    if (qrKeys.isEmpty() || !qrKeys.get(0)[0].equals(target)) return;
                    put(new JSONObject().put("type", "code").put("id", c[0])
                            .put("box", Crypto.seal(c[1], "code", "c", new JSONObject().put("link", room + "." + target + "." + secret))));
                    shortCode = typed.substring(0, 4) + "-" + typed.substring(4);
                    publish();
                } });
            } catch (Exception e) { e.printStackTrace(); }
        } }.start();
    }

    /* ---- joining ---- */
    private void join(String id, JSONObject box) throws Exception {
        String kid = box.optString("kid"), key = null;
        for (String[] q : qrKeys) if (q[0].equals(kid)) key = q[1];
        Known dev = key == null ? known.get(kid) : null;
        if (dev != null && !dev.trusted && System.currentTimeMillis() - dev.seen > 30 * 60000) dev = null;
        if (dev != null) key = dev.key;
        Request r = new Request();
        r.id = id; r.kid = kid; r.key = key;
        JSONObject h;
        try { h = Crypto.unseal(key, "v", box); } catch (Exception e) { put(new JSONObject().put("type", "unknown").put("id", id)); return; }
        r.sid = h.getString("sid");
        if (!seen.add(r.sid)) { put(new JSONObject().put("type", "close").put("id", id)); return; }
        r.name = clip(h.optString("name", "Device"), 60);
        r.code = clip(h.optString("code"), 4);
        if (dev == null) { queue.add(r); publish(); device.asks(r); return; }
        boolean give = dev.control && !someoneControls();
        for (String old : new ArrayList<>(peers.keySet()))
            if (peers.get(old).devKid.equals(kid)) { put(new JSONObject().put("type", "close").put("id", old)); give = dev.control; drop(old); }
        addPeer(r, give);
    }

    private static String clip(String s, int n) { return s.length() > n ? s.substring(0, n) : s; }

    private boolean someoneControls() {
        for (Live p : peers.values()) if (p.control || p.want) return true;
        return false;
    }

    void answer(final String id, final boolean allow, final boolean control, final boolean remember) {
        post(new Task() { void go() throws Exception {
            Request r = null;
            for (Request q : queue) if (q.id.equals(id)) r = q;
            if (r == null) return;
            queue.remove(r);
            if (!allow) refuse(r, "The phone denied the request.", false);
            else if (peers.size() >= 4) refuse(r, "Too many devices are connected.", false);
            else {
                Live p = addPeer(r, control);
                if (remember) trust(p, control);
                qrKeys.clear();
                newQr();
            }
            publish();
        } });
    }

    private Live addPeer(Request r, boolean control) throws Exception {
        final Live p = new Live();
        p.r = r; p.want = control;
        JSONObject back = null;
        Known k = known.get(r.kid);
        p.devKid = r.kid;
        if (k == null) { // a long-lived key for this device only, so it can reconnect without scanning again
            p.devKid = Crypto.randomHex(8);
            k = new Known();
            k.key = Crypto.randomHex(32); k.name = r.name; k.control = control; k.seen = System.currentTimeMillis();
            known.put(p.devKid, k);
            back = new JSONObject().put("kid", p.devKid).put("raw", k.key);
        }
        final JSONObject resume = back;
        final String id = r.id;
        peers.put(id, p);
        p.peer = device.newPeer(new PeerEvents() {
            public void sdp(final String sdp) { on(id, p, new Task() { void go() throws Exception {
                JSONObject o = new JSONObject().put("sdp", new JSONObject().put("type", "offer").put("sdp", sdp));
                if (resume != null) o.put("resume", resume);
                say(p.r, o);
            } }); }
            public void ice(final JSONObject c) { on(id, p, new Task() { void go() throws Exception { say(p.r, new JSONObject().put("ice", c)); } }); }
            public void open() { on(id, p, new Task() { void go() throws Exception { p.open = true; hello(p); if (p.want) setOwner(p); else tell(p); publish(); } }); }
            public void message(final String s) { on(id, p, new Task() { void go() throws Exception { fromViewer(p, new JSONObject(s)); } }); }
            public void state(final String s) { on(id, p, new Task() { void go() {
                if (p.gone != null) p.gone.cancel(false);
                if (s.equals("failed") || s.equals("closed")) drop(id);
                else if (s.equals("disconnected")) p.gone = thread.schedule(new Task() { void go() { if (peers.get(id) == p) drop(id); } }, 20, TimeUnit.SECONDS);
            } }); }
        });
        p.peer.offer();
        publish();
        return p;
    }

    private void on(final String id, final Live p, final Task t) {
        post(new Task() { void go() throws Exception { if (peers.get(id) == p) t.go(); } });
    }

    /* ---- what the connected device sends ---- */
    private void fromViewer(Live p, JSONObject m) throws Exception {
        String t = m.optString("t");
        if (t.equals("sync")) { move(p, m.optJSONObject("p")); move(p, m.optJSONObject("a")); }
        else if (t.equals("m") || t.equals("a")) move(p, m);
        else if (t.equals("quality")) p.peer.quality(m.optString("v"));
        else if (t.equals("ask")) { // asking for control needs a yes on this phone
            Request r = new Request();
            r.id = "control:" + p.r.id; r.name = p.r.name; r.code = "";
            queue.add(r); publish(); device.asks(r);
        } else if (t.equals("leave")) {
            Known k = known.get(p.devKid);
            if (k != null && !k.trusted) known.remove(p.devKid);
            put(new JSONObject().put("type", "close").put("id", p.r.id));
            drop(p.r.id);
        } else {
            move(p, m.optJSONObject("p")); move(p, m.optJSONObject("a")); // movement that happened before this click
            input(p, m);
        }
    }

    // movement arrives as running totals, so late or repeated messages are ignored
    private void move(Live p, JSONObject m) throws JSONException {
        if (m == null) return;
        if (m.optString("t").equals("m") && m.getLong("n") > p.n) {
            double x = m.getDouble("x"), y = m.getDouble("y");
            if (x != p.atX || y != p.atY) input(p, new JSONObject().put("t", "rel").put("dx", x - p.atX).put("dy", y - p.atY));
            p.n = m.getLong("n"); p.atX = x; p.atY = y;
        } else if (m.optString("t").equals("a") && m.getLong("n") > p.an) {
            p.an = m.getLong("n");
            input(p, new JSONObject().put("t", "move").put("x", m.getDouble("x")).put("y", m.getDouble("y")));
        }
    }

    private void input(Live p, JSONObject m) { if (p.control && device.canControl()) device.input(m); }

    void answerControl(final String requestId, final boolean yes) {
        post(new Task() { void go() throws Exception {
            for (Iterator<Request> i = queue.iterator(); i.hasNext(); ) if (i.next().id.equals(requestId)) i.remove();
            Live p = peers.get(requestId.substring("control:".length()));
            if (p != null) { if (yes) setOwner(p); else tell(p); }
            publish();
        } });
    }

    private void setOwner(Live p) throws Exception {
        device.releaseInput();
        for (Live o : peers.values()) { o.control = false; o.want = false; }
        if (p != null) p.control = true;
        for (Live o : peers.values()) tell(o);
        publish();
    }

    private void tell(Live p) throws JSONException {
        if (p.open) p.peer.send(new JSONObject().put("t", "perm").put("control", p.control && device.canControl())
                .put("helper", device.canControl()).put("screen", true).put("phone", true).put("audio", device.sound()).put("installed", controlEdition).toString());
    }

    /** call after the remote control setting is switched on or off */
    void controlChanged() { post(new Task() { void go() throws Exception { for (Live p : peers.values()) tell(p); publish(); } }); }

    /* ---- saved devices ---- */
    private void trust(Live p, boolean control) throws Exception {
        Known k = known.get(p.devKid);
        k.trusted = true; k.control = control; k.name = p.r.name;
        JSONArray list = without(p.devKid);
        list.put(new JSONObject().put("kid", p.devKid).put("raw", k.key).put("name", k.name).put("control", control));
        device.save("trusted", list.toString());
        hello(p);
    }

    private JSONArray without(String kid) throws JSONException {
        JSONArray from = trusted(), to = new JSONArray();
        for (int i = Math.max(0, from.length() - 10); i < from.length(); i++)
            if (!from.getJSONObject(i).getString("kid").equals(kid)) to.put(from.get(i));
        return to;
    }

    private void hello(Live p) throws JSONException {
        Known k = known.get(p.devKid);
        if (p.open && k != null && k.trusted) p.peer.send(new JSONObject().put("t", "trust").put("name", "My phone").toString());
    }

    void forget(final String kid) {
        post(new Task() { void go() throws Exception {
            device.save("trusted", without(kid).toString());
            for (String id : new ArrayList<>(peers.keySet())) if (peers.get(id).devKid.equals(kid)) kickNow(id, "The phone removed your device.", true);
            known.remove(kid);
            publish();
        } });
    }

    void kick(final String id) { post(new Task() { void go() throws Exception { kickNow(id, "Disconnected by the phone.", false); publish(); } }); }

    private void kickNow(String id, String reason, boolean forget) throws Exception {
        final Live p = peers.remove(id);
        if (p == null) return;
        if (p.control) device.releaseInput();
        Known k = known.get(p.devKid);
        if (forget || k == null || !k.trusted) known.remove(p.devKid);
        p.peer.send(new JSONObject().put("t", "bye").put("reason", reason).put("forget", forget).toString());
        refuse(p.r, reason, forget);
        thread.schedule(new Task() { void go() { p.peer.close(); } }, 500, TimeUnit.MILLISECONDS);
    }

    private void drop(String id) {
        Live p = peers.remove(id);
        if (p == null) return;
        Known k = known.get(p.devKid);
        if (k != null) { k.seen = System.currentTimeMillis(); if (!k.trusted) k.control = p.control; }
        if (p.control) device.releaseInput();
        p.peer.close();
        publish();
    }

    /** ends everything; saved devices stay saved */
    void stop() {
        post(new Task() { void go() throws Exception {
            for (String id : new ArrayList<>(peers.keySet())) kickNow(id, "Screen sharing has stopped on the phone.", false);
            stopped = true;
            if (ws != null) ws.close();
            thread.schedule(new Task() { void go() { thread.shutdown(); } }, 700, TimeUnit.MILLISECONDS);
        } });
    }

    private void publish() {
        View v = new View();
        v.online = online; v.link = online ? link : ""; v.shortCode = online ? shortCode : "";
        for (Map.Entry<String, Live> e : peers.entrySet())
            v.peers.add(new String[] { e.getKey(), e.getValue().r.name + (e.getValue().open ? "" : " (connecting…)"),
                    e.getValue().control ? "control" : "view" });
        JSONArray list = trusted();
        for (int i = 0; i < list.length(); i++) {
            JSONObject t = list.optJSONObject(i);
            v.saved.add(new String[] { t.optString("kid"), t.optString("name"), t.optBoolean("control") ? "control" : "view" });
        }
        v.request = queue.isEmpty() ? null : queue.get(0);
        view = v;
        device.changed();
    }
}
