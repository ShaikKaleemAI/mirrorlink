package app.mirrorlink;

import android.app.Activity;
import android.content.ContentValues;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.MimeTypeMap;
import java.io.*;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * What the File share page needs from the phone: saving received files into Downloads, and finding devices nearby.
 * Only your own website and the pages packed in the app are ever loaded next to it.
 */
final class FileBridge {
    private final Activity activity;
    private OutputStream out;
    private Uri uri;   // Android 10 and newer
    private File file; // older
    private int current;

    FileBridge(Activity a) { activity = a; }

    private Local local() throws IOException { return Local.start(WebActivity.pages(activity)); }

    @JavascriptInterface public String address() {
        List<String> all = Local.addresses();
        return all.isEmpty() ? "" : all.get(0) + ":" + Local.PORT;
    }

    @JavascriptInterface public boolean setTarget(String to) {
        if (to.length() > 0 && !to.matches("(10\\.\\d+|192\\.168|172\\.(1[6-9]|2\\d|3[01])|169\\.254)\\.\\d+\\.\\d+:\\d{1,5}")) return false;
        try { local().target = to; return true; } catch (IOException e) { return false; }
    }

    /** others may only reach this phone while it is sharing its screen or sending files */
    @JavascriptInterface public void sharing(boolean on) {
        try {
            Local l = local();
            l.name = Build.MODEL;
            l.sharing = on || ShareService.instance != null;
        } catch (IOException ignored) { }
    }

    @JavascriptInterface public String peers() {
        JSONArray list = new JSONArray();
        try {
            for (String[] d : local().discover(1200)) list.put(new JSONObject().put("name", d[0]).put("address", d[1]));
        } catch (Exception ignored) { }
        return list.toString();
    }

    @JavascriptInterface public void close() {
        activity.runOnUiThread(new Runnable() { public void run() { activity.finish(); } });
    }

    /** starts a file in Downloads; returns its number, or -1 if it cannot be made */
    @JavascriptInterface public synchronized int save(String name, String type) {
        abort();
        name = name.replaceAll("[\\\\/:*?\"<>|\\x00-\\x1f]", "_");
        if (name.length() > 120) name = name.substring(name.length() - 120);
        if (name.isEmpty() || name.startsWith(".")) name = "file" + name;
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues v = new ContentValues();
                v.put("_display_name", name);
                int dot = name.lastIndexOf('.');
                String known = dot < 0 ? null : MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(dot + 1).toLowerCase(java.util.Locale.ROOT));
                v.put("mime_type", known != null ? known : "application/octet-stream");
                v.put("is_pending", 1); // not shown until it is complete
                uri = activity.getContentResolver().insert(Uri.parse("content://media/external/downloads"), v);
                out = activity.getContentResolver().openOutputStream(uri);
            } else {
                File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                dir.mkdirs();
                file = new File(dir, name);
                for (int i = 2; file.exists(); i++) file = new File(dir, i + "-" + name);
                out = new FileOutputStream(file);
            }
            return ++current;
        } catch (Exception e) {
            android.util.Log.w("MirrorLink", "save", e);
            abort();
            return -1;
        }
    }

    @JavascriptInterface public synchronized boolean chunk(int id, String base64) {
        if (id != current || out == null) return false;
        try { out.write(Base64.decode(base64, Base64.DEFAULT)); return true; }
        catch (Exception e) { return false; }
    }

    @JavascriptInterface public synchronized boolean done(int id) {
        if (id != current || out == null) return false;
        try {
            out.close();
            out = null;
            if (uri != null) {
                ContentValues v = new ContentValues();
                v.put("is_pending", 0);
                activity.getContentResolver().update(uri, v, null, null);
            }
            uri = null;
            file = null;
            return true;
        } catch (Exception e) { abort(); return false; }
    }

    /** throws away a file that did not arrive completely */
    @JavascriptInterface public synchronized void abort() {
        try { if (out != null) out.close(); } catch (IOException ignored) { }
        try { if (uri != null) activity.getContentResolver().delete(uri, null, null); } catch (Exception ignored) { }
        if (out != null && file != null) file.delete();
        out = null;
        uri = null;
        file = null;
    }
}
