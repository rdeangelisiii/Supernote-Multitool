package com.sntoolbar;

import android.graphics.Rect;

import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Follows NOTE's tool changes by reading the system log, where NOTE's handwriting client logs every
 * tool it sends: "sendPenInfo type T width W color C", "sendEraserInfo N", "sendRegionInfo".
 * Line formats come from community research (Notipal); like the pen service they are unofficial and
 * a firmware update may change them. PluginHost runs as a system app, so it may read the log.
 */
final class HostLog {
    private static final String TAG = "FloatingToolbar";

    interface Listener {
        /**
         * kind: "pen" (type, size, color set), "eraser" (type set) or "lasso"; "penEnd" (what the pen's eraser
         * end is; type: 0 spot, 1 stroke); "penEraser" (type: the pen service's; size 1: made with the
         * pen's eraser end, 2: with its button held).
         */
        void onTool(String kind, Integer type, Integer size, Integer color, String line);
    }

    private static final Pattern PEN = Pattern.compile("sendPenInfo:?\\s+type\\s+(-?\\d+)\\s+width\\s+(-?\\d+)\\s+color\\s+(-?\\d+)");
    /** The Document app's own way to say it, with the pen service's width and not a step of the list. */
    private static final Pattern DOC_PEN = Pattern.compile("sendPenInfo:?\\s+type:?\\s+(-?\\d+)\\s+width:\\s*(-?\\d+)\\s+color:\\s*(-?\\d+)");
    private static final Pattern DOC_TOOL = Pattern.compile("\\bsend(?:Pen|Eraser|RecognitionEraser|Region)Info\\b");
    /** Where its tool bar is while it floats. See DocBar. */
    private static final Pattern DOC_BAR = Pattern.compile("floatingBar rect\\D*(\\d+)[.\\d]*,(\\d+)[.\\d]*,(\\d+)[.\\d]*,(\\d+)");
    private static final Pattern DOC_OPEN = Pattern.compile("\\bsendWritable\\b.*\\btrue\\b");
    /** It calls these for a tool that was tapped, but also when it only says its own tool again: then AGAIN comes just before. */
    private static final Pattern DOC_PICK = Pattern.compile("\\b(?:penClick type|onEraserClick|onRegionClick|eraserSelect|sidebarRegionClick|sidebarEraserClick)\\b");
    private static final String DOC_AGAIN = "showPenOrEraserSelect";
    private long docPickedAt = 0, docAgainAt = 0; // 0: not since its last tool line
    /** The tool being told of was picked in the Document app's own tool bar. Only for the listener, while it's being told. */
    static volatile boolean docPicked = false;
    private static final Pattern ERASER = Pattern.compile("sendEraserInfo:?\\s+(?:type:\\s*)?(-?\\d+)");
    private static final Pattern RECOG_ERASER = Pattern.compile("sendRecognitionEraserInfo:\\s*(-?\\d+)");
    private static final Pattern LASSO = Pattern.compile("\\bsendRegionInfo\\b");
    /** NOTE's two-finger hold (its temporary eraser) starting (true) and ending (false). */
    private static final Pattern GESTURE = Pattern.compile("eventCallBack\\s+(true|false)");

    /** A finished pen stroke, with the tool it was made with (3, 9 and 16: Region, Stroke and Spot Eraser). */
    private static final Pattern TRAIL = Pattern.compile("push trail num.*penType is (\\d+)(?:, penWidth is (\\d+))?");
    /** What the pen's eraser end is (0 spot, 1 stroke): NOTE sends it when a note opens. Not tied to its toolbar's eraser. */
    private static final Pattern PEN_END = Pattern.compile("sendElectronicEraserInfo\\s+([01])\\b");
    private static final Pattern BUTTON = Pattern.compile("isLamyButtonDoubleClick (true|false)");
    /** The stylus button's last press was a double one (NOTE's lasso). */
    static volatile boolean buttonDouble = false;

    private static final String[] FOLLOW = {"logcat", "-T", "1", "-v", "brief", "-s", "HandWriteClient:D", "drawAPP:I", "NotePresenter:I",
            "Document:D", "DocumentActivity:D", "HandWritePresenter:V", "SideBarView:I", "ToolBarView:I"};
    private static final String[] RECENT = {"logcat", "-d", "-t", "400", "-v", "brief", "-s", "HandWriteClient:D"};

    /** Told of every stroke NOTE records on the page: its pen type (3 region, 9 stroke eraser, 4 lasso, others pens). */
    interface Trails {
        /** The Spot Eraser: the log gives it the Ink pen's type, but a width Ink doesn't have. */
        int SPOT = 116;
        void onTrail(int type);
    }
    static volatile Trails trails;
    /** The same, for CaptureMonitor (a shortcut's Quick use). */
    static volatile Trails trailsToo;
    /** Told when NOTE has drawn its own page again: all that was on it before asOf (System.currentTimeMillis) shows wait ms from now. */
    interface Redraws {
        void onRedraw(long asOf, long wait);
    }
    static volatile Redraws redraws;
    /** "loadLayer execution time: 207 ms": done. "updateDelayed begin loadLayer": it begins (in case the other line is missed). */
    private static final Pattern DRAWN = Pattern.compile(": (?:loadLayer execution time: (\\d+)|updateDelayed begin loadLayer)");

    /** Told of each no-ink area NOTE sends itself. index 0 begins a new list; NOTE's "forget them" is one huge rectangle. */
    interface NoteAreas {
        void onArea(int index, int left, int top, int width, int height);
    }
    static volatile NoteAreas noteAreas;
    private static final Pattern AREA = Pattern.compile("rectList\\.get\\((\\d+)\\) : \\((-?\\d+),(-?\\d+),(-?\\d+),(-?\\d+)\\)");

    /** Where NOTE's own tool bar was last: left, top, width, height. null: not seen yet. */
    static volatile int[] bar;
    /** The line told of last was the Document app's. Only for the listener, while it's being told. */
    static volatile boolean doc = false;
    /** Told when the Document app opened its page to the pen, which takes our no-ink areas away. */
    static volatile Runnable docAreas;

    /** NOTE's log has told of a stroke, so it tells of every one. */
    static volatile boolean trailsSeen = false;

    /** How many pen strokes (ink, not erasers or the lasso) it has told of. Only the log reader's thread counts. */
    static volatile int inks = 0;

    private final Listener listener;
    private volatile boolean running;
    private Thread thread;
    private Process process;

    HostLog(Listener listener) {
        this.listener = listener;
    }

    /** Parse one log line; true if it was a tool line. */
    private boolean handle(String line) {
        if (line != null && !line.contains("HandWriteClient")) {
            if (line.startsWith("Document", 2) || line.startsWith("HandWritePresenter", 2) || line.startsWith("SideBarView", 2)
                    || line.startsWith("ToolBarView", 2)) document(line);
            else erasers(line);
            return false;
        }
        doc = line != null && HostApps.fromDoc(line);
        if (doc && !HostApps.docs) return false;
        if (doc && DOC_OPEN.matcher(line).find()) {
            Runnable to = docAreas;
            if (to != null) to.run();
            return false;
        }
        if (line == null || !line.contains("HandWriteClient") || line.contains("DigestHandWriteClient") || line.contains("reply")) {
            return false;
        }
        if (line.contains("rectList.get(")) {
            NoteAreas to = noteAreas;
            Matcher at = AREA.matcher(line);
            if (!at.find()) return false;
            int w = toInt(at.group(4)), h = toInt(at.group(5));
            // Its tool bar, when it shows, is the first: a long strip along an edge.
            if (toInt(at.group(1)) == 0 && Math.min(w, h) > 0 && Math.min(w, h) <= 250 && Math.max(w, h) >= 1000) {
                if (!doc) bar = new int[]{toInt(at.group(2)), toInt(at.group(3)), w, h};
            }
            if (to != null) to.onArea(toInt(at.group(1)), toInt(at.group(2)), toInt(at.group(3)), w, h);
            return false;
        }
        Matcher m = PEN_END.matcher(line);
        if (m.find()) {
            if (doc) return false; // Settings > Eraser and MagWrite go by NOTE's
            listener.onTool("penEnd", toInt(m.group(1)), null, null, line);
            return false;
        }
        m = (doc ? DOC_PEN : PEN).matcher(line);
        docPicked = false;
        if (doc && DOC_TOOL.matcher(line).find()) {
            docPicked = System.currentTimeMillis() - docPickedAt < 1000;
            docPickedAt = docAgainAt = 0;
            HostApps.docTool(line, docPicked);
        }
        if (m.find()) {
            listener.onTool("pen", toInt(m.group(1)), toInt(m.group(2)), toInt(m.group(3)), line);
            return true;
        }
        m = ERASER.matcher(line);
        if (m.find()) {
            Integer kind = toInt(m.group(1));
            if (doc && kind != null) kind = kind == 0 ? kind : kind == 1 ? (Integer) 2 : null; // it numbers them its own way: 1 is Region
            listener.onTool("eraser", kind, null, null, line);
            return true;
        }
        m = RECOG_ERASER.matcher(line);
        if (m.find()) {
            listener.onTool("eraser", null, null, null, line);
            return true;
        }
        m = GESTURE.matcher(line);
        if (m.find()) {
            listener.onTool("gesture", "true".equals(m.group(1)) ? 1 : 0, null, null, line);
            return true;
        }
        if (LASSO.matcher(line).find()) {
            listener.onTool("lasso", null, null, null, line);
            return true;
        }
        return false;
    }

    /** The Document app's own lines. */
    private void document(String line) {
        if (!HostApps.docs || !HostApps.fromDoc(line)) return;
        if (HostApps.textTool(line)) {
            doc = true;
            listener.onTool("docText", HostApps.docText ? 1 : 0, null, null, line);
        } else if (line.contains("getDisableRect: floatingBar")) {
            Matcher m = DOC_BAR.matcher(line);
            if (m.find()) floatsAt(new Rect(toInt(m.group(1)), toInt(m.group(2)), toInt(m.group(1)) + toInt(m.group(3)), toInt(m.group(2)) + toInt(m.group(4))));
        } else if (line.contains("floating state 0") || line.contains("setToolBarOrientation")) {
            floatsAt(null);
        } else if (line.contains(DOC_AGAIN)) {
            docAgainAt = System.currentTimeMillis();
            docPickedAt = 0;
        } else if (DOC_PICK.matcher(line).find()) {
            long now = System.currentTimeMillis();
            if (now - docAgainAt > 1000) docPickedAt = now;
        } else if (line.contains("DisableWriteArea")) {
            Runnable to = docAreas;
            if (to != null) to.run();
        }
    }

    private static void floatsAt(Rect now) {
        if (java.util.Objects.equals(now, DocBar.floating)) return;
        DocBar.floating = now;
        Runnable to = docAreas;
        if (to != null) to.run();
    }

    private void erasers(String line) {
        Matcher m;
        doc = false;
        if (line.contains("loadLayer")) {
            Redraws to = redraws;
            if (to == null) return;
            m = DRAWN.matcher(line);
            if (!m.find()) return;
            Integer took = toInt(m.group(1));
            // A line is NOTE's own up to 0.2 s after the pen lifts.
            to.onRedraw(System.currentTimeMillis() - 200 - (took == null ? 0 : took), took == null ? 1500 : 300);
        } else if (line.contains("isLamyButtonDoubleClick")) {
            m = BUTTON.matcher(line);
            if (m.find()) buttonDouble = "true".equals(m.group(1));
        } else if (line.contains("push trail num")) {
            m = TRAIL.matcher(line);
            int with = CaptureMonitor.strokeWith;
            Integer type = m.find() ? toInt(m.group(1)) : null;
            if (type == null) return;
            // The drawing is done by one part of the system for both apps: whose stroke it is, is told by the one in front.
            boolean inDoc = HostApps.docLast;
            if (inDoc) HostApps.docStroke();
            if (with != 0 && !inDoc) listener.onTool("penEraser", type, with, null, line);
            trailsSeen = true;
            Trails too = trailsToo;
            if (too != null) too.onTrail(type);
            Trails t = trails;
            Integer width = toInt(m.group(2));
            boolean spot = type == 16 && width != null && (width == 1900 || width == 2500);
            if (!spot && (type == 10 || type == 11 || type == 15 || type == 16)) inks++;
            if (t != null) t.onTrail(spot ? Trails.SPOT : type);
        }
    }

    private static Integer toInt(String s) {
        try {
            return Integer.parseInt(s);
        } catch (Exception e) {
            return null;
        }
    }

    void start() {
        if (running) return;
        running = true;
        thread = new Thread(this::run, "toolbar-hostlog");
        thread.setDaemon(true);
        thread.start();
    }

    void stop() {
        running = false;
        Process p = process;
        if (p != null) p.destroy();
    }

    private void run() {
        // The most recent tool line already in the log tells the tool in use right now.
        replayLatest();
        int failures = 0;
        while (running && failures < 5) {
            try {
                process = new ProcessBuilder(FOLLOW).redirectErrorStream(true).start();
                try (BufferedReader r = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                    String line;
                    while (running && (line = r.readLine()) != null) handle(line);
                }
            } catch (Exception e) {
                Log.w(TAG, "log reader: " + e);
            } finally {
                if (process != null) process.destroy();
                process = null;
            }
            if (!running) return;
            failures++;
            try {
                Thread.sleep(1000L * failures);
            } catch (InterruptedException e) {
                return;
            }
        }
        Log.w(TAG, "log reader stopped");
    }

    private void replayLatest() {
        Process p = null;
        String last = null, end = null;
        try {
            p = new ProcessBuilder(RECENT).redirectErrorStream(true).start();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = r.readLine()) != null) {
                    if (HostApps.fromDoc(line)) continue; // the plugin starts with NOTE's
                    if (PEN_END.matcher(line).find()) end = line;
                    if (line.contains("rectList.get(0)")) handle(line); // where its tool bar is
                    if (line.contains("sendPenInfo") || line.contains("sendEraserInfo")
                            || line.contains("sendRecognitionEraserInfo") || line.contains("sendRegionInfo")) {
                        last = line;
                    }
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "log replay: " + e);
        } finally {
            if (p != null) p.destroy();
        }
        if (end != null) handle(end);
        if (last != null) handle(last);
    }
}
