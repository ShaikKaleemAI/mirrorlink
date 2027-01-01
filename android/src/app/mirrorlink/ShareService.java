package app.mirrorlink;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import org.json.JSONObject;

/** Keeps sharing while the app is in the background, with a notification that stays until sharing stops. */
public class ShareService extends Service implements Host.Device {
    static volatile ShareService instance;
    static volatile Runnable onChange;
    private final Handler main = new Handler(Looper.getMainLooper());
    private RtcPeer.Screen screen;
    private Host host;
    private PowerManager.WakeLock awake;
    private android.net.wifi.WifiManager.MulticastLock listen;

    Host host() { return host; }

    /** Android 10+, allowed by the owner, and not switched off in the app */
    static boolean wantsSound(Context c) {
        return Build.VERSION.SDK_INT >= 29 && c.getSharedPreferences("mirrorlink", MODE_PRIVATE).getBoolean("sound", true)
                && c.checkSelfPermission("android.permission.RECORD_AUDIO") == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    static boolean hasControl(Context c) {
        try {
            for (android.content.pm.ServiceInfo s : c.getPackageManager().getPackageInfo(c.getPackageName(), android.content.pm.PackageManager.GET_SERVICES).services)
                if (s.name.endsWith("ControlService")) return true;
        } catch (Exception ignored) { }
        return false;
    }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent i, int flags, int startId) {
        String action = i == null ? null : i.getAction();
        if ("start".equals(action) && host == null) start((Intent) i.getParcelableExtra("permission"), i.getStringExtra("site"));
        else if ("answer".equals(action) && host != null) {
            String id = i.getStringExtra("id");
            boolean yes = i.getBooleanExtra("yes", false);
            if (id.startsWith("control:")) host.answerControl(id, yes);
            else host.answer(id, yes, i.getBooleanExtra("control", false), false);
            manager().cancel(2);
        } else if ("repost".equals(action) && host != null) changed();
        else if (!"start".equals(action)) stopSelf();
        return START_NOT_STICKY;
    }

    private void start(Intent permission, final String site) {
        instance = this;
        Host.controlEdition = hasControl(this);
        foreground("Waiting for a device to connect"); // must be showing before the screen is captured
        try {
            screen = new RtcPeer.Screen(this, permission, wantsSound(this), new Runnable() { public void run() { stopSelf(); } });
        } catch (Exception e) {
            android.util.Log.e("MirrorLink", "capture", e);
            android.widget.Toast.makeText(this, "Could not capture the screen: " + e.getMessage(), 1).show();
            stopSelf();
            return;
        }
        // "nearby": this phone is its own relay, no internet involved
        boolean nearby = "nearby".equals(site);
        String server = site;
        if (nearby) {
            try {
                Local local = Local.start(WebActivity.pages(this));
                local.name = Build.MODEL;
                local.sharing = true;
            } catch (java.io.IOException e) {
                android.util.Log.e("MirrorLink", "nearby", e);
                android.widget.Toast.makeText(this, "Nearby sharing could not start. Close MirrorLink and open it again.", 1).show();
                stopSelf();
                return;
            }
            server = "http://127.0.0.1:" + Local.PORT;
            listen = ((android.net.wifi.WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE)).createMulticastLock("mirrorlink");
            listen.acquire(); // so that others can find this phone
        }
        host = new Host(server, this);
        if (nearby && !Local.addresses().isEmpty()) host.base = "http://" + Local.addresses().get(0) + ":" + Local.PORT;
        awake = ((PowerManager) getSystemService(Context.POWER_SERVICE)).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mirrorlink:share");
        awake.acquire();
        ControlService.onChange = new Runnable() { public void run() {
            if (host != null) host.controlChanged();
            changed();
        } };
        if (!nearby) loadIce(site);
        displays().registerDisplayListener(turned, main);
    }

    private android.hardware.display.DisplayManager displays() { return (android.hardware.display.DisplayManager) getSystemService(DISPLAY_SERVICE); }

    private final Runnable resize = new Runnable() { public void run() { if (screen != null) screen.rotated(); } };
    private final android.hardware.display.DisplayManager.DisplayListener turned = new android.hardware.display.DisplayManager.DisplayListener() {
        public void onDisplayAdded(int id) { }
        public void onDisplayRemoved(int id) { }
        public void onDisplayChanged(int id) {
            if (id != android.view.Display.DEFAULT_DISPLAY) return;
            resize.run();
            main.removeCallbacks(resize);
            main.postDelayed(resize, 700); // the new size can arrive a moment late
        }
    };

    // the site's relay settings, the same ones the browsers use
    private void loadIce(final String site) {
        final RtcPeer.Screen s = screen;
        new Thread() { public void run() {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(site + "/config").openConnection();
                c.setConnectTimeout(30000);
                c.setReadTimeout(30000);
                InputStream in = c.getInputStream();
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                s.setIce(new JSONObject(out.toString("UTF-8")).getJSONArray("ice"));
            } catch (Exception e) { android.util.Log.w("MirrorLink", "config", e); }
            if (screen == s) main.postDelayed(new Runnable() { public void run() { if (screen == s) loadIce(site); } }, 3600000);
        } }.start();
    }

    @Override public void onConfigurationChanged(Configuration c) { if (screen != null) screen.rotated(); }

    @Override public void onDestroy() {
        instance = null;
        ControlService.onChange = null;
        if (listen != null && listen.isHeld()) listen.release();
        displays().unregisterDisplayListener(turned);
        main.removeCallbacks(resize);
        final RtcPeer.Screen s = screen;
        screen = null;
        if (host != null) {
            host.stop();
            host = null;
            // give viewers a moment to hear that sharing stopped
            main.postDelayed(new Runnable() { public void run() {
                if (s != null) s.close();
                // the goodbye has gone out; close the door to other devices
                if (instance == null) Local.stopSharing();
            } }, 900);
        } else if (s != null) s.close();
        if (awake != null && awake.isHeld()) awake.release();
        manager().cancel(2);
        stopForeground(true);
        changed();
        super.onDestroy();
    }

    /** the switch was changed: stop any held touch and tell every viewer at once */
    void controlSwitched() {
        if (host == null) return;
        if (!controlAllowed(this)) releaseInput();
        host.controlChanged();
    }

    /* ---- notifications ---- */
    private NotificationManager manager() { return (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE); }

    // notification channels are newer than the build tools, so they are created by name
    private Notification.Builder builder(String channel, String title, int importance) {
        Notification.Builder b = new Notification.Builder(this);
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                Class<?> type = Class.forName("android.app.NotificationChannel");
                Object c = type.getConstructor(String.class, CharSequence.class, int.class).newInstance(channel, title, importance);
                NotificationManager.class.getMethod("createNotificationChannel", type).invoke(manager(), c);
                Notification.Builder.class.getMethod("setChannelId", String.class).invoke(b, channel);
            } catch (Exception e) { android.util.Log.e("MirrorLink", "channel", e); }
        }
        return b.setSmallIcon(R.drawable.notify);
    }

    private PendingIntent open() {
        return PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_UPDATE_CURRENT | 0x04000000);
    }

    private PendingIntent command(int code, Intent i) {
        return PendingIntent.getService(this, code, i, PendingIntent.FLAG_UPDATE_CURRENT | 0x04000000); // FLAG_IMMUTABLE
    }

    private void foreground(String text) {
        Notification n = builder("sharing", "Screen sharing", 2)
                .setContentTitle("Your screen is being shared").setContentText(text).setOngoing(true).setContentIntent(open())
                .addAction(R.drawable.notify, "Stop sharing", command(1, new Intent(this, ShareService.class).setAction("stop")))
                .setDeleteIntent(command(5, new Intent(this, ShareService.class).setAction("repost"))) // Android 14 lets it be swiped away
                .build();
        if (Build.VERSION.SDK_INT >= 29) {
            int type = android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION;
            if (Build.VERSION.SDK_INT >= 30 && wantsSound(this)) type |= android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
            startForeground(1, n, type);
        } else startForeground(1, n);
    }

    private Intent reply(String id, boolean yes, boolean control) {
        return new Intent(this, ShareService.class).setAction("answer").putExtra("id", id).putExtra("yes", yes).putExtra("control", control);
    }

    private String asked = "";

    private void prompt() {
        Host.Request r = host == null ? null : host.view().request;
        if (r == null) { asked = ""; manager().cancel(2); return; }
        if (r.id.equals(asked)) return;
        asked = r.id;
        boolean control = r.id.startsWith("control:");
        Notification.Builder b = builder("requests", "Connection requests", 4)
                .setContentTitle(control ? r.name + " wants to control this phone" : r.name + " wants to see your screen")
                .setContentText(control ? "Tap to open" : "Allow only if it shows " + r.code)
                .setPriority(Notification.PRIORITY_HIGH).setDefaults(Notification.DEFAULT_ALL).setAutoCancel(true).setContentIntent(open());
        if (control) {
            b.addAction(R.drawable.notify, "Allow", command(2, reply(r.id, true, true)));
            b.addAction(R.drawable.notify, "Deny", command(3, reply(r.id, false, false)));
        } else {
            if (canControl()) b.addAction(R.drawable.notify, "Allow", command(2, reply(r.id, true, true)));
            b.addAction(R.drawable.notify, "View only", command(4, reply(r.id, true, false)));
            b.addAction(R.drawable.notify, "Deny", command(3, reply(r.id, false, false)));
        }
        manager().notify(2, b.build());
    }

    /* ---- what Host asks of the phone ---- */
    public Host.Peer newPeer(Host.PeerEvents events) { return new RtcPeer(screen, events); }
    public boolean canControl() { return ControlService.instance != null && controlAllowed(this); }
    /** the owner's own switch in the app */
    static boolean controlAllowed(Context c) { return c.getSharedPreferences("mirrorlink", MODE_PRIVATE).getBoolean("allowControl", true); }
    public boolean sound() { return screen != null && screen.sound != null; }
    public void input(JSONObject m) { ControlService c = ControlService.instance; if (c != null) c.input(m); }
    public void releaseInput() { ControlService c = ControlService.instance; if (c != null) c.release(); }
    private SharedPreferences prefs() { return getSharedPreferences("mirrorlink", MODE_PRIVATE); }
    public String load(String key) { return prefs().getString(key, null); }
    public void save(String key, String value) { prefs().edit().putString(key, value).apply(); }
    public void asks(Host.Request r) { changed(); }

    public void changed() {
        main.post(new Runnable() { public void run() {
            if (host != null) {
                int n = host.view().peers.size();
                foreground(n == 0 ? "Waiting for a device to connect" : n == 1 ? "1 device is connected" : n + " devices are connected");
                prompt();
            }
            Runnable r = onChange;
            if (r != null) r.run();
        } });
    }
}
