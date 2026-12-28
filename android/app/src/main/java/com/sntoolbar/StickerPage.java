package com.sntoolbar;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Insert > Sticker: opens the page of Supernote's own Sticker plugin, as its button on NOTE's side bar does.
 * Supernote has no call for this. All plugins run in one app (the plugin host), so the host's own object for the
 * Sticker plugin is looked up (OtherPlugins.java) and gets what the side bar's button causes: its page is shown, and
 * it's told which of its buttons was pressed (without that the page stays empty and the host closes it again).
 * The Sticker plugin's files aren't touched. If the host refuses (SecurityException), nothing else is tried.
 */
final class StickerPage {
    static final String ID = "a5db6166e8fe8e17"; // Supernote's Sticker plugin
    static final String PRESSED = "plugin_button_event"; // PLUGIN_BUTTON_EVENT in sn-plugin-lib

    /** What Supernote's library uses to talk to that plugin: its PluginModule, held by the host's object for it. */
    static Object module(Object app) throws Exception {
        for (Class<?> k = app.getClass(); k != null && k.getName().startsWith("com.ratta."); k = k.getSuperclass()) {
            for (Field f : k.getDeclaredFields()) {
                if (!f.getType().getSimpleName().equals("PluginModule")) continue;
                f.setAccessible(true);
                Object m = f.get(app);
                if (m != null) return m;
            }
        }
        return null;
    }

    /** The message as the host sends it for the side bar's button (from its log), made with that plugin's own classes. */
    static Object press(Object app, ClassLoader loader) throws Exception {
        Object map = Class.forName("com.facebook.react.bridge.Arguments", true, loader).getMethod("createMap").invoke(null);
        Class<?> k = Class.forName("com.facebook.react.bridge.WritableMap", true, loader);
        Method number = k.getMethod("putInt", String.class, int.class), text = k.getMethod("putString", String.class, String.class);
        number.invoke(map, "id", 100);
        number.invoke(map, "pressEvent", 3);
        number.invoke(map, "color", 16777215);
        number.invoke(map, "bgColor", 0);
        text.invoke(map, "name", String.valueOf(app.getClass().getMethod("getName").invoke(app)));
        text.invoke(map, "icon", "");
        return map;
    }

    /** Both steps. On the main thread, where the host shows pages. */
    static void show(Object app, Object module, StringBuilder did) throws Exception {
        Object said = press(app, module.getClass().getClassLoader()); // first: nothing is shown if this can't be made
        app.getClass().getMethod("showPluginView").invoke(app);
        did.append("page shown");
        for (Method m : module.getClass().getMethods()) {
            if (!m.getName().equals("sendData2RN") || m.getParameterTypes().length != 2) continue;
            m.invoke(module, PRESSED, said);
            did.append(", press sent");
            return;
        }
        throw new NoSuchMethodException("sendData2RN");
    }

    private static String state(Object app) {
        try {
            return String.valueOf(app.getClass().getMethod("getState").invoke(app));
        } catch (Throwable e) {
            return "?";
        }
    }

    /** {why: null when done, or missing | off | blocked | failed | closed, how: to look into problems}. Not on the main thread: it waits. */
    static String open(Context ctx) throws Exception {
        long t = System.currentTimeMillis();
        OtherPlugins.Host h = OtherPlugins.host(ctx);
        for (int i = 0; i < 2 && !h.apps.containsKey(ID); i++) h = OtherPlugins.host(ctx); // the host may have been changing its lists
        long took = System.currentTimeMillis() - t;
        Object app = h.apps.get(ID);
        if (h.off.contains(ID)) return answer("off", "turned off");
        if (app == null) return answer("missing", "not among the " + h.apps.size() + " running plugins; " + took + " ms");
        Object module = module(app);
        if (module == null) return answer("failed", "its PluginModule wasn't found");
        String before = state(app);
        StringBuffer did = new StringBuffer();
        String why = run(app, module, did);
        if (why != null) return answer(why.contains("SecurityException") ? "blocked" : "failed", did + "; " + why);
        String after = before;
        for (int i = 0; i < 15 && after.equals(before); i++) {
            Thread.sleep(100);
            after = state(app);
        }
        return answer(after.equals(before) && !after.equals("start") && !after.equals("?") ? "closed" : null,
            did + "; state " + before + ", then " + after + "; found in " + took + " ms");
    }

    /** Null: done, else what went wrong. */
    private static String run(Object app, Object module, StringBuffer did) throws InterruptedException {
        String[] why = {"no answer in 3 s"};
        CountDownLatch done = new CountDownLatch(1);
        new Handler(Looper.getMainLooper()).post(() -> {
            StringBuilder s = new StringBuilder();
            try {
                show(app, module, s);
                why[0] = null;
            } catch (InvocationTargetException e) {
                why[0] = String.valueOf(e.getCause());
            } catch (Throwable e) {
                why[0] = String.valueOf(e);
            }
            did.append(s);
            done.countDown();
        });
        done.await(3, TimeUnit.SECONDS);
        return why[0];
    }

    private static String answer(String why, String how) throws Exception {
        return new JSONObject().put("why", why == null ? JSONObject.NULL : why).put("how", how).toString();
    }

    private StickerPage() {
    }
}
