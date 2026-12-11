package com.emailpool.manager;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Base64;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * In-app updates. The admin publishes a new APK from the Admin card (server/UpdateServer.gs stores it);
 * every phone asks the server (a=u_check) about every 30 s, shows a notification + a card in the app when a higher
 * versionCode exists, and "Update now" downloads it and opens Android's installer (same signing key = installs over the old app).
 */
final class Updater {
    static final String EXTRA_UPDATE = "do_update";
    static final String ACTION_RESULT = "com.emailpool.manager.UPDATE_RESULT";

    private static final String PREFS = "updater";
    private static final String CHANNEL = "updates";
    private static final int NOTIF_ID = 7001;

    // live state, read by the page through MainActivity.Bridge.updateInfo()
    static volatile long assistUntil = 0;        // until then the accessibility service taps "Install"/"Update" on Android's installer screen
    static volatile String state = "idle";       // idle | downloading | ready | perm | installing | error
    static volatile int pct;
    static volatile String msg = "";
    private static volatile boolean busy;
    private static long lastCheck;
    static volatile String lastChk = "";

    private Updater() { }

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ------------------------------------------------------------------ versions

    static int installedCode(Context c) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return Build.VERSION.SDK_INT >= 28 ? (int) pi.getLongVersionCode() : pi.versionCode;
        } catch (Exception e) { return 0; }
    }

    static String installedName(Context c) {
        try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName; }
        catch (Exception e) { return ""; }
    }

    static boolean available(Context c) {
        SharedPreferences p = sp(c);
        return p.getInt("code", 0) > installedCode(c) && !p.getString("url", "").isEmpty();
    }

    /** True when Android lets this app install APKs ("Install unknown apps" allowed). */
    static boolean canInstall(Context c) {
        return Build.VERSION.SDK_INT < 26 || c.getPackageManager().canRequestPackageInstalls();
    }

    static boolean autoOn(Context c) { return sp(c).getBoolean("auto", true); }

    static void setAuto(Context ctx, boolean on) {
        final Context c = ctx.getApplicationContext();
        sp(c).edit().putBoolean("auto", on).putInt("atry", 0).apply();
        QueueBus.changed();
        if (on) new Thread(() -> check(c, true)).start();
    }

    /** Opens Android's "Install unknown apps" page of this app: the one-time permission for auto-update. */
    static void askPermission(Context c) {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                c.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + c.getPackageName()))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            }
        } catch (Exception ignored) { }
    }

    /** Auto-update: switch ON + permission given + newer version on the server -> download and install by itself (max 3 tries per version, 10 min apart). */
    private static void autoStart(Context c) {
        if (busy || !autoOn(c) || !canInstall(c) || !available(c)) return;
        SharedPreferences p = sp(c);
        int code = p.getInt("code", 0);
        boolean same = p.getInt("acode", 0) == code;
        int tries = same ? p.getInt("atry", 0) : 0;
        long now = System.currentTimeMillis();
        if (tries >= 3) return;
        if (same && now - p.getLong("atime", 0) < 10 * 60_000L) return;
        p.edit().putInt("acode", code).putInt("atry", tries + 1).putLong("atime", now).apply();
        start(c);
    }

    static JSONObject info(Context c) {
        SharedPreferences p = sp(c);
        try {
            return new JSONObject().put("avail", available(c)).put("cur", installedCode(c)).put("curName", installedName(c))
                    .put("code", p.getInt("code", 0)).put("name", p.getString("name", ""))
                    .put("notes", p.getString("notes", "")).put("force", p.getBoolean("force", false))
                    .put("state", state).put("pct", pct).put("msg", msg).put("chk", lastChk)
                    .put("canInstall", canInstall(c)).put("auto", autoOn(c));
        } catch (Exception e) { return new JSONObject(); }
    }

    // ------------------------------------------------------------------ check (background thread)

    /** Asks the server for the published version (throttled to once per 25 s unless {@code now}). Shows the notification once per version. */
    static synchronized void check(Context ctx, boolean now) {
        if (!LicenseServer.configured()) { lastChk = "No server URL in this app"; return; }
        long t = SystemClock.elapsedRealtime();
        if (!now && lastCheck != 0 && t - lastCheck < 25_000) return;
        lastCheck = t;
        Context c = ctx.getApplicationContext();
        try {
            Map<String, String> q = new LinkedHashMap<>();
            q.put("a", "u_check");
            q.put("t", String.valueOf(System.currentTimeMillis()));   // never answered from a cache
            JSONObject r = LicenseServer.get(q);
            if (!r.optBoolean("ok")) { lastChk = "Server did not know u_check - deploy a NEW version of the Apps Script (" + r.optString("msg", r.optString("code")) + ")"; return; }
            SharedPreferences p = sp(c);
            int code = r.optInt("code");
            if (code <= 0 || r.optString("url").isEmpty()) lastChk = "Server has no update published yet";
            else lastChk = "Installed v" + installedCode(c) + ", server has v" + code + (code > installedCode(c) ? " - update available" : " - up to date");
            lastChk += " (" + new java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(new java.util.Date()) + ")";
            boolean changed = p.getInt("code", 0) != code || !p.getString("url", "").equals(r.optString("url"));
            p.edit().putInt("code", code).putString("name", r.optString("name")).putString("notes", r.optString("notes"))
                    .putBoolean("force", r.optBoolean("force")).putString("url", r.optString("url")).apply();
            if (available(c)) {
                if (p.getInt("notified", 0) != code) {
                    p.edit().putInt("notified", code).apply();
                    notifyAvailable(c);
                }
                autoStart(c);                                         // permission given + auto ON: install without a tap
            } else {
                File f = apkFile(c);                                  // already up to date: remove the downloaded APK
                if (f.exists()) f.delete();
                if (!busy && !"idle".equals(state)) { state = "idle"; pct = 0; msg = ""; }
            }
            if (changed) QueueBus.changed();
        } catch (Exception e) {
            lastChk = "Update check failed: " + (e.getMessage() == null ? "no connection" : e.getMessage());
        }
    }

    private static void channel(Context c) {
        NotificationChannel ch = new NotificationChannel(CHANNEL, "App updates", NotificationManager.IMPORTANCE_HIGH);
        c.getSystemService(NotificationManager.class).createNotificationChannel(ch);
    }

    private static void notifyAvailable(Context c) {
        try {
            channel(c);
            SharedPreferences p = sp(c);
            Intent i = new Intent(c, MainActivity.class).putExtra(EXTRA_UPDATE, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(c, 7, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            String nm = p.getString("name", "");
            String notes = p.getString("notes", "");
            Notification.Builder b = new Notification.Builder(c, CHANNEL)
                    .setSmallIcon(R.drawable.ic_stat)
                    .setContentTitle("Update available" + (nm.isEmpty() ? "" : " - v" + nm))
                    .setContentText(notes.isEmpty() ? "Tap to update the app" : notes)
                    .setStyle(new Notification.BigTextStyle().bigText((notes.isEmpty() ? "" : notes + "\n") + "Tap to update the app now"))
                    .setContentIntent(pi)
                    .setAutoCancel(true);
            c.getSystemService(NotificationManager.class).notify(NOTIF_ID, b.build());
        } catch (Exception ignored) { }
    }

    // ------------------------------------------------------------------ one-click update

    static File apkFile(Context c) { return new File(c.getApplicationContext().getCacheDir(), "update.apk"); }

    private static void emit(String st, int pc, String m) {
        state = st; pct = pc; msg = m == null ? "" : m;
        QueueBus.changed();
    }

    /** Downloads the published APK (if it is not already downloaded) and opens the installer. Safe to call repeatedly. */
    static void start(Context ctx) {
        final Context c = ctx.getApplicationContext();
        if (busy) return;
        if (!available(c)) { emit("error", 0, "No update available"); return; }
        busy = true;
        new Thread(() -> {
            try {
                SharedPreferences p = sp(c);
                File f = apkFile(c);
                if (!validApk(c, f, p.getInt("code", 0))) {
                    download(c, p.getString("url", ""), f);
                    if (!validApk(c, f, p.getInt("code", 0))) {
                        f.delete();
                        throw new Exception("The downloaded file is not the update - ask the admin to upload it again");
                    }
                }
                install(c, f);
            } catch (Exception e) {
                emit("error", 0, e.getMessage() == null ? "Update failed" : e.getMessage());
                progressNotification(c, "Update failed", e.getMessage() == null ? "Tap to try again" : e.getMessage(), -1);
            } finally {
                busy = false;
            }
        }).start();
    }

    /** Downloaded file is a real APK of THIS app with the published version. */
    private static boolean validApk(Context c, File f, int wantCode) {
        if (!f.exists() || f.length() < 1000) return false;
        try {
            PackageInfo pi = c.getPackageManager().getPackageArchiveInfo(f.getAbsolutePath(), 0);
            if (pi == null || !c.getPackageName().equals(pi.packageName)) return false;
            int code = Build.VERSION.SDK_INT >= 28 ? (int) pi.getLongVersionCode() : pi.versionCode;
            return code >= wantCode && code > installedCode(c);
        } catch (Exception e) { return false; }
    }

    private static void download(Context c, String url, File dest) throws Exception {
        emit("downloading", 0, "Downloading…");
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        File tmp = new File(dest.getParentFile(), "update.apk.part");
        try {
            h.setConnectTimeout(20_000);
            h.setReadTimeout(30_000);
            h.setInstanceFollowRedirects(true);
            if (h.getResponseCode() != 200) throw new Exception("Download failed (HTTP " + h.getResponseCode() + ")");
            String type = String.valueOf(h.getContentType()).toLowerCase();
            if (type.contains("text/html")) throw new Exception("Download link is not available - ask the admin to upload again");
            long total = h.getContentLengthLong();
            long got = 0;
            int lastPct = -1;
            long lastTick = 0;
            try (InputStream in = h.getInputStream(); OutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[16 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    got += n;
                    int pc = total > 0 ? (int) (got * 100 / total) : 0;
                    long now = SystemClock.elapsedRealtime();
                    if (pc != lastPct && now - lastTick > 700) {
                        lastPct = pc; lastTick = now;
                        emit("downloading", pc, "Downloading… " + pc + "%");
                        progressNotification(c, "Downloading update", pc + "%", pc);
                    }
                }
            }
            if (dest.exists()) dest.delete();
            if (!tmp.renameTo(dest)) throw new Exception("Could not save the update");
        } finally {
            h.disconnect();
            if (tmp.exists()) tmp.delete();
        }
    }

    private static void progressNotification(Context c, String title, String text, int pc) {
        try {
            channel(c);
            Intent i = new Intent(c, MainActivity.class).putExtra(EXTRA_UPDATE, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(c, 7, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            Notification.Builder b = new Notification.Builder(c, CHANNEL).setSmallIcon(R.drawable.ic_stat)
                    .setContentTitle(title).setContentText(text).setContentIntent(pi).setOnlyAlertOnce(true);
            if (pc >= 0) b.setProgress(100, pc, false).setOngoing(true); else b.setAutoCancel(true);
            c.getSystemService(NotificationManager.class).notify(NOTIF_ID, b.build());
        } catch (Exception ignored) { }
    }

    /** Hands the APK to Android's installer (PackageInstaller session): the user confirms once, the app is replaced in place. */
    private static void install(Context c, File f) throws Exception {
        if (Build.VERSION.SDK_INT >= 26 && !c.getPackageManager().canRequestPackageInstalls()) {
            emit("perm", 100, "Allow \"Install unknown apps\" for this app, then tap Update again");
            progressNotification(c, "Almost done", "Allow installing from this app, then tap to continue", -1);
            Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + c.getPackageName()))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
            return;
        }
        emit("installing", 100, "Opening the installer…");
        assistUntil = System.currentTimeMillis() + 3 * 60_000L;   // auto-tap the confirm screen (accessibility service)
        PackageInstaller pi = c.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams sp = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        if (Build.VERSION.SDK_INT >= 31) sp.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);   // silent update when Android allows it
        int id = pi.createSession(sp);
        PackageInstaller.Session s = pi.openSession(id);
        try {
            try (InputStream in = new FileInputStream(f); OutputStream out = s.openWrite("update.apk", 0, f.length())) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                s.fsync(out);
            }
            Intent cb = new Intent(c, UpdateReceiver.class).setAction(ACTION_RESULT);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            PendingIntent pend = PendingIntent.getBroadcast(c, id, cb, flags);
            s.commit(pend.getIntentSender());
        } catch (Exception e) {
            s.abandon();
            throw e;
        } finally {
            s.close();
        }
    }

    /** Called by UpdateReceiver with the installer's answer. */
    static void onInstallResult(Context c, Intent data) {
        int status = data.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = data.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm == null) return;
            confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                channel(c);
                PendingIntent pi = PendingIntent.getActivity(c, 8, confirm, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
                Notification.Builder b = new Notification.Builder(c, CHANNEL).setSmallIcon(R.drawable.ic_stat)
                        .setContentTitle("Update ready").setContentText("Tap to install")
                        .setContentIntent(pi).setAutoCancel(true);
                c.getSystemService(NotificationManager.class).notify(NOTIF_ID, b.build());   // fallback if the installer cannot open from the background
            } catch (Exception ignored) { }
            try { c.startActivity(confirm); } catch (Exception ignored) { }
            return;
        }
        if (status == PackageInstaller.STATUS_SUCCESS) {
            apkFile(c).delete();
            c.getSystemService(NotificationManager.class).cancel(NOTIF_ID);
            emit("idle", 0, "");
            return;
        }
        String m = data.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        if (status == PackageInstaller.STATUS_FAILURE_ABORTED) m = "Update cancelled";
        emit("error", 0, m == null || m.isEmpty() ? "Install failed" : m);
        c.getSystemService(NotificationManager.class).cancel(NOTIF_ID);
    }

    // ------------------------------------------------------------------ admin: publish a new APK

    /** Admin: validates the picked APK, uploads it to the server and publishes it. Blocking. Returns {"ok":..,"msg":..}. */
    static JSONObject publish(Context c, Uri apk, String notes, boolean force) {
        File tmp = new File(c.getCacheDir(), "publish.apk");
        try {
            try (InputStream in = c.getContentResolver().openInputStream(apk); OutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            PackageInfo pi = c.getPackageManager().getPackageArchiveInfo(tmp.getAbsolutePath(), 0);
            if (pi == null) return new JSONObject().put("ok", false).put("msg", "That file is not an APK");
            if (!c.getPackageName().equals(pi.packageName))
                return new JSONObject().put("ok", false).put("msg", "Wrong app (" + pi.packageName + ")");
            int code = Build.VERSION.SDK_INT >= 28 ? (int) pi.getLongVersionCode() : pi.versionCode;
            byte[] raw = new byte[(int) tmp.length()];
            try (InputStream in = new FileInputStream(tmp)) {
                int off = 0, n;
                while (off < raw.length && (n = in.read(raw, off, raw.length - off)) > 0) off += n;
            }
            byte[] body = Base64.encode(raw, Base64.NO_WRAP);
            Map<String, String> q = new LinkedHashMap<>();
            q.put("a", "u_up");
            q.put("ak", Remote.adminKey(c));
            q.put("code", String.valueOf(code));
            q.put("name", pi.versionName == null ? "" : pi.versionName);
            q.put("notes", notes == null ? "" : notes.trim());
            q.put("force", force ? "1" : "0");
            JSONObject r = LicenseServer.post(q, body);
            if (r.optBoolean("ok")) {
                r.put("name", pi.versionName).put("code", code);
                check(c, true);
            } else if (!r.has("msg")) r.put("msg", "Server refused the upload");
            return r;
        } catch (Exception e) {
            try { return new JSONObject().put("ok", false).put("msg", "Upload failed: " + (e.getMessage() == null ? "no connection" : e.getMessage())); }
            catch (Exception x) { return new JSONObject(); }
        } finally {
            tmp.delete();
        }
    }
}
