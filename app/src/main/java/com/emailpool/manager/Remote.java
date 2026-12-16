package com.emailpool.manager;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Admin -> user remote inbox (talks to server/RemoteInbox.gs through the same Apps Script URL).
 *  - every phone calls pull() every ~30 s: registers itself and downloads any email|password lines the admin sent
 *  - the admin phone calls users() / push() to list phones and send a .txt to one of them
 */
final class Remote {
    private static final String PREFS = "remote";
    private static final String VER = "r1";
    private static final int CHUNK = 5000;    // characters per upload request (sent as a POST body, server limit is 6000)
    private static final Pattern EMAIL = Pattern.compile(
            "^[a-z0-9._%+'\\-]+@[a-z0-9\\-]+(\\.[a-z0-9\\-]+)*\\.[a-z]{2,}$");

    private Remote() { }

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static String adminKey(Context c) { return sp(c).getString("ak", ""); }

    static void saveAdminKey(Context c, String k) {
        sp(c).edit().putString("ak", k == null ? "" : k.trim()).apply();
    }

    // ------------------------------------------------------------------ user side

    /** Downloads everything waiting for this phone and adds it to the queue. Returns emails added, or -1 on error. */
    static synchronized int pull(Context c) {
        if (!LicenseServer.configured()) return -1;
        Context app = c.getApplicationContext();
        Updater.check(app, false);                              // FIRST: a slow / failing call below must never hide a new app version
        flushMothers(app);                                      // YES emails the admin has not received yet
        long nowT = android.os.SystemClock.elapsedRealtime();
        if (lastHeavy == 0 || nowT - lastHeavy >= 60_000L) {    // v2.96: the heavy balance / status reads only once a minute
            lastHeavy = nowT;
            myAccounts(app);                                    // accounts with status (pending / working / paid / rejected) + balance
        }
        Chat.startFast(app);                                    // messages are checked by their own 6-second thread
        int total = 0;
        try {
            for (int round = 0; round < 20; round++) {
                Map<String, String> q = new LinkedHashMap<>();
                q.put("a", "r_pull");
                q.put("d", LicenseManager.deviceId(app));
                q.put("n", LicenseManager.deviceName());
                q.put("q", String.valueOf(QueueStore.get(app).count()));
                q.put("v", VER);
                q.put("gv", globalVersion(app));                // v2.100: version of the admin settings this phone already applied
                JSONObject r = LicenseServer.get(q);
                if (!r.optBoolean("ok")) return -1;
                JSONArray lic = r.optJSONArray("lic");          // access given by the admin (no key typed)
                if (lic != null && round == 0) {
                    LicenseManager.applyServerKeys(app, lic, r.optLong("now"));
                    QueueBus.changed();
                }
                JSONObject gcfg = r.optJSONObject("g");
                if (gcfg != null && round == 0) applyGlobal(app, gcfg);   // host code + sheet link from the admin
                JSONObject xo = r.optJSONObject("xo");                    // v2.101: an admin transfer/export order waiting for this phone
                if (xo != null && round == 0) runOrder(app, xo);
                JSONArray items = r.optJSONArray("items");
                if (items == null || items.length() == 0) break;

                List<QueueStore.Pair> pairs = new ArrayList<>();
                StringBuilder ids = new StringBuilder();
                for (int i = 0; i < items.length(); i++) {
                    JSONObject o = items.getJSONObject(i);
                    for (String line : o.optString("t").split("\\r?\\n")) {
                        QueueStore.Pair p = parse(line);
                        if (p != null) pairs.add(p);
                    }
                    if (ids.length() > 0) ids.append(',');
                    ids.append(o.getString("id"));
                }
                int added = QueueStore.get(app).addAll(pairs);   // saved on the phone first ...
                total += added;
                QueueBus.changed();

                Map<String, String> ack = new LinkedHashMap<>();   // ... then removed from the server
                ack.put("a", "r_ack");
                ack.put("d", LicenseManager.deviceId(app));
                ack.put("ids", ids.toString());
                LicenseServer.get(ack);
                if (items.length() < 20) break;
            }
        } catch (Exception e) {
            return total > 0 ? total : -1;
        } finally {
            if (total > 0) toast(app, total + " new email(s) received");
        }
        return total;
    }

    private static long lastHeavy;
    private static final Object M_LOCK = new Object();

    /** Sends every waiting mother account (name, email, password) to the admin. Stops at the first network problem. */
    static void flushMothers(Context ctx) {
        final Context c = ctx.getApplicationContext();
        if (!LicenseServer.configured()) return;
        synchronized (M_LOCK) {
            while (true) {
                JSONArray a = Tally.mUnsent(c);
                if (a.length() == 0) return;
                JSONObject it = a.optJSONObject(0);
                if (it == null) { Tally.mDropFirst(c); continue; }
                Map<String, String> q = new LinkedHashMap<>();
                q.put("a", "r_madd");
                q.put("d", LicenseManager.deviceId(c));
                q.put("e", it.optString("e")); q.put("p", it.optString("p")); q.put("n", it.optString("n"));
                try {
                    JSONObject r = LicenseServer.get(q);
                    if (r.optBoolean("ok") || "bademail".equals(r.optString("code"))) { Tally.mDropFirst(c); continue; }
                    return;                                      // server said no: keep it, retry later
                } catch (Exception e) { return; }
            }
        }
    }

    /** Asks the server how many of this phone's mother accounts were claimed and the balance they gave. */
    static void mine(Context ctx) {
        final Context c = ctx.getApplicationContext();
        try {
            Map<String, String> q = new LinkedHashMap<>();
            q.put("a", "r_mine");
            q.put("d", LicenseManager.deviceId(c));
            JSONObject r = LicenseServer.get(q);
            if (r.optBoolean("ok")) {
                Tally.setServerBalance(c, r.optInt("claimed"), r.optDouble("balance", 0));
                Tally.setServerExtra(c, new JSONObject().put("earned", r.optDouble("earned", 0)).put("adj", r.optDouble("adj", 0))
                        .put("paid", r.optDouble("paid", 0)).put("hist", r.optJSONArray("hist") == null ? new JSONArray() : r.optJSONArray("hist")).toString());
                QueueBus.changed();
            }
        } catch (Exception ignored) { }
    }

    private static void toast(final Context c, final String msg) {
        new Handler(Looper.getMainLooper()).post(() -> Toast.makeText(c, msg, Toast.LENGTH_LONG).show());
    }

    /** One "email|password" line -> pair, or null if there is no valid email. */
    static QueueStore.Pair parse(String line) {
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

    // ------------------------------------------------------------------ admin side

    /** {"ok":true,"now":ms,"users":[{id,name,seen,queue,pending}]} or {"ok":false,"msg":...} */
    static JSONObject users(Context c) throws Exception {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("a", "r_users");
        q.put("ak", adminKey(c));
        return LicenseServer.get(q);
    }

    /** Admin page: every phone with access, queue, last seen, mothers and balance in ONE call (r_aall). */
    static JSONObject adminAll(Context c) throws Exception {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("a", "r_aall");
        q.put("ak", adminKey(c));
        return LicenseServer.get(q);
    }

    /** Admin: own name for a phone (empty = back to the phone's own name). */
    static JSONObject rename(Context c, String device, String name) throws Exception {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("a", "r_rename");
        q.put("ak", adminKey(c));
        q.put("d", device);
        q.put("name", name == null ? "" : name.trim());
        return LicenseServer.get(q);
    }

    /** Admin: all mother accounts {ok,rate,total,claimed,items:[{e,p,n,d,ts,c,a}]}. */
    static JSONObject mothers(Context c) throws Exception {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("a", "r_mlist");
        q.put("ak", adminKey(c));
        return LicenseServer.get(q);
    }

    /** Admin: every mother account with its status {ok,rate,total,cnt:{pending,working,paid,rejected},items:[{e,p,n,d,ts,s,a,r,st}]}. */
    static JSONObject statusList(Context c) throws Exception {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("a", "r_slist");
        q.put("ak", adminKey(c));
        return LicenseServer.get(q);
    }

    /** Admin: many accounts at once. paid = accepted (paid at the current rate), working, rejected (+ one reason). One POST, one server pass. */
    static JSONObject bulk(Context c, String paid, String working, String rejected, String reason) throws Exception {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("a", "r_bulk");
        q.put("ak", adminKey(c));
        JSONObject body = new JSONObject();
        body.put("p", paid == null ? "" : paid);
        body.put("w", working == null ? "" : working);
        body.put("r", rejected == null ? "" : rejected);
        body.put("reason", reason == null ? "" : reason);
        return LicenseServer.post(q, body.toString().getBytes("UTF-8"));
    }

    /** Admin: status = pending | working | paid | rejected. amount only for paid ("" = current rate), reason required for rejected. */
    static JSONObject setStatus(Context c, String email, String status, String amount, String reason) throws Exception {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("a", "r_sset");
        q.put("ak", adminKey(c));
        q.put("e", email);
        q.put("s", status);
        if (amount != null && !amount.trim().isEmpty()) q.put("v", amount.trim());
        if (reason != null && !reason.trim().isEmpty()) q.put("r", reason.trim());
        return LicenseServer.get(q);
    }

    /** User page: this phone's accounts with status + balance numbers. The last good answer is kept for offline use. */
    static JSONObject myAccounts(Context c) {
        Context app = c.getApplicationContext();
        try {
            Map<String, String> q = new LinkedHashMap<>();
            q.put("a", "r_smine");
            q.put("d", LicenseManager.deviceId(app));
            JSONObject r = LicenseServer.get(q);
            if (r.optBoolean("ok")) {
                Tally.setServerBalance(app, r.optJSONObject("cnt") == null ? 0 : r.optJSONObject("cnt").optInt("paid"), r.optDouble("balance", 0));
                Tally.setAccountsCache(app, r.toString());
                Tally.setServerExtra(app, new JSONObject().put("earned", r.optDouble("earned", 0)).put("adj", r.optDouble("adj", 0))
                        .put("paid", r.optDouble("paid", 0)).put("hist", r.optJSONArray("hist") == null ? new JSONArray() : r.optJSONArray("hist")).toString());
                QueueBus.changed();
                return addLocal(app, r);
            }
            return fallback(app, r.optString("msg", "Server said no"));
        } catch (Exception e) {
            return fallback(app, "No connection - showing the last saved data");
        }
    }

    /** Owner cancels a mother account (only while pending / working). Not yet sent = local only. */
    static JSONObject cancelMine(Context c, String email) {
        Context app = c.getApplicationContext();
        try {
            boolean unsent = false;
            JSONArray mu = Tally.mUnsent(app);
            for (int i = 0; i < mu.length(); i++) { JSONObject o = mu.optJSONObject(i); if (o != null && email.equalsIgnoreCase(o.optString("e"))) unsent = true; }
            Map<String, String> q = new LinkedHashMap<>();
            q.put("a", "r_scancel");
            q.put("d", LicenseManager.deviceId(app));
            q.put("e", email);
            JSONObject r = LicenseServer.get(q);
            if (r.optBoolean("ok")) { Tally.cancelMother(app, email); QueueBus.changed(); }
            return r.put("e", email);
        } catch (Exception ex) {
            try { return new JSONObject().put("ok", false).put("e", email).put("msg", "No connection - try again"); } catch (Exception e2) { return new JSONObject(); }
        }
    }

    /** Admin: remove a Paid / Rejected account from the admin list. */
    static JSONObject removeMother(Context c, String email) throws Exception {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("a", "r_sremove");
        q.put("ak", adminKey(c));
        q.put("e", email);
        return LicenseServer.get(q).put("e", email);
    }

    /** Admin: CLEAR HISTORY - remove all Paid / Rejected accounts from the admin list. which = paid | rejected | both. */
    static JSONObject clearHistory(Context c, String which) throws Exception {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("a", "r_sclear");
        q.put("ak", adminKey(c));
        q.put("w", which);
        return LicenseServer.get(q);
    }

    /** Accounts answered YES that are still waiting to be sent: shown on the user page at once as Pending (can be cancelled). */
    private static JSONObject addLocal(Context c, JSONObject r) {
        try {
            JSONArray items = r.optJSONArray("items");
            if (items == null) items = new JSONArray();
            JSONArray mu = Tally.mUnsent(c);
            JSONArray extra = new JSONArray();
            for (int i = 0; i < mu.length(); i++) {
                JSONObject o = mu.optJSONObject(i); if (o == null) continue;
                String e = o.optString("e"); boolean dup = false;
                for (int k = 0; k < items.length(); k++) if (e.equalsIgnoreCase(items.optJSONObject(k).optString("e"))) { dup = true; break; }
                if (!dup) extra.put(new JSONObject().put("e", e).put("s", "pending").put("a", 0).put("r", "").put("ts", System.currentTimeMillis()).put("st", 0).put("sending", true));
            }
            if (extra.length() == 0) return r;
            JSONArray all = new JSONArray();
            for (int i = 0; i < extra.length(); i++) all.put(extra.get(i));
            for (int i = 0; i < items.length(); i++) all.put(items.get(i));
            r.put("items", all);
            JSONObject cnt = r.optJSONObject("cnt");
            if (cnt != null) cnt.put("pending", cnt.optInt("pending") + extra.length());
        } catch (Exception ignored) { }
        return r;
    }

    private static JSONObject fallback(Context c, String msg) {
        try {
            JSONObject o = new JSONObject(Tally.accountsCache(c));
            if (o.optBoolean("ok")) return addLocal(c, o.put("offline", true).put("msg", msg));
        } catch (Exception ignored) { }
        try { return new JSONObject().put("ok", false).put("msg", msg); } catch (Exception e) { return new JSONObject(); }
    }

    /** Admin: claim one mother account (adds the current rate to its owner's balance). */
    static JSONObject claim(Context c, String email) throws Exception { return claim(c, email, ""); }

    /** amount "" = use the current rate, otherwise this amount for this one claim. */
    static JSONObject claim(Context c, String email, String amount) throws Exception {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("a", "r_mclaim");
        q.put("ak", adminKey(c));
        q.put("e", email);
        if (amount != null && !amount.trim().isEmpty()) q.put("v", amount.trim());
        return LicenseServer.get(q);
    }

    /** Admin: undo a claim. */
    static JSONObject unclaim(Context c, String email) throws Exception {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("a", "r_munclaim");
        q.put("ak", adminKey(c));
        q.put("e", email);
        return LicenseServer.get(q);
    }

    // ---------------- Withdraw (bKash / Nagad) ----------------

    private static JSONObject offline(String msg) {
        try { return new JSONObject().put("ok", false).put("msg", msg); } catch (Exception e) { return new JSONObject(); }
    }

    /** User: ask to withdraw. method = bkash | nagad. */
    static JSONObject withdrawRequest(Context c, String method, String number, String amount) {
        try {
            Map<String, String> q = new LinkedHashMap<>();
            q.put("a", "r_wreq");
            q.put("d", LicenseManager.deviceId(c.getApplicationContext()));
            q.put("m", method);
            q.put("num", number);
            q.put("v", amount);
            return LicenseServer.get(q);
        } catch (Exception e) { return offline("No connection - try again"); }
    }

    /** User: own withdraw requests + available balance. */
    static JSONObject myWithdraws(Context c) {
        try {
            Map<String, String> q = new LinkedHashMap<>();
            q.put("a", "r_wmine");
            q.put("d", LicenseManager.deviceId(c.getApplicationContext()));
            return LicenseServer.get(q);
        } catch (Exception e) { return offline("No connection to the server"); }
    }

    /** User: cancel an own pending request. */
    static JSONObject withdrawCancel(Context c, String id) {
        try {
            Map<String, String> q = new LinkedHashMap<>();
            q.put("a", "r_wcancel");
            q.put("d", LicenseManager.deviceId(c.getApplicationContext()));
            q.put("i", id);
            return LicenseServer.get(q);
        } catch (Exception e) { return offline("No connection - try again"); }
    }

    /** Admin: every withdraw request. */
    static JSONObject withdrawList(Context c) throws Exception {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("a", "r_wlist");
        q.put("ak", adminKey(c));
        return LicenseServer.get(q);
    }

    /** Admin: status = paid | rejected (reason required for rejected). */
    static JSONObject withdrawSet(Context c, String id, String status, String reason) throws Exception {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("a", "r_wset");
        q.put("ak", adminKey(c));
        q.put("i", id);
        q.put("s", status);
        if (reason != null && !reason.trim().isEmpty()) q.put("r", reason.trim());
        return LicenseServer.get(q).put("i", id).put("s", status);
    }

    /** Admin: every phone with earned / adjusted / paid / balance. */
    static JSONObject balances(Context c) throws Exception {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("a", "r_blist");
        q.put("ak", adminKey(c));
        return LicenseServer.get(q);
    }

    /** Admin: kind = "adj" (v may be negative) or "pay" (v > 0). */
    static JSONObject balanceChange(Context c, String kind, String device, String v, String note) throws Exception {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("a", "pay".equals(kind) ? "r_bpay" : "r_badj");
        q.put("ak", adminKey(c));
        q.put("d", device);
        q.put("v", v);
        q.put("note", note == null ? "" : note);
        return LicenseServer.get(q);
    }

    /** Admin: ledger of one phone. */
    static JSONObject balanceHistory(Context c, String device) throws Exception {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("a", "r_bhist");
        q.put("ak", adminKey(c));
        q.put("d", device);
        return LicenseServer.get(q);
    }

    /** Admin: amount credited per claim. */
    static JSONObject setMotherRate(Context c, double v) throws Exception {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("a", "r_mrate");
        q.put("ak", adminKey(c));
        q.put("v", String.valueOf(v));
        return LicenseServer.get(q);
    }

    /** Gives a phone access for `days` days (0 = lifetime). */
    static JSONObject grant(Context c, String deviceId, int days) throws Exception {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("a", "r_grant");
        q.put("ak", adminKey(c));
        q.put("d", deviceId);
        q.put("days", String.valueOf(days));
        return LicenseServer.get(q);
    }

    /** Takes all access away from a phone. */
    static JSONObject revoke(Context c, String deviceId) throws Exception {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("a", "r_revoke");
        q.put("ak", adminKey(c));
        q.put("d", deviceId);
        return LicenseServer.get(q);
    }

    /** Sends the text (lines) to one phone, in small chunks. Returns {"ok":..,"lines":n,"msg":..}. */
    static JSONObject push(Context c, String deviceId, String text) throws Exception {
        List<String> chunks = new ArrayList<>();
        StringBuilder sb = new StringBuilder();
        int lines = 0;
        for (String raw : text.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            lines++;
            if (sb.length() > 0 && sb.length() + line.length() + 1 > CHUNK) {
                chunks.add(sb.toString());
                sb.setLength(0);
            }
            sb.append(line).append('\n');
        }
        if (sb.length() > 0) chunks.add(sb.toString());
        if (chunks.isEmpty()) return new JSONObject().put("ok", false).put("msg", "The file is empty");

        for (int i = 0; i < chunks.size(); i++) {
            Map<String, String> q = new LinkedHashMap<>();
            q.put("a", "r_push");
            q.put("ak", adminKey(c));
            q.put("d", deviceId);
            JSONObject r = LicenseServer.post(q, chunks.get(i).getBytes("UTF-8"));
            if (!r.optBoolean("ok")) {
                if (!r.has("msg")) r.put("msg", "Server refused the upload");
                r.put("msg", r.getString("msg") + " (part " + (i + 1) + "/" + chunks.size() + ")");
                return r;
            }
        }
        return new JSONObject().put("ok", true).put("lines", lines);
    }

    // ------------------------------------------------------------------ pool transfer (v2.99)

    private static final Object X_LOCK = new Object();

    /** Other users this phone can send pairs to: {ok, now, users:[{id,name,seen}]}. */
    static JSONObject xferUsers(Context c) throws Exception {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("a", "r_xusers");
        q.put("d", LicenseManager.deviceId(c.getApplicationContext()));
        return LicenseServer.get(q);
    }

    /**
     * Moves n pairs from this phone's pool to another user. Pairs are taken out of the local pool before each upload and
     * put back if the server does not confirm, so nothing is lost or sent twice. The mail in use is never sent.
     * Returns {ok, sent, left, msg}.
     */
    static JSONObject xfer(Context ctx, String to, int n) {
        final Context c = ctx.getApplicationContext();
        JSONObject res = new JSONObject();
        int sent = 0;
        try {
            if (!LicenseServer.configured()) return res.put("ok", false).put("sent", 0).put("msg", "The server is not set up");
            if (to == null || to.trim().isEmpty()) return res.put("ok", false).put("sent", 0).put("msg", "Select a user first");
            if (n < 1) return res.put("ok", false).put("sent", 0).put("msg", "Type how many to send");
            synchronized (X_LOCK) {
                QueueStore store = QueueStore.get(c);
                String inUse = c.getSharedPreferences("overlay", Context.MODE_PRIVATE).getString("stock_e", "");
                if (inUse == null) inUse = "";
                int have = store.count() - (!inUse.isEmpty() && store.contains(inUse) ? 1 : 0);
                if (n > have) return res.put("ok", false).put("sent", 0).put("left", store.count())
                        .put("msg", have <= 0 ? "Your pool is empty" : "You can send at most " + have + " right now");
                String tid = java.util.UUID.randomUUID().toString().replace("-", "");
                String err = null;
                int part = 0;
                while (sent < n) {
                    List<QueueStore.Pair> cand = store.list(Math.min(n - sent, 120) + 1);
                    List<QueueStore.Pair> batch = new ArrayList<>();
                    StringBuilder sb = new StringBuilder();
                    for (QueueStore.Pair p : cand) {
                        if (p.email.equals(inUse)) continue;
                        if (batch.size() >= n - sent) break;
                        String line = p.email + "|" + (p.password == null ? "" : p.password.replace("\n", " ").replace("\r", " ")) + "\n";
                        if (sb.length() + line.length() > CHUNK) break;
                        sb.append(line);
                        batch.add(p);
                    }
                    if (batch.isEmpty()) { err = "Your pool changed - try again"; break; }
                    for (QueueStore.Pair p : batch) store.remove(p.email);       // out of the pool first ...
                    QueueBus.changed();
                    boolean ok = false;
                    String msg = "";
                    try {
                        Map<String, String> q = new LinkedHashMap<>();
                        q.put("a", "r_xfer");
                        q.put("d", LicenseManager.deviceId(c));
                        q.put("to", to);
                        q.put("x", tid + "-" + part);
                        JSONObject r = LicenseServer.post(q, sb.toString().getBytes("UTF-8"));
                        ok = r.optBoolean("ok");
                        msg = r.optString("msg", "The server said no");
                    } catch (Exception e) {
                        msg = "No connection to the server";
                    }
                    if (!ok) { store.addAll(batch); QueueBus.changed(); err = msg; break; }   // ... and back if it was not confirmed
                    sent += batch.size();
                    part++;
                }
                res.put("sent", sent).put("left", store.count());
                if (err == null) return res.put("ok", true);
                return res.put("ok", false).put("msg", sent > 0 ? "Sent " + sent + " of " + n + ". Then: " + err : err);
            }
        } catch (Exception e) {
            try { res.put("ok", false).put("sent", sent).put("msg", "Transfer failed - try again"); } catch (Exception ignored) { }
            return res;
        }
    }

    /** Admin: queue an order so the "from" phone, on its own next check-in, moves n pairs to "to" (type "xfer")
     *  or sends a COPY of n pairs to "to" without touching its own pool (type "export"). */
    static JSONObject order(Context c, String from, String to, String type, int n) throws Exception {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("a", "r_xorder");
        q.put("ak", adminKey(c));
        q.put("d", from);
        q.put("to", to);
        q.put("ty", type);
        q.put("n", String.valueOf(n));
        return LicenseServer.get(q);
    }

    /** Runs a transfer/export order this phone received inside its own r_pull answer. Never touches the UI thread. */
    private static void runOrder(Context app, JSONObject xo) {
        try {
            String ty = xo.optString("ty");
            String to = xo.optString("to");
            int n = xo.optInt("n", 0);
            if (n < 1 || to.isEmpty() || to.equals(LicenseManager.deviceId(app))) return;
            if ("xfer".equals(ty)) xfer(app, to, n);
            else if ("export".equals(ty)) exportCopy(app, to, n);
        } catch (Exception ignored) { }
    }

    /** Sends a COPY of up to n pairs from this phone's own pool to another device. Unlike xfer(), the pool itself
     *  is never changed - used so the admin can pull a read-only copy of a user's pool (e.g. to export it as .txt). */
    static JSONObject exportCopy(Context ctx, String to, int n) {
        final Context c = ctx.getApplicationContext();
        JSONObject res = new JSONObject();
        int sent = 0;
        try {
            if (!LicenseServer.configured() || to == null || to.trim().isEmpty() || n < 1)
                return res.put("ok", false).put("sent", 0);
            List<QueueStore.Pair> all = QueueStore.get(c).list(n);
            if (all.isEmpty()) return res.put("ok", true).put("sent", 0);
            String tid = java.util.UUID.randomUUID().toString().replace("-", "");
            int i = 0, part = 0;
            while (i < all.size()) {
                StringBuilder sb = new StringBuilder();
                int start = i;
                while (i < all.size() && sb.length() < CHUNK) {
                    QueueStore.Pair p = all.get(i);
                    sb.append(p.email).append('|')
                      .append(p.password == null ? "" : p.password.replace("\n", " ").replace("\r", " ")).append('\n');
                    i++;
                }
                if (i == start) break;
                try {
                    Map<String, String> q = new LinkedHashMap<>();
                    q.put("a", "r_xfer");
                    q.put("d", LicenseManager.deviceId(c));
                    q.put("to", to);
                    q.put("x", tid + "-" + part);
                    JSONObject r = LicenseServer.post(q, sb.toString().getBytes("UTF-8"));
                    if (r.optBoolean("ok")) sent += (i - start);
                } catch (Exception ignored) { }
                part++;
            }
            return res.put("ok", true).put("sent", sent);
        } catch (Exception e) {
            try { return res.put("ok", false).put("sent", sent); } catch (Exception e2) { return res; }
        }
    }

    // ------------------------------------------------------------------ host code + sheet link set by the admin (v2.100)

    static String globalVersion(Context c) { return sp(c).getString("gv", ""); }
    static boolean hostLocked(Context c) { return hostLocked(c, Cfg.targetApp()); }
    static boolean hostLocked(Context c, String app) { return sp(c).getBoolean("gl_h_" + app.toLowerCase(), "Mako".equalsIgnoreCase(app) && sp(c).getBoolean("glock_host", false)); }
    static boolean motherLocked(Context c, String app) { return sp(c).getBoolean("gl_m_" + app.toLowerCase(), false); }
    static boolean sheetLocked(Context c) { return sp(c).getBoolean("glock_sheet", false); }

    /** Server field names: Mako host keeps the old name "host"; the others are host_tigo, host_niko, mom_mako, mom_tigo, mom_niko. */
    static String hostField(String app) { return "Mako".equalsIgnoreCase(app) ? "host" : "host_" + app.toLowerCase(); }
    static String motherField(String app) { return "mom_" + app.toLowerCase(); }

    /** Applies what the admin saved. An empty field is not managed by the admin: the user's own value stays and is unlocked. */
    static void applyGlobal(Context ctx, JSONObject g) {
        final Context c = ctx.getApplicationContext();
        String sheet = g.optString("sheet", "").trim();
        String tab = g.optString("tab", "").trim();
        boolean sheetChanged = false;
        SharedPreferences.Editor ed = sp(c).edit();
        for (String app : Codes.APPS) {                        // host / mother code of each app: filled and locked when the admin set it, otherwise the user's own
            String h = g.optString(hostField(app), "").trim(), m = g.optString(motherField(app), "").trim();
            if (!h.isEmpty()) Codes.setHost(c, app, h);
            if (!m.isEmpty()) Codes.setMother(c, app, m);
            ed.putBoolean("gl_h_" + app.toLowerCase(), !h.isEmpty()).putBoolean("gl_m_" + app.toLowerCase(), !m.isEmpty());
        }
        ed.apply();
        if (!sheet.isEmpty()) {
            String sid = Tally.parseSheetId(sheet);
            if (sid != null) { Tally.saveSheet(c, sheet, sid, tab); sheetChanged = true; } else sheet = "";
        }
        sp(c).edit().putString("gv", String.valueOf(g.optLong("v")))
                .putBoolean("glock_sheet", !sheet.isEmpty()).apply();
        QueueBus.changed();
        if (sheetChanged && Tally.unsentCount(c) > 0) new Thread(() -> { Tally.flush(c); QueueBus.changed(); }).start();
        toast(c, "Settings updated by the admin");
    }

    /** Admin: what is saved now {ok, g:{v,host,sheet,tab}}. */
    static JSONObject globalGet(Context c) throws Exception {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("a", "r_gget");
        q.put("ak", adminKey(c));
        return LicenseServer.get(q, 60_000);
    }

    /** Admin: save the host / mother codes of every app, the sheet link and the tab for every user. Empty = not managed by the admin.
     *  {@code codes} = {"host":{"Mako":"..","Tigo":"..","Niko":".."},"mother":{...}}. */
    static JSONObject globalSet(Context c, String codes, String sheet, String tab) throws Exception {
        String sh = sheet == null ? "" : sheet.trim();
        if (!sh.isEmpty() && Tally.parseSheetId(sh) == null)
            return new JSONObject().put("ok", false).put("msg", "That is not a Google Sheets link");
        JSONObject cj = new JSONObject(codes == null || codes.isEmpty() ? "{}" : codes);
        JSONObject hj = cj.optJSONObject("host"), mj = cj.optJSONObject("mother");
        Map<String, String> q = new LinkedHashMap<>();
        q.put("a", "r_gset");
        q.put("ak", adminKey(c));
        for (String app : Codes.APPS) {
            q.put(hostField(app), hj == null ? "" : hj.optString(app, "").trim());
            q.put(motherField(app), mj == null ? "" : mj.optString(app, "").trim());
        }
        q.put("sheet", sh);
        q.put("tab", tab == null ? "" : tab.trim());
        JSONObject r = LicenseServer.get(q, 60_000);       // v3.16: admin save may wait for the server lock
        JSONObject sg = r.optJSONObject("g");
        if (r.optBoolean("ok") && sg != null) {
            applyGlobal(c, sg);                                    // this phone too
            boolean stale = false;                                 // an OLD server script silently drops the fields it does not know (Tigo / Niko / mother codes)
            for (String app : Codes.APPS) {
                String h = hj == null ? "" : hj.optString(app, "").trim(), m = mj == null ? "" : mj.optString(app, "").trim();
                if (!h.equals(sg.optString(hostField(app), "").trim()) || !m.equals(sg.optString(motherField(app), "").trim())) stale = true;
            }
            if (stale) return new JSONObject().put("ok", false).put("msg",
                    "NOT fully saved: the Google Apps Script on the server is an OLD version (it only keeps the Mako host code). "
                    + "Paste the new server/Code.gs, then Deploy > Manage deployments > Edit > New version, and press Save again.");
        }
        return r;
    }
}
