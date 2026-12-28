package com.sntoolbar;

import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What changes on NOTE's page, from the system log, for Settings > Clipboard (src/noteclip.ts). It has a log reader of its own that
 * gets only these lines, and that runs only while the switch there is on. Like HostLog's, the lines are unofficial.
 */
final class NoteChanges {
    private static final String TAG = "FloatingToolbar";

    interface Listener {
        /**
         * kind: "trail" (NOTE recorded a stroke of the pen or a tool; type: as HostLog.Trails has it), "delete" (the lasso's Delete
         * or Cut), "clear" (its Erase Page), "undo" (or redo), "change" (something was done that can be undone), "page" (another
         * page or note), "near" (an eraser or the lasso is about to be used), "select" (the lasso's selection box opened: type 1, or closed: 0).
         */
        void onChange(String kind, int type);
    }

    private static final Pattern TRAIL = Pattern.compile("push trail num.*penType is (\\d+)(?:, penWidth is (\\d+))?");
    private static final Pattern PAGE = Pattern.compile("\\bloadLayer: mCurrentPageNumber (-?\\d+)");
    private static final Pattern TOOL = Pattern.compile("\\bsend(?:EraserInfo\\s+\\d|RegionInfo\\b)");
    private static final Pattern END = Pattern.compile("BTN_TOOL_RUBBER\\s+DOWN");
    private static final Pattern BOX = Pattern.compile("AreaSelectionView.*(?:isClose (true|false)|setLassoDate: jniLassoInfo)");
    private static final String WORDS = "push trail num|NotePresenter: onDeleteTransition|EraserType.ClearAll begin|onUndoRedoClick set"
            + "|undoList [0-9]|loadLayer: mCurrentPageNumber|loadNoteData execution|sendEraserInfo|sendRegionInfo|BTN_TOOL_RUBBER"
            + "|getVisibility: [0-9]+ isClose|setLassoDate: jniLassoInfo";
    private static final long NEAR_MS = 300; // the same line comes more than once

    private final Listener listener;
    private volatile boolean running;
    private Process process;
    private String page = "";
    private long nearAt = 0;
    private boolean box = false;
    private String status = "off";

    NoteChanges(Listener listener) {
        this.listener = listener;
    }

    void start() {
        if (running) return;
        running = true;
        Thread t = new Thread(this::run, "note-changes");
        t.setDaemon(true);
        t.start();
    }

    void stop() {
        running = false;
        Process p = process;
        if (p != null) p.destroy();
        status = "off";
    }

    String status() {
        return status;
    }

    void handle(String line) {
        Matcher m;
        if (line.contains("push trail num")) {
            m = TRAIL.matcher(line);
            if (!m.find()) return;
            int type = Integer.parseInt(m.group(1)), width = m.group(2) == null ? 0 : Integer.parseInt(m.group(2));
            listener.onChange("trail", type == 16 && (width == 1900 || width == 2500) ? HostLog.Trails.SPOT : type);
        } else if (line.contains("NotePresenter: onDeleteTransition")) {
            listener.onChange("delete", 0);
        } else if (line.contains("EraserType.ClearAll begin")) {
            listener.onChange("clear", 0);
        } else if (line.contains("onUndoRedoClick set")) {
            listener.onChange("undo", 0);
        } else if (line.contains("RedoUndoStack") && line.contains("undoList ")) {
            listener.onChange("change", 0);
        } else if (line.contains("loadNoteData execution")) {
            page = "";
            listener.onChange("page", 0);
        } else if ((m = PAGE.matcher(line)).find()) {
            if (page.equals(m.group(1))) return;
            page = m.group(1);
            listener.onChange("page", 0);
        } else if ((m = BOX.matcher(line)).find()) {
            boolean open = !"true".equals(m.group(1));
            if (open == box) return; // NOTE writes it again and again
            box = open;
            listener.onChange("select", open ? 1 : 0);
        } else if (END.matcher(line).find() || !line.contains("reply") && TOOL.matcher(line).find()) {
            long now = System.currentTimeMillis();
            if (now - nearAt < NEAR_MS) return;
            nearAt = now;
            listener.onChange("near", 0);
        }
    }

    private void run() {
        String[][] commands = {
                {"logcat", "-T", "1", "-v", "brief", "-e", WORDS, "*:D"},
                {"logcat", "-T", "1", "-v", "brief", "*:D"},
        };
        for (String[] cmd : commands) {
            long started = System.currentTimeMillis();
            try {
                process = new ProcessBuilder(cmd).redirectErrorStream(true).start();
                if (!running) return; // stopped meanwhile
                status = "reading the system log";
                try (BufferedReader r = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                    String line;
                    while (running && (line = r.readLine()) != null) handle(line);
                }
            } catch (Exception e) {
                Log.w(TAG, "note changes: " + e);
            } finally {
                if (process != null) process.destroy();
            }
            if (!running) return;
            // A logcat that quit at once didn't like its options: try the next set.
            if (System.currentTimeMillis() - started > 3000) break;
        }
        status = "stopped";
    }
}
