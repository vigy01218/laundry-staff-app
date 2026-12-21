package com.laundry.staff;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.NotificationManager;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Message;
import android.provider.CallLog;
import android.provider.Settings;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.util.HashSet;
import java.util.Set;

/**
 * The staff app is a window onto the shop's website: it opens the Runner or Ironman page and keeps
 * the staff member signed in. Website changes show up here straight away, with no app update.
 *
 * What the app adds on top of the website:
 *  - Call, WhatsApp, Maps and UPI links open the right app on the phone.
 *  - window.LaundryApp, used by the runner page (js/calls.js) to read calls with the runner's own
 *    customers, so the shop can see whether a customer was called.
 *  - Order alerts on the phone (PushService), even when the app is closed: the page saves this phone's
 *    Firebase address (js/push.js), and the website sends "New pickup" / "Order ready" alerts to it.
 */
public class MainActivity extends Activity {

    // The shop's website. Change this if the site moves to a new address, then make a new release.
    static final String HOST = "www.lasyalaundry.workers.dev";
    static final String HOME = "https://" + HOST + "/runner.html";   // sends Ironmen and admins on to their own page

    private static final int REQ_CALL_LOG = 7;
    private static final int REQ_NOTIFY = 8;
    private static final int REQ_CAMERA = 9;
    private PermissionRequest cameraAsk;   // the page asked for the camera; waiting for the runner's answer
    static final String EXTRA_URL = "open_url";   // set by a tapped order alert
    private static WeakReference<MainActivity> live = new WeakReference<>(null);
    private WebView web;
    private volatile String currentUrl = HOME;
    private WebView popup;   // short-lived, catches window.open(...) and hands the link to another app

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        web = new WebView(this);
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);   // the "order ready" chime
        s.setSupportMultipleWindows(true);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        s.setAllowFileAccess(false);
        s.setUserAgentString(s.getUserAgentString() + " LaundryStaffApp/" + versionName());
        CookieManager.getInstance().setAcceptCookie(true);

        web.addJavascriptInterface(new Bridge(), "LaundryApp");
        web.setWebViewClient(new Client());
        web.setWebChromeClient(new Chrome());

        live = new WeakReference<>(this);
        PushService.makeChannel(this);
        PushService.fetchToken(this);

        String fromAlert = alertUrl(getIntent());
        if (fromAlert != null) web.loadUrl(fromAlert);
        else if (savedInstanceState != null) web.restoreState(savedInstanceState);
        else web.loadUrl(HOME);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        String fromAlert = alertUrl(intent);
        if (fromAlert != null) web.loadUrl(fromAlert);
    }

    @Override
    protected void onDestroy() {
        if (live.get() == this) live = new WeakReference<>(null);
        super.onDestroy();
    }

    /** The page an order alert should open (only the shop's own site), or null. */
    static String alertUrl(Intent i) {
        String u = i == null ? null : i.getStringExtra(EXTRA_URL);
        if (u == null) return null;
        if (u.isEmpty() || !u.startsWith("/")) return HOME;
        return "https://" + HOST + u;
    }

    /** Fire a window event on the open page, from any thread. detail is plain text or null. */
    static void tellPage(String event, String detail) {
        MainActivity a = live.get();
        if (a == null) return;
        String d = detail == null ? "null" : JSONObject.quote(detail);
        a.runOnUiThread(() -> {
            if (a.web != null) a.web.evaluateJavascript("window.dispatchEvent(new CustomEvent('" + event + "', { detail: " + d + " }))", null);
        });
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        web.saveState(out);
    }

    @Override
    protected void onResume() {
        super.onResume();
        web.onResume();
        // Back from a call: let the page send the new call straight away.
        web.evaluateJavascript("window.dispatchEvent(new Event('laundryapp-resume'))", null);
    }

    @Override
    protected void onPause() {
        web.onPause();
        CookieManager.getInstance().flush();
        super.onPause();
    }

    @Override
    public void onBackPressed() {
        if (web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    // ---------- Links ----------

    static boolean isOurSite(Uri u) {
        return u != null && "https".equals(u.getScheme()) && HOST.equalsIgnoreCase(u.getHost());
    }

    /** true when the link was handled here (opened in another app, or sent to the staff home page). */
    boolean handleLink(WebView view, Uri u) {
        if (isOurSite(u)) {
            String path = u.getPath();
            // The website's home page is for customers. Signing out lands there, so go to staff sign-in instead.
            if (path == null || path.isEmpty() || "/".equals(path) || "/index.html".equals(path)) {
                view.loadUrl(HOME);
                return true;
            }
            return false;
        }
        String scheme = u.getScheme() == null ? "" : u.getScheme();
        if (scheme.equals("about") || scheme.equals("data") || scheme.equals("blob")) return false;
        openOutside(u);
        return true;
    }

    void openOutside(Uri u) {
        Intent i;
        if ("tel".equals(u.getScheme())) {
            i = new Intent(Intent.ACTION_DIAL, u);   // opens the dialer with the number; the runner taps call
        } else if ("intent".equals(u.getScheme())) {
            try {
                i = Intent.parseUri(u.toString(), Intent.URI_INTENT_SCHEME);
                i.addCategory(Intent.CATEGORY_BROWSABLE);
                i.setComponent(null);
                i.setSelector(null);
            } catch (Exception e) {
                return;
            }
        } else {
            i = new Intent(Intent.ACTION_VIEW, u);
        }
        try {
            startActivity(i);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "No app on this phone can open that.", Toast.LENGTH_LONG).show();
        }
    }

    private class Client extends WebViewClient {
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
            return handleLink(view, req.getUrl());
        }

        @Override
        public void onPageStarted(WebView view, String url, Bitmap favicon) {
            currentUrl = url;
        }

        @Override
        public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
            currentUrl = url;
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest req, WebResourceError err) {
            if (!req.isForMainFrame()) return;
            String failed = req.getUrl().toString();
            String html = asset("offline.html").replace("{{URL}}", isOurSite(req.getUrl()) ? failed : HOME);
            view.loadDataWithBaseURL("https://" + HOST + "/", html, "text/html", "utf-8", failed);
        }
    }

    private class Chrome extends WebChromeClient {
        // The page's "Scan invoice" button: let our own site use the back camera to read the QR code.
        @Override
        public void onPermissionRequest(PermissionRequest request) {
            boolean wantsCamera = false;
            for (String r : request.getResources()) if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(r)) wantsCamera = true;
            if (!wantsCamera || !isOurSite(request.getOrigin())) {
                request.deny();
                return;
            }
            if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                request.grant(new String[]{PermissionRequest.RESOURCE_VIDEO_CAPTURE});
                return;
            }
            if (cameraAsk != null) cameraAsk.deny();
            cameraAsk = request;
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA);
        }

        @Override
        public void onPermissionRequestCanceled(PermissionRequest request) {
            if (cameraAsk == request) cameraAsk = null;
        }

        // window.open(...): WhatsApp payment links and the like. Catch the address and open it in its app.
        @Override
        public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, Message resultMsg) {
            if (popup != null) popup.destroy();
            popup = new WebView(MainActivity.this);
            popup.setWebViewClient(new WebViewClient() {
                @Override
                public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                    takeOver(v, req.getUrl());
                    return true;
                }

                @Override
                public void onPageStarted(WebView v, String url, Bitmap favicon) {
                    if (url != null && !url.startsWith("about:")) takeOver(v, Uri.parse(url));
                }
            });
            WebView.WebViewTransport t = (WebView.WebViewTransport) resultMsg.obj;
            t.setWebView(popup);
            resultMsg.sendToTarget();
            return true;
        }

        private void takeOver(WebView v, Uri u) {
            v.stopLoading();
            if (isOurSite(u)) web.loadUrl(u.toString());
            else openOutside(u);
        }
    }

    // ---------- Call records ----------

    boolean hasCallLog() {
        return checkSelfPermission(Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED;
    }

    void askCallLog() {
        if (hasCallLog()) {
            notifyPermission();
            return;
        }
        SharedPreferences p = getSharedPreferences("app", Context.MODE_PRIVATE);
        boolean askedBefore = p.getBoolean("asked_call_log", false);
        if (askedBefore && !shouldShowRequestPermissionRationale(Manifest.permission.READ_CALL_LOG)) {
            // The runner said "Don't ask again": Android won't show the question, so open the app's settings.
            Toast.makeText(this, "Tap Permissions, then Call logs, then Allow.", Toast.LENGTH_LONG).show();
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", getPackageName(), null)));
            return;
        }
        p.edit().putBoolean("asked_call_log", true).apply();
        requestPermissions(new String[]{Manifest.permission.READ_CALL_LOG}, REQ_CALL_LOG);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == REQ_CALL_LOG || requestCode == REQ_NOTIFY) notifyPermission();
        if (requestCode == REQ_CAMERA && cameraAsk != null) {
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
                cameraAsk.grant(new String[]{PermissionRequest.RESOURCE_VIDEO_CAPTURE});
            } else {
                cameraAsk.deny();
                if (!shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
                    Toast.makeText(this, "To scan invoices, tap Permissions, then Camera, then Allow.", Toast.LENGTH_LONG).show();
                    startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", getPackageName(), null)));
                }
            }
            cameraAsk = null;
        }
    }

    void notifyPermission() {
        web.evaluateJavascript("window.dispatchEvent(new Event('laundryapp-permission'))", null);
    }

    // ---------- Order alerts ----------

    boolean hasAlerts() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false;
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        return nm == null || nm.areNotificationsEnabled();
    }

    void askAlerts() {
        if (hasAlerts()) {
            notifyPermission();
            return;
        }
        SharedPreferences p = getSharedPreferences("app", Context.MODE_PRIVATE);
        boolean askedBefore = p.getBoolean("asked_notify", false);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                && (!askedBefore || shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS))) {
            p.edit().putBoolean("asked_notify", true).apply();
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFY);
            return;
        }
        // Switched off, or "Don't allow" twice: Android won't ask again, so open the app's alert settings.
        Toast.makeText(this, "Switch on notifications for Laundry Staff.", Toast.LENGTH_LONG).show();
        Intent i = Build.VERSION.SDK_INT >= 26
                ? new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName())
                : new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", getPackageName(), null));
        try {
            startActivity(i);
        } catch (ActivityNotFoundException e) {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", getPackageName(), null)));
        }
    }

    static String last10(String number) {
        if (number == null) return "";
        String d = number.replaceAll("\\D", "");
        return d.length() > 10 ? d.substring(d.length() - 10) : d;
    }

    /** Calls since sinceMs with any of the given numbers (last 10 digits). Other calls are never read out. */
    String readCalls(String numbersJson, double sinceMs) {
        JSONArray out = new JSONArray();
        if (!hasCallLog()) return out.toString();
        Set<String> wanted = new HashSet<>();
        try {
            JSONArray a = new JSONArray(numbersJson);
            for (int i = 0; i < a.length(); i++) {
                String n = last10(a.optString(i));
                if (n.length() == 10) wanted.add(n);
            }
        } catch (Exception e) {
            return out.toString();
        }
        if (wanted.isEmpty()) return out.toString();
        String[] cols = {CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DATE, CallLog.Calls.DURATION};
        try (Cursor c = getContentResolver().query(CallLog.Calls.CONTENT_URI, cols,
                CallLog.Calls.DATE + " > ?", new String[]{String.valueOf((long) sinceMs)},
                CallLog.Calls.DATE + " DESC")) {
            if (c == null) return out.toString();
            while (c.moveToNext() && out.length() < 500) {
                String n = last10(c.getString(0));
                if (!wanted.contains(n)) continue;
                String dir;
                switch (c.getInt(1)) {
                    case CallLog.Calls.OUTGOING_TYPE: dir = "outgoing"; break;
                    case CallLog.Calls.INCOMING_TYPE: dir = "incoming"; break;
                    case CallLog.Calls.MISSED_TYPE: dir = "missed"; break;
                    case CallLog.Calls.REJECTED_TYPE: dir = "rejected"; break;
                    default: continue;
                }
                JSONObject o = new JSONObject();
                o.put("phone", n);
                o.put("direction", dir);
                o.put("started_at", c.getLong(2));
                o.put("duration_s", c.getLong(3));
                out.put(o);
            }
        } catch (Exception e) {
            // no access, or the phone's call list is not readable: send nothing
        }
        return out.toString();
    }

    /** What the website can use. Only answers while the app shows the shop's own website. */
    private class Bridge {
        private boolean ours() {
            return isOurSite(Uri.parse(currentUrl == null ? "" : currentUrl));
        }

        @JavascriptInterface
        public String version() {
            return versionName();
        }

        @JavascriptInterface
        public boolean hasCallAccess() {
            return ours() && hasCallLog();
        }

        @JavascriptInterface
        public void askCallAccess() {
            if (ours()) runOnUiThread(MainActivity.this::askCallLog);
        }

        /** false when this app was built without Firebase: the page then shows nothing about alerts. */
        @JavascriptInterface
        public boolean pushSupported() {
            return PushService.available(MainActivity.this);
        }

        /** This phone's Firebase address, or "" until Firebase answers ('laundryapp-pushtoken' fires then). */
        @JavascriptInterface
        public String pushToken() {
            return ours() ? PushService.savedToken(MainActivity.this) : "";
        }

        @JavascriptInterface
        public boolean hasPushAccess() {
            return hasAlerts();
        }

        /** From 1.2: the app says new pickups out loud itself, so the page should stay quiet. */
        @JavascriptInterface
        public boolean speaksAlerts() {
            return PushService.available(MainActivity.this);
        }

        @JavascriptInterface
        public void askPushAccess() {
            if (ours()) runOnUiThread(MainActivity.this::askAlerts);
        }

        @JavascriptInterface
        public String getCalls(String numbersJson, double sinceMs) {
            if (!ours()) return "[]";
            return readCalls(numbersJson, sinceMs);
        }
    }

    // ---------- Small helpers ----------

    String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    String asset(String name) {
        try (InputStream in = getAssets().open(name)) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
            return b.toString("UTF-8");
        } catch (Exception e) {
            return "<p>No internet. <a href=\"{{URL}}\">Try again</a></p>";
        }
    }
}
