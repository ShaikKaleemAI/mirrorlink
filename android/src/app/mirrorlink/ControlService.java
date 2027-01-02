package app.mirrorlink;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Context;
import android.graphics.Path;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONObject;

/** Turns the viewer's mouse and keyboard into touches and typing. Only works once the owner switches it on in Settings. */
public class ControlService extends AccessibilityService {
    static volatile ControlService instance;
    static volatile Runnable onChange;
    private final Handler main = new Handler(Looper.getMainLooper());

    // pointer, 0..1 of the screen
    private double x = .5, y = .5;
    private boolean down, rightDown;
    private long downAt;
    private final List<double[]> trail = new ArrayList<>();
    private double scrollX, scrollY;

    // a live touch (Android 8+): one stroke that is continued as the finger moves
    private GestureDescription.StrokeDescription stroke;
    private float atX, atY;
    private boolean busy, lifting, pressAgain, liftAgain;
    private boolean scrollQueued;
    private final Set<String> mods = new HashSet<>();

    @Override protected void onServiceConnected() { instance = this; changed(); }
    @Override public boolean onUnbind(android.content.Intent i) { if (instance == this) instance = null; changed(); return super.onUnbind(i); }
    @Override public void onDestroy() { if (instance == this) instance = null; changed(); super.onDestroy(); }
    @Override public void onAccessibilityEvent(AccessibilityEvent e) { } // nothing on the screen is read unless someone types
    @Override public void onInterrupt() { }

    // while sharing the share service listens; otherwise tell the screen, which is usually drawn before this service starts
    private static void changed() {
        Runnable r = onChange != null ? onChange : ShareService.onChange;
        if (r != null) r.run();
    }

    void input(final JSONObject m) {
        main.post(new Runnable() { public void run() {
            try { apply(m); } catch (Exception e) { android.util.Log.e("MirrorLink", "input", e); }
        } });
    }

    void release() {
        main.post(new Runnable() { public void run() {
            down = rightDown = pressAgain = liftAgain = false; trail.clear(); mods.clear(); scrollX = scrollY = 0;
            if (stroke != null) { lifting = true; pump(); }
        } });
    }

    private DisplayMetrics screen() {
        DisplayMetrics m = new DisplayMetrics();
        ((WindowManager) getSystemService(Context.WINDOW_SERVICE)).getDefaultDisplay().getRealMetrics(m);
        return m;
    }

    private static double clamp(double v) { return Math.max(0, Math.min(1, v)); }

    private void apply(JSONObject m) throws Exception {
        String t = m.getString("t");
        if (t.equals("move")) { x = clamp(m.getDouble("x")); y = clamp(m.getDouble("y")); track(); pump(); }
        else if (t.equals("rel")) {
            DisplayMetrics s = screen();
            x = clamp(x + m.getDouble("dx"));
            y = clamp(y + m.getDouble("dy") * s.widthPixels / s.heightPixels); // the viewer measures both ways in widths
            track(); pump();
        } else if (t.equals("down")) {
            if (m.optString("b").equals("right")) rightDown = true;
            else if (!m.optString("b").equals("middle")) {
                if (Build.VERSION.SDK_INT >= 26) touchDown();
                else { down = true; downAt = SystemClock.uptimeMillis(); trail.clear(); track(); }
            }
        } else if (t.equals("up")) {
            if (m.optString("b").equals("right")) { if (rightDown) press(700); rightDown = false; }
            else if (m.optString("b").equals("middle")) performGlobalAction(GLOBAL_ACTION_RECENTS);
            else if (Build.VERSION.SDK_INT >= 26) touchUp();
            else if (down) { down = false; finishDrag(); }
        } else if (t.equals("scroll")) {
            scrollX += m.optDouble("dx", 0); scrollY += m.optDouble("dy", 0);
            if (!scrollQueued) { scrollQueued = true; main.postDelayed(new Runnable() { public void run() { swipe(); } }, 90); }
        } else if (t.equals("nav")) {
            if (m.getString("a").equals("notifications")) performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS);
            else if (m.getString("a").equals("hide")) // 15 is "dismiss notification shade" (Android 12); before that, Back closes it
                performGlobalAction(Build.VERSION.SDK_INT >= 31 ? 15 : GLOBAL_ACTION_BACK);
        } else if (t.equals("text")) type(m.getString("v"));
        else if (t.equals("keydown")) key(m.getString("k"));
        else if (t.equals("keyup")) mods.remove(m.getString("k"));
    }

    private float nowX() { return px(x, screen().widthPixels); }
    private float nowY() { return px(y, screen().heightPixels); }

    private void touchDown() {
        if (stroke != null) { if (lifting) { pressAgain = true; liftAgain = false; } return; }
        atX = nowX(); atY = nowY();
        lifting = false;
        Path p = new Path();
        p.moveTo(atX, atY);
        stroke = new GestureDescription.StrokeDescription(p, 0, 1, true);
        send();
    }

    private void touchUp() {
        if (pressAgain) { liftAgain = true; return; } // a second tap arrived before the first one finished
        if (stroke == null) return;
        lifting = true;
        pump();
    }

    /** move the held finger to where the pointer is now, or lift it */
    private void pump() {
        if (Build.VERSION.SDK_INT < 26 || stroke == null || busy) return;
        float toX = nowX(), toY = nowY();
        boolean moved = toX != atX || toY != atY;
        if (!moved && !lifting) return; // the finger stays down until something changes, so long presses work
        Path p = new Path();
        p.moveTo(atX, atY);
        if (moved) p.lineTo(toX, toY);
        stroke = stroke.continueStroke(p, 0, moved ? 12 : 1, !lifting);
        atX = toX; atY = toY;
        send();
    }

    private void send() {
        final GestureDescription.StrokeDescription sent = stroke;
        busy = true;
        boolean ok = dispatchGesture(new GestureDescription.Builder().addStroke(sent).build(), new GestureResultCallback() {
            @Override public void onCompleted(GestureDescription g) {
                if (stroke != sent) return;
                busy = false;
                if (sent.willContinue()) pump();
                else finished();
            }
            @Override public void onCancelled(GestureDescription g) { if (stroke == sent) finished(); } // e.g. the owner touched the screen
        }, main);
        if (!ok) finished();
    }

    private void finished() {
        stroke = null;
        busy = lifting = false;
        if (!pressAgain) return;
        pressAgain = false;
        touchDown();
        if (liftAgain) { liftAgain = false; touchUp(); }
    }

    private void track() {
        if (down && trail.size() < 400) trail.add(new double[] { x, y });
    }

    private float px(double v, int size) { return (float) Math.max(1, Math.min(size - 2, v * size)); }

    private void gesture(Path path, long millis) {
        // gestures are newer (Android 7) than the build tools, so they are created by name
        try {
            Class<?> description = Class.forName("android.accessibilityservice.GestureDescription");
            Class<?> stroke = Class.forName("android.accessibilityservice.GestureDescription$StrokeDescription");
            Class<?> builder = Class.forName("android.accessibilityservice.GestureDescription$Builder");
            Object b = builder.getConstructor().newInstance();
            builder.getMethod("addStroke", stroke).invoke(b, stroke.getConstructor(Path.class, long.class, long.class).newInstance(path, 0L, millis));
            Object gesture = builder.getMethod("build").invoke(b);
            Class<?> callback = Class.forName("android.accessibilityservice.AccessibilityService$GestureResultCallback");
            AccessibilityService.class.getMethod("dispatchGesture", description, callback, Handler.class).invoke(this, gesture, null, null);
        } catch (Exception e) { android.util.Log.e("MirrorLink", "gesture", e); }
    }

    private void press(long millis) {
        DisplayMetrics s = screen();
        Path p = new Path();
        p.moveTo(px(x, s.widthPixels), px(y, s.heightPixels));
        gesture(p, millis);
    }

    // a tap, a long press or a drag is sent as one stroke when the button is released
    private void finishDrag() {
        if (trail.isEmpty()) return;
        DisplayMetrics s = screen();
        Path p = new Path();
        double[] first = trail.get(0);
        p.moveTo(px(first[0], s.widthPixels), px(first[1], s.heightPixels));
        double far = 0;
        for (double[] q : trail) {
            p.lineTo(px(q[0], s.widthPixels), px(q[1], s.heightPixels));
            far = Math.max(far, Math.hypot(q[0] - first[0], q[1] - first[1]));
        }
        long held = SystemClock.uptimeMillis() - downAt;
        gesture(p, far < .012 ? (held < 450 ? 50 : Math.min(1500, held)) : Math.max(120, Math.min(2500, held)));
        trail.clear();
    }

    private void swipe() {
        scrollQueued = false;
        DisplayMetrics s = screen();
        double dx = Math.max(-.35, Math.min(.35, scrollX * .06)), dy = Math.max(-.35, Math.min(.35, scrollY * .06));
        if (Math.abs(dx) < .01 && Math.abs(dy) < .01) return; // keep small movements until they add up
        scrollX = scrollY = 0;
        // start away from the edges, where Android has its own swipe gestures
        double sx = Math.max(.15, Math.min(.85, x)) - dx / 2, sy = Math.max(.2, Math.min(.8, y)) - dy / 2;
        Path p = new Path();
        p.moveTo(px(sx, s.widthPixels), px(sy, s.heightPixels));
        p.lineTo(px(sx + dx, s.widthPixels), px(sy + dy, s.heightPixels));
        gesture(p, 110);
    }

    /* ---- keyboard ---- */
    private void key(String k) {
        if (k.equals("ctrl") || k.equals("shift") || k.equals("alt") || k.equals("cmd")) {
            if (k.equals("cmd")) performGlobalAction(GLOBAL_ACTION_HOME);
            mods.add(k);
            return;
        }
        if (k.equals("esc")) performGlobalAction(GLOBAL_ACTION_BACK);
        else if (k.equals("tab") && mods.contains("alt")) performGlobalAction(GLOBAL_ACTION_RECENTS);
        else if (k.equals("backspace")) edit(-1, "");
        else if (k.equals("delete")) edit(1, "");
        else if (k.equals("enter")) enter();
        else if (k.equals("left")) caret(-1);
        else if (k.equals("right")) caret(1);
        else if (k.equals("home")) caret(-100000);
        else if (k.equals("end")) caret(100000);
        else if (k.length() == 1) {
            if (mods.contains("ctrl")) shortcut(k.toLowerCase(java.util.Locale.ROOT));
            else if (!mods.contains("cmd") && !mods.contains("alt")) type(mods.contains("shift") ? shifted(k) : k);
        }
    }

    private static String shifted(String k) {
        String plain = "`1234567890-=[]\\;',./", up = "~!@#$%^&*()_+{}|:\"<>?";
        int i = plain.indexOf(k);
        return i >= 0 ? String.valueOf(up.charAt(i)) : k.toUpperCase(java.util.Locale.ROOT);
    }

    private AccessibilityNodeInfo field() {
        AccessibilityNodeInfo n = findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        return n != null && n.isEditable() ? n : null;
    }

    private String secret = ""; // password boxes hide their text from apps, so remember what was typed here
    private Object secretField;

    private String value(AccessibilityNodeInfo n) {
        if (n.isPassword()) {
            if (!n.equals(secretField)) { secretField = n; secret = ""; }
            if (n.getText() == null || n.getText().length() == 0) secret = "";
            return secret;
        }
        CharSequence c = n.getText();
        if (c == null) return "";
        if (Build.VERSION.SDK_INT >= 26) { // the grey hint is not real text
            try { if ((Boolean) AccessibilityNodeInfo.class.getMethod("isShowingHintText").invoke(n)) return ""; }
            catch (Exception ignored) { }
        }
        return c.toString();
    }

    private void set(AccessibilityNodeInfo n, String text, int caret) {
        Bundle b = new Bundle();
        b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
        n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b);
        if (n.isPassword()) secret = text;
        else select(n, caret, caret);
    }

    private void select(AccessibilityNodeInfo n, int from, int to) {
        Bundle b = new Bundle();
        b.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, from);
        b.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, to);
        n.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, b);
    }

    private int[] selection(AccessibilityNodeInfo n, int length) {
        int a = n.getTextSelectionStart(), b = n.getTextSelectionEnd();
        if (n.isPassword() || a < 0 || b < 0 || a > length || b > length) return new int[] { length, length };
        return new int[] { Math.min(a, b), Math.max(a, b) };
    }

    private void type(String s) { edit(0, s); }

    /** replace the selection with s; dir -1 removes the character before the caret, 1 the one after */
    private void edit(int dir, String s) {
        AccessibilityNodeInfo n = field();
        if (n == null) return;
        String v = value(n);
        int[] sel = selection(n, v.length());
        int a = sel[0], b = sel[1];
        if (a == b && dir < 0 && a > 0) a -= v.offsetByCodePoints(a, -1) == a - 2 ? 2 : 1;
        if (a == b && dir > 0 && b < v.length()) b = v.offsetByCodePoints(b, 1);
        set(n, v.substring(0, a) + s + v.substring(b), a + s.length());
    }

    private void caret(int by) {
        AccessibilityNodeInfo n = field();
        if (n == null || n.isPassword()) return;
        int length = value(n).length(), at = Math.max(0, Math.min(length, selection(n, length)[by < 0 ? 0 : 1] + by));
        select(n, at, at);
    }

    private void enter() {
        AccessibilityNodeInfo n = field();
        if (n == null) return;
        if (Build.VERSION.SDK_INT >= 30) {
            // ACTION_IME_ENTER is newer than the build tools, so look it up by its id
            for (AccessibilityNodeInfo.AccessibilityAction a : n.getActionList())
                if (a.getId() == 0x01020054) { n.performAction(a.getId()); return; }
        }
        edit(0, "\n");
    }

    private void shortcut(String k) {
        AccessibilityNodeInfo n = field();
        if (n == null) return;
        if (k.equals("a")) select(n, 0, value(n).length());
        else if (k.equals("c")) n.performAction(AccessibilityNodeInfo.ACTION_COPY);
        else if (k.equals("x")) n.performAction(AccessibilityNodeInfo.ACTION_CUT);
        else if (k.equals("v")) n.performAction(AccessibilityNodeInfo.ACTION_PASTE);
    }
}
