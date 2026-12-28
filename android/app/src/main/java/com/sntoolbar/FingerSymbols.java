package com.sntoolbar;

import android.os.Handler;
import android.view.MotionEvent;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Settings > Shortcuts > Fingers > Symbols: a symbol drawn with three fingers. It follows the fingers' center, from when the last of them is down to when the first one
 * lifts: that's one line. More lines can follow within the pause; then the symbol is read. Used by
 * CaptureMonitor on the note, and in Settings by the box to draw a new one in and the Try it box.
 */
final class FingerSymbols {
    interface Host {
        /** strokes: [x, y, x, y, ...] each, in hundredths of a millimeter. began: when the last line's touch began. */
        void read(List<int[]> strokes, long began);
        default void redraw() {}
    }

    static final int THREE = 3;
    // From Settings (JS): how many fingers draw on the note (0: symbols are off, or none are saved), the pause
    // (ms; 0: no saved symbol has a second line), and the pause while drawing a new one.
    static volatile int fingers = 0, pauseMs = 0, drawMs = 700;

    private static final float LEAST_MM = 10; // smaller is a tap, or fingers settling
    private static final long LONGEST_MS = 6000; // one line

    private final Handler work;
    private final float pxPerMm;
    private final Host host;
    final List<float[]> lines = new ArrayList<>();
    float[] now; // the line being drawn, `count` numbers of it
    int count;
    private float x0, y0, x1, y1;
    boolean drawing = false; // the box for a new symbol: it can always have another line
    private boolean over; // more fingers than asked for, or one has lifted: nothing more in this touch
    private long startedAt, lastBegan;
    private final Runnable finish = this::finish;

    FingerSymbols(Handler work, float pxPerMm, Host host) {
        this.work = work;
        this.pxPerMm = pxPerMm;
        this.host = host;
    }

    /** n: how many fingers draw. Returns whether a line was just finished. */
    boolean touch(MotionEvent ev, int n) {
        int a = ev.getActionMasked(), on = ev.getPointerCount();
        boolean made = false;
        if (a == MotionEvent.ACTION_DOWN) {
            work.removeCallbacks(finish); // the next line, maybe
            over = false;
            now = null;
        }
        if (a == MotionEvent.ACTION_DOWN || a == MotionEvent.ACTION_POINTER_DOWN) {
            if (on > n) {
                over = true;
                now = null;
            } else if (on == n && !over) {
                now = new float[64];
                count = 0;
                startedAt = ev.getEventTime();
                x0 = y0 = Float.MAX_VALUE;
                x1 = y1 = -Float.MAX_VALUE;
                add(ev, -1);
            }
        } else if (a == MotionEvent.ACTION_MOVE && now != null && on == n) {
            for (int h = 0; h < ev.getHistorySize(); h++) add(ev, h);
            add(ev, -1);
        } else if (a == MotionEvent.ACTION_POINTER_UP || a == MotionEvent.ACTION_UP) {
            if (now != null && big() && ev.getEventTime() - startedAt < LONGEST_MS) {
                lines.add(Arrays.copyOf(now, count));
                lastBegan = ev.getDownTime();
                made = true;
            }
            now = null;
            over = true;
        } else if (a == MotionEvent.ACTION_CANCEL) {
            clear();
        }
        if (a == MotionEvent.ACTION_UP && !lines.isEmpty()) {
            work.removeCallbacks(finish);
            work.postDelayed(finish, Math.max(50, drawing ? drawMs : pauseMs));
        }
        host.redraw();
        return made;
    }

    /** Far enough to be a line of a symbol. */
    boolean big() {
        return now != null && Math.max(x1 - x0, y1 - y0) >= LEAST_MM * pxPerMm;
    }

    /** The touch turned out to be something else (a pinch): not a line. */
    void drop() {
        now = null;
        over = true;
    }

    void clear() {
        work.removeCallbacks(finish);
        lines.clear();
        now = null;
        over = true;
        host.redraw();
    }

    private void add(MotionEvent ev, int h) {
        int n = ev.getPointerCount();
        float x = 0, y = 0;
        for (int i = 0; i < n; i++) {
            x += h < 0 ? ev.getX(i) : ev.getHistoricalX(i, h);
            y += h < 0 ? ev.getY(i) : ev.getHistoricalY(i, h);
        }
        x /= n;
        y /= n;
        if (count > 0 && Math.hypot(x - now[count - 2], y - now[count - 1]) < 2) return;
        if (count + 2 > now.length) now = Arrays.copyOf(now, now.length * 2);
        now[count++] = x;
        now[count++] = y;
        x0 = Math.min(x0, x);
        x1 = Math.max(x1, x);
        y0 = Math.min(y0, y);
        y1 = Math.max(y1, y);
    }

    private void finish() {
        if (lines.isEmpty()) return;
        List<int[]> out = new ArrayList<>();
        for (float[] l : lines) {
            int[] s = new int[l.length];
            for (int i = 0; i < s.length; i++) s[i] = Math.round(l[i] * 100 / pxPerMm);
            out.add(s);
        }
        lines.clear();
        host.redraw();
        host.read(out, lastBegan);
    }
}
