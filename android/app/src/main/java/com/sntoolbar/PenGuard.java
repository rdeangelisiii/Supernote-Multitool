package com.sntoolbar;

import android.graphics.Rect;

import java.util.ArrayList;
import java.util.List;

/**
 * No ink under our buttons for a pen that comes down at once. A button blocks ink while the pen hovers over it, but a quick tap
 * lands 1 to 5 ms after the tablet first senses the pen: too soon, and the tap goes through to the page (with the lasso NOTE pastes
 * there). So the buttons are blocked while the pen is away, too. It's let go when the pen comes to the page instead, so a line
 * drawn under the toolbar goes on.
 *
 * Supernote keeps one list of no-ink areas, and whoever sent one last replaces it. So this also follows what NOTE sends (PenLog
 * reads it in its log): NOTE's areas go out with ours, and while NOTE blocks the whole page (a lasso's selection box is open)
 * nothing is sent for the pen being away.
 */
final class PenGuard {

    interface Host {
        void later(Runnable r, long ms);
        void cancel(Runnable r);
        long now();
        /** Is a place the pen reader told of at our buttons? 1 yes, 0 no, -1 can't tell. */
        int atButtons(int x, int y);
        /** The no-ink areas are to be sent again (again: also if they're the same). */
        void changed(boolean again);
        /** NOTE's own block of the whole page was replaced by ours: put it back. */
        void blockPage();
        /** When areas of ours went out last. */
        long sentAt();
    }

    static final long AWAY_MS = 400;     // away this long: not just between two lines of writing
    static final long NO_PLACE_MS = 120; // where it came isn't known: the button's own hover tells by then
    static final long AT_MS = 400;       // it came to a button: hovering or touching takes over
    static final long SETTLE_MS = 30;    // NOTE logs its areas just before it sends them
    static final long HEAL_MS = 120, OLD_MS = 300;

    private final Host host;
    private boolean on = false, near = false;
    private boolean placed = false;      // where it came is known
    private int x = -1, y = -1;
    private boolean noteFull = false;
    private long noteAt = 0;             // when NOTE sent areas last
    private final List<Rect> note = new ArrayList<>();
    private int times = 0, let = 0;

    private final Runnable arm = this::armNow;
    private final Runnable off = () -> set(false);
    private final Runnable heal = this::healNow;
    private final Runnable settle = this::settleNow;

    PenGuard(Host host) {
        this.host = host;
    }

    /** Our buttons are to be blocked now, though the pen isn't at them. */
    boolean on() {
        return on;
    }

    /** What NOTE itself blocks (empty also while that is the whole page). */
    List<Rect> noteAreas() {
        return note;
    }

    /** NOTE's areas are in force, and not a list of ours. */
    boolean noteIsLast() {
        return noteAt > host.sentAt();
    }

    String words() {
        return (on ? "on" : "off") + ", " + times + " times on, " + let + " let go for the page"
                + (noteFull ? "; NOTE blocks the page" : "; NOTE's areas: " + note.size());
    }

    private void set(boolean now) {
        host.cancel(off);
        if (on == now) return;
        on = now;
        if (now) times++;
        host.changed(false);
    }

    /** Either end of the pen came near the screen, or left it. */
    void pen(boolean down) {
        near = down;
        host.cancel(arm);
        if (!down) {
            host.later(arm, AWAY_MS);
            return;
        }
        x = y = -1;
        placed = false;
        if (!on) return;
        host.cancel(off);
        host.later(off, NO_PLACE_MS);
    }

    /** Where it came to, one axis at a time (0: x), as the pen reader counts. Only the first of each after it came. */
    void place(int axis, int value) {
        if (!near || placed) return;
        if (axis == 0 && x < 0) x = value;
        else if (axis == 1 && y < 0) y = value;
        if (x < 0 || y < 0) return;
        placed = true;
        if (!on) return;
        int at = host.atButtons(x, y);
        if (at < 0) return; // the short wait goes on
        host.cancel(off);
        if (at == 0) {
            let++;
            set(false);
        } else host.later(off, AT_MS);
    }

    private void armNow() {
        if (!near && !noteFull) set(true);
    }

    /** NOTE sent an area. index 0 begins a new list. full: the whole page. none: it lets go of all. */
    void noteSent(int index, Rect r, boolean full, boolean none, long at) {
        if (index == 0) {
            note.clear();
            noteFull = false;
        }
        noteAt = Math.max(noteAt, at);
        host.cancel(heal);
        if (full) {
            note.clear();
            noteFull = true;
            on = false; // nothing goes out: it would open the page to the pen
            host.cancel(arm);
            host.cancel(off);
            host.cancel(settle);
            if (host.sentAt() >= at && host.now() - at < OLD_MS) host.later(heal, HEAL_MS);
            return;
        }
        if (!none && !noteFull && r != null && r.width() > 0 && r.height() > 0) note.add(r);
        host.cancel(settle);
        host.later(settle, SETTLE_MS);
    }

    /** Ours went out just after NOTE's block of the page, before its log told of it. */
    private void healNow() {
        if (!noteFull) return;
        host.blockPage();
    }

    private void settleNow() {
        if (!near && times > 0 && !on) {
            on = true;
            times++;
        }
        host.changed(true);
    }

    /** The pen drew on the page although NOTE was last heard to block it: that's over, its line was missed. */
    void drewOnPage() {
        if (!noteFull) return;
        noteFull = false;
        note.clear();
        if (!near) host.later(arm, AWAY_MS);
    }

    /** The log can't be read (any more): as if this didn't exist. */
    void stop() {
        host.cancel(arm);
        host.cancel(settle);
        host.cancel(heal);
        near = noteFull = false;
        note.clear();
        noteAt = 0;
        set(false);
    }
}
