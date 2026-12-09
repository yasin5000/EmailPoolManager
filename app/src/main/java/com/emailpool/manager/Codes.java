package com.emailpool.manager;

import android.content.Context;
import android.content.SharedPreferences;

/** HOST and MOTHER codes, a separate pair for each app (Mako, Tigo, Niko). The floating tool and the Bind step use the pair of the app chosen in Settings > Target app.
 *  The admin can set any of them for every user (Remote.applyGlobal); those boxes are then locked on the phones. */
final class Codes {
    private Codes() { }

    static final String[] APPS = {"Mako", "Tigo", "Niko"};

    private static SharedPreferences p(Context c) { return c.getSharedPreferences("codes", Context.MODE_PRIVATE); }
    private static String k(String app) { return app == null ? "mako" : app.trim().toLowerCase(); }
    private static String cur(Context c) { Cfg.init(c); return Cfg.targetApp(); }

    /** Codes of the app chosen in Settings. */
    static String host(Context c) { return host(c, cur(c)); }
    static String mother(Context c) { return mother(c, cur(c)); }

    static String host(Context c, String app) { return get(c, "host", app); }
    static String mother(Context c, String app) { return get(c, "mother", app); }

    private static String get(Context c, String what, String app) {
        SharedPreferences s = p(c);
        String key = what + "_" + k(app);
        if (s.contains(key)) return s.getString(key, "");
        return "mako".equals(k(app)) ? s.getString(what, "") : "";          // codes saved before v2.102 belong to Mako
    }

    static void setHost(Context c, String app, String v) { p(c).edit().putString("host_" + k(app), v == null ? "" : v.trim()).apply(); }
    static void setMother(Context c, String app, String v) { p(c).edit().putString("mother_" + k(app), v == null ? "" : v.trim()).apply(); }

    /** Saves both codes of the app chosen in Settings. */
    static void save(Context c, String host, String mother) {
        String app = cur(c);
        setHost(c, app, host);
        setMother(c, app, mother);
    }
}
