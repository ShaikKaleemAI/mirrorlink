package app.mirrorlink;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.view.WindowManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import java.util.HashMap;
import java.util.Map;

public class MainActivity extends Activity {
    // blue means online, green means offline
    private static final int BG = 0xfff3f5f9, CARD = 0xffffffff, TEXT = 0xff162034, MUTE = 0xff55617a, LINE = 0xffdce2ec,
            SOFT = 0xffe8edf5, ACCENT = 0xff1d5fd1, GREEN = 0xff0b7a5c, RED = 0xffbf2638, SECOND = 0;
    private Button tabOn, tabOff;
    private LinearLayout tabs, find, found;
    private TextView hintLine, how;
    private boolean searching;
    private boolean screens; // false: choosing between screen share and file share
    private LinearLayout choose, controlCard;
    private Button back;
    private EditText address;
    private String installedFrom; // the website this app was downloaded from
    private Button start, stop, control;
    private LinearLayout live, peers, saved, setup, watch, place;
    private EditText typed;
    private ImageView qr;
    private TextView code, status, controlNote;
    private Switch allow;
    private Updater updater;
    private String drawn = "", savedShown = null, peersShown = null;
    private AlertDialog dialog;
    private String dialogFor = "";

    private SharedPreferences prefs() { return getSharedPreferences("mirrorlink", MODE_PRIVATE); }
    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density + .5f); }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = column();
        root.setPadding(dp(16), dp(20), dp(16), dp(32));
        root.addView(label("MirrorLink", 26, TEXT, true));
        root.addView(label("Share screens and files between your own devices.", 14, MUTE, false));

        tabs = new LinearLayout(this);
        tabs.setPadding(dp(4), dp(4), dp(4), dp(4));
        tabs.setBackground(shape(SOFT, dp(12), 0));
        tabOff = button("Nearby", SECOND);
        tabOn = button("Anywhere", SECOND);
        tabs.addView(tabOff, new LinearLayout.LayoutParams(0, -2, 1));
        tabs.addView(tabOn, new LinearLayout.LayoutParams(0, -2, 1));
        tabOn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { choose(false); } });
        tabOff.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { choose(true); } });
        root.addView(tabs, spaced());
        hintLine = label("", 14, MUTE, false);
        root.addView(hintLine, spaced());

        choose = column();
        Button screen = button("Screen share", ACCENT);
        screen.setTextSize(22);
        screen.setMinHeight(dp(110));
        screen.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { screens = true; render(); if (isNearby()) search(); } });
        choose.addView(screen, spaced());
        Button share = button("File share", 0xff6b3fa0);
        share.setTextSize(22);
        share.setMinHeight(dp(110));
        share.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { shareFiles(); } });
        choose.addView(share, spaced());
        choose.addView(label("Send and receive files with a QR code.", 14, MUTE, false), spaced());
        root.addView(choose, spaced());
        back = button("Back", SECOND);
        back.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { screens = false; render(); } });
        root.addView(back, spaced());

        find = card(root);
        find.addView(label("View another device", 17, TEXT, true));
        find.addView(label("On the other device, choose Nearby and share. It appears here.", 14, MUTE, false));
        found = column();
        find.addView(found, spaced());
        Button again = button("Search again", SECOND);
        again.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { search(); } });
        find.addView(again, spaced());
        Button typeAddress = button("Not listed? Type its address", SECOND);
        typeAddress.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { connectTo("Connect to a device", null); } });
        find.addView(typeAddress, spaced());

        watch = card(root);
        watch.addView(label("View another screen", 17, TEXT, true));
        Button scan = button("Scan QR code", ACCENT);
        scan.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { browse("/#screen"); } });
        watch.addView(scan, spaced());
        typed = new EditText(this);
        typed.setTextColor(TEXT);
        typed.setHintTextColor(MUTE);
        typed.setHint("Or type the code, e.g. ABCD-2345");
        typed.setSingleLine(true);
        typed.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        watch.addView(typed, spaced());
        Button connect = button("Connect with code", SECOND);
        connect.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            String c = typed.getText().toString().toUpperCase(java.util.Locale.ROOT).replaceAll("[^A-Z0-9]", "");
            if (c.length() != 8) typed.setError("The code has 8 letters and numbers");
            else browse("/#code=" + c);
        } });
        watch.addView(connect, spaced());
        Button mine = button("Saved devices and photo scan", SECOND);
        mine.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { browse("/#screen"); } });
        watch.addView(mine, spaced());

        setup = card(root);
        setup.addView(label("Share this phone", 17, TEXT, true));
        setup.addView(label("Get a QR code and a code. You approve everyone who connects.", 14, MUTE, false));
        start = button("Share my screen", ACCENT);
        start.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { toggle(); } });
        setup.addView(start, spaced());
        if (Build.VERSION.SDK_INT >= 29) {
            CheckBox sound = new CheckBox(this);
            sound.setText("Share the phone's sound");
            sound.setTextColor(TEXT);
            sound.setChecked(prefs().getBoolean("sound", true));
            sound.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                public void onCheckedChanged(CompoundButton v, boolean on) { prefs().edit().putBoolean("sound", on).apply(); }
            });
            setup.addView(sound);
            setup.addView(label("Android calls this permission \"record audio\". MirrorLink uses it only for what the phone is playing, never the microphone.", 12, MUTE, false));
        } else setup.addView(label("Sharing the phone's sound needs Android 10 or newer.", 12, MUTE, false));
        CheckBox fast = new CheckBox(this);
        fast.setText("Fast video (turn off if viewers see a black screen)");
        fast.setTextColor(TEXT);
        fast.setChecked(prefs().getBoolean("fast", true));
        fast.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(CompoundButton v, boolean on) { prefs().edit().putBoolean("fast", on).apply(); }
        });
        setup.addView(fast);
        stop = button("Stop sharing", RED);
        stop.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { toggle(); } });
        root.addView(stop, spaced());

        live = card(root);
        status = label("", 15, TEXT, true);
        status.setGravity(Gravity.CENTER);
        live.addView(status);
        qr = new ImageView(this);
        qr.setAdjustViewBounds(true);
        LinearLayout.LayoutParams square = new LinearLayout.LayoutParams(dp(250), dp(250));
        square.gravity = Gravity.CENTER;
        square.topMargin = dp(10);
        live.addView(qr, square);
        code = label("", 30, TEXT, true);
        code.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        code.setGravity(Gravity.CENTER);
        live.addView(code);
        how = label("", 13, MUTE, false);
        how.setGravity(Gravity.CENTER);
        live.addView(how);
        peers = column();
        live.addView(peers, spaced());

        LinearLayout c = controlCard = card(root);
        allow = new Switch(this);
        allow.setText("Let others control this phone");
        allow.setTextColor(TEXT);
        allow.setTextSize(16);
        allow.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { allowTapped(allow.isChecked()); } });
        c.addView(allow);
        controlNote = label("", 14, MUTE, false);
        c.addView(controlNote, spaced());
        control = button("Open Accessibility settings", SECOND);
        control.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        } });
        c.addView(control, spaced());

        saved = card(root);

        place = card(root);
        place.addView(label("Your MirrorLink website (needed once)", 14, MUTE, false));
        address = new EditText(this);
        address.setTextColor(TEXT);
        address.setHintTextColor(MUTE);
        address.setHint("https://your-site.onrender.com");
        address.setSingleLine(true);
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        installedFrom = clean(Stamp.read(getPackageCodePath()));
        address.setText(prefs().getString("site", installedFrom == null ? "" : installedFrom));
        if (address.getText().length() == 0) address.setText(getString(R.string.site));
        place.addView(address);

        updater = new Updater(this);
        TextView version = label(updater.label(), 12, MUTE, false);
        version.setGravity(Gravity.CENTER);
        root.addView(version, spaced());

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.addView(root);
        setContentView(scroll);
        // an earlier version kept a computer's address in place of the website
        if (!prefs().getString("nearby", "").isEmpty()) {
            String back = prefs().getString("online", "");
            if (back.isEmpty()) back = installedFrom == null ? getString(R.string.site) : installedFrom;
            prefs().edit().remove("nearby").putString("site", back).apply();
            address.setText(back);
        }
        showMode();
        link(getIntent());
    }

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); link(i); }

    // the website opens the app with its own address, so it does not have to be typed
    private void link(Intent i) {
        Uri u = i == null ? null : i.getData();
        if (updater.outdated() || u == null || !"mirrorlinkphone".equals(u.getScheme())) return;
        final String site = clean(u.getQueryParameter("site"));
        if (site == null || site.equals(clean(address.getText().toString()))) return;
        // any web page can open this link, so the person confirms a new address
        new AlertDialog.Builder(this).setTitle("Use this website?").setMessage(site + "\n\nContinue only if this is your MirrorLink website.")
                .setPositiveButton("Use it", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
                    address.setText(site);
                    prefs().edit().putString("site", site).apply();
                } }).setNegativeButton("Cancel", null).show();
    }

    private static String clean(String s) {
        if (s == null) return null;
        s = s.trim();
        if (s.isEmpty()) return null;
        if (!s.contains("://")) s = "https://" + s;
        Uri u = Uri.parse(s);
        if (u.getHost() == null || !("https".equals(u.getScheme()) || "http".equals(u.getScheme()))) return null;
        return u.getScheme() + "://" + u.getEncodedAuthority();
    }

    // the switch always answers a tap: it either changes control or says what is missing
    private void allowTapped(boolean on) {
        if (!hasControl()) {
            allow.setChecked(false);
            new AlertDialog.Builder(this).setTitle("This app can only be watched")
                    .setMessage("You have the standard app. Android does not let it tap or type, so this switch cannot turn on.\n\n"
                            + "Control needs the control edition of MirrorLink, installed from a computer with a USB cable. Your website's phone page has the steps.")
                    .setPositiveButton("OK", null).show();
            return;
        }
        prefs().edit().putBoolean("allowControl", on).apply();
        if (ShareService.instance != null) ShareService.instance.controlSwitched();
        if (on && ControlService.instance == null) {
            Toast.makeText(this, switchedOn() ? "Turn MirrorLink control OFF, then ON again" : "Now turn on MirrorLink control here", Toast.LENGTH_LONG).show();
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        }
        render();
    }

    /** the control edition declares the accessibility service; the standard one does not */
    private boolean hasControl() {
        try { getPackageManager().getServiceInfo(new android.content.ComponentName(this, ControlService.class), 0); return true; }
        catch (PackageManager.NameNotFoundException e) { return false; }
    }

    private String site() {
        String site = clean(address.getText().toString());
        if (site == null) { address.setError("Type your website's address"); address.requestFocus(); return null; }
        address.setText(site);
        prefs().edit().putString("site", site).apply();
        return site;
    }

    /* ---- Nearby: no internet, devices on the same Wi-Fi or hotspot ---- */
    private boolean isNearby() { return !"anywhere".equals(prefs().getString("mode", "nearby")); }

    private void choose(boolean nearby) {
        prefs().edit().putString("mode", nearby ? "nearby" : "anywhere").apply();
        showMode();
        if (nearby) search();
    }

    private void showMode() {
        boolean near = isNearby();
        tab(tabOff, near, GREEN);
        tab(tabOn, !near, ACCENT);
        tint(start, near ? GREEN : ACCENT);
        hintLine.setText(near ? "No internet needed. Both devices on the same Wi-Fi or hotspot."
                : "Uses the internet. The two devices can be anywhere.");
        render();
    }

    private void tab(Button b, boolean chosen, int color) {
        tint(b, chosen ? color : SOFT);
        b.setTextColor(chosen ? Color.WHITE : MUTE);
        b.setSelected(chosen);
    }

    private Local local() throws java.io.IOException { return Local.start(WebActivity.pages(this)); }

    private void search() {
        if (searching || !isNearby()) return;
        searching = true;
        found.removeAllViews();
        found.addView(label("Searching…", 14, MUTE, false));
        new Thread("search") { public void run() {
            java.util.List<String[]> list;
            try { list = local().discover(1500); } catch (Exception e) { list = new java.util.ArrayList<>(); }
            final java.util.List<String[]> result = list;
            runOnUiThread(new Runnable() { public void run() {
                searching = false;
                found.removeAllViews();
                if (result.isEmpty()) found.addView(label("No device is sharing nearby yet.", 14, MUTE, false));
                for (final String[] d : result) {
                    Button b = button(d[0], GREEN);
                    b.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { connectTo(d[0], d[1]); } });
                    found.addView(b, spaced());
                }
            } });
        } }.start();
    }

    /** asks for the code shown on the other device (and its address if it was not found) */
    private void connectTo(String title, final String known) {
        LinearLayout box = column();
        box.setPadding(dp(20), 0, dp(20), 0);
        final EditText where = new EditText(this);
        where.setHint("Its address, e.g. 192.168.43.20");
        where.setSingleLine(true);
        where.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        if (known == null) box.addView(where);
        final EditText secret = new EditText(this);
        secret.setHint("Code, e.g. ABCD-2345");
        secret.setSingleLine(true);
        secret.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        box.addView(secret);
        new AlertDialog.Builder(this).setTitle(title).setMessage("Type the code shown on that device.").setView(box)
                .setPositiveButton("Connect", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
                    String to = known != null ? known : where.getText().toString().trim().replace("http://", "");
                    if (to.indexOf(':') < 0) to += ":" + Local.PORT;
                    String c = secret.getText().toString().toUpperCase(java.util.Locale.ROOT).replaceAll("[^A-Z0-9]", "");
                    // only addresses of a local network, since this connection is not over https
                    if (!to.matches("(10\\.\\d+|192\\.168|172\\.(1[6-9]|2\\d|3[01])|169\\.254)\\.\\d+\\.\\d+:\\d{1,5}"))
                        say("That is not an address on a local network");
                    else if (c.length() != 8) say("The code has 8 letters and numbers");
                    else open(to, c);
                } })
                .setNegativeButton("Cancel", null).show();
    }

    private void say(String text) { Toast.makeText(this, text, Toast.LENGTH_LONG).show(); }

    private void open(final String to, final String c) {
        say("Connecting…");
        new Thread("join") { public void run() {
            String link = null, problem = null;
            try {
                link = Local.lookup(to, c);
                if (link == null) problem = "That code did not work. Check the code on the other device.";
                else local().target = to;
            } catch (Exception e) { problem = "Cannot reach that device. Check both are on the same Wi-Fi or hotspot."; }
            final String ready = link, wrong = problem;
            runOnUiThread(new Runnable() { public void run() {
                if (wrong != null) say(wrong);
                else startActivity(new Intent(MainActivity.this, WebActivity.class)
                        .putExtra("url", "http://127.0.0.1:" + Local.PORT + "/view#" + ready));
            } });
        } }.start();
    }

    private void browse(String path) {
        String site = site();
        if (site != null) startActivity(new Intent(this, WebActivity.class).putExtra("url", site + path));
    }

    private void shareFiles() {
        if (!isNearby()) { browse("/files"); return; }
        try { local().target = ""; }
        catch (java.io.IOException e) { say("Nearby sharing could not start. Close other copies of MirrorLink and try again."); return; }
        startActivity(new Intent(this, WebActivity.class).putExtra("url", "http://127.0.0.1:" + Local.PORT + "/files"));
    }

    @Override public void onBackPressed() {
        if (screens && ShareService.instance == null) { screens = false; render(); }
        else super.onBackPressed();
    }

    private void toggle() {
        if (ShareService.instance != null) { stopService(new Intent(this, ShareService.class)); return; }
        if (isNearby()) {
            if (Local.addresses().isEmpty()) { say("Join a Wi-Fi, or turn on your hotspot, then try again."); return; }
        } else if (site() == null) return;
        java.util.List<String> want = new java.util.ArrayList<>();
        if (Build.VERSION.SDK_INT >= 29 && prefs().getBoolean("sound", true)
                && checkSelfPermission("android.permission.RECORD_AUDIO") != PackageManager.PERMISSION_GRANTED)
            want.add("android.permission.RECORD_AUDIO");
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED)
            want.add("android.permission.POST_NOTIFICATIONS");
        if (want.isEmpty()) capture();
        else requestPermissions(want.toArray(new String[0]), 4);
    }

    // sharing goes ahead with or without sound
    @Override public void onRequestPermissionsResult(int request, String[] names, int[] results) { if (request == 4) capture(); }

    private void capture() {
        MediaProjectionManager m = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        Intent ask = m.createScreenCaptureIntent();
        if (Build.VERSION.SDK_INT >= 34) {
            // Android 14 offers "a single app", but control needs the whole screen, so ask for that
            try {
                Class<?> config = Class.forName("android.media.projection.MediaProjectionConfig");
                ask = (Intent) MediaProjectionManager.class.getMethod("createScreenCaptureIntent", config)
                        .invoke(m, config.getMethod("createConfigForDefaultDisplay").invoke(null));
            } catch (Exception e) { android.util.Log.w("MirrorLink", "whole screen", e); }
        }
        startActivityForResult(ask, 1);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        if (request != 1 || result != RESULT_OK || data == null) return;
        Intent i = new Intent(this, ShareService.class).setAction("start").putExtra("permission", data).putExtra("site", isNearby() ? "nearby" : prefs().getString("site", ""));
        if (Build.VERSION.SDK_INT >= 26) {
            try { Context.class.getMethod("startForegroundService", Intent.class).invoke(this, i); }
            catch (Exception e) { startService(i); }
        } else startService(i);
    }

    @Override protected void onResume() {
        super.onResume();
        final Runnable r = new Runnable() { public void run() { runOnUiThread(new Runnable() { public void run() { render(); } }); } };
        ShareService.onChange = r;
        render();
        updater.check(home());
        if (!updater.outdated() && ShareService.instance == null) search();
        if (!updater.outdated()) askForControl();
        toldStuck = false;
        // Android can take a few seconds to start the service: look again before saying anything
        address.postDelayed(new Runnable() { public void run() { if (!isFinishing()) render(); } }, 1500);
        address.postDelayed(stuck, 4000);
    }

    /** the website this app updates itself from, also while it is using a nearby computer */
    private String home() {
        if (installedFrom != null) return installedFrom;
        String online = prefs().getString("site", "");
        return online == null || online.isEmpty() ? clean(getString(R.string.site)) : clean(online);
    }

    @Override protected void onDestroy() {
        updater.close();
        super.onDestroy();
    }

    /** on in Android's settings, which can be true before (or without) Android actually starting the service */
    private boolean switchedOn() {
        String on = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        return on != null && on.contains(getPackageName() + "/");
    }

    private boolean askedControl, toldStuck;

    /**
     * Android's switch is on but the service never started: common after an app update, and on phones that close
     * apps to save battery. No app can flip that switch itself, so lead the person through it.
     */
    private void fixControl() {
        if (isFinishing() || updater.outdated() || !hasControl() || ControlService.instance != null || !switchedOn()
                || !ShareService.controlAllowed(this) || toldStuck) return;
        toldStuck = true;
        new AlertDialog.Builder(this).setTitle("Control needs a restart")
                .setMessage("Accessibility shows MirrorLink control as on, but Android has not started it.\n\n"
                        + "1. Tap Open settings.\n2. Choose MirrorLink control.\n3. Turn it OFF, then ON again.\n\n"
                        + "If it happens again, tap Keep it running and allow Autostart and no battery limit for MirrorLink.")
                .setPositiveButton("Open settings", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
                    startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                } })
                .setNeutralButton("Keep it running", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) { keepRunning(); } })
                .setNegativeButton("Later", null).show();
    }

    /** Xiaomi and similar have their own "Autostart" list; elsewhere the app's settings page holds the battery limit */
    private void keepRunning() {
        try {
            startActivity(new Intent().setClassName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"));
        } catch (Exception e) {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
        }
    }

    /** once each time the app is opened: say what the permission does, then go to where it is turned on */
    private void askForControl() {
        if (askedControl || !hasControl() || ControlService.instance != null || switchedOn() || !ShareService.controlAllowed(this)) return;
        askedControl = true;
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle("Allow control of this phone?");
        b.setMessage("With the Accessibility permission, devices you allow can tap, swipe and type on this phone while you share it. "
                + "Allow only your own devices or people you know.\n\nOn the next screen choose MirrorLink control and turn it on.");
        b.setPositiveButton("Continue", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        } });
        b.setNegativeButton("Not now", null);
        b.show();
    }

    private final Runnable stuck = new Runnable() { public void run() { render(); fixControl(); } };

    @Override protected void onPause() {
        super.onPause();
        address.removeCallbacks(stuck);
        ShareService.onChange = null;
        updater.pause();
    }

    private void render() {
        ShareService s = ShareService.instance;
        Host host = s == null ? null : s.host();
        boolean on = host != null;
        stop.setVisibility(on ? View.VISIBLE : View.GONE);
        boolean near = isNearby();
        if (ShareService.instance != null) screens = true; // sharing: stay with the screen share page
        choose.setVisibility(screens || on ? View.GONE : View.VISIBLE);
        back.setVisibility(screens && !on ? View.VISIBLE : View.GONE);
        watch.setVisibility(on || near || !screens ? View.GONE : View.VISIBLE);
        find.setVisibility(on || !near || !screens ? View.GONE : View.VISIBLE);
        tabs.setVisibility(on ? View.GONE : View.VISIBLE);
        hintLine.setVisibility(on ? View.GONE : View.VISIBLE);
        place.setVisibility(on || near || installedFrom != null ? View.GONE : View.VISIBLE);
        setup.setVisibility(on || !screens ? View.GONE : View.VISIBLE);
        live.setVisibility(on ? View.VISIBLE : View.GONE);
        controlCard.setVisibility(screens || on ? View.VISIBLE : View.GONE);
        control.setVisibility(View.GONE);
        // on only when control would really work
        allow.setChecked(hasControl() && ShareService.controlAllowed(this) && ControlService.instance != null);
        if (!hasControl()) controlNote.setText("This is the standard app: devices you allow can only watch. Control needs the control edition, installed from a computer (see your website's phone page).");
        else if (!ShareService.controlAllowed(this)) controlNote.setText("Off. Devices you allow can only watch.");
        else controlNote.setText(ControlService.instance != null
                ? "✓ On. Devices you allow can tap, swipe and type. Switch it off any time."
                : switchedOn() ? "MirrorLink control is switched on, but Android has not started it. This can happen after an update. "
                + "Open Accessibility settings, turn MirrorLink control off, then on again. If it still does not start, restart the phone."
                : "Remote control is off. To let an allowed device tap, swipe and type: open Accessibility settings, choose MirrorLink control and turn it on."
                + (Build.VERSION.SDK_INT >= 33 ? "\n\nIf Android says \"Restricted setting\": open this app's info page, tap ⋮ at the top, choose \"Allow restricted settings\", then try again." : ""));
        if (hasControl() && ShareService.controlAllowed(this) && ControlService.instance == null) control.setVisibility(View.VISIBLE);
        if (!on) {
            saved.setVisibility(View.GONE);
            savedShown = peersShown = null;
            drawn = "";
            brightness(false);
            if (dialog != null) dialog.dismiss();
            dialogFor = "";
            return;
        }
        final Host h = host;
        Host.View v = host.view();
        boolean local = v.link.startsWith("http://");
        status.setText(v.online ? v.peers.isEmpty() ? "Ready to connect" : "Sharing" : near ? "Starting…" : "Connecting to your website… the first time can take a minute");
        how.setText(near ? "On the other device, open MirrorLink, choose Nearby, pick this phone and type this code."
                + (local ? "\n\nAddress, if it is not listed: " + Local.addresses().toString().replaceAll("[\\[\\]]", "") : "")
                : "Scan the QR code, or open MirrorLink on the other device and type this code.");
        // nearby devices connect with the code; a QR is for the internet way
        qr.setVisibility(v.link.isEmpty() || near ? View.GONE : View.VISIBLE);
        code.setText(v.shortCode);
        if (!v.link.equals(drawn) && !v.link.isEmpty()) qr.setImageBitmap(picture(drawn = v.link));
        brightness(!near && !v.link.isEmpty() && v.peers.isEmpty()); // a bright screen is much easier for a camera to read

        StringBuilder key = new StringBuilder();
        for (String[] p : v.peers) key.append(p[0]).append(p[1]).append(p[2]);
        if (!key.toString().equals(peersShown)) {
            peersShown = key.toString();
            peers.removeAllViews();
            for (final String[] p : v.peers)
                peers.addView(row(p[1], p[2].equals("control") ? "can control" : "view only", "Disconnect", new View.OnClickListener() {
                    public void onClick(View x) { h.kick(p[0]); }
                }));
        }
        key = new StringBuilder("#");
        for (String[] p : v.saved) key.append(p[0]);
        if (!key.toString().equals(savedShown)) {
            savedShown = key.toString();
            saved.removeAllViews();
            saved.addView(label("Always allowed devices", 14, MUTE, false));
            for (final String[] p : v.saved)
                saved.addView(row(p[1], p[2].equals("control") ? "can control" : "view only", "Remove", new View.OnClickListener() {
                    public void onClick(View x) { h.forget(p[0]); }
                }));
        }
        saved.setVisibility(v.saved.isEmpty() ? View.GONE : View.VISIBLE);
        ask(host, v.request);
    }

    private void ask(final Host host, final Host.Request r) {
        String id = r == null ? "" : r.id;
        if (id.equals(dialogFor)) return;
        if (dialog != null) dialog.dismiss();
        dialogFor = id;
        if (r == null) return;
        final boolean onlyControl = id.startsWith("control:");
        AlertDialog.Builder b = new AlertDialog.Builder(this).setCancelable(false);
        final CheckBox always = new CheckBox(this);
        always.setText("Always allow this device while I am sharing");
        if (onlyControl) {
            b.setTitle(r.name + " wants to control this phone");
            b.setPositiveButton("Allow", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) { host.answerControl(r.id, true); } });
            b.setNegativeButton("Deny", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) { host.answerControl(r.id, false); } });
        } else {
            b.setTitle(r.name + " wants to connect");
            b.setMessage("Check that the other device shows " + r.code + ".\n\nAllow only your own devices or people you know. Never a caller or a stranger.");
            b.setView(always);
            // only offer control when this app can actually give it
            final boolean offer = hasControl() && ShareService.controlAllowed(this);
            if (offer) b.setPositiveButton("Allow control", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) {
                host.answer(r.id, true, true, always.isChecked());
                if (ControlService.instance == null) {
                    Toast.makeText(MainActivity.this, switchedOn() ? "Turn MirrorLink control OFF, then ON again" : "One more step: turn on MirrorLink control", Toast.LENGTH_LONG).show();
                    startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                }
            } });
            else b.setMessage("Check that the other device shows " + r.code + ".\n\n" + (hasControl() ? "Control is switched off" : "This is the standard app") + ": the other device can watch but not control. Allow only people you know.");
            b.setNeutralButton("View only", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) { host.answer(r.id, true, false, always.isChecked()); } });
            b.setNegativeButton("Deny", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) { host.answer(r.id, false, false, false); } });
        }
        dialog = b.show();
    }

    private void brightness(boolean full) {
        WindowManager.LayoutParams p = getWindow().getAttributes();
        float want = full ? 1f : -1f; // -1 is the phone's own setting
        if (p.screenBrightness == want) return;
        p.screenBrightness = want;
        getWindow().setAttributes(p);
    }

    private Bitmap picture(String text) {
        try {
            Map<EncodeHintType, Object> hints = new HashMap<>();
            hints.put(EncodeHintType.MARGIN, 4); // the white border cameras need to find the code
            int n = 600;
            BitMatrix m = new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, n, n, hints);
            int[] px = new int[n * n];
            for (int y = 0; y < n; y++) for (int x = 0; x < n; x++) px[y * n + x] = m.get(x, y) ? Color.BLACK : Color.WHITE;
            return Bitmap.createBitmap(px, n, n, Bitmap.Config.RGB_565);
        } catch (Exception e) { return null; }
    }

    /* ---- small layout helpers ---- */
    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private LinearLayout.LayoutParams spaced() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = dp(12);
        return p;
    }

    private LinearLayout card(LinearLayout parent) {
        LinearLayout l = column();
        l.setBackground(shape(CARD, dp(14), LINE));
        l.setPadding(dp(16), dp(14), dp(16), dp(14));
        parent.addView(l, spaced());
        return l;
    }

    private TextView label(String s, int size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return t;
    }

    private GradientDrawable shape(int color, int radius, int border) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radius);
        if (border != 0) g.setStroke(dp(1), border);
        return g;
    }

    /** SECOND is the quiet, outlined kind of button */
    private void tint(Button b, int color) {
        b.setBackground(shape(color == SECOND ? CARD : color, dp(10), color == SECOND ? LINE : 0));
        b.setTextColor(color == SECOND ? TEXT : Color.WHITE);
        b.setStateListAnimator(null);
    }

    private Button button(String s, int color) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(16);
        b.setMinHeight(dp(52));
        tint(b, color);
        return b;
    }

    private View row(String name, String detail, String action, View.OnClickListener click) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, dp(6), 0, dp(6));
        TextView t = label(name + "\n" + detail, 15, TEXT, false);
        r.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        Button b = button(action, SECOND);
        b.setTextSize(14);
        r.addView(b, new LinearLayout.LayoutParams(-2, -2));
        b.setOnClickListener(click);
        return r;
    }
}
