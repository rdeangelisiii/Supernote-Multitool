package com.sntoolbar;

import android.content.Context;
import android.util.Log;

import java.lang.reflect.Method;

/**
 * The e-ink screen's fast refresh mode, used while the toolbar is dragged so the outline keeps up
 * with the finger. Unofficial: Supernote's "eink" system service, called the way the Notipal
 * plugin does (enableFullUiAuto, then sendHwcCmd(1020, {9, 1})). If the service or its methods
 * aren't there, nothing happens and dragging works as before.
 */
final class EinkFast {
    private static final String TAG = "FloatingToolbar";
    private static final int HWC_CMD = 1020;
    private static final int HWC_REGAL = 9;

    private static final long AGAIN_MS = 300;

    private static boolean on = false;
    private static long askedAt = 0;
    private static boolean failed = false;
    private static int again = 0; // to look into problems
    /** MagWrite's box needs it now: whoever else used it leaves it on. */
    static volatile boolean magNeeds = false;
    static String lastResult = "not used yet";

    private EinkFast() {}

    static synchronized boolean isOn() {
        return on;
    }

    /**
     * For as long as something moves under the pen: call it with every move. NOTE holds the screen back while the pen
     * is down, and turns this same mode off a moment after the pen came (its log: setFullAuto false), so what's dragged
     * would only show where it went once the pen lifts. It works best on from before the pen touches.
     */
    static synchronized void keep(Context ctx) {
        if ((on || failed) && android.os.SystemClock.uptimeMillis() - askedAt < AGAIN_MS) return;
        if (on) again++;
        failed = !switchTo(ctx, true, on);
    }

    /** Switch fast mode on (true) or off (false). Returns whether the call went through. */
    static synchronized boolean set(Context ctx, boolean enable) {
        return on == enable || switchTo(ctx, enable, false);
    }

    private static boolean switchTo(Context ctx, boolean enable, boolean only) {
        askedAt = android.os.SystemClock.uptimeMillis();
        try {
            Object eink = ctx.getSystemService("eink");
            if (eink == null) {
                lastResult = "no e-ink service";
                return false;
            }
            Method two = find(eink, "enableFullUiAuto", Boolean.TYPE, Boolean.TYPE);
            Method one = two == null ? find(eink, "enableFullUiAuto", Boolean.TYPE) : null;
            if (two == null && one == null) {
                lastResult = "no fast-mode call";
                return false;
            }
            if (two != null) two.invoke(eink, enable, false);
            else one.invoke(eink, enable);
            Method hwc = only ? null : find(eink, "sendHwcCmd", Integer.TYPE, int[].class);
            if (hwc != null) hwc.invoke(eink, HWC_CMD, new int[]{HWC_REGAL, 1});
            on = enable;
            lastResult = (enable ? "on" : "off") + " ok, asked again " + again + " times";
            return true;
        } catch (Exception e) {
            lastResult = (enable ? "on" : "off") + " failed: " + (e.getCause() != null ? e.getCause() : e);
            Log.w(TAG, "fast mode " + enable + ": " + e);
            return false;
        }
    }

    private static Method find(Object o, String name, Class<?>... types) {
        for (Method m : o.getClass().getMethods()) {
            if (m.getName().equals(name) && java.util.Arrays.equals(m.getParameterTypes(), types)) return m;
        }
        return null;
    }
}
