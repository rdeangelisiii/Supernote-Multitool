package com.sntoolbar;

import android.content.Context;
import android.content.ContextWrapper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.ref.Reference;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Which other plugins get the touches on the page too, so Settings can say that one gesture may set off both.
 * All plugins run in one app (the plugin host), which keeps a list of who asked for touches. That list is read here,
 * only read: nothing in it is changed. (StickerPage.java uses the same look around to find the Sticker plugin.) Other plugins' files are left alone: the host doesn't let a plugin look into
 * another one's folder. So a plugin that watches the screen some other way (an input monitor, like this one's) isn't
 * noticed, and what a plugin does with the touches can't be known.
 */
final class OtherPlugins {
    static final String ME = "ftbar7k2q9xw4m1c", HOST = "com.ratta.supernote.pluginhost";
    static final int OBJECTS = 20000;
    static final long TIME = 1500; // ms for going through the host's objects
    private static final Pattern MANAGER = Pattern.compile("com\\.ratta\\..*\\.(EventManager|PluginManager|PluginContainerService|PluginHostService)(\\$.*)?");
    private static final String[] GUESSES = {
        HOST + ".plugin.PluginManager", HOST + ".PluginManager", HOST + ".manager.PluginManager",
        HOST + ".plugin.manager.PluginManager", HOST + ".core.PluginManager", HOST + ".services.PluginContainerService",
    };

    /** What the plugin host knows. */
    static final class Host {
        boolean list; // the list of who asked for touches was found
        final Set<String> asked = new LinkedHashSet<>(); // plugin IDs in it, this one's too
        final Map<String, String> names = new HashMap<>(); // of the installed plugins, by ID
        final Set<String> off = new HashSet<>(); // installed, but turned off
        final Map<String, Object> apps = new HashMap<>(); // running plugins, by ID
        int objects;
        final Set<String> kinds = new LinkedHashSet<>(); // the host's classes seen on the way, to look into problems if the list isn't found
    }

    // ------------------------------------------------------------------ the host's objects

    /** Goes from object to object, starting at these, until the list is found and all is seen (or the limit is met). */
    static Host read(Collection<?> from, Collection<Class<?>> classes) {
        Host h = new Host();
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<Class<?>> known = new HashSet<>();
        ArrayDeque<Object> next = new ArrayDeque<>();
        for (Class<?> c : classes) statics(c, known, next);
        for (Object o : from) if (o != null) next.add(o);
        long end = System.nanoTime() + TIME * 1000000;
        while (!next.isEmpty() && h.objects < OBJECTS && System.nanoTime() < end) {
            Object o = next.poll();
            if (!seen.add(o)) continue;
            h.objects++;
            try {
                one(o, h, known, next);
            } catch (Throwable ignored) { // changed while it was read, or not allowed
            }
        }
        return h;
    }

    private static void one(Object o, Host h, Set<Class<?>> known, ArrayDeque<Object> next) throws Exception {
        Class<?> c = o.getClass();
        String name = c.getName(), last = c.getSimpleName();
        if (last.equals("PluginEventListener")) {
            if (!"motion_event".equals(c.getMethod("getEvent").invoke(o))) return;
            h.list = true;
            Object id = c.getMethod("getPluginID").invoke(o);
            if (id != null) h.asked.add(id.toString());
        } else if (last.equals("PluginInfo")) {
            info(String.valueOf(o), h);
        } else if (o instanceof Map) {
            // Copied as a whole: the host may be changing it.
            next.addAll(some(new ArrayList<>(((Map<?, ?>) o).values())));
        } else if (o instanceof Collection) {
            next.addAll(some(new ArrayList<>((Collection<?>) o)));
        } else if (o instanceof Object[]) {
            next.addAll(some(java.util.Arrays.asList((Object[]) o)));
        } else if (o instanceof Reference) {
            Object in = ((Reference<?>) o).get();
            if (in != null) next.add(in);
        } else if (name.equals("android.util.SparseArray")) {
            int n = (Integer) c.getMethod("size").invoke(o);
            for (int i = 0; i < n; i++) {
                Object in = c.getMethod("valueAt", int.class).invoke(o, i);
                if (in != null) next.add(in);
            }
        } else if (ours(name)) {
            if (h.kinds.size() < 60) h.kinds.add(last.isEmpty() ? name.substring(name.lastIndexOf('.') + 1) : last);
            for (Class<?> k = c; k != null && ours(k.getName()); k = k.getSuperclass()) {
                if (k.getSimpleName().equals("PluginAppAPI")) { // a running plugin
                    Object id = k.getMethod("getPluginID").invoke(o), called = k.getMethod("getName").invoke(o);
                    if (id != null && !h.apps.containsKey(id.toString())) h.apps.put(id.toString(), o);
                    if (id != null && called != null && !h.names.containsKey(id.toString())) h.names.put(id.toString(), called.toString());
                }
                statics(k, known, next);
                for (Field f : k.getDeclaredFields()) if (!Modifier.isStatic(f.getModifiers())) field(f, o, next);
            }
        }
    }

    /** Only the plugin host's own objects are looked into (and what holds a value for it). Not what's on a page. */
    private static boolean ours(String name) {
        return name.startsWith("com.ratta.") && !name.startsWith("com.ratta.supernote.plugincommon.data.")
            || name.startsWith("androidx.lifecycle.") && name.endsWith("LiveData");
    }

    private static List<Object> some(List<?> all) {
        List<Object> out = new ArrayList<>();
        for (Object o : all) if (o != null && out.size() < 1000) out.add(o);
        return out;
    }

    private static void statics(Class<?> c, Set<Class<?>> known, ArrayDeque<Object> next) {
        if (!known.add(c)) return;
        try {
            for (Field f : c.getDeclaredFields()) if (Modifier.isStatic(f.getModifiers())) field(f, null, next);
        } catch (Throwable ignored) {
        }
    }

    private static void field(Field f, Object of, ArrayDeque<Object> next) {
        if (f.getType().isPrimitive() || f.getType() == String.class) return;
        try {
            f.setAccessible(true);
            Object v = f.get(of);
            if (v != null) next.add(v);
        } catch (Throwable ignored) {
        }
    }

    private static final Pattern NAME = Pattern.compile("\\{name='(.*?)', versionName="), ON = Pattern.compile(", enable=(true|false)"),
        PATH = Pattern.compile("/plugins/([A-Za-z0-9_-]+)");

    /** An installed plugin, from the way the host writes it: PluginInfo{name='…', …, enable=true, …, pluginPath='…/plugins/ID'}. */
    private static void info(String s, Host h) {
        Matcher path = PATH.matcher(s), name = NAME.matcher(s), on = ON.matcher(s);
        if (!path.find()) return;
        if (name.find()) h.names.put(path.group(1), name.group(1));
        if (on.find() && on.group(1).equals("false")) h.off.add(path.group(1));
    }

    // ------------------------------------------------------------------ the answer

    static final class Answer {
        final Set<String> listening = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        String how = "";
    }

    static Answer answer(Host h) {
        Answer a = new Answer();
        for (String id : h.asked) if (!id.equals(ME) && !h.off.contains(id)) {
            String n = h.names.get(id);
            a.listening.add(n == null || n.trim().isEmpty() ? "Another plugin" : n.trim());
        }
        a.how = (h.list ? "the host's list was read, " + h.asked.size() + " in it" + (h.asked.contains(ME) ? "" : " (this plugin isn't)") : "the host's list wasn't found")
            + "; names of " + h.names.size() + " plugins, " + h.off.size() + " off; " + h.objects + " objects"
            + (h.list ? "" : " (" + String.join(", ", h.kinds) + ")");
        return a;
    }

    // ------------------------------------------------------------------ the host's lines in the system log, if its list isn't found

    private static final List<String> MY_NAMES = java.util.Arrays.asList("FloatingToolbar", "Multitool"); // as the host may write this plugin
    private static final Pattern ASKED = Pattern.compile("registerEventListener PluginName:(.*) id:(\\d+), event:motion_event\\b"),
        ENTRY = Pattern.compile("PluginEventListener\\{ids=\\[([\\d, ]*)\\], event='motion_event'"), ENGLISH = Pattern.compile("\"en\":\"(.*?)\"");
    private static final Map<String, String> signedUp = new HashMap<>(); // the number a plugin asked with -> its name
    private static List<String[]> inLog = new ArrayList<>(); // each plugin's numbers, from the newest line with the list

    /** A line in which a plugin asks for touches, or one with the whole list (written at every touch). */
    static synchronized void line(String s) {
        Matcher m = ASKED.matcher(s);
        if (m.find()) {
            Matcher en = ENGLISH.matcher(m.group(1)); // a name in several languages
            signedUp.put(m.group(2), en.find() ? en.group(1) : m.group(1).trim());
        } else if (s.contains("eventListeners content:")) {
            List<String[]> now = new ArrayList<>();
            for (m = ENTRY.matcher(s); m.find(); ) now.add(m.group(1).split(", *"));
            inLog = now;
        }
    }

    /** The others in the newest list, by name. Null: no list seen. */
    static synchronized Set<String> others() {
        if (inLog.isEmpty()) return null;
        Set<String> out = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        int unknown = 0;
        boolean me = false;
        for (String[] ids : inLog) {
            String name = null;
            for (String id : ids) if (name == null) name = signedUp.get(id);
            if (MY_NAMES.contains(name)) me = true;
            else if (name == null || name.isEmpty()) unknown++;
            else out.add(name);
        }
        if (unknown > (me ? 0 : 1)) out.add("Another plugin"); // one without a name may be this one
        return out;
    }

    /** Read what the log has now. Also when the plugin starts: the lines in which the others ask are written then, and don't stay. */
    static void readLog() {
        Process p = null;
        try {
            p = new ProcessBuilder("logcat", "-d", "-v", "brief", "--pid=" + android.os.Process.myPid(), "EventManager:I", "PluginManager:I", "*:S").redirectErrorStream(true).start();
            try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream()))) {
                for (String s; (s = r.readLine()) != null; ) line(s);
            }
        } catch (Exception ignored) { // then only what was read before
        } finally {
            if (p != null) p.destroy();
        }
    }

    /** The plugin host's objects, starting at what this plugin was given. Takes a moment the first time: not on the main thread. */
    static Host host(Context ctx) {
        List<Object> from = new ArrayList<>();
        // The contexts this plugin was given lead to the host: some are its own objects.
        ClassLoader loader = OtherPlugins.class.getClassLoader();
        List<Context> around = new ArrayList<>();
        for (Context c = ctx; c != null && around.size() < 12; c = c instanceof ContextWrapper ? ((ContextWrapper) c).getBaseContext() : null) around.add(c);
        if (ctx.getApplicationContext() != null) around.add(ctx.getApplicationContext());
        for (Context c : around) {
            from.add(c);
            if (c.getClass().getName().startsWith(HOST)) loader = c.getClass().getClassLoader();
        }
        try { // what every plugin's requests go through
            Object api = Class.forName("com.ratta.supernote.pluginlib.api.HostCommonAPI", true, loader).getMethod("getInstance").invoke(null);
            if (api != null) {
                from.add(api);
                loader = api.getClass().getClassLoader();
            }
        } catch (Throwable ignored) {
        }
        return read(from, managers(ctx, loader));
    }

    /** {read: whether the list could be read, listening: [names], how: to look into problems}. Takes a moment the first time: not on the main thread. */
    static String look(Context ctx) throws Exception {
        long t = System.currentTimeMillis();
        Host h = host(ctx);
        for (int i = 0; i < 2 && h.asked.isEmpty(); i++) h = host(ctx); // the host may have been changing it
        Answer a = answer(h);
        boolean read = !h.asked.isEmpty();
        if (!read) {
            readLog();
            Set<String> others = others();
            read = others != null;
            if (read) a.listening.addAll(others);
            a.how += read ? "; its log was read instead" : "; nor in its log";
        }
        return new JSONObject().put("read", read).put("listening", new JSONArray(a.listening))
            .put("how", a.how + "; " + managers.size() + " classes; " + (System.currentTimeMillis() - t) + " ms").toString();
    }

    private static Set<Class<?>> managers; // looked for once: it takes about a second

    private static synchronized Set<Class<?>> managers(Context ctx, ClassLoader loader) {
        if (managers != null) return managers;
        Set<String> names = new LinkedHashSet<>();
        try {
            names.addAll(managerNames(ctx.getPackageManager().getApplicationInfo(HOST, 0).sourceDir));
        } catch (Throwable ignored) {
        }
        Collections.addAll(names, GUESSES);
        Set<Class<?>> found = new LinkedHashSet<>();
        for (String n : names) {
            try {
                found.add(Class.forName(n, false, loader));
            } catch (Throwable ignored) { // a guess that isn't there
            }
        }
        return managers = found;
    }

    @SuppressWarnings("deprecation") // the only way to list an app's classes without reading its whole file
    private static List<String> managerNames(String apk) throws Exception {
        List<String> out = new ArrayList<>();
        dalvik.system.DexFile d = new dalvik.system.DexFile(apk);
        try {
            for (java.util.Enumeration<String> e = d.entries(); e.hasMoreElements(); ) {
                String n = e.nextElement();
                if (MANAGER.matcher(n).matches()) out.add(n);
            }
        } finally {
            d.close();
        }
        return out;
    }
}
