package app.mirrorlink;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.webkit.*;
import android.widget.FrameLayout;

/** Watching and controlling another screen, inside the app: your website's scanner and viewer. */
public class WebActivity extends Activity {
    private WebView web;
    private FrameLayout frame;
    private PermissionRequest camera;
    private ValueCallback<Uri[]> photo;
    private Uri home;
    private FileBridge files;

    /** the viewer page packed inside the app, for "Nearby" */
    static Local.Pages pages(android.content.Context c) {
        final android.content.res.AssetManager assets = c.getApplicationContext().getAssets();
        return new Local.Pages() { public byte[] get(String name) throws java.io.IOException {
            java.io.InputStream in = assets.open(name);
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            in.close();
            return out.toByteArray();
        } };
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        home = Uri.parse(getIntent().getStringExtra("url"));
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        frame = new FrameLayout(this);
        web = new WebView(this);
        web.setBackgroundColor(0xfff3f5f9);
        frame.addView(web);
        setContentView(frame);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true); // remembers saved laptops and mouse settings
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);
        s.setUserAgentString(s.getUserAgentString() + " MirrorLinkApp");
        files = new FileBridge(this);
        web.addJavascriptInterface(files, "MLApp");
        // saving into Downloads needs a permission only before Android 10
        if (android.os.Build.VERSION.SDK_INT < 29 && "/files".equals(home.getPath())
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[] { Manifest.permission.WRITE_EXTERNAL_STORAGE }, 3);
        web.setWebViewClient(new WebViewClient() {
            @Override public void doUpdateVisitedHistory(WebView v, String url, boolean reload) { bars(); }
            // only your own website opens in here
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                // "Connect to another screen" in a nearby view goes back to the app's own screen
                if ("127.0.0.1".equals(r.getUrl().getHost()) && "/".equals(r.getUrl().getPath())) { finish(); return true; }
                if (ours(r.getUrl())) return false;
                try { startActivity(new Intent(Intent.ACTION_VIEW, r.getUrl())); } catch (Exception ignored) { }
                return true;
            }
            @Override public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
                if (!r.isForMainFrame()) return;
                v.loadData("<body style='background:%230e1116;color:%23eee;font:16px sans-serif;text-align:center;padding:40px'>"
                        + "Cannot reach your website. Check the internet connection and the address, then go back and try again.</body>", "text/html", "utf-8");
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public void onPermissionRequest(final PermissionRequest r) {
                runOnUiThread(new Runnable() { public void run() {
                    boolean video = false;
                    for (String x : r.getResources()) video |= PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(x);
                    if (!video || !ours(r.getOrigin())) { r.deny(); return; }
                    camera = r;
                    if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) grant();
                    else requestPermissions(new String[] { Manifest.permission.CAMERA }, 1);
                } });
            }
            @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> result, FileChooserParams params) {
                if (photo != null) photo.onReceiveValue(null);
                photo = result;
                Intent pick = params.createIntent();
                if (params.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE) {
                    pick.setType("*/*");
                    pick.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                }
                try { startActivityForResult(pick, 2); }
                catch (Exception e) { photo = null; return false; }
                return true;
            }
        });
        web.loadUrl(home.toString());
    }

    private boolean ours(Uri u) {
        return u != null && home.getScheme().equals(u.getScheme()) && home.getHost().equalsIgnoreCase(u.getHost()) && home.getPort() == u.getPort();
    }

    private void grant() {
        if (camera != null) camera.grant(new String[] { PermissionRequest.RESOURCE_VIDEO_CAPTURE });
        camera = null;
    }

    @Override public void onRequestPermissionsResult(int request, String[] names, int[] results) {
        if (request != 1 || camera == null) return;
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) grant();
        else { camera.deny(); camera = null; }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        if (request != 2 || photo == null) return;
        Uri[] chosen = WebChromeClient.FileChooserParams.parseResult(result, data);
        if (result == RESULT_OK && data != null && data.getClipData() != null) {
            chosen = new Uri[data.getClipData().getItemCount()];
            for (int i = 0; i < chosen.length; i++) chosen[i] = data.getClipData().getItemAt(i).getUri();
        }
        photo.onReceiveValue(chosen);
        photo = null;
    }

    // while watching a screen, hide the phone's own bars so the picture gets all the room
    private void bars() {
        String path = web.getUrl() == null ? "" : String.valueOf(Uri.parse(web.getUrl()).getPath());
        getWindow().getDecorView().setSystemUiVisibility(!path.equals("/view") ? 0
                : View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus) bars();
    }

    @Override public void onBackPressed() {
        if (web.canGoBack()) web.goBack();
        else finish();
    }

    @Override protected void onDestroy() {
        files.sharing(false);
        files.abort();
        web.destroy();
        super.onDestroy();
    }
}
