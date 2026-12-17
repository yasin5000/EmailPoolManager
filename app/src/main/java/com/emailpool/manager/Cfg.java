package com.emailpool.manager;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * ONE slider on the Settings page: "speed" (%). Plus (+) = faster, minus (-) = slower, applied LIVE (every wait / poll reads it again each time).
 * It drives everything: screen checks, taps, swipes, and the mail / password PASTE - NEXT steps and the Bind steps.
 * The detail values (TUNE) are no longer shown; they are only the MAX time a step may wait - every step moves on the moment its screen is ready.
 */
final class Cfg {
    private Cfg() { }

    static final float SPEED_MIN = 25f, SPEED_MAX = 1000000f, SPEED_STEP = 25f, SPEED_DEF = 100f;   // up to 10000x (slider is logarithmic)

    // ---- which clone app PLAY opens: "Multiple App" (default: clones Mako itself) or "Clone Master" (opens an existing Mako clone)
    static final String APP_MULTIPLE = "Multiple App", APP_MASTER = "Clone Master";

    // ---- how the clone app is closed between accounts: Recents swipe, Force stop, or both (Recents first, Force stop when Recents fails)
    static final String CLOSE_RECENTS = "recents", CLOSE_FORCE = "force", CLOSE_BOTH = "both", CLOSE_KILL = "kill", CLOSE_ALL = "closeall";

    private static SharedPreferences sp;

    // ---- detailed settings (base values; the mail / password ones are also scaled by the paste speed)
    // {key, label, hint, unit, min, max, step, default}
    private static final Object[][] TUNE = {
        {"paste_tap_ms",   "Wait after COPY, before tapping the box", "Mail / password: pause between the copy and the tap on the text box. Raise it if the box is not ready yet.", "ms", 0f, 3000f, 50f, 150f},
        {"paste_focus_ms", "Wait after tapping the box, before PASTE", "Time the box gets to take focus before the text is pasted. Raise it if the paste lands in nothing.", "ms", 0f, 4000f, 50f, 250f},
        {"paste_check_ms", "Wait after PASTE, before checking", "How long the tool waits after a good paste before it checks the text is really in the box.", "ms", 0f, 3000f, 50f, 200f},
        {"paste_retry_ms", "Wait before pasting again", "Pause before the next paste try when the text did not land.", "ms", 0f, 3000f, 50f, 300f},
        {"paste_refocus_every", "Tap the box again every N tries", "1 = tap the box before every new paste try, 2 = every second try ...", "tries", 1f, 10f, 1f, 2f},
        {"paste_max_tries", "Paste tries before the tool re-checks the screen", "After this many tries without the text landing, it only goes on while the mail / password screen is still there.", "tries", 3f, 60f, 1f, 20f},
        {"paste_pass_trust", "Password: trust the paste after N accepted pastes", "Password boxes hide their text, so after this many accepted pastes the tool trusts it and presses NEXT.", "pastes", 1f, 8f, 1f, 2f},
        {"next_wait_ms",   "Wait after NEXT before checking again", "How long the tool waits after pressing NEXT to see if the screen moved on (minimum 800 ms).", "ms", 500f, 8000f, 100f, 1200f},
        {"next_tries",     "NEXT presses before pasting again", "If NEXT did nothing this many times, the text is pasted again.", "times", 1f, 12f, 1f, 4f},
        {"bind_tries",       "Bind: whole-bind retries", "The Bind Invitation Code is redone from the profile page this many times (app stays open), then the tool STOPS.", "tries", 1f, 50f, 1f, 12f},
        {"bind_open_ms",     "Bind: wait for the dialog to open", "After tapping the Bind row the tool only WATCHES for the dialog this long. It taps the row again only if the dialog never came.", "ms", 1000f, 10000f, 250f, 3000f},
        {"bind_focus_ms",    "Bind: wait after tapping the code box", "Time the code box gets to take focus (and the keyboard to open) before the code is pasted.", "ms", 200f, 4000f, 100f, 900f},
        {"bind_check_ms",    "Bind: wait after paste, before checking", "How long the tool waits after pasting before it checks the box holds EXACTLY the Mother code.", "ms", 200f, 3000f, 100f, 700f},
        {"bind_confirm_ms",  "Bind: pause before Confirm", "After the code is verified, the tool waits this long (keyboard / layout settles), checks the code AGAIN and only then presses Confirm.", "ms", 200f, 4000f, 100f, 900f},
        {"bind_paste_tries", "Bind: paste tries", "How many times the code is pasted until the box holds exactly the Mother code.", "tries", 1f, 20f, 1f, 8f},
        {"bind_result_s",    "Bind: wait for the result after Confirm", "After Confirm the tool only watches. It presses Confirm again only if the dialog is still there after this many seconds.", "s", 4f, 40f, 1f, 14f},
        {"bind_stable_s",    "Bind: seconds the result must stay stable", "Bind counts as done only if the dialog stays away and no error shows for this long.", "s", 1f, 10f, 1f, 1f},
    };

    private static Object[] tune(String k) {
        for (Object[] t : TUNE) if (t[0].equals(k)) return t;
        return null;
    }

    static void init(Context c) {
        if (sp == null) sp = c.getApplicationContext().getSharedPreferences("cfg", Context.MODE_PRIVATE);
    }

    private static float clamp(float v, float lo, float hi) { return Math.max(lo, Math.min(hi, v)); }

    /** FIXED full speed for every step of every app (Mako / Tigo / Niko alike). There is no speed setting any more. */
    static final float FULL_SPEED = 10000f;   // v2.143: 2x the previous full speed (loading waits use msLoad: never below half of their base, so they stay as they were)

    /** v3.20: OPTIONAL slower speed from the Gender screen until the mission ends. Only used when the Settings switch "s_slow" is ON (default OFF = the speed stays exactly
     *  as before). The value is the Settings slider "speed_slow" (100 = the normal base waits). */
    static float slowSpeed() { return sp == null ? 100f : Math.max(SPEED_MIN, Math.min(SPEED_MAX, sp.getFloat("speed_slow", 100f))); }
    static boolean slowOn() { return sp != null && sp.getFloat("s_slow", 0f) >= 0.5f; }
    /** true from the moment the Gender screen is seen until the mission ends / STOP (set by the accessibility service). */
    static volatile boolean afterGender;

    private static float speedPct() { return afterGender && slowOn() ? slowSpeed() : FULL_SPEED; }

    private static float pastePct() { return afterGender && slowOn() ? slowSpeed() : FULL_SPEED; }

    /** Value of a setting. Times are scaled by the speed (at 65 % they equal the v2.37 slow preset). */
    /** On / off switches of the Settings page (the messages): m_* and t_toast. Saved as 1 / 0, default ON. */
    private static boolean isSwitch(String k) { return k.startsWith("m_") || k.equals("t_toast") || k.equals("s_slow"); }

    private static float val(String k) {
        if (isSwitch(k)) return sp != null && sp.contains(k) ? sp.getFloat(k, 1f) : (k.equals("s_slow") ? 0f : 1f);
        Object[] tn = tune(k);
        if (tn != null) return (Float) tn[7];   // fixed maximum wait / count (not editable any more)
        float s = speedPct();
        switch (k) {
            case "speed_slow":   return slowSpeed();
            case "speed":        return s;
            case "paste_speed":  return pastePct();
            // ---- derived from speed
            case "poll_ms":      return clamp(500f * 100f / FULL_SPEED, 60f, 2000f);   // v3.20: screen LOOKING stays at full speed always (a new screen is acted on at once); only the waits between actions are slower after Gender
            //   // v3.19: floor 60 (was 8)
            case "tap_ms":       return clamp(72f * 100f / s, 60f, 300f);    // v3.19: floor 60 ms (was 20 ms: too short a touch, ignored / double-fired by the app)
            case "swipe_ms":     return clamp(300f * 100f / s, 220f, 1200f); // v3.19: floor 220 ms (was 40 ms = a fling that the phone can read as a system gesture)
            case "hold_ms":      return clamp(550f * 100f / s, 100f, 2000f);
            case "drag_ms":      return clamp(650f * 100f / s, 125f, 2500f);
            case "repeat_s":     return clamp(5f * 100f / s, 0f, 30f);
            // ---- fixed
            case "drag_to":      return 18f;
            case "plus_x":       return 50f;
            case "plus_y":       return 88.6f;
            case "master_plus_x": return 86.3f;   // Clone Master: green + button, bottom right
            case "master_plus_y": return 91.4f;
            case "google_x":     return 50f;
            case "google_y":     return 68.5f;
            case "close_x":      return 30f;
            case "close_y":      return 6f;
            case "home_x":       return 12.5f;   // Mako bottom bar: Home tab (first of 4)
            case "home_y":       return 90.2f;
            case "prof_x":       return 87.5f;
            case "prof_y":       return 90.2f;
            case "list_from":    return 72f;
            case "list_to":      return 30f;
            case "prof_from":    return 78f;
            case "prof_to":      return 25f;
            case "rec_from":     return 60f;
            case "rec_to":       return 10f;
            case "stuck_s":      return 240f;   // "Getting account info" may take long: 4 min before Back
            case "signin_s":     return 30f;
            case "back_retries": return 3f;
            case "app_restarts": return 6f;
            case "leave_retries": return 12f;   // app thrown out before the mission ended: Recents clean + same clone again, this many times
            default:             return 1f;   // every automatic step (t_*) is always ON
        }
    }

    static int i(String k) { return Math.round(val(k)); }

    static float f(String k) { return val(k); }

    /** Position setting as a fraction of the screen (50 -> 0.5). */
    static float pct(String k) { return val(k) / 100f; }

    static boolean on(String k) { return val(k) >= 0.5f; }

    /** A wait scaled by the global speed (higher speed -> shorter wait). */
    static long ms(long base) {
        if (base <= 0) return base;
        return Math.max(4L, Math.round(base * 100f / speedPct()));   // floor 3 ms so a huge speed never turns a wait into 0
    }

    /** A GATE that stops the same risky action (Back, blind tap, admin / reward / profile / gender tap ...) from being repeated too soon: as fast as the speed says,
     *  but never shorter than 350 ms (or the base itself when that is smaller) - the screen needs that long to react, otherwise one tap becomes two and the app is left / a wrong app opens. */
    static long msSafe(long base) {
        if (base <= 0) return base;
        return Math.max(ms(base), Math.min(base, 600L));   // v3.19: 600 (was 350)
    }

    /** A wait for a screen / list that is still LOADING or rendering: speed may shorten it, but never below half of the base time. */
    static long msLoad(long base) {
        if (base <= 0) return base;
        return Math.max(ms(base), base / 2);
    }

    /** A wait of the mail / password paste steps, scaled by the paste speed. */
    static long msp(long base) {
        if (base <= 0) return base;
        return Math.max(5L, Math.round(base * 100f / pastePct()));   // floor: the field needs a moment to take focus
    }

    /** A swipe duration: {@code base} was tuned for a 300 ms swipe. */
    static int swipe(int base) { return Math.max(30, Math.round(base * val("swipe_ms") / 300f)); }

    // ---- bridge to the Settings page

    private static JSONObject item(String k, String label, String hint) throws Exception {
        return new JSONObject().put("k", k).put("label", label).put("hint", hint).put("unit", "%")
                .put("toggle", false).put("min", SPEED_MIN).put("max", SPEED_MAX).put("step", SPEED_STEP)
                .put("def", SPEED_DEF).put("val", val(k)).put("log", true);
    }

    private static JSONObject sw(String k, String label, String hint) throws Exception {
        return new JSONObject().put("k", k).put("label", label).put("hint", hint).put("toggle", true).put("val", val(k));
    }

    static String json() {
        try {
            JSONArray items = new JSONArray();
            JSONArray msg = new JSONArray();
            msg.put(sw("m_all", "ALL messages (master switch)", "OFF = no message of the tool is shown at all. ON = the groups below decide."));
            msg.put(sw("t_toast", "Step messages", "What the tool is doing now: \"Tapped Google\", \"Gender screen: Male tapped\", \"Profile opened - scrolling down\", \"Mother code pasted\" ..."));
            msg.put(sw("m_tap", "Tap position messages", "Where every tap goes: \"TAP at 540,1959px = 50 % , 83.7 %\", \"NODE CLICK ...\", \"PROFILE tap try N\", \"Birthday arrow try N\"."));
            msg.put(sw("m_problem", "Problem messages", "When something failed or is retried: \"Google error - Back ...\", \"... not found\", \"Timed out\", \"Bind failed ...\", \"Stuck loading ...\"."));
            msg.put(sw("m_diag", "Diagnostic messages", "\"UNKNOWN SCREEN ...\" (what the tool can read on a screen it does not know), \"ERROR in screen check\", screenshot problems."));
            JSONArray spd = new JSONArray();
            spd.put(sw("s_slow", "Slower waits after Gender (off = speed unchanged)", "OFF (default) = the tool keeps its normal full speed all the way. ON = from the Gender screen until the mission ends every wait / tap / paste uses the speed below. Looking at the screen stays instant either way."));
            spd.put(item("speed_slow", "Speed after Gender", "Only used when the switch above is ON. 100 % = normal base waits, lower = slower, higher = faster."));
            return new JSONArray()
                    .put(new JSONObject().put("title", "Speed").put("items", spd))
                    .put(new JSONObject().put("title", "Messages (on / off)").put("items", msg)).toString();
        } catch (Exception e) { return "[]"; }
    }

    static void set(String k, double v) {
        if (sp == null) return;
        if (isSwitch(k)) { sp.edit().putFloat(k, v >= 0.5 ? 1f : 0f).apply(); return; }
        if (k.equals("speed_slow")) sp.edit().putFloat(k, (float) Math.max(SPEED_MIN, Math.min(SPEED_MAX, v))).apply();
    }

    static String cloneApp() {
        String v = sp == null ? APP_MULTIPLE : sp.getString("clone_app", APP_MULTIPLE);
        return APP_MASTER.equals(v) ? APP_MASTER : APP_MULTIPLE;
    }

    static boolean cloneMaster() { return APP_MASTER.equals(cloneApp()); }

    static void setCloneApp(String v) {
        if (sp == null) return;
        sp.edit().putString("clone_app", APP_MASTER.equalsIgnoreCase(v == null ? "" : v.trim()) ? APP_MASTER : APP_MULTIPLE).apply();
    }

    // ---- which app PLAY clones / opens inside the clone app: Mako (default), Tigo or Niko
    static final String[] TARGETS = {"Mako", "Tigo", "Niko"};

    static String targetApp() {
        String v = sp == null ? TARGETS[0] : sp.getString("target_app", TARGETS[0]);
        for (String t : TARGETS) if (t.equalsIgnoreCase(v)) return t;
        return TARGETS[0];
    }

    static void setTargetApp(String v) {
        if (sp == null) return;
        String x = v == null ? "" : v.trim();
        for (String t : TARGETS) if (t.equalsIgnoreCase(x)) { sp.edit().putString("target_app", t).apply(); return; }
        sp.edit().putString("target_app", TARGETS[0]).apply();
    }

    static String closeMode() {
        String v = sp == null ? CLOSE_BOTH : sp.getString("close_mode", CLOSE_BOTH);
        if (CLOSE_RECENTS.equals(v) || CLOSE_FORCE.equals(v) || CLOSE_KILL.equals(v) || CLOSE_ALL.equals(v)) return v;
        return CLOSE_BOTH;
    }

    static void setCloseMode(String v) {
        if (sp == null) return;
        String m = v == null ? "" : v.trim().toLowerCase();
        sp.edit().putString("close_mode", CLOSE_RECENTS.equals(m) || CLOSE_FORCE.equals(m) || CLOSE_KILL.equals(m) || CLOSE_ALL.equals(m) ? m : CLOSE_BOTH).apply();
    }

    static void reset() {
        if (sp != null) { String keep = cloneApp(), keepClose = closeMode(), keepTarget = targetApp(); sp.edit().clear().putString("clone_app", keep).putString("close_mode", keepClose).putString("target_app", keepTarget).apply(); }   // Reset all = speeds only; the chosen clone app and close method stay
    }
}
