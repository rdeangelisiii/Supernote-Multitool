package com.sntoolbar;

import android.content.Context;
import android.util.Log;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

/**
 * The Eraser tab. NOTE tells the pen service what the pen's eraser end is (sendElectronicEraserInfo), but
 * unlike the message for the pen (HostPen), nobody has written down what that message looks like. So it's worked out
 * from NOTE's own app on this tablet: the method that sends it is gone through on paper (DexRun), once for Spot and once
 * for Stroke. What the service does with it is known from its log: strokes made with the eraser end come out as type 16,
 * width 2500 (Spot) or type 9, width 3400 (Stroke). The message only counts when it says just that. For Region (type 3,
 * width 400, as the toolbar's) NOTE has a second method, with the same command.
 */
final class EraserCommand {
    private static final String TAG = "FloatingToolbar";
    private static final String TOKEN = "android.demo.IMyService";
    /** Type and width of the eraser end's strokes, as Spot, Stroke and Region; and the color that goes with them. */
    private static final int[][] KNOWN = {{16, 2500}, {9, 3400}, {3, 400}};
    private static final int COLOR = 255;
    private static final int SIZE = 3; // what NOTE always gives with the eraser end's type (its log)
    private static final int LINES = 700; // of NOTE's instructions, at most, that are kept

    /** What was found, in words, for Settings. */
    volatile String words = "not looked up yet";
    /** The messages for Spot, Stroke and Region (that one may be null), or null. */
    volatile DexRun.Message[] found;
    /** The instructions that were read, when it wasn't found: to look into problems. */
    volatile String lines = "";

    boolean usable() { return found != null; }

    void look(Context ctx, String pkg) {
        found = null;
        try {
            words = lookIn(DexRun.of(ctx, pkg));
        } catch (Throwable t) {
            Log.w(TAG, "eraser command: " + t);
            words = "couldn't read NOTE's app (" + t + ")";
        }
    }

    /** Sets found and lines; answers what was found, in words. */
    String lookIn(DexRun run) {
        String last = "NOTE's app doesn't have the command by that name";
        for (DexRun.Dex dex : run.files) {
            // The names may have been shortened when the app was built. What a method writes to the log stays: its own name.
            Set<Integer> penText = dex.stringsWith("sendPenInfo"), endText = dex.stringsWith("sendElectronicEraserInfo");
            if (endText.isEmpty()) continue;
            for (int c = 0; c < dex.classes; c++) {
                List<DexRun.Method> pens = new ArrayList<>(), ends = new ArrayList<>();
                for (DexRun.Method m : dex.methodsOf(c)) {
                    if (m.code == 0) continue;
                    if (m.name.equals("sendPenInfo") || dex.says(m, penText)) pens.add(m);
                    if (m.name.equals("sendElectronicEraserInfo") || dex.says(m, endText)) ends.add(m);
                }
                if (ends.isEmpty()) continue;
                last = read(run, pens, ends);
                if (found != null) return last;
            }
        }
        return last;
    }

    private String read(DexRun run, List<DexRun.Method> pens, List<DexRun.Method> ends) {
        StringBuilder said = new StringBuilder();
        Set<DexRun.Method> used = new java.util.LinkedHashSet<>(ends);
        used.addAll(pens);
        // Only to look into problems. From NOTE's log, "sendPenInfo: type 10 width 2 color 0" is known to be code 2, type 10, width 400.
        for (DexRun.Method m : pens) {
            DexRun.Result r = run.run(m, args(m, 10, 2, 0));
            used.addAll(r.used);
            said.append(said.length() > 0 ? "; " : "").append("pen ").append(m.params).append(": ").append(r);
        }
        if (pens.isEmpty()) said.append("pen: not there");
        DexRun.Message[] got = null;
        for (DexRun.Method m : ends) {
            for (int turned = 0; turned < 2 && got == null; turned++) {
                DexRun.Result[] r = new DexRun.Result[2];
                for (int type = 0; type < 2; type++) {
                    r[type] = run.run(m, turned == 0 ? args(m, type, SIZE) : args(m, SIZE, type));
                    used.addAll(r[type].used);
                }
                if (turned == 0) said.append("; eraser end ").append(m.params).append(": Spot ").append(r[0]).append(", Stroke ").append(r[1]);
                DexRun.Message spot = known(r[0], 0), stroke = known(r[1], 1);
                if (spot != null && stroke != null && spot.code == stroke.code) got = new DexRun.Message[]{spot, stroke, null};
            }
        }
        if (got != null) {
            for (DexRun.Method m : ends) {
                DexRun.Message region = known(run.run(m, args(m)), 2);
                if (region != null && region.code == got[0].code) got[2] = region;
            }
            said.append(got[2] != null ? "; Region: found" : "; Region: not found");
            found = got;
            lines = "";
        } else {
            said.append("; not used: it doesn't come to what the pen service is known to get");
            StringBuilder out = new StringBuilder();
            for (DexRun.Method m : used) {
                int left = LINES - out.toString().split("\n").length;
                if (left < 5) break;
                DexRun.write(m, out, left);
            }
            lines = out.toString();
        }
        return said.toString();
    }

    /**
     * The message for this type (0 Spot, 1 Stroke, 2 Region), or null when what is sent isn't it. On every way it must be the same
     * command; the width may hang on something unknown, as long as it can be the known one.
     */
    private static DexRun.Message known(DexRun.Result r, int type) {
        if (r.twice || r.sent.isEmpty()) return null;
        int code = -1;
        boolean width = false;
        for (DexRun.Message m : r.sent.values()) {
            if (!TOKEN.equals(m.token) || m.parts.size() != 4 || code != -1 && m.code != code) return null;
            code = m.code;
            Object w = m.parts.get(2);
            if (!HostPen.NOTE_APP.equals(m.parts.get(0)) || !m.parts.get(1).equals(KNOWN[type][0]) || !m.parts.get(3).equals(COLOR)) return null;
            if (!(w instanceof Integer) || w.equals(KNOWN[type][1])) width = true;
        }
        if (!width || code < 1 || code > 200 || code == HostPen.CODE_DISABLE_AREAS || code == HostPen.CODE_PEN_INFO) return null;
        DexRun.Message out = new DexRun.Message();
        out.token = TOKEN;
        out.code = code;
        out.parts = Arrays.<Object>asList(HostPen.NOTE_APP, KNOWN[type][0], KNOWN[type][1], COLOR);
        return out;
    }

    /** These numbers for a method's whole-number arguments, in order; whatever else it takes isn't known. */
    private static List<Object> args(DexRun.Method m, int... numbers) {
        List<Object> out = new ArrayList<>();
        int no = 0;
        for (String p : m.params) out.add(p.equals("I") && no < numbers.length ? (Object) numbers[no++] : new DexRun.Unknown(p));
        return out;
    }
}
