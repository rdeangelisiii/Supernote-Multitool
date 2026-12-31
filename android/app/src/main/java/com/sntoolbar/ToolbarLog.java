package com.sntoolbar;

import android.content.Context;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.WindowManager;

import androidx.annotation.NonNull;

import com.facebook.react.bridge.Promise;
import com.facebook.react.bridge.ReactApplicationContext;
import com.facebook.react.bridge.ReactContextBaseJavaModule;
import com.facebook.react.bridge.ReactMethod;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The log file someone can send when the plugin doesn't work for them: Settings > Help > Create debug log file, or by itself (PROBLEM) when
 * the plugin doesn't start. It's only ever saved on the tablet, in EXPORT.
 * Kept apart from the rest, and to what every Android since 8.1 has, so it still works when the rest can't be loaded.
 * Nothing in it may tell what's in someone's notes or what their files are called: see clean().
 */
public class ToolbarLog extends ReactContextBaseJavaModule {
    static final String PROBLEM = "Multitool-problem.txt";
    private static final String ID = "ftbar7k2q9xw4m1c";
    private static final long START_MS = 60000; // the plugin's scripts should be going long before
    private static final int MAX_LINES = 500, MAX_LENGTH = 400;

    private static final List<String> steps = new ArrayList<>();
    private static volatile boolean ready = false, told = false; // the plugin started; its scripts said what's wrong
    private static File early; // written because the start took too long

    private final ReactApplicationContext app;

    ToolbarLog(ReactApplicationContext c) {
        super(c);
        app = c;
        ready = told = false;
        synchronized (steps) {
            steps.clear();
        }
        step("Android side loading");
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            if (ready || told) return;
            step("not started after " + START_MS / 1000 + " seconds");
            new Thread(() -> {
                File f = write(app, PROBLEM, "Multitool didn't finish starting.");
                if (ready && f != null) f.delete(); // it did after all, just now
                else early = f;
            }).start();
        }, START_MS);
    }

    @NonNull
    @Override
    public String getName() {
        return "ToolbarLog";
    }

    static void step(String what) {
        synchronized (steps) {
            if (steps.size() < 80) steps.add(new SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(new Date()) + "  " + what);
        }
    }

    static void failed(String where, Throwable e) {
        StringWriter w = new StringWriter();
        e.printStackTrace(new PrintWriter(w));
        step("FAILED: " + where + "\n" + w);
    }

    // ------------------------------------------------------------------ for the scripts

    @ReactMethod
    public void note(String what) {
        step(what);
    }

    /** The scripts are going and look after it themselves (they can ask whether the plugin may save files). */
    @ReactMethod
    public void trouble(String what) {
        told = true;
        step("FAILED: " + what);
    }

    @ReactMethod
    public void ready() {
        if (!ready) step("started");
        ready = true;
        File f = early;
        early = null;
        if (f != null) f.delete();
    }

    /** extra: what the scripts know. problem: the start failed. Resolves "EXPORT/<name>", or "error: ...". */
    @ReactMethod
    public void save(String extra, boolean problem, Promise p) {
        new Thread(() -> {
            String name = problem ? PROBLEM : "Multitool-log-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date()) + ".txt";
            File f = write(app, name, extra);
            p.resolve(f == null ? "error: " + why : f.getParentFile().getName() + "/" + f.getName());
        }).start();
    }

    // ------------------------------------------------------------------ the file

    private static volatile String why = "";

    private static synchronized File write(Context c, String name, String extra) {
        String text;
        try {
            text = text(c, extra);
        } catch (Throwable e) {
            text = "The log couldn't be put together: " + e;
        }
        for (String dir : new String[]{"EXPORT", "Document"}) {
            File f = new File(new File(Environment.getExternalStorageDirectory(), dir), name);
            try (Writer w = new OutputStreamWriter(new FileOutputStream(f), StandardCharsets.UTF_8)) {
                w.write(text);
                return f;
            } catch (Throwable e) { // also when the plugin may not save files
                why = String.valueOf(e.getMessage());
            }
        }
        return null;
    }

    static String text(Context c, String extra) {
        StringBuilder b = new StringBuilder("Multitool debug log, " + new Date() + "\n");
        b.append("Writing, file names, passwords and the names of other apps are left out, as far as that can be told. Please read it before you share it.\n\n===== Tablet =====\n");
        b.append("Plugin: ").append(pluginVersion(c)).append('\n');
        b.append("Model: ").append(Build.MODEL).append(", ").append(Build.DEVICE).append(", ").append(Build.BOARD).append('\n');
        b.append("System: ").append(Build.DISPLAY).append(" (").append(Build.VERSION.INCREMENTAL).append(")\n");
        b.append("Android: ").append(Build.VERSION.RELEASE).append(" (").append(Build.VERSION.SDK_INT).append(")\n");
        try {
            DisplayMetrics m = new DisplayMetrics();
            ((WindowManager) c.getSystemService(Context.WINDOW_SERVICE)).getDefaultDisplay().getRealMetrics(m);
            b.append("Screen: ").append(m.widthPixels).append(" x ").append(m.heightPixels).append(", density ").append(m.density).append('\n');
        } catch (Throwable e) {
            b.append("Screen: ").append(e).append('\n');
        }
        for (String app : new String[]{"com.ratta.supernote.note", "com.ratta.supernote.pluginhost"}) {
            try {
                String v = c.getPackageManager().getPackageInfo(app, 0).versionName;
                b.append(app).append(": ").append(v).append('\n');
            } catch (Throwable e) {
                b.append(app).append(": not found\n");
            }
        }
        b.append("\n===== Start =====\n");
        synchronized (steps) {
            for (String s : steps) b.append(clean(s)).append('\n');
        }
        if (extra != null && !extra.isEmpty()) b.append('\n').append(clean(extra)).append('\n');
        b.append("\n===== System log, only the plugin's own lines and errors =====\n");
        for (String s : systemLog()) b.append(s).append('\n');
        return b.toString();
    }

    private static String pluginVersion(Context c) {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                new FileInputStream(new File(c.getFilesDir(), "plugins/" + ID + "/PluginConfig.json")), StandardCharsets.UTF_8))) {
            StringBuilder b = new StringBuilder();
            for (String l; (l = r.readLine()) != null; ) b.append(l);
            org.json.JSONObject o = new org.json.JSONObject(b.toString());
            return o.optString("name") + " " + o.optString("versionName") + " (" + o.optString("versionCode") + ")";
        } catch (Throwable e) {
            return "version not found";
        }
    }

    private static List<String> systemLog() {
        ArrayDeque<String> out = new ArrayDeque<>();
        Process p = null;
        try {
            p = new ProcessBuilder("logcat", "-d", "-v", "time", "-t", "8000").redirectErrorStream(true).start();
            int pid = android.os.Process.myPid();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                for (String l; (l = r.readLine()) != null; ) {
                    if (!wanted(l, pid)) continue;
                    out.add(clean(l));
                    if (out.size() > MAX_LINES) out.remove();
                }
            }
        } catch (Throwable e) {
            out.add("couldn't be read: " + e);
        } finally {
            if (p != null) p.destroy();
        }
        return new ArrayList<>(out);
    }

    // "12-31 10:20:30.123 W/FloatingToolbar( 1234): the text"
    private static final Pattern LINE = Pattern.compile("^\\S+ \\S+ ([VDIWEF])/(.*?)\\s*\\(\\s*(\\d+)\\): .*");

    /** The plugin's own lines, errors of React Native and crashes in its process, and the tools NOTE and the Document app tell the pen service. */
    private static final Pattern DOC_TOOL = Pattern.compile("\\bsend(?:Pen|Eraser|Region)Info\\b");

    static boolean wanted(String line, int pid) {
        Matcher m = LINE.matcher(line);
        if (!m.matches()) return false;
        String level = m.group(1), tag = m.group(2);
        if (tag.equals("HandWriteClient")) return line.contains("Info");
        if (tag.equals("Document")) return DOC_TOOL.matcher(line).find();
        if (!m.group(3).equals(String.valueOf(pid))) return false;
        if (tag.equals("FloatingToolbar")) return true;
        if (tag.equals("ReactNativeJS") && line.contains("[toolbar]")) return true;
        return "WEF".contains(level) && tag.matches("ReactNative.*|AndroidRuntime|System\\.err|unknown:.*|linker");
    }

    private static final Pattern NAMES_A_FILE = Pattern.compile("(?i)/(storage|sdcard|mnt)\\b|file://|content://|(?<!supernote)\\.(note|mark|pdf|epub|docx?|txt|cbz|fb2|xps|spd|png|jpe?g|webp|bmp|gif|heic|heif)\\b");

    // ToolbarModule notes what's in front: only Supernote's own apps are told
    private static final Pattern OTHER_APP = Pattern.compile("(front: )(?!com\\.(ratta|supernote)\\.)\\S+");

    /** Without anything that could be the name of someone's file, and no endless lines. */
    static String clean(String text) {
        StringBuilder b = new StringBuilder();
        for (String l : text.split("\n", -1)) {
            l = OTHER_APP.matcher(l).replaceAll("$1another app");
            Matcher m = NAMES_A_FILE.matcher(l);
            if (m.find()) {
                Matcher h = LINE.matcher(l);
                int colon = l.indexOf(": "), from = h.matches() ? l.indexOf("): ") + 3 : colon < 0 ? 0 : colon + 2;
                l = l.substring(0, Math.min(from, m.start())) + "(left out: it names a file)";
            }
            if (l.length() > MAX_LENGTH) l = l.substring(0, MAX_LENGTH) + "…";
            if (b.length() > 0) b.append('\n');
            b.append(l);
        }
        return b.toString();
    }
}
