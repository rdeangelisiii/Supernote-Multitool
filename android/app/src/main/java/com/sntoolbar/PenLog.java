package com.sntoolbar;

import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Capture: the stylus button, and either end of the pen coming near the screen or leaving it. Android
 * tells the plugin of the pen only while it touches the screen, so a button pressed while hovering never
 * reaches CaptureMonitor as an event. The system's own pen reader logs it:
 *   1798234333.598  1289  1646 I dev/input/pen event: EV_KEY   BTN_STYLUS             DOWN
 * BTN_DIGI is the tip near the screen, BTN_TOOL_RUBBER the eraser end. NOTE logs the same lines while it
 * is open; the system's reader started first, so the lowest process number is the one listened to.
 * Just after the pen came near, the same reader logs where ("3  0  1450": x, "3  1  21362": y). For PenGuard, with the no-ink
 * areas NOTE sends.
 */
final class PenLog {
    private static final String TAG = "FloatingToolbar";
    private static final Pattern LINE =
            Pattern.compile("^\\s*(\\d+)\\.(\\d{3})\\s+(\\d+)\\s+\\d+\\s+\\w\\s+dev/input/pen event\\s*:.*\\b(BTN_STYLUS|BTN_DIGI|BTN_TOOL_RUBBER)\\s+(DOWN|UP)");

    interface Listener {
        /** key: BTN_STYLUS, BTN_DIGI or BTN_TOOL_RUBBER. at: when (as System.currentTimeMillis). */
        void onPenKey(String key, boolean down, long at);
        /** Where the pen is, as the pen reader counts. axis 0: x, 1: y. */
        default void onPlace(int axis, int value) {}
        /** NOTE sent a no-ink area (left, top, width, height). index 0 begins a new list. */
        default void onNoteArea(int index, int l, int t, int w, int h, long at) {}
        /** NOTE recorded a line drawn where no such area was. */
        default void onDrawn() {}
        /** The log can't be read any more. */
        default void onStopped() {}
    }

    private static final Pattern PLACE = Pattern.compile("^\\s*[\\d.]+\\s+(\\d+)\\s+\\d+\\s+\\w\\s+dev/input/pen\\s*:\\s*3\\s+([01])\\s+(\\d+)");
    private static final Pattern WHEN = Pattern.compile("^\\s*(\\d+)\\.(\\d{3})\\s");
    private static final Pattern FULL = Pattern.compile("sendFullScreenDisableArea Rect\\((-?\\d+), (-?\\d+) - (-?\\d+), (-?\\d+)\\)");
    private static final Pattern AREA = Pattern.compile("rectList\\.get\\((\\d+)\\) : \\((-?\\d+),(-?\\d+),(-?\\d+),(-?\\d+)\\)");

    private final Listener listener;
    private volatile boolean running;
    private Process process;
    private int reader = Integer.MAX_VALUE;
    private int presses = 0;
    private String status = "off";

    PenLog(Listener listener) {
        this.listener = listener;
    }

    void start() {
        if (running) return;
        running = true;
        Thread t = new Thread(this::run, "capture-penlog");
        t.setDaemon(true);
        t.start();
    }

    void stop() {
        running = false;
        if (process != null) process.destroy();
        status = "off";
    }

    /** To look into problems. */
    String status() {
        return status + ", " + presses + " presses seen";
    }

    private void run() {
        // The tag has spaces, which logcat's own filters can't take: it looks for the words instead.
        String[][] commands = {
                {"logcat", "-T", "1", "-v", "epoch", "-e",
                        "BTN_(STYLUS|DIGI|TOOL_RUBBER)|^3 +[01] +[0-9]|sendFullScreenDisableArea Rect|rectList.get.[0-9]+. : |push trail num", "*:I"},
                {"logcat", "-T", "1", "-v", "epoch", "*:I"},
        };
        for (String[] cmd : commands) {
            long started = System.currentTimeMillis();
            try {
                process = new ProcessBuilder(cmd).redirectErrorStream(true).start();
                status = "reading the system log";
                try (BufferedReader r = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                    String line;
                    while (running && (line = r.readLine()) != null) handle(line);
                }
            } catch (Exception e) {
                Log.w(TAG, "pen log: " + e);
                status = "could not read the system log (" + e.getMessage() + ")";
            } finally {
                if (process != null) process.destroy();
            }
            if (!running) return;
            // A logcat that quit at once didn't like its options: try the next set.
            if (System.currentTimeMillis() - started > 3000) break;
        }
        status = "stopped";
        listener.onStopped();
    }

    void handle(String line) {
        Matcher m;
        if (!line.contains("BTN_")) {
            if ((m = PLACE.matcher(line)).find()) {
                if (Integer.parseInt(m.group(1)) == reader) listener.onPlace(Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)));
            } else if ((m = AREA.matcher(line)).find() && !line.contains("Digest")) {
                listener.onNoteArea(num(m, 1), num(m, 2), num(m, 3), num(m, 4), num(m, 5), when(line));
            } else if ((m = FULL.matcher(line)).find() && !line.contains("Digest")) {
                listener.onNoteArea(0, num(m, 1), num(m, 2), num(m, 3) - num(m, 1), num(m, 4) - num(m, 2), when(line));
            } else if (line.contains("push trail num") && line.contains("size 0,")) listener.onDrawn();
            return;
        }
        m = LINE.matcher(line);
        if (!m.find()) return;
        int pid = Integer.parseInt(m.group(3));
        if (pid > reader) return; // NOTE telling the same
        reader = pid;
        boolean down = "DOWN".equals(m.group(5));
        if (down && "BTN_STYLUS".equals(m.group(4))) presses++;
        listener.onPenKey(m.group(4), down, Long.parseLong(m.group(1)) * 1000 + Long.parseLong(m.group(2)));
    }

    private static int num(Matcher m, int group) {
        return Integer.parseInt(m.group(group));
    }

    private static long when(String line) {
        Matcher m = WHEN.matcher(line);
        return m.find() ? Long.parseLong(m.group(1)) * 1000 + Long.parseLong(m.group(2)) : System.currentTimeMillis();
    }
}
