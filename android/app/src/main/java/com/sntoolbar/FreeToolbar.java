package com.sntoolbar;

import android.content.Context;
import android.graphics.PixelFormat;
import android.graphics.PointF;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.WindowManager;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The Freeform layout: buttons in small windows of their own (ToolbarViews with only some buttons), so the
 * page between them stays free. With "Connect buttons", those side by side are in one window with one
 * border; which ones are together comes from JS (groupsOf in src/freeform.ts). A finger moves a window the
 * way it moves the toolbar in one piece (Drag, Long press or Locked), with all the buttons in it. To take
 * them apart: hold one with one finger, and pull another one away with a second. It takes along what's
 * connected to the held one only through it. The second one can be the pen (see below). Where they end up (magnet, no overlap) is decided in JS too,
 * which sends the places back. Each window has a pull tab of its own (ToolbarView.placeTab).
 */
final class FreeToolbar implements ToolbarView.Fingers {

    interface Listener {
        void onTap(String button);
        void onList(String button);
        void onHoldSettings();
        void onQuickTap(int id, int taps, List<int[]> strokes);
        /** The pen came to a button or left it: noInkRects and penOnQuick may have changed. */
        void onPen();
        void onDragStart();
        void onPenHold(String button);
        void onPenSlide(int phase, float rawX, float rawY);
        /**
         * A button (P, L, E, S, 1, 2 or 3) was moved: its middle on the screen, and the screen's size.
         * group: all that moved together ("P,L").
         */
        void onMoved(String key, String group, int x, int y, int w, int h);

        /**
         * With Auto rotate: connected buttons ("P,L") were moved and may have turned on the way. places: the middle of each
         * (x, y, x, y, ...). turn: from how they were arranged to how they are now (see Turn).
         */
        void onPlaced(String group, float[] places, int turn, int w, int h);

        /** These connected buttons ("P,L") are to turn a quarter turn, on a screen of this size. */
        void onTurn(String group, int w, int h);
    }

    /** What the buttons look like: all that ToolbarView needs to know. */
    static final class Look {
        int size, moveMode, penType, penColor;
        String penLabel, customs, activeTool;
        String eraserKind = "";
        boolean holdSettings;
        // The pull tab, which each of the windows has: at the top, everywhere, only when the pen hovers, a double tap on it.
        boolean tabAtTop, tabAlways, tabOnHover, tabSettings, tabRotate;
        boolean rotateTab, rotateOnHover; // the small handle that turns connected buttons
        int topLine; // nothing goes above this
        int edgeZone; // this near the top (or that line) is at the top (pixels)
    }

    private static final long FAST_MS = 3000;     // fast screen updates, after the last move at most
    private static final long AFTER_PULL_MS = 1000;
    private static final float JOINED = 1.217f;   // the farthest apart connected ones are, in diameters (joinsOf in src/freeform.ts)

    /** A window: one button, or a few connected ones. */
    private static final class Group {
        List<String> ids = new ArrayList<>(); // "pen", "custom1", ...
        ToolbarView view;
        WindowManager.LayoutParams params;
        String drawn = "";
        boolean penNear, penOnQuick;
    }

    private final Context ctx;
    private final WindowManager wm;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final float dp;

    private List<String> ids = new ArrayList<>(); // the buttons to show
    private final List<Group> groups = new ArrayList<>(); // the windows that are up
    private final Map<String, float[]> tall = new HashMap<>(), wide = new HashMap<>(); // by name (P, L, ...)
    private final List<List<String>> tallGroups = new ArrayList<>(), wideGroups = new ArrayList<>();
    private Look look = new Look();
    private boolean shown = false;
    private String tapped; // the button used last: panels open beside it

    // Auto rotate. The turn each button has from how the user arranged it (as Turn.code; not there: as arranged).
    private boolean autoRotate = false;
    private final Map<String, Integer> turns = new HashMap<>();
    private Turn turning; // the drag in progress may turn them; null: it doesn't

    /** Connected buttons that turn while they're dragged, so they lie along the closest edge. */
    private static final class Turn {
        PointF[] home;   // as the user arranged them
        PointF[] start;  // as the drag began, from the first one's middle
        boolean fromRight; // arranged on the right half of the screen: so they're mirrored on the left one
        int code;        // now: quarter turns clockwise, + 4 if mirrored after that, + 8 for fromRight
        int startCode;
        boolean right;   // on the right half now
        int boxW, boxH;  // the box around their border as the drag began
        int[] tab;       // how much larger the tabs made the window then
        boolean moving = false; // far enough to turn
        int wantX, wantY; // where that box would be now, if nothing turned
    }

    private Group dragged;
    private int fromX, fromY; // where it was
    private boolean moveQueued = false;
    private final Runnable applyMove = () -> {
        moveQueued = false;
        if (dragged != null && turning != null && turning.moving) turnTo(dragged);
        if (dragged != null) update(dragged);
    };
    // A second finger on a connected button: from its first move that one is in a window of its own, with what goes along.
    private Group held; // the window both fingers are in, or null
    private String pulled; // the button under the second one
    private int holdFinger, pullFinger;
    private float pullX, pullY;
    // The pen as the second finger. The tablet cancels a finger's touch as soon as the pen comes near, and says nothing
    // about that finger any more. So a button that was held just then counts as held for a while.
    private static final long HELD_MS = 300;       // held at least this long: not a hand that brushes past
    private static final long PEN_WAIT_MS = 3000;  // the pen has to be on another one by then
    private static final float PEN_SLOP = 6;       // dp, farther than this it pulls; less is a tap (as for the pull tab)
    private Group downIn, beside; // the window a finger went down in; the one with a button held when the pen came
    private String downOn, besideOn; // the button
    private float downX, downY;
    private boolean penPulls = false; // the pull is the pen's
    private final Runnable penLate = this::forgetHeld;
    private volatile boolean pulling = false;
    private volatile long pulledUntil = 0;
    private final Runnable turned = () -> {
        if (!shown) return;
        if (held != null) letGo(false);
        arrange();
    };
    private final Runnable slow = () -> {
        if (!EinkFast.magNeeds) EinkFast.set(ctx(), false);
    };

    FreeToolbar(Context ctx, WindowManager wm, Listener listener) {
        this.ctx = ctx;
        this.wm = wm;
        this.listener = listener;
        dp = ctx.getResources().getDisplayMetrics().density;
    }

    private Context ctx() {
        return ctx;
    }

    boolean isUp() {
        return shown;
    }

    /**
     * ids: the buttons to show ("pen", "custom1", ...). json: {tall: {P: [x, y], ...}, wide:
     * {...}, tallGroups: [["P", "L"], ["E"]], wideGroups: [...]}: each button's middle and which ones are
     * connected, on the screen held upright, and turned on its side. auto: Auto rotate is on; turn: {P: 1, ...}, see turns.
     */
    void configure(List<String> ids, String json, Look l) {
        look = l;
        this.ids = new ArrayList<>(ids);
        try {
            org.json.JSONObject o = new org.json.JSONObject(json);
            read(o.optJSONObject("tall"), tall);
            read(o.optJSONObject("wide"), wide);
            read(o.optJSONArray("tallGroups"), tallGroups);
            read(o.optJSONArray("wideGroups"), wideGroups);
            autoRotate = o.optBoolean("auto");
            turns.clear();
            org.json.JSONObject t = o.optJSONObject("turn");
            if (t != null) for (java.util.Iterator<String> i = t.keys(); i.hasNext(); ) {
                String k = i.next();
                turns.put(k, t.optInt(k));
            }
        } catch (Exception e) {
            Log.w("FloatingToolbar", "freeform layout: " + e);
        }
        if (shown) arrange();
    }

    private static void read(org.json.JSONObject o, Map<String, float[]> to) {
        to.clear();
        if (o == null) return;
        for (java.util.Iterator<String> i = o.keys(); i.hasNext(); ) {
            String k = i.next();
            org.json.JSONArray p = o.optJSONArray(k);
            if (p != null && p.length() == 2) to.put(k, new float[]{(float) p.optDouble(0), (float) p.optDouble(1)});
        }
    }

    private static void read(org.json.JSONArray a, List<List<String>> to) {
        to.clear();
        if (a == null) return;
        for (int i = 0; i < a.length(); i++) {
            org.json.JSONArray g = a.optJSONArray(i);
            List<String> names = new ArrayList<>();
            for (int j = 0; g != null && j < g.length(); j++) names.add(g.optString(j));
            to.add(names);
        }
    }

    void show() {
        if (shown) return;
        shown = true;
        arrange();
    }

    void hide() {
        if (!shown) return;
        shown = false;
        main.removeCallbacks(turned);
        for (Group g : new ArrayList<>(groups)) remove(g);
    }

    // ------------------------------------------------------------------ the windows

    /** Puts every button in the window it belongs in, and every window in its place. */
    private void arrange() {
        if (held != null && dragged != null) return; // some are being taken away: when they're let go
        int[] s = screen();
        boolean side = s[0] > s[1];
        Map<String, float[]> at = side ? wide : tall;
        List<List<String>> want = new ArrayList<>();
        List<String> left = new ArrayList<>(ids);
        for (List<String> names : side ? wideGroups : tallGroups) {
            List<String> g = new ArrayList<>();
            for (String id : ids) if (names.contains(ToolbarView.keyOf(id)) && left.remove(id)) g.add(id);
            if (!g.isEmpty()) want.add(g);
        }
        for (String id : left) want.add(new ArrayList<>(java.util.Collections.singletonList(id)));
        // A window that keeps the same buttons stays. The others are used again for what's left.
        Group[] use = new Group[want.size()];
        List<Group> spare = new ArrayList<>(groups);
        for (int i = 0; i < use.length; i++) {
            for (Group g : spare) if (g.ids.equals(want.get(i))) use[i] = g;
            spare.remove(use[i]);
        }
        for (int i = 0; i < use.length; i++) {
            for (Group g : spare) if (use[i] == null && g.ids.contains(want.get(i).get(0))) use[i] = g;
            spare.remove(use[i]);
        }
        for (Group g : spare) remove(g);
        for (int i = 0; i < use.length; i++) {
            Group g = use[i];
            if (g == null) g = make();
            else if (!g.ids.equals(want.get(i))) forget(g);
            g.ids = want.get(i);
            draw(g, at, s);
            if (g.params == null) add(g, null);
            else if (dragged != g) place(g);
        }
        placeTabs(at, s);
    }

    /**
     * Gives every window its pull tab (and connected buttons their rotate tab), off the other buttons and tabs. One with others on all sides has it over one
     * of them, and goes above that one.
     */
    private void placeTabs(Map<String, float[]> at, int[] s) {
        List<Group> all = new ArrayList<>(groups);
        all.sort((a, b) -> ids.indexOf(a.ids.get(0)) - ids.indexOf(b.ids.get(0))); // the same buttons, the same places
        int n = all.size();
        boolean[][] over = new boolean[n][n]; // the first one's tab is over the second one, or over one that ...
        List<float[]> tabs = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            Group g = all.get(i);
            if (g == dragged) continue; // when it's let go
            float[] first = middle(g.ids.get(0), at, s);
            float r = g.view.borderRadius(), l = s[0], t = s[1], rt = 0, b = 0;
            for (String id : g.ids) {
                float[] p = middle(id, at, s);
                l = Math.min(l, p[0] - r);
                t = Math.min(t, p[1] - r);
                rt = Math.max(rt, p[0] + r);
                b = Math.max(b, p[1] + r);
            }
            List<float[]> others = new ArrayList<>();
            for (int k = 0; k < n; k++) {
                if (k == i) continue;
                for (String id : all.get(k).ids) {
                    float[] p = middle(id, at, s);
                    others.add(new float[]{p[0] - first[0], p[1] - first[1], r, over[k][i] ? 20 : 1}); // not over each other
                }
            }
            for (float[] o : tabs) others.add(new float[]{o[0] - first[0], o[1] - first[1], o[2], 5});
            g.view.setTabRoom(others.toArray(new float[0][]), new float[]{-first[0], look.topLine - first[1], s[0] - first[0], s[1] - first[1]});
            g.view.placeTab(l, t - look.topLine, rt, b - look.topLine, new int[]{s[0], s[1] - look.topLine}, look.edgeZone, look.tabAtTop, look.tabAlways);
            for (float[] o : g.view.tabCircles()) tabs.add(new float[]{o[0] + first[0], o[1] + first[1], o[2]});
            place(g); // the window may be larger now: its buttons stay where they are
            for (int k = 0; k < n; k++) {
                for (String id : all.get(k).ids) {
                    float[] p = middle(id, at, s);
                    if (k == i || over[i][k] || over[k][i] || !g.view.tabOver(p[0] - first[0], p[1] - first[1], r)) continue;
                    for (int x = 0; x < n; x++) for (int y = 0; y < n; y++) if ((x == i || over[x][i]) && (y == k || over[k][y])) over[x][y] = true;
                }
            }
        }
        // From the lowest up: over a few, or over one that's over another.
        for (int i = 0; i < n; i++) {
            boolean moved = false;
            for (int x = 0; x < n; x++) for (int y = 0; y < n; y++) {
                if (!over[x][y] || groups.indexOf(all.get(x)) > groups.indexOf(all.get(y))) continue;
                raise(all.get(x));
                moved = true;
            }
            if (!moved) break;
        }
    }

    /** Puts a window above the others (the last one added is on top). */
    private void raise(Group g) {
        groups.remove(g);
        try {
            wm.removeView(g.view);
            wm.addView(g.view, g.params);
        } catch (Exception e) {
            Log.e("FloatingToolbar", "could not raise a button: " + e);
            g.params = null;
            return;
        }
        groups.add(g);
    }

    private Group make() {
        Group g = new Group();
        g.view = new ToolbarView(ctx, new ToolbarView.Listener() {
            @Override
            public void onButtonTap(String button) {
                if (ToolbarView.ROTATE.equals(button)) {
                    turn(g);
                    return;
                }
                tapped = button;
                listener.onTap(button);
            }

            @Override
            public void onButtonList(String button) {
                tapped = button;
                listener.onList(button);
            }

            @Override
            public void onHoldSettings() {
                tapped = g.ids.get(0);
                listener.onHoldSettings();
            }

            @Override
            public void onQuickTap(int n, int taps, List<int[]> strokes) {
                tapped = g.view.quickButton();
                listener.onQuickTap(n, taps, strokes);
            }

            @Override
            public void onPenHold(String button) {
                tapped = button;
                listener.onPenHold(button);
            }

            @Override
            public void onPenSlide(int phase, float rawX, float rawY) {
                listener.onPenSlide(phase, rawX, rawY);
            }

            @Override
            public void onPenNear(boolean near) {
                g.penNear = near;
                listener.onPen();
            }

            @Override
            public void onPenOnTab(boolean on) {
                g.penOnQuick = on;
                listener.onPen();
            }

            @Override
            public void onDragStart() {
                startDrag(g);
            }

            @Override
            public void onDragMove(int x, int y) {
                drag(g, x, y);
            }

            @Override
            public void onDragEnd() {
                drop(g);
            }
        });
        g.view.setFingers(this);
        return g;
    }

    private static float[] middle(String id, Map<String, float[]> at, int[] s) {
        float[] p = at.get(ToolbarView.keyOf(id));
        return p != null ? p : new float[]{s[0] / 2f, s[1] / 2f};
    }

    /** Redraws a window only when something it shows has changed. */
    private void draw(Group g, Map<String, float[]> at, int[] s) {
        float[] first = middle(g.ids.get(0), at, s);
        float[][] from = new float[g.ids.size()][];
        boolean custom = false;
        for (int i = 0; i < from.length; i++) {
            float[] p = middle(g.ids.get(i), at, s);
            from[i] = new float[]{p[0] - first[0], p[1] - first[1]};
            custom |= g.ids.get(i).startsWith("custom");
        }
        boolean pen = g.ids.contains(ToolbarView.PEN);
        String now = look.size + "|" + look.moveMode + "|" + look.holdSettings
                + (pen ? "|" + look.penLabel + "|" + look.penType + "|" + look.penColor : "") + (custom ? "|" + look.customs : "");
        if (dragged != g) g.view.setOnly(g.ids.toArray(new String[0]), from);
        if (!now.equals(g.drawn)) {
            g.drawn = now;
            if (pen) {
                g.view.setPenType(look.penType);
                g.view.setPenColor(look.penColor);
            }
            if (custom) g.view.setCustoms(look.customs);
            g.view.setHoldForSettings(look.holdSettings);
            g.view.configure(look.size, true, look.moveMode, look.penLabel);
        }
        g.view.setTabOnHover(look.tabOnHover);
        g.view.setTabSettings(look.tabSettings);
        g.view.setTabRotate(look.tabRotate);
        g.view.setRotateTab(look.rotateTab, look.rotateOnHover);
        g.view.setEraserKind(look.eraserKind);
        g.view.setActiveTool(g.ids.contains(look.activeTool) ? look.activeTool : null);
    }

    void setActiveTool(String tool) {
        look.activeTool = tool;
        for (Group g : groups) g.view.setActiveTool(g.ids.contains(tool) ? tool : null);
    }

    void setEraserKind(String kind) {
        look.eraserKind = kind;
        for (Group g : groups) g.view.setEraserKind(kind);
    }

    void quickDone(int id, boolean known) {
        for (Group g : groups) g.view.quickDone(id, known);
    }

    private int[] screen() {
        DisplayMetrics m = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(m);
        return new int[]{m.widthPixels, m.heightPixels};
    }

    /** Sets where its window goes. True if that's somewhere else than now. */
    private boolean toPlace(Group g) {
        int[] s = screen();
        return toPlace(g, middle(g.ids.get(0), s[0] > s[1] ? wide : tall, s));
    }

    /** The same, with its first button's middle at p. */
    private boolean toPlace(Group g, float[] p) {
        PointF in = g.view.middleOf(g.ids.get(0));
        return moveTo(g, Math.round(p[0] - in.x), Math.round(p[1] - in.y));
    }

    /** Keeps the whole border of its buttons on the screen (the window's clear edge and the pull tab may hang over). */
    private boolean moveTo(Group b, int x, int y) {
        int[] s = screen(), tab = b.view.tabOver(false);
        int in = b.view.edgeInset() - b.view.edgeGap();
        x = Math.max(-in - tab[0], Math.min(s[0] - b.view.viewWidth() + in + tab[2], x));
        y = Math.max((look.topLine > 0 ? look.topLine - b.view.underLine() : -in) - tab[1], Math.min(s[1] - b.view.viewHeight() + in + tab[3], y));
        b.view.setWindowPosition(x, y);
        if (b.params.x == x && b.params.y == y) return false;
        b.params.x = x;
        b.params.y = y;
        return true;
    }

    private void place(Group b) {
        if (toPlace(b)) update(b);
    }

    private void update(Group b) {
        if (!shown || b.params == null) return;
        try {
            wm.updateViewLayout(b.view, b.params);
        } catch (Exception e) {
            Log.w("FloatingToolbar", "move a button: " + e);
        }
    }

    @SuppressWarnings("deprecation")
    private void add(Group b, float[] at) {
        b.params = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        b.params.gravity = Gravity.TOP | Gravity.START;
        if (at == null) toPlace(b);
        else toPlace(b, at);
        try {
            wm.addView(b.view, b.params);
        } catch (Exception e) {
            Log.e("FloatingToolbar", "could not show a button: " + e);
            b.params = null;
            return;
        }
        groups.add(b);
    }

    /** Its fingers and the pen no longer count (it's going away, or gets other buttons). */
    private void forget(Group g) {
        if (held == g) noPull();
        if (beside == g) forgetHeld();
        if (downIn == g) downIn = null;
        if (dragged == g) settle();
        g.view.dropTouch();
        g.view.quickReset();
    }

    private void remove(Group g) {
        forget(g);
        g.penNear = g.penOnQuick = false;
        groups.remove(g);
        try {
            wm.removeView(g.view);
        } catch (Exception e) {
            Log.w("FloatingToolbar", "remove a button: " + e);
        }
        g.params = null;
    }

    private static Rect rect(Group g) {
        return new Rect(g.params.x, g.params.y, g.params.x + g.view.viewWidth(), g.params.y + g.view.viewHeight());
    }

    /** A button is at this place on the screen. */
    boolean contains(int x, int y) {
        for (Group g : groups) if (rect(g).contains(x, y)) return true;
        return false;
    }

    /** The button used last with those connected to it (else the first), for panels and messages beside it. Null: none is up. */
    Rect rect() {
        for (Group g : groups) if (g.ids.contains(tapped)) return rect(g);
        return groups.isEmpty() ? null : rect(groups.get(0));
    }

    /** Where NOTE must not ink now: the buttons the pen is at (all: every button). */
    List<Rect> noInkRects(boolean all) {
        List<Rect> out = new ArrayList<>();
        for (Group g : groups) {
            if (!all && !g.penNear) continue;
            for (Rect r : g.view.noInkRects()) {
                r.offset(g.params.x, g.params.y);
                out.add(r);
            }
        }
        return out;
    }

    /** The pen is at a Quick Tap button or a pull tab: no ink anywhere, since a line may run past it. */
    boolean penOnQuick() {
        for (Group g : groups) if (g.penOnQuick) return true;
        return false;
    }

    int hoverEventCount() {
        int n = 0;
        for (Group g : groups) n += g.view.hoverEventCount();
        return n;
    }

    // ------------------------------------------------------------------ dragging
    // The views' own touch code decides when, as for the toolbar in one piece: Drag, Long press or Locked.

    private void startDrag(Group g) {
        dragged = g;
        fromX = g.params.x;
        fromY = g.params.y;
        EinkFast.set(ctx, true);
        main.postDelayed(slow, FAST_MS);
        turning = autoRotate && g.ids.size() > 1 && held == null ? turnOf(g) : null; // not while they're taken apart
        listener.onDragStart();
    }

    // ------------------------------------------------------------------ Auto rotate

    private Turn turnOf(Group g) {
        Turn t = new Turn();
        int n = g.ids.size();
        PointF first = g.view.middleOf(g.ids.get(0));
        t.start = new PointF[n];
        // From one arrangement by the user? Else (put together from others) they're as arranged now.
        Integer code = turns.get(ToolbarView.keyOf(g.ids.get(0)));
        for (int i = 0; i < n; i++) {
            PointF p = g.view.middleOf(g.ids.get(i));
            t.start[i] = new PointF(p.x - first.x, p.y - first.y);
            if (code != null && !code.equals(turns.get(ToolbarView.keyOf(g.ids.get(i))))) code = null;
        }
        int[] tab = g.view.tabOver(false);
        t.boxW = g.view.viewWidth() - tab[0] - tab[2];
        t.boxH = g.view.viewHeight() - tab[1] - tab[3];
        t.right = g.params.x + tab[0] + t.boxW / 2f > screen()[0] / 2f;
        t.startCode = t.code = code != null ? code : t.right ? 8 : 0;
        t.fromRight = (t.code & 8) != 0;
        t.home = EdgeTurn.unturned(t.start, t.code, (t.code & 4) != 0);
        t.tab = tab;
        return t;
    }

    /** Where the dragged ones go, turned to fit the closest edge. They stay as they are where that would put one on another button. */
    private void turnTo(Group g) {
        Turn t = turning;
        int[] s = screen(), tab = g.view.tabOver(false);
        int in = g.view.edgeInset() - g.view.edgeGap(), top = look.topLine > 0 ? look.topLine - g.view.underLine() : -in;
        // The box they'd be in as the drag began, on the screen: which edges it's near decides.
        int x = Math.max(-in, Math.min(s[0] + in - t.boxW, t.wantX)), y = Math.max(top, Math.min(s[1] + in - t.boxH, t.wantY));
        Rect r = new Rect(x, y, x + t.boxW, y + t.boxH);
        int zone = look.edgeZone;
        int best = EdgeTurn.best(t.home, EdgeTurn.edges(r, s, look.topLine, zone), s[1] >= s[0]);
        float past = 12 * dp, over = (r.left + r.right - s[0]) / 2f;
        t.right = over > (t.right ? -past : past);
        boolean mirror = (best & 4) != 0 && t.right != t.fromRight;
        int code = (best & 3) + (mirror ? 4 : 0) + (t.fromRight ? 8 : 0);
        if (code != t.code) {
            PointF[] to = EdgeTurn.turned(t.home, code, mirror);
            if (room(g, to, boxFor(to, t, r, s, in, top))) {
                t.code = code;
                float[][] from = new float[to.length][];
                for (int i = 0; i < from.length; i++) from[i] = new float[]{to[i].x - to[0].x, to[i].y - to[0].y};
                g.view.setTabRoom(null, null); // that was from the first one's old place
                g.view.setOnly(g.ids.toArray(new String[0]), from);
                tab = g.view.tabOver(false);
            }
        }
        Rect at = boxFor(EdgeTurn.turned(t.home, t.code, (t.code & 4) != 0), t, r, s, in, top);
        moveTo(g, at.left - tab[0], at.top - tab[1]);
    }

    /** The box around buttons in these places: r itself, or with its side at the same edge, or around the same middle; on the screen. */
    private Rect boxFor(PointF[] c, Turn t, Rect r, int[] s, int in, int top) {
        float[] now = size(c), was = size(t.start);
        int w = Math.round(t.boxW + now[0] - was[0]), h = Math.round(t.boxH + now[1] - was[1]), zone = look.edgeZone;
        int x = r.left < zone ? r.left : s[0] - r.right < zone ? r.right - w : r.centerX() - w / 2;
        int y = r.top < look.topLine + zone ? r.top : s[1] - r.bottom < zone ? r.bottom - h : r.centerY() - h / 2;
        x = Math.max(-in, Math.min(s[0] + in - w, x));
        y = Math.max(top, Math.min(s[1] + in - h, y));
        return new Rect(x, y, x + w, y + h);
    }

    /** {width, height} from the outermost middles, and where they start {left, top}. */
    private static float[] size(PointF[] c) {
        float l = Float.MAX_VALUE, t = Float.MAX_VALUE, r = -Float.MAX_VALUE, b = -Float.MAX_VALUE;
        for (PointF p : c) {
            l = Math.min(l, p.x);
            t = Math.min(t, p.y);
            r = Math.max(r, p.x);
            b = Math.max(b, p.y);
        }
        return new float[]{r - l, b - t, l, t};
    }

    /** Whether these places in this box are off all the other buttons. */
    private boolean room(Group g, PointF[] c, Rect box) {
        float[] z = size(c);
        float x0 = box.left + (box.width() - z[0]) / 2 - z[2], y0 = box.top + (box.height() - z[1]) / 2 - z[3], near = 2 * g.view.borderRadius() * 0.98f;
        for (Group o : groups) {
            if (o == g || o.params == null) continue;
            for (String id : o.ids) {
                PointF q = o.view.middleOf(id);
                for (PointF p : c) if (Math.hypot(o.params.x + q.x - x0 - p.x, o.params.y + q.y - y0 - p.y) < near) return false;
            }
        }
        return true;
    }

    /** As the drag began. */
    private void unturn(Group g) {
        if (turning == null || turning.code == turning.startCode) return;
        turning.code = turning.startCode;
        float[][] from = new float[turning.start.length][];
        for (int i = 0; i < from.length; i++) from[i] = new float[]{turning.start[i].x, turning.start[i].y};
        g.view.setOnly(g.ids.toArray(new String[0]), from);
    }

    // ------------------------------------------------------------------

    private void drag(Group g, int x, int y) {
        if (dragged != g) return;
        main.removeCallbacks(slow);
        main.postDelayed(slow, FAST_MS);
        EinkFast.keep(ctx);
        boolean moves;
        // The first bit of the way is as before: a second finger may come to take them apart, or it's only held down.
        if (turning != null && (turning.moving || Math.hypot(x - fromX, y - fromY) > 12 * dp)) {
            int[] tab = turning.tab;
            moves = !turning.moving || turning.wantX != x + tab[0] || turning.wantY != y + tab[1];
            turning.moving = true;
            turning.wantX = x + tab[0];
            turning.wantY = y + tab[1];
        } else moves = moveTo(g, x, y);
        if (moves && !moveQueued) {
            moveQueued = true; // only the latest place is drawn
            main.postDelayed(applyMove, penPulls || g.view.penDragging() ? ToolbarView.PEN_DRAG_MS : 0);
        }
    }

    private void drop(Group g) {
        if (dragged != g) return;
        boolean apart = held != null;
        Turn t = turning;
        if (t != null && t.moving) turnTo(g); // the last bit
        if (g.view.heldStill()) unturn(g);
        settle();
        // Held still until Settings opened (Long press): a finger is never quite still, so it goes back.
        if (g.view.heldStill()) moveTo(g, fromX, fromY);
        update(g);
        if (g.params.x == fromX && g.params.y == fromY && (t == null || t.code == t.startCode)) {
            if (apart) {
                noPull();
                arrange(); // together again
            }
            return;
        }
        int[] s = screen();
        String id = g.ids.get(0);
        StringBuilder all = new StringBuilder();
        for (String o : g.ids) all.append(all.length() > 0 ? "," : "").append(ToolbarView.keyOf(o));
        if (t != null) {
            float[] places = new float[2 * g.ids.size()];
            for (int i = 0; i < g.ids.size(); i++) {
                PointF p = g.view.middleOf(g.ids.get(i));
                places[2 * i] = g.params.x + p.x;
                places[2 * i + 1] = g.params.y + p.y;
            }
            listener.onPlaced(all.toString(), places, t.code, s[0], s[1]);
            return;
        }
        PointF in = g.view.middleOf(id);
        listener.onMoved(ToolbarView.keyOf(id), all.toString(), Math.round(g.params.x + in.x), Math.round(g.params.y + in.y), s[0], s[1]);
    }

    /** The rotate tab, or Pull tab rotate: the new places come back with the layout, as after a drag. */
    private void turn(Group g) {
        if (g.ids.size() < 2) return; // it would look the same
        StringBuilder all = new StringBuilder();
        for (String id : g.ids) all.append(all.length() > 0 ? "," : "").append(ToolbarView.keyOf(id));
        int[] s = screen();
        listener.onTurn(all.toString(), s[0], s[1]);
    }

    /** Nothing is dragged any more. */
    private void settle() {
        main.removeCallbacks(applyMove);
        moveQueued = false;
        if (dragged != null) dragged.view.setLifted(false);
        dragged = null;
        turning = null;
        main.removeCallbacks(slow);
        slow.run();
    }

    // ------------------------------------------------------------------ taking them apart

    /** Two fingers are at it, or just were: not a gesture on the page. */
    boolean takingOut() {
        return pulling || System.currentTimeMillis() < pulledUntil;
    }

    private Group of(ToolbarView v) {
        for (Group g : groups) if (g.view == v) return g;
        return null;
    }

    // Both fingers' touches come to the window the first one is in.
    @Override
    public boolean onFinger(ToolbarView v, MotionEvent ev) {
        Group g = of(v);
        if (g == null) return false;
        int i = ev.getActionIndex();
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (held != null) letGo(true); // its end never came
                if (ev.getToolType(0) != MotionEvent.TOOL_TYPE_FINGER) return penDown(g, ev);
                forgetHeld();
                downIn = g;
                downOn = g.view.on(ev.getX(), ev.getY());
                downX = ev.getRawX();
                downY = ev.getRawY();
                return false;
            case MotionEvent.ACTION_POINTER_DOWN:
                downIn = null;
                return held != null || grab(g, ev, i);
            case MotionEvent.ACTION_MOVE:
                if (held != g) {
                    if (downIn == g && Math.hypot(ev.getRawX() - downX, ev.getRawY() - downY) > 12 * dp) downIn = null;
                    return false;
                }
                pull(ev);
                return true;
            case MotionEvent.ACTION_POINTER_UP: {
                if (held != g) return false;
                int id = ev.getPointerId(i);
                if (id == holdFinger || id == pullFinger) letGo(true);
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                boolean up = ev.getActionMasked() == MotionEvent.ACTION_UP;
                if (held != g) {
                    if (!up && downIn == g) penCame(g, ev);
                    downIn = null;
                    return false;
                }
                String tap = up && penPulls && dragged == null && g.ids.contains(pulled) && !g.view.isQuick(pulled) ? pulled : null;
                letGo(true);
                if (tap != null) {
                    tapped = tap;
                    listener.onTap(tap);
                }
                return true;
            }
            default:
                return false;
        }
    }

    /** A finger's touch was cut short, as by the pen coming near. Did it hold a connected button? */
    private void penCame(Group g, MotionEvent ev) {
        if (downOn == null || g.ids.size() < 2 || look.moveMode == ToolbarView.MOVE_LOCKED) return;
        if (ev.getEventTime() - ev.getDownTime() < HELD_MS) return;
        // With Long press it was lifted already, and a finger is never quite still.
        if (dragged == g && moveTo(g, fromX, fromY)) update(g);
        beside = g;
        besideOn = downOn;
        main.removeCallbacks(penLate);
        main.postDelayed(penLate, PEN_WAIT_MS);
    }

    private void forgetHeld() {
        main.removeCallbacks(penLate);
        beside = null;
    }

    /** The pen on another one of the buttons connected to the held one: it pulls that one away, or taps it. */
    private boolean penDown(Group g, MotionEvent ev) {
        boolean can = beside == g && ev.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS;
        forgetHeld();
        if (!can) return false;
        String on = g.view.on(ev.getX(), ev.getY());
        if (on == null || on.equals(besideOn) || !g.ids.contains(on) || !g.ids.contains(besideOn)) return false;
        g.view.dropTouch();
        g.view.setPenPulls(true);
        held = g;
        pulled = on;
        holdFinger = -1;
        pullFinger = ev.getPointerId(0);
        pullX = ev.getRawX();
        pullY = ev.getRawY();
        penPulls = pulling = true;
        return true;
    }

    /** A second finger is on another one of the connected buttons. */
    private boolean grab(Group g, MotionEvent ev, int i) {
        if (g.ids.size() < 2 || look.moveMode == ToolbarView.MOVE_LOCKED || ev.getPointerCount() != 2) return false;
        if (ev.getToolType(0) != MotionEvent.TOOL_TYPE_FINGER || ev.getToolType(1) != MotionEvent.TOOL_TYPE_FINGER) return false;
        String on = g.view.nearest(ev.getX(1 - i), ev.getY(1 - i), 9), other = g.view.nearest(ev.getX(i), ev.getY(i), 0.65f);
        if (other == null || other.equals(on)) return false;
        if (dragged == g) {
            // All of them are on their way already: that goes on. With Long press the first finger may only be holding.
            if (turning != null && turning.moving || Math.hypot(g.params.x - fromX, g.params.y - fromY) > 12 * dp) return false;
            settle();
            if (moveTo(g, fromX, fromY)) update(g);
        }
        g.view.dropTouch(); // no tap, and no Settings
        held = g;
        pulled = other;
        holdFinger = ev.getPointerId(1 - i);
        pullFinger = ev.getPointerId(i);
        pullX = rawX(ev, i);
        pullY = rawY(ev, i);
        pulling = true;
        return true;
    }

    private static float rawX(MotionEvent ev, int i) {
        return ev.getRawX() + ev.getX(i) - ev.getX(0);
    }

    private static float rawY(MotionEvent ev, int i) {
        return ev.getRawY() + ev.getY(i) - ev.getY(0);
    }

    private void pull(MotionEvent ev) {
        int i = ev.findPointerIndex(pullFinger);
        if (i < 0) return;
        float dx = rawX(ev, i) - pullX, dy = rawY(ev, i) - pullY;
        if (dragged == null) {
            if (Math.hypot(dx, dy) <= (penPulls ? PEN_SLOP : 12) * dp) return;
            int h = penPulls ? -1 : ev.findPointerIndex(holdFinger);
            split(penPulls ? besideOn : h < 0 ? null : held.view.nearest(ev.getX(h), ev.getY(h), 9));
        }
        if (dragged != null) drag(dragged, fromX + Math.round(dx), fromY + Math.round(dy));
    }

    /** Gives the pulled button a window of its own. The others stay where they are, in as many as they need now. */
    private void split(String on) {
        Group g = held;
        int[] s = screen();
        Map<String, float[]> at = s[0] > s[1] ? wide : tall;
        Map<String, float[]> now = new HashMap<>();
        for (String id : g.ids) {
            PointF in = g.view.middleOf(id);
            now.put(id, new float[]{g.params.x + in.x, g.params.y + in.y});
        }
        // The others that are still connected to the held one without the pulled one stay with it. The rest goes along.
        List<String> go = new ArrayList<>(g.ids);
        go.remove(pulled);
        List<String> stay = joinedTo(on == null || on.equals(pulled) ? go.get(0) : on, go, now);
        go.clear();
        for (String id : g.ids) if (!stay.contains(id)) go.add(id);
        g.view.quickReset();
        g.view.noTab(); // back when it's let go
        g.ids = stay; // in this window: the touches come to it
        draw(g, at, s);
        toPlace(g, now.get(stay.get(0)));
        update(g);
        Group part = make();
        part.ids = go;
        part.view.noTab();
        draw(part, at, s);
        add(part, now.get(go.get(0)));
        if (part.params == null) return;
        part.view.setLifted(true);
        startDrag(part);
    }

    /** Takes a button and all that's connected to it out of `rest`, in the usual order. */
    private List<String> joinedTo(String id, List<String> rest, Map<String, float[]> now) {
        List<String> in = new ArrayList<>(java.util.Collections.singletonList(id));
        float near = JOINED * groups.get(0).view.diameter();
        for (int i = 0; i < in.size(); i++) {
            float[] a = now.get(in.get(i));
            for (String o : rest) {
                float[] b = now.get(o);
                if (!in.contains(o) && Math.hypot(a[0] - b[0], a[1] - b[1]) < near) in.add(o);
            }
        }
        List<String> out = new ArrayList<>();
        for (String o : rest) if (in.contains(o)) out.add(o);
        rest.removeAll(out);
        return out;
    }

    /** Either finger was lifted: it stays there. */
    private void letGo(boolean save) {
        if (dragged != null && save) drop(dragged);
        else if (dragged != null) settle();
        noPull();
    }

    private void noPull() {
        if (held != null) pulledUntil = System.currentTimeMillis() + AFTER_PULL_MS;
        if (held != null && penPulls) held.view.setPenPulls(false);
        penPulls = false;
        held = null;
        pulling = false;
    }

    /** The screen was turned. */
    @Override
    public void onTurned(ToolbarView v) {
        main.removeCallbacks(turned);
        main.post(turned);
    }
}
