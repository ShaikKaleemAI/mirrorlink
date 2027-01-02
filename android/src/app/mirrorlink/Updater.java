package app.mirrorlink;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Old versions do not run: when the website has a newer one, the app shows only the update screen,
 * downloads the new version and hands it to Android, which checks that it is signed with the same key.
 */
final class Updater {
    private static final String DONE = "app.mirrorlink.INSTALL";
    private final Activity app;
    private TextView text;
    private Button button;
    private boolean checking, working, shown, registered, waiting;
    private String site;
    private android.app.Dialog gate; // in the way until we know this version is still current
    private boolean gated;
    private final android.os.Handler later = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable again = new Runnable() { public void run() { check(site); } };

    Updater(Activity app) { this.app = app; }

    private int mine() {
        try { return app.getPackageManager().getPackageInfo(app.getPackageName(), 0).versionCode; }
        catch (Exception e) { return Integer.MAX_VALUE; }
    }

    private int latest() { return app.getSharedPreferences("mirrorlink", Context.MODE_PRIVATE).getInt("latest", 0); }

    /** e.g. "Version 3.1 · updated 1 Jan 2027, 11:00 IST" */
    String label() {
        try { return "Version " + app.getPackageManager().getPackageInfo(app.getPackageName(), 0).versionName + " · updated " + app.getString(R.string.built); }
        catch (Exception e) { return ""; }
    }

    boolean outdated() { return latest() > mine(); }

    private final Runnable open = new Runnable() { public void run() {
        if (gate != null && !app.isFinishing()) try { gate.dismiss(); } catch (IllegalArgumentException ignored) { }
        gate = null;
    } };

    /** stop looking while the app is not on screen */
    void pause() { later.removeCallbacks(again); }

    /** from = the website the app came from (https), or null when unknown */
    void check(String from) {
        site = from;
        if (outdated()) block();
        // and look again in a few minutes while the app stays open
        later.removeCallbacks(again);
        later.postDelayed(again, 5 * 60 * 1000);
        if (checking || from == null || !from.startsWith("https://")) return;
        checking = true;
        if (!gated) { // once for each start of the app: nothing is usable until the answer, or 6 seconds without one
            gated = true;
            gate = new android.app.AlertDialog.Builder(app).setMessage("Checking for updates…").setCancelable(false).create();
            gate.show();
            later.postDelayed(open, 6000);
        }
        new Thread() { public void run() {
            try {
                HttpURLConnection c = open(site + "/version.json");
                InputStream in = c.getInputStream();
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                for (int n; (n = in.read(buf)) > 0 && out.size() < 65536; ) out.write(buf, 0, n);
                int code = new JSONObject(out.toString("UTF-8")).getJSONObject("android").getInt("code");
                // remembered, so that going offline does not bring the old version back
                app.getSharedPreferences("mirrorlink", Context.MODE_PRIVATE).edit().putInt("latest", code).apply();
                app.runOnUiThread(new Runnable() { public void run() { if (outdated()) block(); } });
            } catch (Exception e) {
                android.util.Log.w("MirrorLink", "update check", e);
            }
            app.runOnUiThread(open);
            checking = false;
        } }.start();
    }

    private static HttpURLConnection open(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(40000); // a sleeping free server takes a while to wake
        c.setReadTimeout(40000);
        c.setUseCaches(false);
        return c;
    }

    private void block() {
        if (ShareService.instance != null) app.stopService(new Intent(app, ShareService.class));
        if (!shown) {
            shown = true;
            LinearLayout root = new LinearLayout(app);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setGravity(Gravity.CENTER);
            root.setBackgroundColor(0xfff3f5f9);
            int pad = (int) (28 * app.getResources().getDisplayMetrics().density);
            root.setPadding(pad, pad, pad, pad);
            TextView title = new TextView(app);
            title.setText("Update required");
            title.setTextSize(24);
            title.setTextColor(0xff162034);
            title.setGravity(Gravity.CENTER);
            root.addView(title);
            text = new TextView(app);
            text.setTextColor(0xff55617a);
            text.setTextSize(15);
            text.setGravity(Gravity.CENTER);
            text.setPadding(0, pad / 2, 0, pad);
            root.addView(text);
            button = new Button(app);
            button.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { update(); } });
            root.addView(button);
            TextView version = new TextView(app);
            version.setText(label());
            version.setTextColor(0xff55617a);
            version.setTextSize(12);
            version.setGravity(Gravity.CENTER);
            version.setPadding(0, pad, 0, 0);
            root.addView(version);
            app.setContentView(root);
            update();
        } else if (waiting) {
            update(); // back from the settings page
        }
    }

    private void say(final String message, final String action) {
        app.runOnUiThread(new Runnable() { public void run() {
            if (text == null) return;
            text.setText(message);
            button.setText(action);
            button.setEnabled(!working);
        } });
    }

    private void update() {
        if (working) return;
        if (site == null || !site.startsWith("https://")) { say("A new version is out. Connect to the internet and open the app again.", "Try again"); return; }
        waiting = Build.VERSION.SDK_INT >= 26 && !app.getPackageManager().canRequestPackageInstalls();
        if (waiting) {
            say("A new version is out. Allow MirrorLink to install its own updates, then come back.", "Allow updates");
            button.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
                button.setOnClickListener(new View.OnClickListener() { public void onClick(View w) { update(); } });
                if (app.getPackageManager().canRequestPackageInstalls()) update();
                else app.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + app.getPackageName())));
            } });
            return;
        }
        listen();
        working = true;
        say("Downloading the new version…", "Please wait");
        final String file = ShareService.hasControl(app) ? "/MirrorLink-control.apk" : "/MirrorLink.apk";
        new Thread() { public void run() {
            try {
                HttpURLConnection c = open(site + file);
                if (c.getResponseCode() != 200) throw new Exception("HTTP " + c.getResponseCode());
                int length = c.getContentLength();
                PackageInstaller installer = app.getPackageManager().getPackageInstaller();
                PackageInstaller.SessionParams p = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                p.setAppPackageName(app.getPackageName());
                if (Build.VERSION.SDK_INT >= 31) p.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
                int id = installer.createSession(p);
                PackageInstaller.Session s = installer.openSession(id);
                InputStream in = c.getInputStream();
                OutputStream out = s.openWrite("app", 0, length > 0 ? length : -1);
                byte[] buf = new byte[65536];
                int got = 0, shownAt = -1;
                for (int n; (n = in.read(buf)) > 0; ) {
                    out.write(buf, 0, n);
                    got += n;
                    int percent = length > 0 ? (int) (got * 100L / length) : 0;
                    if (percent != shownAt) { shownAt = percent; say("Downloading the new version… " + percent + "%", "Please wait"); }
                }
                s.fsync(out);
                out.close();
                Intent done = new Intent(DONE).setPackage(app.getPackageName());
                int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
                say("Installing… tap Update if Android asks.", "Please wait");
                s.commit(PendingIntent.getBroadcast(app, id, done, flags).getIntentSender());
                s.close();
            } catch (Exception e) {
                android.util.Log.w("MirrorLink", "update", e);
                working = false;
                say("The update could not be downloaded. Check your internet connection.", "Try again");
            }
        } }.start();
    }

    private final BroadcastReceiver result = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            int status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            Intent confirm = (Intent) i.getParcelableExtra(Intent.EXTRA_INTENT);
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION && confirm != null) {
                working = false; // so that the button can show the question again
                say("Tap Update when Android asks.", "Update");
                app.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } else if (status != PackageInstaller.STATUS_SUCCESS) {
                working = false;
                say("Android did not install the update. If Play Protect blocked it, delete the app and install it again from your website.", "Try again");
            }
        }
    };

    private void listen() {
        if (registered) return;
        registered = true;
        IntentFilter f = new IntentFilter(DONE);
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(result, f, Context.RECEIVER_NOT_EXPORTED);
        else app.registerReceiver(result, f);
    }

    void close() { if (registered) { registered = false; app.unregisterReceiver(result); } }
}
