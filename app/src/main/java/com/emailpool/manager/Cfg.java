package com.emailpool.manager;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;

/** Every tunable click setting (speed, positions, drag, toggles). Edited on the app's Settings page, read live by the services. */
final class Cfg {
    private Cfg() { }

    private static final class Def {
        final String key, label, hint, unit, group;
        final boolean toggle;
        final float min, max, step, def;
        Def(String group, String key, String label, String hint, String unit, boolean toggle, float min, float max, float step, float def) {
            this.group = group; this.key = key; this.label = label; this.hint = hint; this.unit = unit;
            this.toggle = toggle; this.min = min; this.max = max; this.step = step; this.def = def;
        }
    }

    private static final Map<String, Def> DEFS = new LinkedHashMap<>();
    private static SharedPreferences sp;

    private static void num(String g, String k, String label, String hint, String unit, float min, float max, float step, float def) {
        DEFS.put(k, new Def(g, k, label, hint, unit, false, min, max, step, def));
    }

    private static void tog(String g, String k, String label, String hint) {
        DEFS.put(k, new Def(g, k, label, hint, "", true, 0, 1, 1, 1));
    }

    static {
        String S = "Speed";
        num(S, "speed", "Global speed", "All waits are divided by this. 200% = twice as fast, 50% = half as fast. Slow phone? lower it.", "%", 25, 400, 5, 65);
        num(S, "poll_ms", "Screen check every", "How often the service looks at the screen.", "ms", 200, 3000, 50, 1500);
        num(S, "tap_ms", "Tap press time", "How long each finger tap lasts.", "ms", 20, 300, 5, 110);
        num(S, "swipe_ms", "Swipe / scroll time", "Duration of every swipe (smaller = faster swipe).", "ms", 100, 1200, 20, 450);
        num(S, "repeat_s", "REPEAT pause", "Wait before the next account starts when REPEAT is on.", "s", 1, 30, 1, 8);

        String D = "Drag (Mako bubble on the I agree screen)";
        num(D, "hold_ms", "Hold before drag", "Press-and-hold time on the bubble.", "ms", 200, 2000, 50, 850);
        num(D, "drag_ms", "Drag time", "How long the drag takes (smaller = faster drag).", "ms", 200, 2500, 50, 1000);
        num(D, "drag_to", "Drag up to", "Where the bubble is dropped, % of screen height from the top.", "%", 5, 60, 1, 18);

        String P = "Tap positions (% of screen, from top-left)";
        num(P, "plus_x", "'+' in Multiple App - X", "Used when the + button is not found by itself.", "%", 5, 95, 0.5f, 50);
        num(P, "plus_y", "'+' in Multiple App - Y", "", "%", 40, 98, 0.5f, 88.6f);
        num(P, "google_x", "Google button - X", "Used only when the screen shows no text.", "%", 5, 95, 0.5f, 50);
        num(P, "google_y", "Google button - Y", "", "%", 30, 95, 0.5f, 70);
        num(P, "close_x", "Reward popup close tap - X", "Blank spot tapped to close the Newbie Reward popup.", "%", 3, 97, 0.5f, 30);
        num(P, "close_y", "Reward popup close tap - Y", "", "%", 2, 40, 0.5f, 6);
        num(P, "prof_x", "Profile tab - X", "Used when the profile tab is not found by itself.", "%", 50, 98, 0.5f, 87.5f);
        num(P, "prof_y", "Profile tab - Y", "", "%", 70, 99, 0.5f, 90.2f);

        String W = "Swipe paths (% of screen height)";
        num(W, "list_from", "Multiple App list: from", "Swipe start.", "%", 30, 95, 1, 72);
        num(W, "list_to", "Multiple App list: to", "Swipe end.", "%", 5, 80, 1, 30);
        num(W, "prof_from", "Profile page scroll: from", "Swipe start.", "%", 30, 95, 1, 78);
        num(W, "prof_to", "Profile page scroll: to", "Swipe end.", "%", 5, 80, 1, 25);
        num(W, "rec_from", "Recents swipe-away: from", "Swipe start.", "%", 30, 95, 1, 60);
        num(W, "rec_to", "Recents swipe-away: to", "Swipe end.", "%", 2, 80, 1, 10);

        String T = "Automatic steps (ON / OFF)";
        tog(T, "t_signin", "Sign in: COPY + PASTE mail + NEXT", "Google 'Email or phone' screen.");
        tog(T, "t_password", "Password: COPY + PASTE pass + NEXT", "Google password screen.");
        tog(T, "t_agree", "I agree", "Google terms screen.");
        tog(T, "t_drag", "Drag Mako bubble away (before I agree)", "Moves the round bubble that covers the button.");
        tog(T, "t_services", "Google services: MORE -> ACCEPT", "");
        tog(T, "t_reward", "Close Newbie Reward popup", "");
        tog(T, "t_gender", "Gender: Male -> Continue", "");
        tog(T, "t_filter", "Filter sheet: press Back", "");
        tog(T, "t_profile", "Tap the profile tab", "");
        tog(T, "t_scroll", "Scroll the profile page down", "Bind code steps start after this scroll.");
        tog(T, "t_bind", "Bind: tap row + paste Mother code", "");
        tog(T, "t_confirm", "Bind: press Confirm (ends the mission)", "If OFF the mission is not ended automatically.");
        tog(T, "t_error", "Google error: Back / new clone retry", "");
        tog(T, "t_stuck", "'Getting account info' stuck: Back + retry", "");
        tog(T, "t_toast", "Show step messages (toasts)", "Little 'Tapped ...' pop-ups.");

        String R = "Waits and retries";
        num(R, "stuck_s", "Stuck loading wait", "Seconds on 'Getting account info' before Back is pressed.", "s", 5, 90, 1, 35);
        num(R, "signin_s", "Sign-in screen wait", "Seconds to wait for the Google sign-in screen after tapping Google.", "s", 3, 40, 1, 18);
        num(R, "back_retries", "Error: Back retries", "How many times Back + same pair is tried on a Google error.", "", 0, 10, 1, 3);
        num(R, "app_restarts", "Error: new-clone restarts", "How many times the app is closed and a new clone made.", "", 0, 10, 1, 3);
    }

    static void init(Context c) {
        if (sp == null) sp = c.getApplicationContext().getSharedPreferences("cfg", Context.MODE_PRIVATE);
    }

    private static float val(String k) {
        Def d = DEFS.get(k);
        if (d == null) return 0;
        return sp == null ? d.def : sp.getFloat(k, d.def);
    }

    static int i(String k) { return Math.round(val(k)); }

    static float f(String k) { return val(k); }

    /** Position setting as a fraction of the screen (50 -> 0.5). */
    static float pct(String k) { return val(k) / 100f; }

    static boolean on(String k) { return val(k) >= 0.5f; }

    /** A wait scaled by the global speed (higher speed -> shorter wait). */
    static long ms(long base) {
        if (base <= 0) return base;
        float spd = Math.max(25f, val("speed"));
        return Math.max(1L, Math.round(base * 100f / spd));
    }

    /** A swipe duration: {@code base} was tuned for a 300 ms swipe. */
    static int swipe(int base) { return Math.max(40, Math.round(base * val("swipe_ms") / 300f)); }

    // ---- bridge to the Settings page

    static String json() {
        try {
            JSONArray groups = new JSONArray();
            JSONObject cur = null;
            JSONArray items = null;
            String curName = null;
            for (Def d : DEFS.values()) {
                if (!d.group.equals(curName)) {
                    curName = d.group;
                    cur = new JSONObject().put("title", curName);
                    items = new JSONArray();
                    cur.put("items", items);
                    groups.put(cur);
                }
                items.put(new JSONObject().put("k", d.key).put("label", d.label).put("hint", d.hint).put("unit", d.unit)
                        .put("toggle", d.toggle).put("min", d.min).put("max", d.max).put("step", d.step)
                        .put("def", d.def).put("val", val(d.key)));
            }
            return groups.toString();
        } catch (Exception e) { return "[]"; }
    }

    static void set(String k, double v) {
        Def d = DEFS.get(k);
        if (d == null || sp == null) return;
        float x = (float) v;
        if (d.toggle) x = x >= 0.5f ? 1f : 0f;
        else x = Math.max(d.min, Math.min(d.max, x));
        sp.edit().putFloat(k, x).apply();
    }

    static void reset() {
        if (sp != null) sp.edit().clear().apply();
    }
}
