package com.emailpool.manager;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.RingtoneManager;
import android.net.Uri;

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
    private static final String CHANNEL = "messages_v2";     // new channel id: sound + vibration are fixed when a channel is created
    private static final int NOTIF_USER = 21, NOTIF_ADMIN = 22;
    private static volatile boolean viewing;                // the chat page is on screen: no notification, the page refreshes itself

    private static SharedPreferences sp(Context c) { return c.getApplicationContext().getSharedPreferences("chat", Context.MODE_PRIVATE); }

    static void setViewing(boolean v) { viewing = v; }

    private static Thread fast;

    /** v2.96: one background thread checks for new messages every 4 s while the app process is alive (the server answers from a cache). */
    static synchronized void startFast(Context ctx) {
        if (fast != null && fast.isAlive()) return;
        final Context c = ctx.getApplicationContext();
        fast = new Thread(() -> {
            while (true) {
                try { poll(c); } catch (Throwable ignored) { }
                try { Thread.sleep(4000); } catch (InterruptedException e) { return; }
            }
        }, "chat-poll");
        fast.setDaemon(true);
        fast.start();
    }

    // ------------------------------------------------------------------ user side

    static JSONObject send(Context c, String text) throws Exception {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("a", "r_cs");
        q.put("d", LicenseManager.deviceId(c));
        q.put("t", text);
        return LicenseServer.get(q);
    }

    // v2.97: the page asks every few seconds; only NEW messages are downloaded and merged here
    private static final Map<String, JSONArray> HAVE = new java.util.HashMap<>();

    private static long newestOf(JSONArray a) {
        long n = 0;
        for (int i = 0; a != null && i < a.length(); i++) n = Math.max(n, a.optJSONObject(i).optLong("ts"));
        return n;
    }

    /** Adds the new items to what is already known (by message id), oldest first, last 100. */
    private static synchronized JSONArray merge(String key, JSONArray fresh) throws Exception {
        JSONArray have = HAVE.get(key);
        if (have == null) have = new JSONArray();
        java.util.Set<String> ids = new java.util.HashSet<>();
        java.util.List<JSONObject> all = new java.util.ArrayList<>();
        for (int i = 0; i < have.length(); i++) { JSONObject o = have.getJSONObject(i); ids.add(o.optString("i")); all.add(o); }
        for (int i = 0; fresh != null && i < fresh.length(); i++) { JSONObject o = fresh.getJSONObject(i); if (ids.add(o.optString("i"))) all.add(o); }
        java.util.Collections.sort(all, (x, y) -> Long.compare(x.optLong("ts"), y.optLong("ts")));
        JSONArray out = new JSONArray();
        for (int i = Math.max(0, all.size() - 100); i < all.size(); i++) out.put(all.get(i));
        HAVE.put(key, out);
        return out;
    }

    /** The whole conversation of this phone. Opening it marks everything as read. */
    static JSONObject load(Context c) throws Exception {
        String key = "u:" + LicenseManager.deviceId(c);
        JSONArray have; synchronized (Chat.class) { have = HAVE.get(key); }
        Map<String, String> q = new LinkedHashMap<>();
        q.put("a", "r_cg");
        q.put("d", LicenseManager.deviceId(c));
        q.put("s", String.valueOf(newestOf(have)));
        JSONObject r = LicenseServer.get(q);
        if (r.optBoolean("ok")) {
            r.put("items", merge(key, r.optJSONArray("items")));
            markRead(c, r);
        }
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
        String key = "a:" + dev;
        JSONArray have; synchronized (Chat.class) { have = HAVE.get(key); }
        Map<String, String> q = adm(c, "r_cthread");
        q.put("d", dev);
        q.put("s", String.valueOf(newestOf(have)));
        JSONObject r = LicenseServer.get(q);
        if (r.optBoolean("ok")) {
            r.put("items", merge(key, r.optJSONArray("items")));
            cancel(c, NOTIF_ADMIN);
        }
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
    static synchronized void poll(Context ctx) {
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
                    int oldUnread = p.getInt("unread", 0);
                    p.edit().putInt("unread", n).apply();
                    if (n != oldUnread) QueueBus.changed();
                    if (n > 0 && newest > p.getLong("seen", 0) && !viewing) {
                        p.edit().putLong("seen", newest).apply();
                        notify(c, NOTIF_USER, "Message from admin", last, "user");
                    }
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
                        String who = u.optString("name");
                        if (who.isEmpty()) who = "a user";
                        String txt = pretty(u.optString("t"));
                        int people = u.optInt("who");
                        String extra = n > 1 ? "\n(" + n + " unread" + (people > 1 ? " from " + people + " users" : "") + ")" : "";
                        notify(c, NOTIF_ADMIN, "Message from " + who, (txt.isEmpty() ? "New message" : txt) + extra, "admin");
                    }
                }
            }
        } catch (Exception ignored) { }
    }

    /** "[[REQ:50]]" is the automatic email request: show it as plain words. */
    static String pretty(String t) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("^\\[\\[REQ:(\\d+)\\]\\]$").matcher(t == null ? "" : t.trim());
        return m.matches() ? "Requests " + m.group(1) + " emails" : t;
    }

    static int adminUnread(Context c) { return sp(c).getInt("a_unread", 0); }

    private static void cancel(Context c, int id) {
        try { c.getSystemService(NotificationManager.class).cancel(id); } catch (Exception ignored) { }
    }

    private static void notify(Context c, int id, String title, String text, String who) {
        try {
            NotificationManager nm = c.getSystemService(NotificationManager.class);
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Messages", NotificationManager.IMPORTANCE_HIGH);
            Uri snd = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);
            ch.setSound(snd, new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
            ch.enableVibration(true);
            ch.setVibrationPattern(new long[]{0, 250, 150, 250});
            ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            nm.createNotificationChannel(ch);
            Intent i = new Intent(c, MainActivity.class).putExtra(EXTRA_CHAT, who)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(c, id, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            Notification.Builder b = new Notification.Builder(c, CHANNEL)
                    .setSmallIcon(R.drawable.ic_stat)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setStyle(new Notification.BigTextStyle().bigText(text))
                    .setContentIntent(pi)
                    .setCategory(Notification.CATEGORY_MESSAGE)
                    .setWhen(System.currentTimeMillis())
                    .setShowWhen(true)
                    .setAutoCancel(true);
            nm.notify(id, b.build());
        } catch (Exception ignored) { }
    }
}
