package com.emailpool.manager;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

public class MainActivity extends Activity {
    private static final int REQ_NOTIF = 1;
    private static final int REQ_FILE = 2;
    private static final int REQ_PUSH = 3;
    private static final int REQ_APK = 4;
    private static final int REQ_EXPORT = 5;
    private String exportPending;   // text waiting to be written once the user picks where to save it
    private String apkNotes = "";
    private boolean apkForce;
    private String pushTarget;     // device id the admin is sending a file to
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Runnable remoteTick = new Runnable() {
        @Override public void run() {
            final android.content.Context app = getApplicationContext();
            new Thread(() -> Updater.check(app, false)).start();   // update check on its own thread
            new Thread(() -> Remote.pull(app)).start();
            h.postDelayed(this, 30_000);
        }
    };

    private WebView web;
    private final Runnable onQueueChanged = this::pushToWeb;
    private ValueCallback<Uri[]> filePickCallback;
    private long lastSync;
    private static final Pattern EMAIL = Pattern.compile(
            "^[a-z0-9._%+'\\-]+@[a-z0-9\\-]+(\\.[a-z0-9\\-]+)*\\.[a-z]{2,}$");

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Chat.startFast(this);
        web = new WebView(this);
        web.setBackgroundColor(0xFF0B0F1A);
        web.setOverScrollMode(WebView.OVER_SCROLL_NEVER);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);          // file:///android_asset stays reachable
        s.setAllowContentAccess(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        Cfg.init(getApplicationContext());
        web.addJavascriptInterface(new Bridge(), "Native");
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                return !r.getUrl().toString().startsWith("file:///android_asset/");
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (filePickCallback != null) filePickCallback.onReceiveValue(null);
                filePickCallback = callback;
                Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("text/plain");
                try {
                    startActivityForResult(Intent.createChooser(i, "Select email|password list"), REQ_FILE);
                } catch (Exception e) {
                    filePickCallback = null;
                    Toast.makeText(MainActivity.this, "No file picker app found", Toast.LENGTH_SHORT).show();
                    return false;
                }
                return true;
            }
        });
        setContentView(web);
        web.loadUrl("file:///android_asset/index.html");
        handleUpdateIntent(getIntent());
        handleChatIntent(getIntent());
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        handleUpdateIntent(i);
        handleChatIntent(i);
    }

    /** Phone Back: the page closes its open card / page first; only when there is none the app goes back as usual. */
    @Override public void onBackPressed() {
        if (web == null) { super.onBackPressed(); return; }
        web.evaluateJavascript("(window.goBack&&window.goBack())===true", value -> {
            if (!"true".equals(value)) super.onBackPressed();
        });
    }

    private String pendingChat = "";

    /** Notification tapped ("Message from admin"): open the chat page. */
    private void handleChatIntent(Intent i) {
        if (i == null) return;
        String w = i.getStringExtra(Chat.EXTRA_CHAT);
        if (w == null || w.isEmpty()) return;
        i.removeExtra(Chat.EXTRA_CHAT);
        pendingChat = w;
        sendToWeb("onOpenChat", "\"" + w + "\"");           // page already loaded; otherwise the page asks via takeOpenChat()
    }

    /** Notification tapped ("Update available"): start the one-click update. */
    private void handleUpdateIntent(Intent i) {
        if (i != null && i.getBooleanExtra(Updater.EXTRA_UPDATE, false)) {
            i.removeExtra(Updater.EXTRA_UPDATE);
            Updater.start(this);
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_APK) {
            Uri u = (resultCode == RESULT_OK && data != null) ? data.getData() : null;
            if (u == null) { sendToWeb("onApkPublished", "{\"ok\":false,\"msg\":\"Cancelled\"}"); return; }
            final android.content.Context app = getApplicationContext();
            final String notes = apkNotes; final boolean force = apkForce;
            new Thread(() -> sendToWeb("onApkPublished", Updater.publish(app, u, notes, force).toString())).start();
            return;
        }
        if (requestCode == REQ_PUSH) {
            Uri u = (resultCode == RESULT_OK && data != null) ? data.getData() : null;
            String target = pushTarget;
            pushTarget = null;
            if (u != null && target != null) pushFile(u, target);
            else sendToWeb("onPushed", "{\"ok\":false,\"msg\":\"Cancelled\"}");
            return;
        }
        if (requestCode == REQ_EXPORT) {
            Uri u = (resultCode == RESULT_OK && data != null) ? data.getData() : null;
            String text = exportPending;
            exportPending = null;
            if (u == null || text == null) { sendToWeb("onExportSaved", "{\"ok\":false,\"msg\":\"Cancelled\"}"); return; }
            new Thread(() -> {
                String json;
                try (java.io.OutputStream out = getContentResolver().openOutputStream(u)) {
                    out.write(text.getBytes(StandardCharsets.UTF_8));
                    json = "{\"ok\":true}";
                } catch (Exception e) {
                    json = "{\"ok\":false,\"msg\":\"Could not save the file\"}";
                }
                sendToWeb("onExportSaved", json);
            }).start();
            return;
        }
        if (requestCode != REQ_FILE) return;
        Uri uri = (resultCode == RESULT_OK && data != null) ? data.getData() : null;
        if (filePickCallback != null) {
            filePickCallback.onReceiveValue(uri == null ? null : new Uri[]{uri});
            filePickCallback = null;
        }
        if (uri != null) importFile(uri);
    }

    /** Admin: reads the picked .txt and uploads it to the chosen phone's inbox (background thread). */
    private void pushFile(final Uri uri, final String target) {
        final android.content.Context app = getApplicationContext();
        new Thread(() -> {
            String json;
            try {
                StringBuilder sb = new StringBuilder();
                try (BufferedReader r = new BufferedReader(
                        new InputStreamReader(getContentResolver().openInputStream(uri), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = r.readLine()) != null) sb.append(line).append('\n');
                }
                json = Remote.push(app, target, sb.toString()).toString();
            } catch (Exception e) {
                json = "{\"ok\":false,\"msg\":\"Could not read or send the file\"}";
            }
            sendToWeb("onPushed", json);
        }).start();
    }

    /** Calls window.<fn>(<json>) in the page (any thread). */
    private void sendToWeb(final String fn, final String json) {
        runOnUiThread(() -> {
            if (web != null) web.evaluateJavascript("window." + fn + "&&window." + fn + "(" + json + ")", null);
        });
    }

    /** Reads a text file of "email|password" lines (one pair per line) and queues them. */
    private void importFile(Uri uri) {
        List<QueueStore.Pair> pairs = new ArrayList<>();
        int invalid = 0;
        try (BufferedReader r = new BufferedReader(
                new InputStreamReader(getContentResolver().openInputStream(uri), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                QueueStore.Pair p = parseLine(line);
                if (p != null) pairs.add(p); else if (!line.trim().isEmpty()) invalid++;
            }
        } catch (Exception e) {
            Toast.makeText(this, "Couldn't read that file", Toast.LENGTH_LONG).show();
            return;
        }
        int added = QueueStore.get(this).addAll(pairs);
        QueueBus.changed();
        Toast.makeText(this, "Added " + added + " • " + (pairs.size() - added) + " duplicate(s) • "
                + invalid + " invalid line(s)", Toast.LENGTH_LONG).show();
    }

    /** Parses one "email|password" line. Returns null if the line has no valid email. */
    private QueueStore.Pair parseLine(String line) {
        String t = line.trim();
        if (t.isEmpty()) return null;
        String email, password = "";
        int bar = t.indexOf('|');
        if (bar >= 0) {
            email = t.substring(0, bar).trim().toLowerCase();
            password = t.substring(bar + 1).trim();
        } else {
            email = t.replaceAll("[,;\\s].*$", "").trim().toLowerCase();
        }
        email = email.replaceAll("^[<\"'(]+|[>\"')]+$", "");
        if (!EMAIL.matcher(email).matches()) return null;
        return new QueueStore.Pair(email, password);
    }

    @Override protected void onResume() {
        super.onResume();
        QueueBus.register(onQueueChanged);
        pushToWeb();
        web.onResume();
        syncInBackground();
        flushYes();
        h.removeCallbacks(remoteTick);
        h.post(remoteTick);
        if ("perm".equals(Updater.state) && Build.VERSION.SDK_INT >= 26 && getPackageManager().canRequestPackageInstalls())
            Updater.start(this);                                // user just allowed "install unknown apps": go on
        final android.content.Context appc = getApplicationContext();
        new Thread(() -> Updater.check(appc, true)).start();
        UpdateJob.schedule(appc);                               // keeps checking every ~15 min even when the app is closed
    }

    /** Retries YES emails that could not be written to the Google Sheet yet. */
    private void flushYes() {
        if (Tally.unsentCount(this) == 0) return;
        final android.content.Context app = getApplicationContext();
        new Thread(() -> { Tally.flush(app); QueueBus.changed(); }).start();
    }

    @Override protected void onPause() {
        QueueBus.unregister(onQueueChanged);
        h.removeCallbacks(remoteTick);
        web.onPause();   // the overlay service keeps running independently
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (web != null) { web.removeJavascriptInterface("Native"); web.destroy(); web = null; }
        super.onDestroy();
    }

    @Override public void onRequestPermissionsResult(int code, String[] p, int[] r) {
        super.onRequestPermissionsResult(code, p, r);
        pushToWeb();
    }

    /** Lets the server know this phone is alive and refreshes the time left (at most every 30 s). */
    private void syncInBackground() {
        if (!LicenseServer.configured() || SystemClock.elapsedRealtime() - lastSync < 30_000) return;
        lastSync = SystemClock.elapsedRealtime();
        new Thread(() -> {
            LicenseManager.sync(getApplicationContext(), OverlayService.running);
            QueueBus.changed();
        }).start();
    }

    private void pushToWeb() {
        if (web != null) web.evaluateJavascript("window.onNative&&window.onNative()", null);
    }

    private boolean a11yEnabled() {
        String enabled = Settings.Secure.getString(getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        return enabled != null && enabled.toLowerCase().contains(
                new ComponentName(this, EmailAccessibilityService.class).flattenToString().toLowerCase());
    }

    private boolean notifGranted() {
        return Build.VERSION.SDK_INT < 33 ||
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
    }

    private void openOverlaySettings() {
        startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:" + getPackageName())));
    }

    /** Methods callable from the page as window.Native.* (run on a binder thread unless noted). */
    private class Bridge {

        @JavascriptInterface public String add(String raw) {
            List<QueueStore.Pair> pairs = new ArrayList<>();
            int invalid = 0;
            for (String line : raw.split("\\r?\\n")) {
                QueueStore.Pair p = parseLine(line);
                if (p != null) pairs.add(p); else if (!line.trim().isEmpty()) invalid++;
            }
            int added = QueueStore.get(MainActivity.this).addAll(pairs);
            QueueBus.changed();
            try {
                return new JSONObject().put("added", added)
                        .put("duplicates", pairs.size() - added).put("invalid", invalid).toString();
            } catch (Exception e) { return "{}"; }
        }

        @JavascriptInterface public String list(int limit) {
            List<QueueStore.Pair> l = QueueStore.get(MainActivity.this).list(limit);
            JSONArray arr = new JSONArray();
            for (QueueStore.Pair p : l) {
                JSONObject o = new JSONObject();
                try { o.put("email", p.email).put("password", p.password); } catch (Exception ignored) { }
                arr.put(o);
            }
            return arr.toString();
        }

        /** The mail the floating tool is working on (kept on the phone until its sign-in is finished). */
        @JavascriptInterface public String stockEmail() {
            String e = getSharedPreferences("overlay", MODE_PRIVATE).getString("stock_e", null);
            return e == null ? "" : e;
        }

        private void dropStock(String onlyIfEmail) {
            android.content.SharedPreferences sp = getSharedPreferences("overlay", MODE_PRIVATE);
            String e = sp.getString("stock_e", null);
            if (e != null && (onlyIfEmail == null || e.equals(onlyIfEmail))) sp.edit().remove("stock_e").remove("stock_p").apply();
        }

        @JavascriptInterface public void remove(String email) {
            QueueStore.get(MainActivity.this).remove(email);
            dropStock(email);
            QueueBus.changed();
        }

        @JavascriptInterface public void clear() {
            QueueStore.get(MainActivity.this).clear();
            dropStock(null);
            QueueBus.changed();
        }

        /** Skip the mail that keeps failing: remove it from the queue AND from the tool's saved stock. Returns that mail ("" if none). */
        @JavascriptInterface public String skipCurrent() {
            String e = stockEmail();
            if (e.isEmpty()) {
                QueueStore.Pair h = QueueStore.get(MainActivity.this).peek();
                if (h != null) e = h.email;
            }
            if (!e.isEmpty()) QueueStore.get(MainActivity.this).remove(e);
            dropStock(null);
            QueueBus.changed();
            return e;
        }

        @JavascriptInterface public String status() {
            try {
                return new JSONObject()
                        .put("count", QueueStore.get(MainActivity.this).count())
                        .put("overlay", Settings.canDrawOverlays(MainActivity.this))
                        .put("a11y", a11yEnabled())
                        .put("notif", notifGranted())
                        .put("running", OverlayService.running).toString();
            } catch (Exception e) { return "{}"; }
        }

        @JavascriptInterface public String license() {
            LicenseManager.Status s = LicenseManager.status(MainActivity.this);
            try {
                return new JSONObject().put("state", s.state).put("lifetime", s.lifetime)
                        .put("expiry", s.expiryMs).put("remaining", s.remainingMs)
                        .put("server", LicenseServer.configured())
                        .put("device", LicenseManager.deviceLabel(MainActivity.this)).toString();
            } catch (Exception e) { return "{}"; }
        }

        /** Runs the (possibly slow) server check in the background; the page gets the answer in window.onActivate(). */
        @JavascriptInterface public String activate(String key) {
            final String k = key;
            new Thread(() -> {
                LicenseManager.Result r = LicenseManager.activate(getApplicationContext(), k);
                String json;
                try { json = new JSONObject().put("ok", r.ok).put("msg", r.msg).toString(); }
                catch (Exception e) { json = "{\"ok\":false,\"msg\":\"Error\"}"; }
                final String js = "window.onActivate&&window.onActivate(" + json + ")";
                runOnUiThread(() -> {
                    QueueBus.changed();   // refresh the notification / overlay
                    if (web != null) web.evaluateJavascript(js, null);
                });
            }).start();
            return "{\"pending\":true}";
        }

        // ---- YES / NO counter + Google Sheet ----

        @JavascriptInterface public String tally() { return Tally.snapshot(MainActivity.this).toString(); }

        @JavascriptInterface public void setName(String name) {
            Tally.setName(MainActivity.this, name);
            QueueBus.changed();
        }

        /** Returns {"ok":true} or {"ok":false,"msg":...}. Empty link clears the sheet. */
        @JavascriptInterface public String setSheet(String link, String tab) {
            if (Remote.sheetLocked(MainActivity.this)) return "{\"ok\":false,\"msg\":\"The sheet link is set by the admin\"}";
            String l = link == null ? "" : link.trim();
            try {
                if (l.isEmpty()) {
                    Tally.saveSheet(MainActivity.this, "", "", "");
                    QueueBus.changed();
                    return "{\"ok\":true}";
                }
                String id = Tally.parseSheetId(l);
                if (id == null) return "{\"ok\":false,\"msg\":\"That is not a Google Sheets link\"}";
                Tally.saveSheet(MainActivity.this, l, id, tab);
                QueueBus.changed();
                flushYes();
                return "{\"ok\":true}";
            } catch (Exception e) { return "{\"ok\":false,\"msg\":\"Error\"}"; }
        }

        @JavascriptInterface public void resetTally() {
            Tally.reset(MainActivity.this);
            QueueBus.changed();
        }

        @JavascriptInterface public void retryUpload() { flushYes(); }

        @JavascriptInterface public String cfg() { return Cfg.json(); }
        @JavascriptInterface public void setCfg(String key, double value) { Cfg.set(key, value); }
        @JavascriptInterface public void resetCfg() { Cfg.reset(); }
        /** Settings: which clone app PLAY opens ("Multiple App" or "Clone Master"). */
        @JavascriptInterface public String getCloneApp() { return Cfg.cloneApp(); }
        @JavascriptInterface public String setCloneApp(String v) { Cfg.setCloneApp(v); return Cfg.cloneApp(); }
        /** Settings: which app PLAY clones / opens ("Mako", "Tigo" or "Niko"). */
        @JavascriptInterface public String getTargetApp() { return Cfg.targetApp(); }
        @JavascriptInterface public String setTargetApp(String v) { Cfg.setTargetApp(v); return Cfg.targetApp(); }
        /** Settings: how the clone app is closed ("recents", "force" or "both"). */
        @JavascriptInterface public String getCloseMode() { return Cfg.closeMode(); }
        @JavascriptInterface public String setCloseMode(String v) { Cfg.setCloseMode(v); return Cfg.closeMode(); }

        /** Codes of every app: {"Mako":{"host":..,"mother":..,"hl":bool,"ml":bool}, "Tigo":{..}, "Niko":{..}, "app":"<chosen app>"}; hl / ml = set by the admin (locked). */
        @JavascriptInterface public String codes() {
            try {
                org.json.JSONObject o = new org.json.JSONObject();
                for (String app : Codes.APPS)
                    o.put(app, new org.json.JSONObject().put("host", Codes.host(MainActivity.this, app)).put("mother", Codes.mother(MainActivity.this, app))
                            .put("hl", Remote.hostLocked(MainActivity.this, app)).put("ml", Remote.motherLocked(MainActivity.this, app)));
                return o.put("app", Cfg.targetApp()).toString();
            } catch (Exception e) { return "{}"; }
        }

        /** Saves the codes typed on the Codes page: {"Mako":{"host":..,"mother":..}, "Tigo":{..}, "Niko":{..}}. Boxes the admin controls are never overwritten. */
        @JavascriptInterface public void saveCodesAll(String json) {
            try {
                org.json.JSONObject o = new org.json.JSONObject(json);
                for (String app : Codes.APPS) {
                    org.json.JSONObject a = o.optJSONObject(app);
                    if (a == null) continue;
                    if (!Remote.hostLocked(MainActivity.this, app)) Codes.setHost(MainActivity.this, app, a.optString("host", ""));
                    if (!Remote.motherLocked(MainActivity.this, app)) Codes.setMother(MainActivity.this, app, a.optString("mother", ""));
                }
            } catch (Exception ignored) { }
        }

        /** Old single-pair call: codes of the app chosen in Settings. */
        @JavascriptInterface public void saveCodes(String host, String mother) {
            String app = Cfg.targetApp();
            if (!Remote.hostLocked(MainActivity.this, app)) Codes.setHost(MainActivity.this, app, host);
            if (!Remote.motherLocked(MainActivity.this, app)) Codes.setMother(MainActivity.this, app, mother);
        }

        // ---- Host / mother codes of each app + sheet link set by the admin for everyone ----

        /** What the admin controls on this phone: {sheet:bool}. (Per-app locks are in codes().) */
        @JavascriptInterface public String globalInfo() {
            try {
                return new org.json.JSONObject().put("sheet", Remote.sheetLocked(MainActivity.this)).toString();
            } catch (Exception e) { return "{}"; }
        }

        /** Admin. Answer in window.onGlobal(json). */
        @JavascriptInterface public void loadGlobal() {
            final android.content.Context app = getApplicationContext();
            new Thread(() -> {
                String json;
                try { json = Remote.globalGet(app).toString(); }
                catch (Exception e) { json = "{\"ok\":false,\"msg\":" + org.json.JSONObject.quote("No connection to the server (" + e.getClass().getSimpleName() + ": " + e.getMessage() + ")") + "}"; }
                sendToWeb("onGlobal", json);
            }).start();
        }

        /** Admin. Answer in window.onGlobalSaved(json). */
        @JavascriptInterface public void saveGlobal(final String codes, final String sheet, final String tab) {
            final android.content.Context app = getApplicationContext();
            new Thread(() -> {
                String json;
                try { json = Remote.globalSet(app, codes, sheet, tab).toString(); }
                catch (Exception e) { json = "{\"ok\":false,\"msg\":" + org.json.JSONObject.quote("No connection to the server (" + e.getClass().getSimpleName() + ": " + e.getMessage() + ")") + "}"; }
                sendToWeb("onGlobalSaved", json);
            }).start();
        }

        @JavascriptInterface public String clipboard() {
            try {
                ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                ClipData d = cm.getPrimaryClip();
                if (d == null || d.getItemCount() == 0) return "";
                CharSequence t = d.getItemAt(0).coerceToText(MainActivity.this);
                return t == null ? "" : t.toString();
            } catch (Exception e) { return ""; }
        }

        // ---- App update ----

        @JavascriptInterface public String updateInfo() { return Updater.info(MainActivity.this).toString(); }

        @JavascriptInterface public void startUpdate() { Updater.start(MainActivity.this); }

        /** One-time permission for auto-update ("Install unknown apps"). */
        @JavascriptInterface public void enableAutoUpdate() { Updater.askPermission(MainActivity.this); }

        @JavascriptInterface public void setAutoUpdate(boolean on) { Updater.setAuto(MainActivity.this, on); }

        @JavascriptInterface public void checkUpdate() {
            final android.content.Context app = getApplicationContext();
            new Thread(() -> Updater.check(app, true)).start();
        }

        /** Admin: pick the new APK, upload and publish it. Answer in window.onApkPublished(json). */
        @JavascriptInterface public void pickApk(final String notes, final boolean force) {
            runOnUiThread(() -> {
                apkNotes = notes == null ? "" : notes;
                apkForce = force;
                Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                try {
                    startActivityForResult(Intent.createChooser(i, "Select the new APK"), REQ_APK);
                } catch (Exception e) {
                    sendToWeb("onApkPublished", "{\"ok\":false,\"msg\":\"No file picker app found\"}");
                }
            });
        }

        // ---- Admin: send a .txt to another phone ----

        @JavascriptInterface public String adminKey() { return Remote.adminKey(MainActivity.this); }

        @JavascriptInterface public void saveAdminKey(String k) { Remote.saveAdminKey(MainActivity.this, k); }

        // ---- Chat (user <-> admin) ----
        @JavascriptInterface public String takeOpenChat() { String w = pendingChat; pendingChat = ""; return w; }
        @JavascriptInterface public void chatViewing(boolean v) { Chat.setViewing(v); }
        @JavascriptInterface public int chatUnread() { return Chat.unread(getApplicationContext()); }
        @JavascriptInterface public int chatAdminUnread() { return Chat.adminUnread(getApplicationContext()); }
        /** Answer in window.onChat(json). */
        @JavascriptInterface public void chatLoad() {
            final android.content.Context app = getApplicationContext();
            new Thread(() -> {
                String json;
                try { json = Chat.load(app).toString(); } catch (Exception e) { json = "{\"ok\":false,\"msg\":\"No connection to the server\"}"; }
                sendToWeb("onChat", json);
            }).start();
        }
        /** Answer in window.onChatSent(json). */
        @JavascriptInterface public void chatSend(final String text) {
            final android.content.Context app = getApplicationContext();
            new Thread(() -> {
                String json;
                try { json = Chat.send(app, text).toString(); } catch (Exception e) { json = "{\"ok\":false,\"msg\":\"No connection - try again\"}"; }
                sendToWeb("onChatSent", json);
            }).start();
        }
        /** Admin. Answer in window.onChatThreads(json). */
        @JavascriptInterface public void chatThreads() {
            final android.content.Context app = getApplicationContext();
            new Thread(() -> {
                String json;
                try { json = Chat.threads(app).toString(); } catch (Exception e) { json = "{\"ok\":false,\"msg\":\"No connection to the server\"}"; }
                sendToWeb("onChatThreads", json);
            }).start();
        }
        /** Admin. Answer in window.onChatThread(json). */
        @JavascriptInterface public void chatThread(final String dev) {
            final android.content.Context app = getApplicationContext();
            new Thread(() -> {
                String json;
                try { json = Chat.thread(app, dev).toString(); } catch (Exception e) { json = "{\"ok\":false,\"msg\":\"No connection to the server\"}"; }
                sendToWeb("onChatThread", json);
            }).start();
        }
        /** Admin. Answer in window.onChatReplied(json). */
        @JavascriptInterface public void chatReply(final String dev, final String text) {
            final android.content.Context app = getApplicationContext();
            new Thread(() -> {
                String json;
                try { json = Chat.reply(app, dev, text).toString(); } catch (Exception e) { json = "{\"ok\":false,\"msg\":\"No connection - try again\"}"; }
                sendToWeb("onChatReplied", json);
            }).start();
        }

        /** Answer arrives in window.onUsers(json). */
        @JavascriptInterface public void loadUsers() {
            final android.content.Context app = getApplicationContext();
            new Thread(() -> {
                String json;
                try { json = Remote.users(app).toString(); }
                catch (Exception e) { json = "{\"ok\":false,\"msg\":\"No connection to the server\"}"; }
                sendToWeb("onUsers", json);
            }).start();
        }

        // ---- Pool transfer (v2.99) ----

        /** Users this phone can send pairs to. Answer in window.onXUsers(json). */
        @JavascriptInterface public void loadXferUsers() {
            final android.content.Context app = getApplicationContext();
            new Thread(() -> {
                String json;
                try { json = Remote.xferUsers(app).toString(); }
                catch (Exception e) { json = "{\"ok\":false,\"msg\":\"No connection to the server\"}"; }
                sendToWeb("onXUsers", json);
            }).start();
        }

        /** Moves n pairs from this pool to another user. Answer in window.onXfer(json). */
        @JavascriptInterface public void transferPool(final String to, final int n) {
            final android.content.Context app = getApplicationContext();
            new Thread(() -> sendToWeb("onXfer", Remote.xfer(app, to, n).toString())).start();
        }

        // ---- Admin panel (separate page) ----

        /** Everything about every phone. Answer in window.onAdminAll(json). */
        @JavascriptInterface public void loadAdminAll() {
            final android.content.Context app = getApplicationContext();
            new Thread(() -> {
                String json;
                try { json = Remote.adminAll(app).toString(); }
                catch (Exception e) { json = "{\"ok\":false,\"msg\":\"No connection to the server\"}"; }
                sendToWeb("onAdminAll", json);
            }).start();
        }

        /** Rename a phone (admin's own name). Answer in window.onRenamed(json). */
        @JavascriptInterface public void renameUser(final String deviceId, final String name) {
            final android.content.Context app = getApplicationContext();
            new Thread(() -> {
                String json;
                try { json = Remote.rename(app, deviceId, name).toString(); }
                catch (Exception e) { json = "{\"ok\":false,\"msg\":\"No connection to the server\"}"; }
                sendToWeb("onRenamed", json);
            }).start();
        }

        // ---- Admin: mother accounts page ----

        /** Answer in window.onMothers(json). */
        @JavascriptInterface public void loadMothers() {
            final android.content.Context app = getApplicationContext();
            new Thread(() -> {
                String json;
                try { json = Remote.mothers(app).toString(); }
                catch (Exception e) { json = "{\"ok\":false,\"msg\":\"No connection to the server\"}"; }
                sendToWeb("onMothers", json);
            }).start();
        }

        /** Admin: all mother accounts with status. Answer in window.onSList(json). */
        @JavascriptInterface public void loadStatusList() {
            final android.content.Context app = getApplicationContext();
            new Thread(() -> {
                String json;
                try { json = Remote.statusList(app).toString(); }
                catch (Exception e) { json = "{\"ok\":false,\"msg\":\"No connection to the server\"}"; }
                sendToWeb("onSList", json);
            }).start();
        }

        /** Admin: change a status (pending / working / paid / rejected). Answer in window.onSSet(json). */
        @JavascriptInterface public void setMotherStatus(final String email, final String status, final String amount, final String reason) {
            final android.content.Context app = getApplicationContext();
            new Thread(() -> {
                String json;
                try { json = Remote.setStatus(app, email, status, amount, reason).toString(); }
                catch (Exception e) { json = "{\"ok\":false,\"msg\":\"No connection to the server\"}"; }
                sendToWeb("onSSet", json);
            }).start();
        }

        /** User: "I need n emails" -> an automatic chat message to the admin. Answer in window.onEmailReq(json). */
        @JavascriptInterface public void requestEmails(final int n) {
            final android.content.Context app = getApplicationContext();
            new Thread(() -> {
                String json;
                try { json = Chat.send(app, "[[REQ:" + Math.max(1, Math.min(n, 100000)) + "]]").toString(); }
                catch (Exception e) { json = "{\"ok\":false,\"msg\":\"No connection - try again\"}"; }
                sendToWeb("onEmailReq", json);
            }).start();
        }

        /** Admin: bulk status change. Answer in window.onSBulk(json). */
        @JavascriptInterface public void bulkStatus(final String paid, final String working, final String rejected, final String reason) {
            final android.content.Context app = getApplicationContext();
            new Thread(() -> {
                String json;
                try { json = Remote.bulk(app, paid, working, rejected, reason).toString(); }
                catch (Exception e) { json = "{\"ok\":false,\"msg\":\"No connection to the server\"}"; }
                sendToWeb("onSBulk", json);
            }).start();
        }

        /** User page: own accounts with status + balance. Answer in window.onMyAccounts(json). */
        @JavascriptInterface public void loadMyAccounts() {
            final android.content.Context app = getApplicationContext();
            new Thread(() -> sendToWeb("onMyAccounts", Remote.myAccounts(app).toString())).start();
        }

        /** User: cancel one of own accounts (only pending / working). Answer in window.onMyCancel(json). */
        @JavascriptInterface public void cancelMyAccount(final String email) {
            final android.content.Context app = getApplicationContext();
            new Thread(() -> sendToWeb("onMyCancel", Remote.cancelMine(app, email).toString())).start();
        }

        /** User: withdraw request. method = bkash | nagad. Answer in window.onWdReq(json). */
        @JavascriptInterface public void requestWithdraw(final String method, final String number, final String amount) {
            final android.content.Context app = getApplicationContext();
            new Thread(() -> sendToWeb("onWdReq", Remote.withdrawRequest(app, method, number, amount).toString())).start();
        }

        /** User: own withdraw requests + available balance. Answer in window.onMyWd(json). */
        @JavascriptInterface public void loadMyWithdraws() {
            final android.content.Context app = getApplicationContext();
            new Thread(() -> sendToWeb("onMyWd", Remote.myWithdraws(app).toString())).start();
        }

        /** User: cancel an own pending withdraw. Answer in window.onWdCancel(json). */
        @JavascriptInterface public void cancelWithdraw(final String id) {
            final android.content.Context app = getApplicationContext();
            new Thread(() -> sendToWeb("onWdCancel", Remote.withdrawCancel(app, id).toString())).start();
        }

        /** Admin: all withdraw requests. Answer in window.onWdList(json). */
        @JavascriptInterface public void loadWithdraws() {
            final android.content.Context app = getApplicationContext();
            new Thread(() -> {
                String json;
                try { json = Remote.withdrawList(app).toString(); }
                catch (Exception e) { json = "{\"ok\":false,\"msg\":\"No connection to the server\"}"; }
                sendToWeb("onWdList", json);
            }).start();
        }

        /** Admin: mark a request paid / rejected. Answer in window.onWdSet(json). */
        @JavascriptInterface public void setWithdraw(final String id, final String status, final String reason) {
            final android.content.Context app = getApplicationContext();
            new Thread(() -> {
                String json;
                try { json = Remote.withdrawSet(app, id, status, reason).toString(); }
                catch (Exception e) { json = "{\"ok\":false,\"msg\":\"No connection to the server\"}"; }
                sendToWeb("onWdSet", json);
            }).start();
        }

        /** Admin: remove a Paid / Rejected account from the list. Answer in window.onSRemove(json). */
        @JavascriptInterface public void removeMotherAccount(final String email) {
            final android.content.Context app = getApplicationContext();
            new Thread(() -> {
                String json;
                try { json = Remote.removeMother(app, email).toString(); }
                catch (Exception e) { json = "{\"ok\":false,\"msg\":\"No connection to the server\"}"; }
                sendToWeb("onSRemove", json);
            }).start();
        }

        /** Admin: queue a transfer order - the "from" phone moves n pairs of its own pool to "to" on its next check-in.
         *  Answer in window.onXOrder(json). */
        @JavascriptInterface public void queueTransfer(final String from, final String to, final String n) {
            final android.content.Context app = getApplicationContext();
            new Thread(() -> {
                String json;
                try { json = Remote.order(app, from, to, "xfer", Integer.parseInt(n.trim())).toString(); }
                catch (Exception e) { json = "{\"ok\":false,\"msg\":\"Bad request\"}"; }
                sendToWeb("onXOrder", json);
            }).start();
        }

        /** Admin: queue an export order - the given phone sends a COPY of n pairs (its pool is untouched) to THIS
         *  (the admin's) phone, where it lands in the normal pool like any other received mail. Answer in window.onXOrder(json). */
        @JavascriptInterface public void queueExport(final String from, final String n) {
            final android.content.Context app = getApplicationContext();
            new Thread(() -> {
                String json;
                try { json = Remote.order(app, from, LicenseManager.deviceId(app), "export", Integer.parseInt(n.trim())).toString(); }
                catch (Exception e) { json = "{\"ok\":false,\"msg\":\"Bad request\"}"; }
                sendToWeb("onXOrder", json);
            }).start();
        }

        /** Saves the CURRENT pool on this phone (email|password, one per line) as a .txt file the user picks a place for. */
        @JavascriptInterface public void exportPoolTxt(final String filename) {
            final List<QueueStore.Pair> l = QueueStore.get(MainActivity.this).list(200000);
            final StringBuilder sb = new StringBuilder();
            for (QueueStore.Pair p : l) sb.append(p.email).append('|').append(p.password == null ? "" : p.password).append('\n');
            exportPending = sb.toString();
            runOnUiThread(() -> {
                try {
                    Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                            .setType("text/plain").putExtra(Intent.EXTRA_TITLE, (filename == null || filename.trim().isEmpty() ? "pool" : filename.trim()) + ".txt");
                    startActivityForResult(i, REQ_EXPORT);
                } catch (Exception e) {
                    exportPending = null;
                    sendToWeb("onExportSaved", "{\"ok\":false,\"msg\":\"No app to save files\"}");
                }
            });
        }

        /** Admin: clear all Paid / Rejected accounts from the list (which = paid | rejected | both). Answer in window.onSClear(json). */
        @JavascriptInterface public void clearMotherHistory(final String which) {
            final android.content.Context app = getApplicationContext();
            new Thread(() -> {
                String json;
                try { json = Remote.clearHistory(app, which).toString(); }
                catch (Exception e) { json = "{\"ok\":false,\"msg\":\"No connection to the server\"}"; }
                sendToWeb("onSClear", json);
            }).start();
        }

        /** Answer in window.onMClaim(json). */
        @JavascriptInterface public void claimMother(final String email) {
            final android.content.Context app = getApplicationContext();
            new Thread(() -> {
                String json;
                try { json = Remote.claim(app, email).put("e", email).toString(); }
                catch (Exception e) { json = "{\"ok\":false,\"msg\":\"No connection to the server\"}"; }
                sendToWeb("onMClaim", json);
            }).start();
        }

        /** Claim with an amount typed by the admin ("" = current rate). Answer in window.onMClaim(json). */
        @JavascriptInterface public void claimMotherAmt(final String email, final String amount) {
            final android.content.Context app = getApplicationContext();
            new Thread(() -> {
                String json;
                try { json = Remote.claim(app, email, amount).put("e", email).toString(); }
                catch (Exception e) { json = "{\"ok\":false,\"msg\":\"No connection to the server\"}"; }
                sendToWeb("onMClaim", json);
            }).start();
        }

        /** Undo a claim. Answer in window.onMUnclaim(json). */
        @JavascriptInterface public void unclaimMother(final String email) {
            final android.content.Context app = getApplicationContext();
            new Thread(() -> {
                String json;
                try { json = Remote.unclaim(app, email).toString(); }
                catch (Exception e) { json = "{\"ok\":false,\"msg\":\"No connection to the server\"}"; }
                sendToWeb("onMUnclaim", json);
            }).start();
        }

        /** Admin: all phones with balances. Answer in window.onBalances(json). */
        @JavascriptInterface public void loadBalances() {
            final android.content.Context app = getApplicationContext();
            new Thread(() -> {
                String json;
                try { json = Remote.balances(app).toString(); }
                catch (Exception e) { json = "{\"ok\":false,\"msg\":\"No connection to the server\"}"; }
                sendToWeb("onBalances", json);
            }).start();
        }

        /** kind "adj" or "pay". Answer in window.onBalChange(json). */
        @JavascriptInterface public void changeBalance(final String kind, final String device, final String value, final String note) {
            final android.content.Context app = getApplicationContext();
            new Thread(() -> {
                String json;
                try { json = Remote.balanceChange(app, kind, device, value, note).put("d", device).put("k", kind).toString(); }
                catch (Exception e) { json = "{\"ok\":false,\"msg\":\"No connection to the server\"}"; }
                sendToWeb("onBalChange", json);
            }).start();
        }

        /** Answer in window.onBalHist(json). */
        @JavascriptInterface public void loadBalanceHistory(final String device) {
            final android.content.Context app = getApplicationContext();
            new Thread(() -> {
                String json;
                try { json = Remote.balanceHistory(app, device).toString(); }
                catch (Exception e) { json = "{\"ok\":false,\"msg\":\"No connection to the server\"}"; }
                sendToWeb("onBalHist", json);
            }).start();
        }

        /** Answer in window.onMRate(json). */
        @JavascriptInterface public void setMotherRate(final double v) {
            final android.content.Context app = getApplicationContext();
            new Thread(() -> {
                String json;
                try { json = Remote.setMotherRate(app, v).toString(); }
                catch (Exception e) { json = "{\"ok\":false,\"msg\":\"No connection to the server\"}"; }
                sendToWeb("onMRate", json);
            }).start();
        }

        @JavascriptInterface public void copyText(String t) {
            try {
                ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE))
                        .setPrimaryClip(ClipData.newPlainText("value", t == null ? "" : t));
            } catch (Exception ignored) { }
        }

        /** Admin: give a phone `days` days of access (0 = lifetime). Answer in window.onGranted(json). */
        @JavascriptInterface public void grant(final String deviceId, final int days) {
            final android.content.Context app = getApplicationContext();
            new Thread(() -> {
                String json;
                try { json = Remote.grant(app, deviceId, days).toString(); }
                catch (Exception e) { json = "{\"ok\":false,\"msg\":\"No connection to the server\"}"; }
                sendToWeb("onGranted", json);
            }).start();
        }

        /** Admin: remove a phone's access. Answer in window.onGranted(json). */
        @JavascriptInterface public void revokeAccess(final String deviceId) {
            final android.content.Context app = getApplicationContext();
            new Thread(() -> {
                String json;
                try { json = Remote.revoke(app, deviceId).toString(); }
                catch (Exception e) { json = "{\"ok\":false,\"msg\":\"No connection to the server\"}"; }
                sendToWeb("onGranted", json);
            }).start();
        }

        /** Opens the file picker; the result is uploaded to that phone and reported in window.onPushed(json). */
        @JavascriptInterface public void pickForUser(final String deviceId) {
            runOnUiThread(() -> {
                pushTarget = deviceId;
                Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("text/plain");
                try {
                    startActivityForResult(Intent.createChooser(i, "Select the .txt to send"), REQ_PUSH);
                } catch (Exception e) {
                    pushTarget = null;
                    Toast.makeText(MainActivity.this, "No file picker app found", Toast.LENGTH_SHORT).show();
                    sendToWeb("onPushed", "{\"ok\":false,\"msg\":\"No file picker app found\"}");
                }
            });
        }

        @JavascriptInterface public void requestOverlay() { runOnUiThread(MainActivity.this::openOverlaySettings); }

        @JavascriptInterface public void openAccessibility() {
            runOnUiThread(() -> {
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                Toast.makeText(MainActivity.this,
                        "Find “Email Pool” and turn it on", Toast.LENGTH_LONG).show();
            });
        }

        @JavascriptInterface public void requestNotifications() {
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT >= 33)
                    requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
            });
        }

        @JavascriptInterface public void startOverlay() {
            runOnUiThread(() -> {
                if (!LicenseManager.isActive(MainActivity.this)) {
                    Toast.makeText(MainActivity.this, "Activate a key first", Toast.LENGTH_SHORT).show();
                    pushToWeb();
                    return;
                }
                if (!Settings.canDrawOverlays(MainActivity.this)) { openOverlaySettings(); return; }
                if (!notifGranted()) requestNotifications();
                startForegroundService(new Intent(MainActivity.this, OverlayService.class));
                web.postDelayed(MainActivity.this::pushToWeb, 400);
            });
        }

        @JavascriptInterface public void stopOverlay() {
            runOnUiThread(() -> {
                Intent i = new Intent(MainActivity.this, OverlayService.class)
                        .setAction(OverlayService.ACTION_STOP);
                startService(i);
                web.postDelayed(MainActivity.this::pushToWeb, 400);
            });
        }
    }
}
