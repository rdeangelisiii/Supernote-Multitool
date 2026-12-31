package com.sntoolbar;

import android.graphics.Rect;
import android.os.Handler;
import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Where the Document app's own tool bar is, with an open list of it. The pen service keeps one list of no-ink areas, and ours
 * replaces the app's: a pen's tap on one of its buttons then left a dot on the PDF. So its tool bar goes out with ours.
 *
 * The app logs that it sends its areas, but not where they are. That's read from Android's outline of the app's screen: only the
 * places of the tool bar's own parts are used, nothing of the page is in it. A floating bar isn't told right there, but the app
 * logs that one's place.
 */
final class DocBar {
    private static final String TAG = "FloatingToolbar";
    private static final long SETTLE_MS = 150; // the app is still laying out when it says so

    /** The floating bar, as the app logged it. null: it's docked. */
    static volatile Rect floating = null;

    interface Size {
        int[] now();
    }

    private final Handler main;
    private final Size screen;
    private final Runnable changed;
    private final ExecutorService work = Executors.newSingleThreadExecutor();
    private List<Rect> found = Collections.emptyList(); // main thread
    private boolean busy = false, again = false;
    private int reads = 0;
    private String last = "not read yet", hidden = "none";
    private final Runnable look = this::lookNow;

    DocBar(Handler main, Size screen, Runnable changed) {
        this.main = main;
        this.screen = screen;
        this.changed = changed;
    }

    /** What to keep free of ink. Main thread. */
    List<Rect> rects() {
        List<Rect> out = new ArrayList<>();
        for (Rect r : found) out.add(new Rect(r));
        return out;
    }

    /** It may have changed. Main thread. */
    void look() {
        main.removeCallbacks(look);
        main.postDelayed(look, SETTLE_MS);
    }

    void stop() {
        main.removeCallbacks(look);
    }

    String words() {
        return found.size() + " areas " + found + (floating != null ? ", floating" : "") + "; read " + reads + " times, last: " + last + "; in full screen: " + hidden;
    }

    private void lookNow() {
        if (busy) {
            again = true;
            return;
        }
        busy = true;
        final int[] size = screen.now();
        work.execute(() -> {
            long t = System.currentTimeMillis();
            Found f = null;
            String why = "";
            try {
                f = read(size[0], size[1]);
            } catch (Exception e) {
                why = e.getClass().getSimpleName();
                Log.w(TAG, "the Document app's tool bar: " + e);
            }
            final Found now = f;
            final String words = (now == null ? "couldn't: " + why : now.told ? now.parts.toString() : "the Document app wasn't in it") + ", "
                    + (System.currentTimeMillis() - t) + " ms";
            main.post(() -> {
                busy = false;
                reads++;
                last = words;
                if (now != null && now.told && !now.bar) hidden = now.rects + " " + now.parts;
                if (now != null && now.told && !now.rects.equals(found)) {
                    found = now.rects;
                    changed.run();
                }
                if (again) {
                    again = false;
                    look();
                }
            });
        });
    }

    private static Found read(int w, int h) throws Exception {
        Process p = new ProcessBuilder("dumpsys", "activity", "top").redirectErrorStream(true).start();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
            return parse(r, w, h, floating);
        } finally {
            p.destroy();
        }
    }

    // ------------------------------------------------------------------ the outline

    static final class Found {
        final List<Rect> rects = new ArrayList<>();
        /** The parts of the tool bar that show, to look into problems ("tap": can be tapped). */
        final List<String> parts = new ArrayList<>();
        /** The app was in it, with a tool bar (shown or not). */
        boolean told = false;
        /** Its buttons show. */
        boolean bar = false;
    }

    private static final class Part {
        final int indent, left, top;
        final boolean shows, inBar;
        /** The part right below the tool bar's root that this is, or is in. */
        final Piece piece;

        Part(int indent, int left, int top, boolean shows, boolean inBar, Piece piece) {
            this.indent = indent;
            this.left = left;
            this.top = top;
            this.shows = shows;
            this.inBar = inBar;
            this.piece = piece;
        }
    }

    private static final class Piece {
        final Rect at;
        boolean buttons = false;
        /** What in it can be tapped. */
        final List<Rect> taps = new ArrayList<>();

        Piece(Rect at) {
            this.at = at;
        }
    }

    /** "  the.Class{1a2b3c V.E...C.. ........ 0,0-116,2560 #7f0a app:id/name}", its place counted from the part it's in. */
    private static final Pattern PART = Pattern.compile("^( *)([\\w.$]+)\\{[0-9a-f]+ ([VIG])(\\S*) \\S+ (-?\\d+),(-?\\d+)-(-?\\d+),(-?\\d+)");

    static Found parse(BufferedReader in, int w, int h, Rect floating) throws java.io.IOException {
        Found out = new Found();
        List<Piece> pieces = new ArrayList<>();
        ArrayDeque<Part> above = new ArrayDeque<>();
        boolean app = false, parts = false, bar = false;
        for (String line; (line = in.readLine()) != null; ) { // read to its end: the command would wait otherwise
            if (line.startsWith("  ACTIVITY ")) {
                app = line.startsWith("  ACTIVITY " + HostApps.DOC + "/");
                parts = false;
                continue;
            }
            if (!app) continue;
            if (!parts) {
                if (line.trim().equals("View Hierarchy:")) {
                    parts = true;
                    above.clear();
                }
                continue;
            }
            Matcher m = PART.matcher(line);
            if (!m.find()) {
                if (!line.trim().startsWith("DecorView")) parts = !line.trim().isEmpty() && !line.trim().endsWith(":");
                continue;
            }
            int indent = m.group(1).length();
            while (!above.isEmpty() && above.peek().indent >= indent) above.pop();
            Part up = above.peek();
            String name = m.group(2).substring(m.group(2).lastIndexOf('.') + 1);
            int l = (up == null ? 0 : up.left) + Integer.parseInt(m.group(5)), t = (up == null ? 0 : up.top) + Integer.parseInt(m.group(6));
            Rect at = new Rect(l, t, l + Integer.parseInt(m.group(7)) - Integer.parseInt(m.group(5)), t + Integer.parseInt(m.group(8)) - Integer.parseInt(m.group(6)));
            boolean shows = (up == null || up.shows) && m.group(3).equals("V"), root = name.equals("SideBarView");
            Piece piece = up == null ? null : up.piece;
            if (root) bar = true;
            else if (up != null && up.inBar) {
                if (piece == null && shows) pieces.add(piece = new Piece(at));
                if (shows && at.width() > 0 && at.height() > 0) {
                    if (piece != up.piece && out.parts.size() < 12) out.parts.add(name + " " + at.toShortString());
                    else if (piece == up.piece && !piece.buttons && taps(m) && out.parts.size() < 30) out.parts.add("tap " + name + " " + at.toShortString());
                    if (name.equals("ButtonBoxView")) {
                        piece.buttons = out.bar = true;
                        out.parts.add("buttons " + at.toShortString());
                        add(out, floating != null ? floating : at, w, h);
                    } else if (taps(m)) piece.taps.add(at);
                }
            }
            above.push(new Part(indent, l, t, shows, root || (up != null && up.inBar), piece));
        }
        // Its lists: they show, and something in them can be tapped. One as big as the screen only holds its buttons, like the
        // one in the corner that leaves full screen: those by themselves.
        for (Piece p : pieces) {
            if (p.buttons || p.taps.isEmpty()) continue;
            if (big(p.at, w, h, 3)) {
                for (Rect r : p.taps) if (!big(r, w, h, 10)) add(out, r, w, h);
            } else add(out, p.at, w, h);
        }
        out.told = bar;
        return out;
    }

    private static boolean taps(Matcher m) {
        return m.group(4).length() > 5 && m.group(4).charAt(5) == 'C';
    }

    /** More than one part in so many of the screen. */
    private static boolean big(Rect r, int w, int h, int part) {
        return (long) r.width() * r.height() > (long) w * h / part;
    }

    /** Never a big part of the page: a part of the tool bar that covers it may be there without showing anything. */
    private static void add(Found out, Rect r, int w, int h) {
        Rect in = new Rect(Math.max(0, r.left), Math.max(0, r.top), Math.min(w, r.right), Math.min(h, r.bottom));
        if (in.width() <= 0 || in.height() <= 0 || big(in, w, h, 3)) return;
        if (!out.rects.contains(in)) out.rects.add(in);
    }
}
