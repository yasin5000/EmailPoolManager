package com.emailpool.manager;

import android.content.Context;
import android.content.SharedPreferences;

/** The two codes saved from the app: HOST code and MOTHER code. The floating "MOTHER CODE" button pastes the mother code. */
final class Codes {
    private Codes() { }

    private static SharedPreferences p(Context c) { return c.getSharedPreferences("codes", Context.MODE_PRIVATE); }

    static String host(Context c) { return p(c).getString("host", ""); }
    static String mother(Context c) { return p(c).getString("mother", ""); }

    static void save(Context c, String host, String mother) {
        p(c).edit().putString("host", host == null ? "" : host.trim())
                .putString("mother", mother == null ? "" : mother.trim()).apply();
    }
}
