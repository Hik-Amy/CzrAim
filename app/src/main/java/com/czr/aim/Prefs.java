package com.czr.aim;

import android.content.Context;
import android.content.SharedPreferences;

final class Prefs {
    private static final String NAME = "czraim";
    private Prefs() {}

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    static String targetPackage(Context c) {
        return sp(c).getString("pkg", "com.pi.czrxdfirst");
    }

    static void setTargetPackage(Context c, String v) {
        sp(c).edit().putString("pkg", v).apply();
    }

    static boolean esp(Context c) {
        return sp(c).getBoolean("esp", true);
    }

    static void setEsp(Context c, boolean v) {
        sp(c).edit().putBoolean("esp", v).apply();
    }

    static boolean aim(Context c) {
        return sp(c).getBoolean("aim", false);
    }

    static void setAim(Context c, boolean v) {
        sp(c).edit().putBoolean("aim", v).apply();
    }

    static float maxDist(Context c) {
        return sp(c).getFloat("dist", 150f);
    }

    static void setMaxDist(Context c, float v) {
        sp(c).edit().putFloat("dist", v).apply();
    }
}
