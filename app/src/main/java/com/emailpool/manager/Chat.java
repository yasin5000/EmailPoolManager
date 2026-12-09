package com.emailpool.manager;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Chat between a user phone and the admin (server/Code.gs: r_cs, r_cg, r_cthreads, r_cunread, r_cthread, r_creply).
 * There is no push service: phones poll (Remote.pull every ~30 s while the app is open, UpdateJob every ~15 min otherwise)
 * and show a notification when a new message arrived. Tapping it opens the chat page.
 */
final class Chat {
    private Chat() { }

    static final String EXTRA_CHAT = "open_chat";           // "user" or "admin"
    private static final String CHANNEL = "messages";
    private static final int NOTIF_USER = 21, NOTIF_ADMIN = 22;
    private static volatile boolean viewing;                // the chat page is on screen: no notification, the page refreshes itself

    private static SharedPreferences sp(Context c) { return c.getApplicationContext().getSharedPreferences("chat", Context.MODE_PRIVATE); }

    static void setViewing(boolean v) { viewing = v; }

    // ------------------------------------------------------------------ user side

    static JSONObject send(Context c, String text) throws Exception {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("a", "r_cs");
        q.put("d", LicenseManager.deviceId(c));
        q.put("t", text);
        return LicenseServer.get(q);
    }

    /** The whole conversation of this phone. Opening it marks everything as read. */
    static JSONObject load(Context c) throws Exception {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("a", "r_cg");
        q.put("d", LicenseManager.deviceId(c));
        q.put("s", "0");
        JSONObject r = LicenseServer.get(q);
        if (r.optBoolean("ok")) markRead(c, r);
        return r;
    }

    private static void markRead(Context c, JSONObject r) {
        long newest = r.optLong("now");
        JSONArray it = r.optJSONArray("items");
        for (int i = 0; it != null && i < it.length(); i++) newest = Math.max(newest, it.optJSONObject(i).optLong("ts"));
        sp(c).edit().putLong("read", newest).putLong("seen", newest).putInt("unread", 0).apply();
        cancel(c, NOTIF_USER);
    }

    static int unread(Context c) { return sp(c).getInt("unread", 0); }

    // ------------------------------------------------------------------ admin side

    private static Map<String, String> adm(Context c, String action) {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("a", action);
        q.put("ak", Remote.adminKey(c));
        return q;
    }

    static JSONObject threads(Context c) throws Exception { return LicenseServer.get(adm(c, "r_cthreads")); }

    static JSONObject thread(Context c, String dev) throws Exception {
        Map<String, String> q = adm(c, "r_cthread");
        q.put("d", dev);
        JSONObject r = LicenseServer.get(q);
        if (r.optBoolean("ok")) cancel(c, NOTIF_ADMIN);
        return r;
    }

    static JSONObject reply(Context c, String dev, String text) throws Exception {
        Map<String, String> q = adm(c, "r_creply");
        q.put("d", dev);
        q.put("t", text);
        return LicenseServer.get(q);
    }

    // ------------------------------------------------------------------ background check + notification

    /** Called from Remote.pull (every ~30 s with the app open) and UpdateJob (~15 min). Never throws. */
    static void poll(Context ctx) {
        final Context c = ctx.getApplicationContext();
        if (!LicenseServer.configured()) return;
        try {
            SharedPreferences p = sp(c);
            // ---- user: new admin replies
            Map<String, String> q = new LinkedHashMap<>();
            q.put("a", "r_cg");
            q.put("d", LicenseManager.deviceId(c));
            long read = p.getLong("read", 0);
            q.put("s", String.valueOf(read));
            JSONObject r = LicenseServer.get(q);
            if (r.optBoolean("ok")) {
                if (read == 0) {                                   // first run: nothing older than now counts as new
                    p.edit().putLong("read", r.optLong("now")).putLong("seen", r.optLong("now")).apply();
                } else {
                    JSONArray it = r.optJSONArray("items");
                    int n = 0; long newest = 0; String last = "";
                    for (int i = 0; it != null && i < it.length(); i++) {
                        JSONObject m = it.optJSONObject(i);
                        if (m == null || !"a".equals(m.optString("f"))) continue;
                        n++; newest = Math.max(newest, m.optLong("ts")); last = m.optString("t");
                    }
                    p.edit().putInt("unread", n).apply();
                    if (n > 0 && newest > p.getLong("seen", 0) && !viewing) {
                        p.edit().putLong("seen", newest).apply();
                        notify(c, NOTIF_USER, "Message from admin", last, "user");
                    }
                    QueueBus.changed();
                }
            }
            // ---- admin phone: new messages from users
            if (!Remote.adminKey(c).isEmpty()) {
                JSONObject u = LicenseServer.get(adm(c, "r_cunread"));
                if (u.optBoolean("ok")) {
                    int n = u.optInt("unread");
                    long last = u.optLong("last");
                    p.edit().putInt("a_unread", n).apply();
                    if (n > 0 && last > p.getLong("a_seen", 0) && !viewing) {
                        p.edit().putLong("a_seen", last).apply();
                        notify(c, NOTIF_ADMIN, "New message from a user", n == 1 ? "1 unread message" : n + " unread messages", "admin");
                    }
                }
            }
        } catch (Exception ignored) { }
    }

    static int adminUnread(Context c) { return sp(c).getInt("a_unread", 0); }

    private static void cancel(Context c, int id) {
        try { c.getSystemService(NotificationManager.class).cancel(id); } catch (Exception ignored) { }
    }

    private static void notify(Context c, int id, String title, String text, String who) {
        try {
            NotificationManager nm = c.getSystemService(NotificationManager.class);
            nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Messages", NotificationManager.IMPORTANCE_HIGH));
            Intent i = new Intent(c, MainActivity.class).putExtra(EXTRA_CHAT, who)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(c, id, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            Notification.Builder b = new Notification.Builder(c, CHANNEL)
                    .setSmallIcon(R.drawable.ic_stat)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setStyle(new Notification.BigTextStyle().bigText(text))
                    .setContentIntent(pi)
                    .setAutoCancel(true);
            nm.notify(id, b.build());
        } catch (Exception ignored) { }
    }
}
