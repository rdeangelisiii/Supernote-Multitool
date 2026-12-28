package com.sntoolbar;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Region;
import android.graphics.Shader;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;

import java.util.ArrayList;
import java.util.List;

/**
 * MagWrite: a frame on the page shows where the writing goes; you write in a big box
 * elsewhere, which shows the page under the frame, magnified, and each stroke lands in the frame,
 * shrunk by the zoom.
 *
 * When the pen lifts, the stroke is handed to JS, which adds it to the page.
 * The frame only hovers over the page: drag it with a finger or the pen (no ink is drawn under it),
 * and the box follows what's in it as it moves. The box is horizontal (nearly as wide as the screen, at
 * its bottom, or at the top while the frame is where the box goes) or vertical (narrower and taller, at the
 * bottom too, on the side of the screen the frame isn't on). The page picture is a whole page made in JS (setPage);
 * strokes written since are drawn over it.
 *
 * Bar (top of the box; the pen, or a finger too if that option is on): move, line up, left, right, new line, pen/eraser (held: a list), zoom −, zoom,
 * zoom +, height, horizontal/vertical, ✕. In the vertical box it has two rows.
 */
@SuppressLint("ViewConstructor")
final class MagWriteWindow extends View {

    interface Listener {
        /** A finished stroke: x, y, pressure triples in screen pixels, and its thickness on the page (1: the pen's own). */
        void onStroke(float[] xyp, float thin);
        /** An eraser or the lasso was chosen on the bar. */
        void onEraser();
        /** A lasso loop was drawn: x, y pairs in screen pixels (the page under the frame). select() answers with the same no. */
        void onLoop(int no, float[] xy);
        /** What loop no selected was dragged this far (screen pixels on the page), or its Copy was tapped. select() answers. */
        void onSelectionPut(int no, boolean copy, float dx, float dy);
        /** Its Delete was tapped. */
        void onSelectionDelete(int no);
        /** Undo or Redo was tapped on the bar. */
        void onUndo(boolean redo);
        /** The eraser is rubbing: its latest path (x, y pairs in screen pixels), a few times a second. */
        void onRub(float[] xy, int mode);
        /** An eraser stroke in the box: x, y pairs in screen pixels (the page under the frame). */
        void onErase(float[] xy, int mode);
        /** The stylus button was pressed twice: NOTE's lasso, which only works on the page. */
        void onLasso();
        void onCloseTapped();
        void onPrefs(float zoom, boolean realPen, int height, boolean vertical);
        /** Where the page takes no ink: the box and the narrow strips beside it. */
        void onRect(Rect box);
        /** The pen is over the frame or the box's move button (hovering or touching): no ink anywhere. */
        void onFramePen(boolean on);
        /** The frame was put somewhere else: the page picture may be out of date. */
        void onPlaced();
        /** The pen is over the box (hovering or writing), or has left it. */
        void onPenNear(boolean near);
        /** A stroke in the box comes near its edge: no ink on the page beside it until the stroke ends. */
        void onLeaving(boolean on);
        /** Whether the page takes no ink now (Settings, a preview, the pen dragging something). */
        boolean inkBlocked();
        /** Whether the box was here a moment ago: the page takes no ink there yet. */
        boolean boxWas(int x, int y);
        /** A line was written on the page itself: x, y pairs in screen pixels. The box shows it already, as mark id. */
        void onPageStroke(int id, float[] xy, long began);
        /** Something was erased on the page itself, along these x, y pairs in screen pixels. */
        void onPageErase(float[] xy, int mode, long began);
    }

    private final Listener listener;
    private final WindowManager wm;
    private final WindowManager.LayoutParams lp, frameLp;
    private final FrameView frame;
    private final float dp;
    private final int screenW, screenH;
    private boolean attached = false;

    private int boxW, boxH, barH; // barH: all its rows
    private boolean vertical = false;
    private float zoom = 2f;
    private boolean eraser = false, lasso = false; // neither: the pen
    private boolean lastLasso = false; // the lasso was the last one chosen that isn't the pen
    /**
     * The erasers (as in src/magwrite.ts): a spot, whole strokes, or what's circled: REGION cuts strokes at its line
     * (named Spot-region), NOTE_REGION takes them whole, as NOTE's Region Eraser does (named Region).
     */
    static final int SPOT = 0, STROKE = 1, REGION = 2, NOTE_REGION = 3;
    private static final float REGION_LINE = 1.0f; // mm
    private int mainEraser = STROKE, buttonEraser = REGION, endEraser = STROKE;
    // The frame on the page (screen pixels).
    private float fx, fy;
    private int lineLeft; // where a new line starts: the left edge where the frame was last dropped
    private boolean frameLow = false; // the frame is where the box goes at the bottom: the box is at the top (never with the vertical box)
    private boolean frameRight = false; // vertical: the frame is in the right half: the box is on the left
    private boolean dragged = false; // the box was dragged somewhere: it stays there unless the frame is under it

    /** Something drawn over the page picture, in screen pixels: a written stroke, or an erased one (painted white). */
    private static final class Mark {
        final float[] pts;
        final float width; // on the page, in screen pixels
        final int argb;
        final boolean marker;
        final RectF box = new RectF(); // what it covers, with its width
        final int no; // written: its number since the box opened; erased: the last number before it; written on the page: below 0
        boolean erased = false; // painted white over what was erased
        long endedAt = 0; // written on the page: when (its number says nothing about the page's picture)
        List<float[]> outline; // the line's real shape as NOTE has it (null: drawn as an even line)
        Mark(float[] pts, float width, int argb, boolean marker, int no) {
            this.pts = pts;
            this.width = width;
            this.argb = argb;
            this.marker = marker;
            this.no = no;
            if (pts.length > 1) {
                box.set(pts[0], pts[1], pts[0], pts[1]);
                for (int i = 2; i + 1 < pts.length; i += 2) box.union(pts[i], pts[i + 1]);
                box.inset(-width - 4, -width - 4);
            }
        }
    }

    private final List<Mark> marks = new ArrayList<>();
    private int strokeNo = 0;
    private Bitmap page; // the whole page's picture (null: not loaded yet)
    private String message;
    private int pageJob = 0; // the newest picture asked for (older ones still loading are dropped)
    /**
     * The box's contents (page and marks), drawn once. The stroke being written is drawn over it and
     * only goes in when the pen lifts, so this big picture stays the same while writing.
     */
    private Bitmap cache;
    private boolean cacheDirty = true;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Float> cur = new ArrayList<>();
    private final List<Float> curP = new ArrayList<>();
    private final Path live = new Path(); // the stroke being written, in view pixels
    private boolean drawing = false;
    private Runnable pageReady; // a page picture that arrived during a stroke: shown when the pen lifts

    private final Paint white = new Paint(), line = new Paint(Paint.ANTI_ALIAS_FLAG), bar = new Paint(Paint.ANTI_ALIAS_FLAG), ink = new Paint(Paint.ANTI_ALIAS_FLAG),
            rub = new Paint(Paint.ANTI_ALIAS_FLAG), dash = new Paint(Paint.ANTI_ALIAS_FLAG), mesh = new Paint(), shapeInk = new Paint(Paint.ANTI_ALIAS_FLAG), text = new Paint(Paint.ANTI_ALIAS_FLAG), nameText = new Paint(Paint.ANTI_ALIAS_FLAG), bmp = new Paint(Paint.FILTER_BITMAP_FLAG);
    private float penPx = 0, penMm = 0;
    private boolean realPen = false; // lines are the pen's real size in the box, so thinner on the page
    private int penArgb = 0xFF000000;
    private boolean penMarker = false;

    MagWriteWindow(Context ctx, Listener listener) {
        super(ctx);
        this.listener = listener;
        wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
        DisplayMetrics m = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(m);
        screenW = m.widthPixels;
        screenH = m.heightPixels;
        dp = ctx.getResources().getDisplayMetrics().density;
        white.setColor(0xFFFFFFFF);
        line.setColor(0xFF000000);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(1.5f * dp);
        bar.setColor(0xFF000000);
        bar.setStyle(Paint.Style.STROKE);
        bar.setStrokeCap(Paint.Cap.ROUND);
        ink.setColor(0xFF000000);
        ink.setStyle(Paint.Style.STROKE);
        ink.setStrokeCap(Paint.Cap.ROUND);
        ink.setStrokeJoin(Paint.Join.ROUND);
        rub.setColor(0xFFAAAAAA);
        rub.setStyle(Paint.Style.STROKE);
        rub.setStrokeCap(Paint.Cap.ROUND);
        rub.setStrokeJoin(Paint.Join.ROUND);
        dash.setColor(0xFF000000);
        dash.setStyle(Paint.Style.STROKE);
        dash.setStrokeWidth(2 * dp);
        dash.setPathEffect(new DashPathEffect(new float[] {7 * dp, 5 * dp}, 0));
        // The Region Eraser's line, as NOTE draws it: a fine lattice you can see through, like a window
        // screen (wires of one pixel, holes of three), always 1.0 mm wide, at any zoom.
        Bitmap hole = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888); // clear, but for one row and one column
        for (int i = 0; i < 4; i++) {
            hole.setPixel(i, 0, 0xFF000000);
            hole.setPixel(0, i, 0xFF000000);
        }
        mesh.setShader(new BitmapShader(hole, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT));
        mesh.setStyle(Paint.Style.STROKE);
        mesh.setStrokeCap(Paint.Cap.ROUND);
        mesh.setStrokeJoin(Paint.Join.ROUND);
        mesh.setStrokeWidth(REGION_LINE / 25.4f * m.xdpi);
        text.setColor(0xFF000000);
        text.setTextAlign(Paint.Align.CENTER);
        text.setTextSize(17 * dp);
        nameText.setColor(0xFF000000);
        nameText.setTextAlign(Paint.Align.CENTER);
        nameText.setTextSize(15 * dp);
        int type = Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE;
        lp = new WindowManager.LayoutParams(1, 1, type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        // The frame: a window of its own over the page; touches on it drag it and never reach the note.
        frameLp = new WindowManager.LayoutParams(1, 1, type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        frameLp.gravity = Gravity.TOP | Gravity.START;
        frame = new FrameView(ctx);
        freshLp = new WindowManager.LayoutParams(1, 1, type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        freshLp.gravity = Gravity.TOP | Gravity.START;
        freshView = new FreshView(ctx);
        freshView.setVisibility(GONE);
    }

    // ------------------------------------------------------------------ lines NOTE hasn't drawn yet
    //
    // A line written on the page is first only on the screen itself (the pen service puts it there). NOTE
    // draws it into its own page once the pen has been away for 3 seconds, and every time the pen is back at the
    // frame that starts over. When the frame moves, the screen under it is made again from NOTE's page, and the
    // new lines are gone until then. So from the moment the frame is about to move they are shown
    // here, in a see-through window under the frame and the box, over the page. It takes no touches and
    // stays as it is while the pen writes (redrawing it could wipe a line being written). NOTE's log tells when it has
    // drawn its page (also after its undo, erasers and lasso): then it's done.

    private final WindowManager.LayoutParams freshLp;
    private final FreshView freshView;
    private final List<Mark> fresh = new ArrayList<>(); // written on the page, not in NOTE's own page yet
    private boolean freshOn = false, freshNew = false; // shown; and there are lines it doesn't show yet
    private volatile long penSeenAt = 0;
    private static final long FRESH_MAX = 15000; // if NOTE's log never tells: this long after the pen was last seen
    private final Runnable freshOld = this::freshTooOld;
    private int freshShown = 0, freshLines = 0; // to look into problems
    private long freshSince = 0, freshLast = 0;

    private final class FreshView extends View {
        FreshView(Context ctx) { super(ctx); }

        @Override
        protected void onDraw(Canvas c) {
            // As in the box, but at the page's own size and place.
            c.translate(fx - freshLp.x, fy - freshLp.y);
            c.scale(1 / zoom, 1 / zoom);
            c.translate(0, -barH);
            for (Mark m : fresh) drawMark(c, m);
        }
    }

    private void addFresh(Mark m) {
        fresh.add(m);
        freshNew = true;
        main.removeCallbacks(freshOld);
        main.postDelayed(freshOld, FRESH_MAX);
    }

    /** The frame (or the box) is about to move: have the new lines in view before it does. */
    private void keepFresh() {
        if (!attached || hidden || fresh.isEmpty() || (freshOn && !freshNew)) return;
        RectF all = new RectF(fresh.get(0).box);
        for (Mark m : fresh) all.union(m.box);
        Rect at = new Rect((int) Math.floor(all.left), (int) Math.floor(all.top), (int) Math.ceil(all.right), (int) Math.ceil(all.bottom));
        if (!at.intersect(0, 0, screenW, screenH)) return;
        if (!freshOn) {
            freshShown++;
            freshSince = SystemClock.uptimeMillis();
        }
        freshLines = Math.max(freshLines, fresh.size());
        freshOn = true;
        freshNew = false;
        freshLp.x = at.left;
        freshLp.y = at.top;
        freshLp.width = at.width();
        freshLp.height = at.height();
        freshView.setVisibility(VISIBLE);
        try {
            wm.updateViewLayout(freshView, freshLp);
        } catch (Exception ignored) {
        }
        freshView.invalidate();
    }

    /** NOTE has drawn its page, with all that was written before asOf (System.currentTimeMillis). */
    void noteRedrew(long asOf) {
        boolean some = false;
        for (int i = fresh.size() - 1; i >= 0; i--) {
            if (fresh.get(i).endedAt >= asOf) continue;
            fresh.remove(i);
            some = true;
        }
        if (fresh.isEmpty()) freshGone();
        else if (some && freshOn) freshView.invalidate();
    }

    private void freshTooOld() {
        long left = penSeenAt + FRESH_MAX - SystemClock.uptimeMillis();
        if (left > 0) main.postDelayed(freshOld, left);
        else freshGone();
    }

    private void freshGone() {
        main.removeCallbacks(freshOld);
        fresh.clear();
        freshNew = false;
        if (!freshOn) return;
        freshOn = false;
        freshLast = SystemClock.uptimeMillis() - freshSince;
        freshView.setVisibility(GONE);
    }

    /** To look into problems. */
    String freshReport() {
        return freshShown == 0 ? "not needed yet" : freshShown + " times, up to " + freshLines + " lines, the last time for " + freshLast + " ms";
    }

    boolean isOpen() {
        return attached;
    }

    private int height = 1; // the box's: 0 small, 1 medium, 2 large

    private static final float ROW_H = 46; // dp, one row of buttons
    // The vertical box.
    private static final float V_WIDTH = 0.4583f; // of the screen's short side (880 of 1920 px)
    private static final float[] V_HEIGHT = {0.271f, 0.4066f, 0.5422f}; // of its long side (1388 of 2560 px: with that width, a quarter of the screen)
    private static final float V_MARGIN = 10; // dp, from the corner's two edges

    /** How big the box is, by its height (0 small, 1 medium, 2 large) and whether it's vertical. */
    private void sizeBox() {
        if (!vertical) {
            float[] hf = {0.16f, 0.22f, 0.3f};
            barH = Math.round(ROW_H * dp);
            boxW = Math.round(screenW * 0.94f);
            boxH = Math.round(screenH * hf[height]) + barH;
            return;
        }
        barH = 2 * Math.round(ROW_H * dp);
        boxW = Math.round(Math.min(screenW, screenH) * V_WIDTH);
        boxH = Math.round(Math.max(screenW, screenH) * V_HEIGHT[height]);
    }

    /** The height, the zoom or the shape was changed (in Settings, or on the bar) while the boxes are open: use it at once. */
    void configure(int height, float zoom, boolean vertical) {
        if (!attached) return;
        this.height = Math.max(0, Math.min(2, height));
        if (zoom >= ZOOM_MIN) this.zoom = zoom;
        if (vertical != this.vertical) {
            this.vertical = vertical;
            openList = NO_LIST;
            dragged = false; // to its own place
        }
        sizeBox();
        if (!dragged) sides();
        lp.width = boxW;
        lp.height = boxH;
        lp.x = dragged ? Math.max(0, Math.min(screenW - boxW, lp.x)) : boxX();
        lp.y = dragged ? Math.max(0, Math.min(screenH - boxH, lp.y)) : boxY();
        try {
            wm.updateViewLayout(this, lp);
        } catch (Exception ignored) {
        }
        placeFrame(); // its size follows, and the box moves out of its way if needed
        listener.onRect(blocks());
    }

    /** Show both boxes. height: 0 small, 1 medium, 2 large (the writing box). x, y: the frame's center (-1: its usual place). */
    void open(int height, float zoom, float x, float y, boolean realPen, boolean vertical) {
        this.realPen = realPen;
        this.vertical = vertical;
        openList = NO_LIST;
        canUndo = canRedo = false;
        notice = null;
        this.height = Math.max(0, Math.min(2, height));
        sizeBox();
        this.zoom = zoom >= ZOOM_MIN ? zoom : 2f;
        dragged = false;
        lineLeft = Math.round(screenW * 0.06f);
        fx = lineLeft;
        fy = Math.round(screenH * 0.12f);
        if (x >= 0 && y >= 0) {
            fx = Math.max(0, Math.min(screenW - frameW(), x - frameW() / 2));
            fy = y - frameH() / 2; // placeFrame keeps it on the page
            lineLeft = Math.round(fx);
        }
        sides();
        lp.width = boxW;
        lp.height = boxH;
        lp.x = boxX();
        lp.y = boxY();
        frameDrag = false;
        marks.clear();
        onPage = null;
        ended.clear();
        strokeNo = 0;
        message = null;
        dropSelection();
        showOrHide();
        if (!attached) {
            wm.addView(freshView, freshLp); // first, so it's under the other two
            wm.addView(frame, frameLp);
            wm.addView(this, lp);
            attached = true;
        } else {
            wm.updateViewLayout(this, lp);
        }
        placeFrame();
        listener.onRect(blocks());
        invalidate();
    }

    private boolean hidden = false;

    /** Out of sight and out of reach (Settings covers the note), but still open: everything stays as it is. */
    void setHidden(boolean on) {
        if (on == hidden) return;
        hidden = on;
        openList = NO_LIST;
        if (on) {
            freshGone();
            letGo();
            setPenNear(false);
            stopLeaving();
        }
        showOrHide();
    }

    private void showOrHide() {
        setVisibility(hidden ? GONE : VISIBLE);
        frame.setVisibility(hidden ? GONE : VISIBLE);
        invalidate();
    }

    void close() {
        if (!attached) return;
        try {
            wm.removeView(this);
        } catch (Exception ignored) {
        }
        try {
            wm.removeView(frame);
        } catch (Exception ignored) {
        }
        freshGone();
        try {
            wm.removeView(freshView);
        } catch (Exception ignored) {
        }
        main.removeCallbacks(dragStep);
        setPenOnFrame(false);
        frameDrag = false;
        attached = false;
        drawing = false;
        pageReady = null;
        dropSelection();
        live.rewind();
        marks.clear();
        onPage = null;
        ended.clear();
        stopLeaving();
        cur.clear();
        curP.clear();
        pageJob++;
        if (page != null) page.recycle();
        page = null;
        if (cache != null) cache.recycle();
        cache = null;
        setPenNear(false);
        EinkFast.magNeeds = false;
        EinkFast.set(getContext(), false);
    }

    void setPen(float mm, int argb, boolean marker) {
        DisplayMetrics m = getResources().getDisplayMetrics();
        penMm = mm;
        penPx = mm > 0 ? mm / 25.4f * m.xdpi : 0;
        penArgb = argb;
        penMarker = marker;
    }

    private static final float THINNEST = 0.1f; // mm on the page

    /**
     * How thick a line comes out on the page, as a part of the pen's own size. The box magnifies the
     * page, so with the pen's real size in the box it's 1/zoom there, but never thinner than THINNEST.
     */
    private float thin() {
        if (!realPen) return 1;
        return Math.min(1, Math.max(1 / zoom, penMm > 0 ? THINNEST / penMm : 0));
    }

    // ------------------------------------------------------------------ the page picture

    /**
     * A new picture of the whole page (PNG), read off the main thread. Strokes numbered up to upTo
     * are in it, and what was written on the page before asOf, so they aren't drawn over it any more.
     */
    void setPage(String png, int upTo, long asOf) {
        final int job = ++pageJob;
        new Thread(() -> {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            Bitmap b = null;
            try {
                b = BitmapFactory.decodeFile(png, o);
            } catch (Throwable ignored) {
            }
            final Bitmap got = b;
            final Runnable show = () -> {
                if (!attached || job != pageJob) {
                    if (got != null) got.recycle();
                    return;
                }
                if (got == null) {
                    if (page == null) setMessage("Couldn't load this page");
                    return;
                }
                if (page != null) page.recycle();
                page = got;
                message = null;
                for (int i = marks.size() - 1; i >= 0; i--) {
                    Mark m = marks.get(i);
                    if (m.no < 0 ? m.endedAt < asOf - 100 : m.no <= upTo) marks.remove(i);
                }
                redraw();
            };
            main.post(() -> {
                if (drawing) {
                    pageReady = show; // not in the middle of a stroke
                } else {
                    show.run();
                }
            });
        }, "mag-page").start();
    }

    /** Another page shows now: forget the old one's picture and the strokes numbered up to upTo. */
    void newPage(int upTo) {
        pageJob++;
        if (page != null) page.recycle();
        page = null;
        message = null;
        dropSelection();
        freshGone();
        onPage = null;
        ended.clear();
        for (int i = marks.size() - 1; i >= 0; i--) if (marks.get(i).no <= upTo) marks.remove(i); // the page's own ones too
        redraw();
    }

    void setMessage(String m) {
        message = m;
        redraw();
    }

    /** Strokes erased on the page: {width, x, y, x, y, …} in screen pixels, painted out at once. */
    void erased(List<float[]> list) {
        if (!list.isEmpty()) freshGone(); // it may have been one of those
        for (float[] f : list) {
            if (f.length < 3) continue;
            Mark m = new Mark(java.util.Arrays.copyOfRange(f, 1, f.length), f[0], 0xFFFFFFFF, false, strokeNo);
            m.erased = true;
            marks.add(m);
            bake(m);
        }
        invalidate();
    }

    /** Undo took these off the page: {id, width, x, y, x, y, …}. A line of the box's own just goes; one that's in the page's picture is painted out. */
    void takeBack(List<float[]> list) {
        List<float[]> others = new ArrayList<>();
        for (float[] f : list) {
            Mark own = null;
            for (Mark m : marks) if (!m.erased && f[0] != 0 && m.no == (int) f[0]) own = m;
            if (own == null) {
                others.add(java.util.Arrays.copyOfRange(f, 1, f.length));
                continue;
            }
            marks.remove(own);
            if (fresh.contains(own)) freshGone();
            redrawPart(own.box);
        }
        if (!others.isEmpty()) erased(others);
    }

    /** Undo put this on the page again: shown until a page picture made after now has it. */
    void show(int id, float[] pts, float width, int argb, boolean marker, List<float[]> parts) {
        Mark m = new Mark(pts, width, argb, marker, id);
        m.endedAt = System.currentTimeMillis();
        marks.add(m);
        if (parts.isEmpty()) redrawPart(m.box);
        else outline(id, parts);
    }

    /** The real shape of a line shown as an even one so far (id: its number; below 0: written on the page), in screen pixels. */
    void outline(int id, List<float[]> parts) {
        for (Mark m : fresh) {
            if (m.no != id || m.outline != null) continue;
            m.outline = parts;
            freshNew = true;
        }
        for (Mark m : marks) {
            if (m.no != id || m.erased) continue;
            m.outline = parts;
            for (float[] p : parts) for (int i = 0; i + 1 < p.length; i += 2) m.box.union(p[i], p[i + 1]);
            redrawPart(m.box);
            return;
        }
    }

    /** Draw one place again (screen pixels on the page), when something there changed or went. */
    private void redrawPart(RectF at) {
        Rect r = new Rect((int) Math.floor(vx(at.left)) - 2, (int) Math.floor(vy(at.top)) - 2, (int) Math.ceil(vx(at.right)) + 2, (int) Math.ceil(vy(at.bottom)) + 2);
        if (!r.intersect(0, barH, boxW, boxH)) return; // outside the frame
        if (!cacheDirty && cache != null) drawCache(r);
        invalidate(r);
    }

    /** Redraw the box's contents as well (invalidate() alone keeps them). */
    private void redraw() {
        cacheDirty = true;
        invalidate();
    }

    Rect rect() {
        return new Rect(lp.x, lp.y, lp.x + boxW, lp.y + boxH);
    }

    /** Where the page takes no ink: the box, and the narrow strips between it and the edges of the screen, so a line that slips past its edge leaves nothing there. */
    Rect blocks() {
        Rect r = rect();
        float gap = 40 * dp;
        if (r.left < gap) r.left = 0;
        if (r.top < gap) r.top = 0;
        if (r.right > screenW - gap) r.right = screenW;
        if (r.bottom > screenH - gap) r.bottom = screenH;
        return r;
    }

    // ------------------------------------------------------------------ places

    private int bottomY() { return screenH - boxH - Math.round(24 * dp); }

    /** The box's own place, by where the frame is. Vertical: at the bottom, on the other side. */
    private int boxX() {
        if (!vertical) return (screenW - boxW) / 2;
        int m = Math.round(V_MARGIN * dp);
        return frameRight ? m : screenW - boxW - m;
    }

    private int boxY() {
        int m = Math.round((vertical ? V_MARGIN : 24) * dp);
        return frameLow ? m : screenH - boxH - m;
    }

    /** Which side the frame is on, afresh. Horizontal: placeBox decides, from the top. */
    private void sides() {
        frameRight = vertical && fx + frameW() / 2 > screenW / 2f;
        frameLow = false;
    }

    // Dragging the frame. Moves are drawn at most every 40 ms (the e-ink screen can't keep up with more).
    private boolean frameDrag = false, framePen = false, stepQueued = false;
    private float dragRawX, dragRawY, dragFx, dragFy;
    private final Runnable dragStep = () -> {
        stepQueued = false;
        if (attached) placeFrame();
    };

    // The pen over something it can drag (the frame, or the box's move button): ink is blocked on the
    // whole page from the moment it hovers there. Blocking it only when the pen touches is too late:
    // the stroke has already begun by then (the toolbar's pull tab works the same way). While the pen
    // isn't there nothing is blocked at the frame, so a line begun beside it keeps going behind it.
    private boolean penOnFrame = false;
    private final Runnable frameLeft = () -> setPenOnFrame(false);

    private void setPenOnFrame(boolean on) {
        main.removeCallbacks(frameLeft);
        if (penOnFrame == on) return;
        penOnFrame = on;
        listener.onFramePen(on);
    }

    private boolean onFrameHover(MotionEvent ev) {
        if (ev.getActionMasked() == MotionEvent.ACTION_HOVER_EXIT) {
            main.removeCallbacks(frameLeft);
            main.postDelayed(frameLeft, 150); // the pen may just be touching down; if it left, it can write again at once
        } else {
            setPenOnFrame(true);
            penSeenAt = SystemClock.uptimeMillis();
            keepFresh(); // before it's touched: the window takes a moment
        }
        return true;
    }

    private boolean onFrameTouch(MotionEvent ev) {
        int a = ev.getActionMasked();
        penSeenAt = SystemClock.uptimeMillis();
        if (a == MotionEvent.ACTION_DOWN) keepFresh();
        if (a == MotionEvent.ACTION_DOWN) {
            int tool = ev.getToolType(0);
            boolean pen = tool == MotionEvent.TOOL_TYPE_STYLUS || tool == MotionEvent.TOOL_TYPE_ERASER;
            // A hand resting on the frame while the pen is at the box doesn't move it.
            frameDrag = pen || !penNear;
            if (!frameDrag) return true;
            framePen = pen;
            if (pen) setPenOnFrame(true);
            dragRawX = ev.getRawX();
            dragRawY = ev.getRawY();
            dragFx = fx;
            dragFy = fy;
            // Once, not over and over (EinkFast.keep): that seems to wipe lines just written on the page until NOTE has them in its own picture.
            EinkFast.set(getContext(), true);
        } else if (a == MotionEvent.ACTION_POINTER_DOWN && frameDrag && !framePen) {
            // More fingers: a spread or pinch, not a drag. Put the frame back where it was.
            main.removeCallbacks(dragStep);
            stepQueued = false;
            frameDrag = false;
            EinkFast.set(getContext(), penNear);
            fx = dragFx;
            fy = dragFy;
            placeFrame();
        } else if (a == MotionEvent.ACTION_MOVE && frameDrag) {
            fx = dragFx + ev.getRawX() - dragRawX;
            fy = dragFy + ev.getRawY() - dragRawY;
            if (!stepQueued) {
                stepQueued = true;
                main.postDelayed(dragStep, 40);
            }
        } else if ((a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) && frameDrag) {
            main.removeCallbacks(dragStep);
            stepQueued = false;
            frameDrag = false;
            EinkFast.set(getContext(), penNear);
            boolean moved = Math.hypot(fx - dragFx, fy - dragFy) > 2 * dp;
            placeFrame();
            if (framePen) main.postDelayed(frameLeft, 1500); // if no hover follows, the pen has left
            if (moved) {
                lineLeft = Math.round(fx);
                listener.onPlaced();
            }
        }
        return true;
    }

    /** The frame with its border, on the screen (its window has room for the tab on every side of that). */
    private Rect frameRect() {
        int room = tabRoom();
        return new Rect(frameLp.x + room, frameLp.y + room, frameLp.x + frameLp.width - room, frameLp.y + frameLp.height - room);
    }

    /** The tab, on the screen: in the middle of one of the frame's edges, reaching into its border. */
    private Rect tabRect() { return tabRect(tabSide); }

    private Rect tabRect(int side) {
        Rect f = frameRect();
        int w = Math.round(TAB_W * dp), h = Math.round(TAB_H * dp), over = Math.round(TAB_OVER * dp);
        // In the middle of the part of the edge that's on the screen (the border can reach past it).
        int l = Math.max(0, f.left), t = Math.max(0, f.top), r = Math.min(screenW, f.right), b = Math.min(screenH, f.bottom);
        if (side == RIGHT || side == LEFT) {
            w = Math.min(w, b - t); // along the edge
            int x = side == RIGHT ? f.right - over : f.left + over - h, y = (t + b - w) / 2;
            return new Rect(x, y, x + h, y + w);
        }
        w = Math.min(w, r - l);
        int x = (l + r - w) / 2, y = side == BOTTOM ? f.bottom - over : f.top + over - h;
        return new Rect(x, y, x + w, y + h);
    }

    private int tabRoom() { return Math.round((TAB_H - TAB_OVER) * dp); }

    /**
     * The box stays at the bottom of the screen for as long as the frame is above it. Only once the frame reaches into
     * that place does the box go to the top, and it's back as soon as the frame is out of there.
     * A box moved by hand stays put until the frame crosses that line or is under it.
     */
    private void placeBox() {
        int edge = Math.round(FRAME_LINE * dp); // the border, outside the frame's area; the tab is on the far side (placeTab)
        float line = bottomY() - edge, bottom = fy + frameH();
        // Going back up it must clear the line by a little, so the box doesn't flicker between the two.
        boolean low = frameLow ? bottom > line - 12 * dp : bottom > line;
        boolean crossed = low != frameLow;
        frameLow = low;
        Rect f = new Rect(Math.round(fx), Math.round(fy) - (low ? edge : 0), Math.round(fx + frameW()), Math.round(bottom) + (low ? 0 : edge));
        if (dragged && !crossed && !Rect.intersects(f, rect())) return;
        toItsPlace();
    }

    /**
     * The vertical box stays at the bottom, on the right while the frame's middle is in the left half of the screen,
     * and on the left while it's in the right half (it must be past the middle by a little, so the box doesn't
     * flicker between the two). High on the page the frame passes freely. Lower down there's no room for both
     * in the middle: the frame is kept beside the box, or above it if that's nearer, and once it's
     * pulled past the middle they trade places. What the frame can show on the two sides meets in the middle, so
     * no part of the page is out of reach. A box moved by hand stays put until the frame crosses the middle or is under it.
     */
    private void placeVertical() {
        float past = 12 * dp;
        boolean right = fx + frameW() / 2 - screenW / 2f > (frameRight ? -past : past);
        boolean crossed = right != frameRight;
        frameRight = right;
        if (dragged && !crossed && !Rect.intersects(outer(), rect())) return;
        toItsPlace();
        if (!Rect.intersects(outer(), rect())) return;
        int edge = Math.round(FRAME_LINE * dp), w = Math.round(frameW()), h = Math.round(frameH()); // they touch: the tab is never between the two (placeTab)
        float x = frameRight ? lp.x + boxW + edge : lp.x - edge - w, y = lp.y - edge - h;
        if (!keepRow && y >= 0 && fy - y < Math.abs(fx - x)) fy = y;
        else fx = x;
    }

    private boolean keepRow = false; // the frame moves by the bar's arrows: only sideways out of the box's way

    /** The frame with its black line (vertical), where it's going to be. */
    private Rect outer() {
        int edge = Math.round(FRAME_LINE * dp);
        int l = Math.round(fx), top = Math.round(fy); // rounded as in placeFrame
        return new Rect(l - edge, top - edge, l + Math.round(frameW()) + edge, top + Math.round(frameH()) + edge);
    }

    /** ← and → on the bar: half a frame. Where the vertical box is in the way, on to its other side. */
    private void step(int way) {
        float was = fx, half = screenW / 2f;
        fx += way * frameW() * 0.5f;
        placeFrame();
        if (!vertical || Math.abs(fx - was) > 10 * dp || (way > 0) == frameRight) return;
        fx = half + way * 13 * dp - frameW() / 2; // just past the middle
        placeFrame();
    }

    private void toItsPlace() {
        dragged = false;
        int x = boxX(), y = boxY();
        if (x == lp.x && y == lp.y) return;
        lp.x = x;
        lp.y = y;
        if (!attached) return;
        try {
            wm.updateViewLayout(this, lp);
        } catch (Exception ignored) {
        }
        listener.onRect(blocks());
    }

    // ------------------------------------------------------------------ geometry

    private float frameW() { return boxW / zoom; }
    private float frameH() { return (boxH - barH) / zoom; }

    /** Box point (view) -> screen point under the frame. */
    private float sx(float vx) { return fx + vx / zoom; }
    private float sy(float vy) { return fy + (vy - barH) / zoom; }
    private float vx(float sx) { return (sx - fx) * zoom; }
    private float vy(float sy) { return (sy - fy) * zoom + barH; }

    private static final float FRAME_BORDER = 8; // dp
    private static final float FRAME_LINE = 5.5f; // dp, to the outside of its black line: that touches the box, and the white edge beyond it goes under the box
    private static final float TAB_W = 60, TAB_H = 24, TAB_OVER = 5; // dp; how far it reaches into the border

    private static final int BOTTOM = 0, TOP = 1, RIGHT = 2, LEFT = 3;
    private int tabSide = BOTTOM; // the frame's edge the tab is on
    private final Region catches = new Region(); // the part of the frame's window that catches the pen and fingers

    /**
     * The tab is on the side of the frame that faces away from the box, so the two can sit right next to each other: above
     * it or below it, with the vertical box on its left or right. Close to the edge of the
     * screen, where it would be off it, it's on the opposite side (or, if the box is right there, on an edge beside it). It's drawn in the frame's own window, so the
     * two always move as one.
     */
    private int bestTabSide() {
        Rect f = frameRect(), b = rect();
        int[] order = vertical
                ? new int[] {b.centerX() > f.centerX() ? LEFT : RIGHT, b.centerX() > f.centerX() ? RIGHT : LEFT, TOP, BOTTOM}
                : new int[] {b.centerY() > f.centerY() ? TOP : BOTTOM, b.centerY() > f.centerY() ? BOTTOM : TOP, RIGHT, LEFT};
        for (int side : order) {
            Rect t = tabRect(side);
            int spare = side == tabSide ? 0 : Math.round(6 * dp); // so it doesn't flicker between two
            boolean fits = side == LEFT ? t.left >= spare : side == RIGHT ? t.right <= screenW - spare : side == TOP ? t.top >= spare : t.bottom <= screenH - spare;
            if (fits && !Rect.intersects(t, b)) return side;
        }
        return order[1];
    }

    private void placeTab() {
        tabSide = bestTabSide();
        Rect f = frameRect(), t = tabRect();
        f.offset(-frameLp.x, -frameLp.y);
        t.offset(-frameLp.x, -frameLp.y);
        synchronized (catches) {
            catches.set(f);
            catches.op(t, Region.Op.UNION);
        }
        frame.requestLayout();
        frame.invalidate();
    }

    /** Put the frame at fx, fy (kept on the page), and show what's in it. */
    private void placeFrame() {
        keepFresh();
        fx = Math.max(0, Math.min(screenW - frameW(), fx));
        fy = Math.max(0, Math.min(screenH - frameH(), fy));
        if (vertical) placeVertical(); // the frame may have to make way
        int pad = Math.round(FRAME_BORDER * dp); // the border is outside the area it frames
        int room = pad + tabRoom(); // and the tab's, on whichever side it is
        frameLp.x = Math.round(fx) - room;
        frameLp.y = Math.round(fy) - room;
        frameLp.width = Math.round(frameW()) + 2 * room;
        frameLp.height = Math.round(frameH()) + 2 * room;
        if (attached) {
            try {
                wm.updateViewLayout(frame, frameLp);
            } catch (Exception ignored) {
            }
        }
        frame.invalidate();
        if (!vertical) placeBox();
        placeTab();
        redraw();
    }

    // Bar buttons, left to right (the vertical box has its own order: V_ROWS).
    private static final int B_MOVE = 0, B_UP = 1, B_LEFT = 2, B_RIGHT = 3, B_NEWLINE = 4, B_TOOL = 5, B_SIZE = 6, B_UNDO = 7, B_REDO = 8,
            B_MINUS = 9, B_ZOOM = 10, B_PLUS = 11, B_HEIGHT = 12, B_TURN = 13, B_CLOSE = 14, B_COUNT = 15;
    /** Each starts a new section of the bar: a line is drawn before it. */
    private static final int[] SECTIONS = {B_UP, B_TOOL, B_UNDO, B_MINUS, B_HEIGHT, B_CLOSE};
    /** The vertical box's two rows, eight places each; Pen/Eraser takes two. */
    private static final int V_PLACES = 8;
    private static final int[][] V_ROWS = {
            {B_MOVE, B_UP, B_LEFT, B_RIGHT, B_NEWLINE, B_HEIGHT, B_TURN, B_CLOSE},
            {B_TOOL, B_TOOL, B_SIZE, B_UNDO, B_REDO, B_MINUS, B_ZOOM, B_PLUS}};

    // The list of zooms, opened by the zoom's own button: every one − and + can reach. Whole sizes on the left, halves on the right.
    private static final float ZOOM_MIN = 1.5f, ZOOM_MAX = 6f, ZOOM_STEP = 0.5f;
    private static final int ZOOMS = 10, ZOOM_ROWS = 5, B_ZOOM_ITEM = 100; // B_ZOOM_ITEM + n: the list's item n
    private static final float ITEM_W = 60, ITEM_H = 38; // dp; five rows fit in the smallest box

    // Pen/Eraser: a tap switches between the pen and what was last chosen beside it (the Stroke Eraser at first). Held, it
    // opens a list: the pen, the lasso, then the erasers. Slide to one and lift, or lift and tap one.
    private static final int TOOLS = 6, B_TOOL_ITEM = 200; // B_TOOL_ITEM: the pen; + n: the list's item n
    private static final int T_PEN = 0, T_LASSO = 1;
    private static final int[] TOOL_MODES = {-1, -1, SPOT, STROKE, NOTE_REGION, REGION};
    private static final float TOOL_W = 126; // dp

    private static final int NO_LIST = -1;
    private int openList = NO_LIST; // the button whose list is open: B_ZOOM or B_TOOL

    private RectF toolItem(int n) {
        float w = TOOL_W * dp, h = Math.min(ITEM_H * dp, (boxH - barH - 4 * dp) / TOOLS); // all of them fit in the smallest box too
        float l = Math.max(0, Math.min(boxW - w, button(B_TOOL).left)), t = barH + n * h;
        return new RectF(l, t, l + w, t + h);
    }

    private static String toolName(int n) { return n == T_PEN ? "Pen" : n == T_LASSO ? "Lasso" : ERASER_NAMES[TOOL_MODES[n]]; }

    private int toolNow() { return lasso ? T_LASSO : eraser ? eraserItem() : T_PEN; }

    /** The list's item for the bar's eraser. */
    private int eraserItem() {
        for (int n = T_LASSO + 1; n < TOOLS; n++) if (TOOL_MODES[n] == mainEraser) return n;
        return T_LASSO + 1;
    }

    private void useTool(int n) {
        lasso = n == T_LASSO;
        eraser = n > T_LASSO;
        if (eraser) mainEraser = TOOL_MODES[n];
        if (n != T_PEN) {
            lastLasso = lasso;
            listener.onEraser();
        }
        dropSelection();
        invalidate();
    }

    private static final int HOLD_MS = 500; // as on the toolbar
    private boolean held = false; // this touch has opened the list
    private int over = NO_LIST; // the item it's on now
    private final Runnable hold = this::holdDone;

    private void holdDone() {
        if (!attached || hidden || (downButton != B_TOOL && fingerButton != B_TOOL)) return;
        held = true;
        openList = B_TOOL;
        invalidate();
    }

    private void startHold(int b) {
        main.removeCallbacks(hold);
        held = false;
        over = NO_LIST;
        if (b == B_TOOL && openList != B_TOOL) main.postDelayed(hold, HOLD_MS);
    }

    /** The pen or finger that touched Pen/Eraser moved. */
    private void holdMoved(float x, float y) {
        int b = buttonAt(x, y);
        if (!held) {
            if (b != B_TOOL) main.removeCallbacks(hold); // slid off before the list opened
            return;
        }
        int now = b >= B_TOOL_ITEM ? b : NO_LIST;
        if (now == over) return;
        over = now;
        invalidate();
    }

    /** It lifted (or was taken away). True: this touch had opened the list, so it isn't a tap. */
    private boolean holdEnded(boolean up, float x, float y) {
        main.removeCallbacks(hold);
        if (!held) return false;
        held = false;
        over = NO_LIST;
        int b = up ? buttonAt(x, y) : NO_LIST;
        if (b >= B_TOOL_ITEM) tapButton(b);
        else invalidate(); // the list stays, to tap one
        return true;
    }

    /** The zoom of the list's item n: 2 to 6 down the left column, 1.5 to 5.5 down the right. */
    private static float zoomOf(int n) {
        return 2 + n % ZOOM_ROWS - n / ZOOM_ROWS * ZOOM_STEP;
    }

    private RectF zoomItem(int n) {
        RectF b = button(B_ZOOM);
        float w = ITEM_W * dp, h = ITEM_H * dp, l = b.centerX() - w + n / ZOOM_ROWS * w, t = barH + n % ZOOM_ROWS * h;
        return new RectF(l, t, l + w, t + h);
    }

    private RectF button(int b) {
        if (vertical) {
            float w = boxW / (float) V_PLACES, h = barH / (float) V_ROWS.length;
            RectF at = null;
            for (int r = 0; r < V_ROWS.length; r++) {
                for (int i = 0; i < V_PLACES; i++) {
                    if (V_ROWS[r][i] != b) continue;
                    if (at == null) at = new RectF(i * w, r * h, (i + 1) * w, (r + 1) * h);
                    else at.right = (i + 1) * w;
                }
            }
            return at;
        }
        float w = boxW / (float) (B_COUNT + 1); // Pen/Eraser takes two places, for its longest name
        return new RectF((b > B_TOOL ? b + 1 : b) * w, 0, (b >= B_TOOL ? b + 2 : b + 1) * w, barH);
    }

    private int buttonAt(float x, float y) {
        if (y > barH) {
            if (openList == B_ZOOM) for (int n = 0; n < ZOOMS; n++) if (zoomItem(n).contains(x, y)) return B_ZOOM_ITEM + n;
            if (openList == B_TOOL) for (int n = 0; n < TOOLS; n++) if (toolItem(n).contains(x, y)) return B_TOOL_ITEM + n;
            if (openList == NO_LIST && selectionReady()) for (int b = B_COPY; b <= B_DELETE; b++) if (selectionButton(b).contains(x, y)) return b;
            return -1;
        }
        for (int b = 0; b < B_COUNT; b++) if (button(b).contains(x, y)) return b;
        return -1;
    }

    // ------------------------------------------------------------------ drawing

    /** Ink of a width on the page (screen px), magnified. */
    private void inkFor(float px, int argb, boolean marker) {
        ink.setColor(marker ? (argb & 0x00FFFFFF) | 0x88000000 : argb);
        ink.setStrokeCap(marker ? Paint.Cap.BUTT : Paint.Cap.ROUND);
        ink.setStrokeWidth(px > 0 ? Math.max(1f, px * zoom) : 2 * dp);
    }

    /** Draw the magnified page and everything written since into the cache (its top is the bar's lower edge). only: just there, in view pixels (null: all of it). */
    private void drawCache(Rect only) {
        int w = boxW, h = boxH - barH;
        if (w <= 0 || h <= 0) return;
        if (cache == null || cache.getWidth() != w || cache.getHeight() != h) {
            if (cache != null) cache.recycle();
            cache = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        }
        Canvas c = new Canvas(cache);
        if (only != null) c.clipRect(only.left, only.top - barH, only.right, only.bottom - barH);
        c.drawRect(0, 0, w, h, white);
        if (page != null) {
            c.save();
            c.scale(zoom, zoom);
            c.translate(-fx, -fy);
            float s = screenW / (float) page.getWidth(); // picture pixels -> screen pixels
            c.scale(s, s);
            c.drawBitmap(page, 0, 0, bmp);
            c.restore();
        } else {
            c.drawText(message != null ? message : "Loading the page\u2026", w / 2f, h / 2f, text);
        }
        c.translate(0, -barH);
        RectF seen = only == null ? new RectF(fx, fy, fx + frameW(), fy + frameH()) : new RectF(sx(only.left), sy(only.top), sx(only.right), sy(only.bottom));
        for (Mark m : marks) if (RectF.intersects(seen, m.box)) drawMark(c, m); // the others are outside the frame
        if (only == null) cacheDirty = false;
    }

    private void drawMark(Canvas c, Mark m) {
        if (m.outline == null) {
            inkFor(m.width, m.argb, m.marker);
            drawPoly(c, m.pts, ink, true);
            return;
        }
        Path path = new Path();
        path.setFillType(Path.FillType.EVEN_ODD); // the parts inside others are the holes of loops
        for (float[] p : m.outline) {
            if (p.length < 6) continue;
            path.moveTo(vx(p[0]), vy(p[1]));
            for (int i = 2; i + 1 < p.length; i += 2) path.lineTo(vx(p[i]), vy(p[i + 1]));
            path.close();
        }
        shapeInk.setColor(m.marker ? (m.argb & 0x00FFFFFF) | 0x88000000 : m.argb);
        c.drawPath(path, shapeInk);
    }

    /** Which eraser the stylus button and the pen's eraser end are: the same as on the page. The bar's own is chosen on the bar. */
    void setErasers(int button, int end) {
        buttonEraser = button;
        endEraser = end;
    }

    private static final String[] ERASER_NAMES = {"Spot", "Stroke", "Spot-region", "Region"};

    /** A line is drawn around what goes, and it goes when the pen lifts. */
    private boolean circles() { return eraseMode == REGION || eraseMode == NOTE_REGION; }

    /**
     * Where the name of the eraser in use goes, while it erases: above its ring, or above where a region eraser's line
     * began; below it near the top. Always inside the box.
     */
    private RectF nameRect() {
        int n = circles() ? 2 : cur.size();
        float x = cur.get(n - 2), y = cur.get(n - 1), off = (circles() ? 0 : rubRadius()) + 8 * dp;
        float w = nameText.measureText(ERASER_NAMES[eraseMode]) + 10 * dp, h = 22 * dp;
        float left = Math.max(3 * dp, Math.min(boxW - w - 3 * dp, x - w / 2));
        float top = y - off - h;
        if (top < barH + 2 * dp) top = y + off;
        top = Math.max(barH + 2 * dp, Math.min(boxH - h - 3 * dp, top));
        return new RectF(left, top, left + w, top + h);
    }

    private void drawName(Canvas c) {
        if (strokeByButton && HostLog.buttonDouble) return; // pressed twice: it's the lasso, and erases nothing
        RectF r = nameRect();
        c.drawRoundRect(r, 5 * dp, 5 * dp, white); // readable over the writing
        Paint.FontMetrics fm = nameText.getFontMetrics();
        c.drawText(ERASER_NAMES[eraseMode], r.centerX(), r.centerY() - (fm.ascent + fm.descent) / 2, nameText);
        nameAt = r;
    }

    private RectF nameAt = null; // where it was drawn last

    private void invalidateName() {
        RectF r = nameRect();
        if (nameAt != null) r.union(nameAt);
        invalidate(new Rect((int) r.left - 2, (int) r.top - 2, (int) r.right + 3, (int) r.bottom + 3));
    }

    /** How far the eraser reaches (as in src/magwrite.ts), in the box. */
    private float rubRadius() { return screenW / 1404f * 11.8f * zoom * (eraseMode == SPOT ? 0.8f : 1f); }

    // While rubbing, the path since the last report goes out every 40 ms, so strokes vanish right away.
    private int rubSent = 0;
    private long rubAt = 0;

    private void reportRub() {
        if (circles() || (strokeByButton && HostLog.buttonDouble)) return; // erases when the pen lifts
        long now = SystemClock.uptimeMillis();
        if (now - rubAt < 40) return;
        int from = Math.max(0, rubSent - 2); // joined to the last report
        float[] xy = new float[cur.size() - from];
        for (int i = 0; i + 1 < xy.length; i += 2) {
            xy[i] = sx(cur.get(from + i));
            xy[i + 1] = sy(cur.get(from + i + 1));
        }
        rubSent = cur.size();
        rubAt = now;
        listener.onRub(xy, eraseMode);
    }

    /** Add a finished stroke to the cache, without drawing the rest of it again. */
    private void bake(Mark m) {
        if (cacheDirty || cache == null) return; // drawn whole next time, with this stroke
        Canvas c = new Canvas(cache);
        c.translate(0, -barH);
        drawMark(c, m);
    }

    /** Redraw just where the stroke's new points are (from index `from` in cur). */
    private void invalidateFrom(int from) {
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        for (int i = Math.max(0, from - 2); i + 1 < cur.size(); i += 2) { // joined to the last point drawn
            minX = Math.min(minX, cur.get(i)); maxX = Math.max(maxX, cur.get(i));
            minY = Math.min(minY, cur.get(i + 1)); maxY = Math.max(maxY, cur.get(i + 1));
        }
        if (minX > maxX) return;
        if (strokeErases) invalidateName();
        int pad = (int) Math.ceil(strokeErases ? rubRadius() + 2 * dp : Math.max(8 * dp, penPx * zoom)) + 3;
        invalidate(new Rect((int) minX - pad, (int) minY - pad, (int) maxX + pad, (int) maxY + pad));
    }

    // To look into problems: from the pen's point to the box drawing it (the screen itself comes after that).
    private long pointAt = 0, lagSum = 0, lagMax = 0, lagCount = 0;
    private boolean onGpu = false;

    String timing() {
        if (lagCount == 0) return "nothing written yet";
        return lagSum / lagCount + " ms on average, " + lagMax + " ms at most, " + lagCount + " updates, drawn by the " + (onGpu ? "GPU" : "CPU");
    }

    @Override
    protected void onDraw(Canvas c) {
        c.drawRect(0, 0, boxW, boxH, white);
        if (cacheDirty || cache == null) drawCache(null);
        if (cache != null) c.drawBitmap(cache, 0, barH, null);
        if (drawing && !cur.isEmpty()) {
            // The stroke being written, or the eraser's path.
            c.save();
            c.clipRect(0, barH, boxW, boxH);
            if (loops) {
                c.drawPath(live, dash);
            } else if (strokeErases && circles()) {
                drawName(c); // under the line, which it must not break
                c.drawPath(live, mesh); // the line being drawn around what goes
            } else if (strokeErases) {
                // Only a ring, the size of what it erases, so the strokes can be seen going.
                int n = cur.size();
                rub.setStrokeWidth(2 * dp);
                c.drawCircle(cur.get(n - 2), cur.get(n - 1), rubRadius(), rub);
                drawName(c);
            } else {
                inkFor(penPx * thin(), penArgb, penMarker);
                c.drawPath(live, ink);
            }
            c.restore();
        }
        drawSelection(c);
        if (onPage != null && onPage.inks() && onPage.pts.size() > 1) { // the line being written on the page itself
            c.save();
            c.clipRect(0, barH, boxW, boxH);
            inkFor(penPx, penArgb, penMarker);
            drawPoly(c, onPage.points(), ink, true);
            c.restore();
        }
        if (drawing && pointAt > 0) {
            lagSum += SystemClock.uptimeMillis() - pointAt;
            lagMax = Math.max(lagMax, SystemClock.uptimeMillis() - pointAt);
            lagCount++;
            pointAt = 0;
            onGpu = c.isHardwareAccelerated();
        }
        c.drawLine(0, barH, boxW, barH, line);
        c.drawRoundRect(new RectF(0.75f * dp, 0.75f * dp, boxW - 0.75f * dp, boxH - 0.75f * dp), 8 * dp, 8 * dp, line);
        String[] labels = {"\u2725", "\u2191", "\u2190", "\u2192", "\u21B5", toolName(toolNow()), "", "", "", "\u2212", zoomLabel(zoom), "+", new String[]{"S", "M", "L"}[height], "", "\u2715"};
        for (int b = 0; b < B_COUNT; b++) {
            RectF r = button(b);
            if (b == B_SIZE) { // a thick line: the pen is magnified too; a thin one: its real size
                bar.setStrokeWidth((realPen ? 1.5f : 7) * dp);
                c.drawLine(r.centerX() - 13 * dp, r.centerY(), r.centerX() + 13 * dp, r.centerY(), bar);
                continue;
            }
            if (b == B_UNDO || b == B_REDO) {
                drawTurn(c, r.centerX(), r.centerY(), b == B_REDO, b == B_REDO ? canRedo : canUndo);
                continue;
            }
            if (b == B_TURN) {
                drawShapes(c, r.centerX(), r.centerY());
                continue;
            }
            label(c, labels[b], b == B_ZOOM ? r.centerX() - 7 * dp : r.centerX(), r.centerY() - (b == B_TOOL ? 6 * dp : 0));
            if (b == B_ZOOM) { // a small arrow: it opens a list
                float x = r.centerX() + (7 + text.measureText(labels[b]) / 2 / dp) * dp, y = r.centerY();
                Path arrow = new Path();
                arrow.moveTo(x - 5 * dp, y - 3 * dp);
                arrow.lineTo(x + 5 * dp, y - 3 * dp);
                arrow.lineTo(x, y + 4 * dp);
                arrow.close();
                c.drawPath(arrow, text);
            }
            if (b == B_TOOL) {
                c.drawRoundRect(new RectF(r.left + 4 * dp, r.top + 5 * dp, r.right - 4 * dp, r.bottom - 5 * dp), 6 * dp, 6 * dp, line);
                float size = text.getTextSize();
                text.setTextSize(10 * dp);
                label(c, "Tap or Hold", r.centerX(), r.centerY() + 9 * dp);
                text.setTextSize(size);
                float x = r.right - 8 * dp, y = r.bottom - 9 * dp; // the toolbar's mark for more options, when held
                Path corner = new Path();
                corner.moveTo(x, y);
                corner.lineTo(x - 7 * dp, y);
                corner.lineTo(x, y - 7 * dp);
                corner.close();
                c.drawPath(corner, text);
            }
        }
        for (int b : SECTIONS) {
            RectF r = button(b);
            if (r.left > 0) c.drawLine(r.left, r.top + 9 * dp, r.left, r.bottom - 9 * dp, line);
        }
        if (vertical) { // between the two rows
            line.setColor(0xFFAAAAAA);
            c.drawLine(9 * dp, barH / 2f, boxW - 9 * dp, barH / 2f, line);
            line.setColor(0xFF000000);
        }
        if (openList == B_ZOOM) drawList(c, B_ZOOM_ITEM, ZOOMS);
        if (openList == B_TOOL) drawList(c, B_TOOL_ITEM, TOOLS);
        if (notice != null) {
            float w = text.measureText(notice) / 2 + 16 * dp, y = boxH - 30 * dp;
            RectF r = new RectF(boxW / 2f - w, y - 18 * dp, boxW / 2f + w, y + 18 * dp);
            c.drawRoundRect(r, 8 * dp, 8 * dp, white);
            c.drawRoundRect(r, 8 * dp, 8 * dp, line);
            label(c, notice, r.centerX(), y);
        }
    }

    // Undo and Redo: gray while there's nothing to undo or redo.
    private boolean canUndo = false, canRedo = false;

    void setSteps(boolean undo, boolean redo) {
        if (undo == canUndo && redo == canRedo) return;
        canUndo = undo;
        canRedo = redo;
        invalidate((int) button(B_UNDO).left, 0, (int) button(B_REDO).right + 1, barH);
    }

    /** An upright box and a lying one, sharing a corner: the one in use black and in front, the other gray. */
    private void drawShapes(Canvas c, float x, float y) {
        RectF up = new RectF(x - 11 * dp, y - 11 * dp, x, y + 11 * dp), flat = new RectF(x - 11 * dp, y, x + 11 * dp, y + 11 * dp);
        for (int i = 0; i < 2; i++) {
            RectF r = (i == 1) == vertical ? up : flat;
            if (i == 1) c.drawRoundRect(r, 2 * dp, 2 * dp, white);
            bar.setColor(i == 1 ? 0xFF000000 : 0xFFAAAAAA);
            bar.setStrokeWidth((i == 1 ? 2.5f : 2) * dp);
            c.drawRoundRect(r, 2 * dp, 2 * dp, bar);
        }
        bar.setColor(0xFF000000);
    }

    /** A curved arrow: back to the left (undo), or the same to the right (redo). */
    private void drawTurn(Canvas c, float x, float y, boolean right, boolean on) {
        c.save();
        c.translate(x, y);
        if (right) c.scale(-1, 1);
        int argb = on ? 0xFF000000 : 0xFFAAAAAA;
        bar.setColor(argb);
        bar.setStrokeWidth(2.5f * dp);
        Path p = new Path();
        p.moveTo(-6 * dp, -4 * dp);
        p.lineTo(4 * dp, -4 * dp);
        p.arcTo(new RectF(-2 * dp, -4 * dp, 10 * dp, 8 * dp), -90, 180, false);
        p.lineTo(-5 * dp, 8 * dp);
        c.drawPath(p, bar);
        bar.setColor(0xFF000000);
        Path head = new Path();
        head.moveTo(-12 * dp, -4 * dp);
        head.lineTo(-5 * dp, -10 * dp);
        head.lineTo(-5 * dp, 2 * dp);
        head.close();
        shapeInk.setColor(argb);
        c.drawPath(head, shapeInk);
        c.restore();
    }

    private String notice; // a short message over the box's contents
    private final Runnable noticeOver = () -> setNotice(null);

    void setNotice(String m) {
        main.removeCallbacks(noticeOver);
        notice = m;
        if (m != null) main.postDelayed(noticeOver, 3000);
        invalidate();
    }

    private void drawList(Canvas c, int first, int count) {
        boolean zooms = first == B_ZOOM_ITEM;
        RectF all = zooms ? zoomItem(0) : toolItem(0);
        all.union(zooms ? zoomItem(count - 1) : toolItem(count - 1));
        c.drawRect(all, white);
        for (int n = 0; n < count; n++) {
            RectF r = zooms ? zoomItem(n) : toolItem(n);
            if (zooms ? zoomOf(n) == zoom : n == toolNow()) { // the one in use: white on black
                c.drawRoundRect(new RectF(r.left + 4 * dp, r.top + 4 * dp, r.right - 4 * dp, r.bottom - 4 * dp), 6 * dp, 6 * dp, text);
                text.setColor(0xFFFFFFFF);
            }
            label(c, zooms ? zoomLabel(zoomOf(n)) : toolName(n), r.centerX(), r.centerY());
            text.setColor(0xFF000000);
            if (first + n == over) c.drawRoundRect(new RectF(r.left + 2 * dp, r.top + 2 * dp, r.right - 2 * dp, r.bottom - 2 * dp), 7 * dp, 7 * dp, thick());
        }
        c.drawRect(all, line);
    }

    private Paint thick() {
        bar.setStrokeWidth(3 * dp);
        return bar;
    }

    /** Text with its middle at x, y. */
    private void label(Canvas c, String s, float x, float y) {
        Paint.FontMetrics fm = text.getFontMetrics();
        c.drawText(s, x, y - (fm.ascent + fm.descent) / 2, text);
    }

    private static String zoomLabel(float zoom) {
        return (zoom == Math.floor(zoom) ? String.valueOf((int) zoom) : String.valueOf(zoom)) + "\u00D7";
    }

    /** screen: points are screen pixels (stored strokes); else view pixels (the stroke being written). */
    private void drawPoly(Canvas c, float[] p, Paint paint, boolean screen) {
        if (p.length < 2) return;
        Path path = new Path();
        path.moveTo(screen ? vx(p[0]) : p[0], screen ? vy(p[1]) : p[1]);
        for (int i = 2; i + 1 < p.length; i += 2) path.lineTo(screen ? vx(p[i]) : p[i], screen ? vy(p[i + 1]) : p[i + 1]);
        if (p.length == 2) path.lineTo((screen ? vx(p[0]) : p[0]) + 0.5f, screen ? vy(p[1]) : p[1]);
        c.drawPath(path, paint);
    }

    // ------------------------------------------------------------------ touch

    private int downButton = -1;
    private float downRawX, downRawY;
    private int downLpX, downLpY;
    private boolean strokeErases = false; // the stroke being made is an eraser's
    private int eraseMode = STROKE; // which one
    private boolean strokeByButton = false; // made with the stylus button held

    private static boolean buttonHeld(MotionEvent ev) {
        return (ev.getButtonState() & (MotionEvent.BUTTON_STYLUS_PRIMARY | MotionEvent.BUTTON_STYLUS_SECONDARY)) != 0;
    }

    // Buttons with a finger. Not while the pen is at the box, and only with a single
    // finger, so a hand resting on the bar while writing presses nothing.
    private int fingerButton = -1;

    private boolean onFingerTouch(MotionEvent ev) {
        int a = ev.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) {
            fingerButton = !penNear ? buttonAt(ev.getX(), ev.getY()) : -1;
            startHold(fingerButton);
            if (openList != NO_LIST && !penNear && fingerButton < 0) closeList();
            downRawX = ev.getRawX();
            downRawY = ev.getRawY();
            downLpX = lp.x;
            downLpY = lp.y;
            return true;
        }
        if (fingerButton < 0) return true;
        if (a == MotionEvent.ACTION_MOVE && fingerButton == B_MOVE && !penNear) {
            moveBox(ev);
            return true;
        }
        if (a == MotionEvent.ACTION_MOVE && fingerButton == B_TOOL && !penNear) {
            holdMoved(ev.getX(), ev.getY());
            return true;
        }
        boolean up = a == MotionEvent.ACTION_UP;
        if (up || a == MotionEvent.ACTION_CANCEL || a == MotionEvent.ACTION_POINTER_DOWN || penNear) {
            int b = fingerButton;
            fingerButton = -1;
            if (b == B_MOVE) {
                dragged = true;
                listener.onRect(blocks());
            } else if (b == B_TOOL && holdEnded(up && !penNear, ev.getX(), ev.getY())) {
                return true;
            } else if (up && !penNear && buttonAt(ev.getX(), ev.getY()) == b) {
                tapButton(b);
            }
        }
        return true;
    }

    /** Drag the box to where the pen or finger has moved since it touched the move button. */
    private void moveBox(MotionEvent ev) {
        keepFresh();
        lp.x = Math.max(0, Math.min(screenW - boxW, downLpX + Math.round(ev.getRawX() - downRawX)));
        lp.y = Math.max(0, Math.min(screenH - boxH, downLpY + Math.round(ev.getRawY() - downRawY)));
        try {
            wm.updateViewLayout(this, lp);
        } catch (Exception ignored) {
        }
        if (bestTabSide() != tabSide) placeTab(); // the box may be on another side of the frame now
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        OwnTouches.note(ev);
        int a = ev.getActionMasked();
        int tool = ev.getToolType(0);
        // Only the pen writes (a resting hand can't). A finger can use the bar's buttons.
        if (tool != MotionEvent.TOOL_TYPE_STYLUS && tool != MotionEvent.TOOL_TYPE_ERASER) return onFingerTouch(ev);
        fingerButton = -1;
        float x = ev.getX(), y = ev.getY();
        if (a == MotionEvent.ACTION_DOWN) {
            setPenNear(true);
            downButton = buttonAt(x, y);
            startHold(downButton);
            downRawX = ev.getRawX();
            downRawY = ev.getRawY();
            downLpX = lp.x;
            downLpY = lp.y;
            if (downButton >= 0) setPenOnFrame(true);
            if (downButton >= 0 && downButton != B_MOVE) pressLeaves(); // a press can slide off the box too (the pen button's list is slid to)
            if (openList != NO_LIST && downButton < 0) {
                closeList(); // a tap beside the list only closes it: no ink
            } else if (downButton < 0 && y > barH && lasso && tool == MotionEvent.TOOL_TYPE_STYLUS && !buttonHeld(ev) && grab(ev)) {
                // it holds what's selected (or that is still being moved)
            } else if (downButton < 0 && y > barH) {
                drawing = true;
                boolean end = tool == MotionEvent.TOOL_TYPE_ERASER;
                strokeByButton = !end && buttonHeld(ev);
                strokeErases = eraser || end || strokeByButton;
                loops = lasso && !strokeErases;
                dropSelection();
                eraseMode = end ? endEraser : strokeByButton ? buttonEraser : mainEraser;
                nameAt = null;
                cur.clear();
                curP.clear();
                live.rewind();
                EinkFast.set(getContext(), true); // on already if the pen hovered first
                requestUnbufferedDispatch(ev); // points as they come, not once per screen update
                addPoint(x, y, ev.getPressure());
                pointAt = ev.getEventTime();
                invalidateFrom(0);
                rubSent = 0;
                rubAt = 0;
                if (strokeErases) reportRub();
            }
            return true;
        }
        if (a == MotionEvent.ACTION_MOVE) {
            if (holding) {
                nearTheEdge(x, y);
                dragTo(x, y);
            } else if (drawing) {
                if (!strokeErases && buttonHeld(ev) && ev.getEventTime() - ev.getDownTime() < 150) {
                    // Android can report the button a moment after the pen touches.
                    strokeByButton = strokeErases = true;
                    loops = false;
                    eraseMode = buttonEraser;
                }
                nearTheEdge(x, y);
                int from = cur.size();
                for (int h = 0; h < ev.getHistorySize(); h++) addPoint(ev.getHistoricalX(h), ev.getHistoricalY(h), ev.getHistoricalPressure(h));
                addPoint(x, y, ev.getPressure());
                if (pointAt == 0) pointAt = ev.getEventTime(); // the oldest point not drawn yet
                invalidateFrom(from);
                if (strokeErases) reportRub();
            } else if (downButton == B_MOVE) {
                moveBox(ev);
            } else if (downButton == B_TOOL) {
                holdMoved(x, y);
            }
            return true;
        }
        if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
            boolean up = a == MotionEvent.ACTION_UP;
            if (leaving) {
                leaving = false;
                main.postDelayed(stayed, 60);
            }
            if (holding) {
                dropped(up);
            } else if (drawing) {
                drawing = false;
                if (up || strokeErases) finishStroke(); // what was rubbed is gone from the box already
                else invalidate();
                cur.clear();
                curP.clear();
                live.rewind();
                pointAt = 0;
                Runnable ready = pageReady;
                pageReady = null;
                if (ready != null) ready.run();
            } else if (downButton == B_MOVE) {
                dragged = true;
                listener.onRect(blocks());
                main.postDelayed(frameLeft, 1500);
            } else if (downButton == B_TOOL && holdEnded(up, x, y)) {
                // the list was opened by this touch
            } else if (up && downButton >= 0 && buttonAt(x, y) == downButton) {
                tapButton(downButton);
            }
            if (downButton >= 0 && downButton != B_MOVE && penOnFrame) main.postDelayed(frameLeft, 400); // if no hover follows, the pen has left
            downButton = -1;
            // If no hover follows, the pen has left.
            main.removeCallbacks(penLeft);
            main.postDelayed(penLeft, 1500);
            return true;
        }
        return true;
    }

    // A stroke that goes on past the box would leave ink on the page there (or erase it), since only the
    // box itself is blocked. So the whole page is, from just before the edge until the stroke ends.
    private boolean leaving = false;
    private final Runnable stayed = this::stay;

    private void stay() { listener.onLeaving(false); }

    private void nearTheEdge(float x, float y) {
        if (!leaving && nearEdge(x, y)) pressLeaves();
    }

    /** No ink on the page beside the box until the pen is lifted. */
    private void pressLeaves() {
        leaving = true;
        main.removeCallbacks(stayed);
        listener.onLeaving(true);
    }

    /** The box goes away: its stroke may never be told to end. */
    private void stopLeaving() {
        leaving = false;
        main.removeCallbacks(stayed);
        listener.onLeaving(false);
    }

    private boolean nearEdge(float x, float y) {
        float e = 24 * dp;
        return x < e || x > boxW - e || y < barH || y > boxH - e;
    }

    // ------------------------------------------------------------------ the lasso
    //
    // A loop is drawn around handwriting; src/magwrite.ts finds out what's in it (select()). That gets a dashed box, with Copy
    // and Delete beside it, and can be dragged with the pen. It shows where it's dragged to at once, and stays shown there
    // until the page has it. Everything here is in screen pixels on the page, so the frame may move meanwhile.

    private static final int B_COPY = 300, B_DELETE = 301; // the buttons beside the selection
    private static final float SEL_W = 84, SEL_H = 38; // dp, each of them
    private static final float SEL_PAD = 6; // dp, from the writing to the dashed line
    private static final long SEL_WAIT = 15000; // no answer for this long: it can be used again

    private static final class Selection {
        final RectF box; // around the writing, with its width
        final List<Mark> marks;
        float dx = 0, dy = 0; // how far it's dragged
        long busyAt = 0; // it was sent to the page then; 0: it's there
        Selection(RectF box, List<Mark> marks) {
            this.box = box;
            this.marks = marks;
        }
        RectF now() { return new RectF(box.left + dx, box.top + dy, box.right + dx, box.bottom + dy); }
    }

    private Selection sel;
    private int loopNo = 0; // the newest loop; answers about older ones don't count
    private float[] loop; // the loop just drawn, until it's known what is in it
    private boolean loops = false; // the stroke being made is a loop
    private boolean holding = false; // the pen has hold of the selection
    private float holdX, holdY;

    private boolean selectionBusy() { return sel != null && sel.busyAt > 0 && SystemClock.uptimeMillis() - sel.busyAt < SEL_WAIT; }

    /** Its buttons show, and can be tapped. */
    private boolean selectionReady() { return sel != null && !holding && !selectionBusy() && RectF.intersects(sel.now(), new RectF(fx, fy, fx + frameW(), fy + frameH())); }

    /** Nothing is selected any more. */
    private void dropSelection() {
        loopNo++;
        holding = false;
        if (sel == null && loop == null) return;
        sel = null;
        loop = null;
        invalidate();
    }

    /** The pen is taken away in the middle of a drag: it goes back to where it was. */
    private void letGo() {
        if (!holding) return;
        holding = false;
        sel.dx = sel.dy = 0;
    }

    private void loopDrawn(float[] scr) {
        invalidate();
        RectF all = new Mark(scr, 0, 0, false, 0).box;
        if (Math.max(all.width() - 8, all.height() - 8) * zoom < 12 * dp) return; // a tap: it only lets go of what was selected
        loop = scr;
        listener.onLoop(loopNo, scr);
    }

    /** What loop no holds: a box around it (screen pixels), and its strokes to show while it's dragged. Null: nothing (any more). */
    void select(int no, RectF box, List<float[]> pts, float[] widths, int[] argb, boolean[] marker) {
        if (no != loopNo) return;
        loop = null;
        holding = false;
        sel = null;
        if (box != null) {
            List<Mark> list = new ArrayList<>();
            for (int i = 0; i < pts.size(); i++) list.add(new Mark(pts.get(i), widths[i], argb[i], marker[i], 0));
            sel = new Selection(box, list);
        }
        invalidate();
    }

    /** The dashed box, in the view. */
    private RectF selectionRect() {
        RectF b = sel.now();
        float pad = SEL_PAD * dp;
        return new RectF(vx(b.left) - pad, vy(b.top) - pad, vx(b.right) + pad, vy(b.bottom) + pad);
    }

    /** Copy and Delete: side by side above the dashed box, below it where there's no room, or else over its top. */
    private RectF selectionButton(int b) {
        RectF at = selectionRect();
        float w = SEL_W * dp, h = SEL_H * dp, gap = 6 * dp;
        float l = Math.max(gap, Math.min(boxW - 2 * w - gap, (Math.max(0, at.left) + Math.min(boxW, at.right)) / 2 - w));
        float t = at.top - gap - h;
        if (t < barH + gap) t = at.bottom + gap;
        if (t + h > boxH - gap) t = barH + gap;
        l += (b - B_COPY) * w;
        return new RectF(l, t, l + w, t + h);
    }

    /** The pen touches the box's contents, with the lasso in use. False: a new loop begins. */
    private boolean grab(MotionEvent ev) {
        if (sel == null) return false;
        if (selectionBusy()) return true; // it's being moved: a moment
        if (!selectionRect().contains(ev.getX(), ev.getY())) return false;
        holding = true;
        sel.busyAt = 0;
        holdX = ev.getX();
        holdY = ev.getY();
        EinkFast.set(getContext(), true);
        invalidate();
        return true;
    }

    private void dragTo(float x, float y) {
        x = Math.max(0, Math.min(boxW, x));
        y = Math.max(barH, Math.min(boxH, y));
        // It stays on the page.
        sel.dx = Math.max(-sel.box.left, Math.min(screenW - sel.box.right, (x - holdX) / zoom));
        sel.dy = Math.max(-sel.box.top, Math.min(screenH - sel.box.bottom, (y - holdY) / zoom));
        invalidate();
    }

    private void dropped(boolean up) {
        holding = false;
        if (!up || Math.hypot(sel.dx, sel.dy) * zoom < 3 * dp) {
            sel.dx = sel.dy = 0;
        } else {
            sel.busyAt = SystemClock.uptimeMillis();
            listener.onSelectionPut(loopNo, false, sel.dx, sel.dy);
        }
        invalidate();
    }

    private void selectionTapped(boolean copy) {
        if (!selectionReady()) return;
        sel.busyAt = SystemClock.uptimeMillis();
        if (copy) {
            // A little to the right and down, or the other way where that would be outside the frame.
            float by = 16 * dp / zoom;
            listener.onSelectionPut(loopNo, true, sel.box.right + by <= fx + frameW() ? by : sel.box.left - by >= 0 ? -by : 0, sel.box.bottom + by <= fy + frameH() ? by : sel.box.top - by >= 0 ? -by : 0);
        } else {
            listener.onSelectionDelete(loopNo);
        }
        invalidate();
    }

    private void drawSelection(Canvas c) {
        if (loop == null && sel == null) return;
        c.save();
        c.clipRect(0, barH, boxW, boxH);
        if (loop != null) drawPoly(c, loop, dash, true);
        if (sel != null) {
            if (sel.dx != 0 || sel.dy != 0) {
                for (Mark m : sel.marks) { // gone from where it was
                    inkFor(m.width * 1.5f + 6, 0xFFFFFFFF, false);
                    drawPoly(c, m.pts, ink, true);
                }
                c.save();
                c.translate(sel.dx * zoom, sel.dy * zoom);
                for (Mark m : sel.marks) drawMark(c, m);
                c.restore();
            }
            RectF at = selectionRect();
            Path p = new Path();
            p.addRect(at.left, at.top, at.right, at.bottom, Path.Direction.CW);
            c.drawPath(p, dash);
            if (selectionReady()) {
                for (int b = B_COPY; b <= B_DELETE; b++) {
                    RectF r = selectionButton(b);
                    r.inset(3 * dp, 2 * dp);
                    c.drawRoundRect(r, 7 * dp, 7 * dp, white);
                    c.drawRoundRect(r, 7 * dp, 7 * dp, line);
                    label(c, b == B_COPY ? "Copy" : "Delete", r.centerX(), r.centerY());
                }
            }
        }
        c.restore();
    }

    // ------------------------------------------------------------------ the pen on the page itself
    //
    // What is written on the page shows in the box as it's written, and what is erased there goes from
    // the box when the pen lifts, long before NOTE's new picture of the page is ready. The pen is
    // followed through CaptureMonitor; NOTE's log then tells whether the stroke was one, and of what
    // (HostLog). If it was none (a tap on one of NOTE's menus), it goes from the box again.

    private static final int PEN = 0, NO_TOOL = -1, ERASERS = 10; // ERASERS + SPOT, STROKE or REGION
    private int pageTool = NO_TOOL; // what the pen's tip does on the page

    void setPageTool(int tool) { pageTool = tool; }

    private static final class PagePoint {
        final int action, tool;
        final float x, y;
        final boolean button;
        final long began;
        PagePoint(int action, int tool, float x, float y, boolean button, long began) {
            this.action = action;
            this.tool = tool;
            this.x = x;
            this.y = y;
            this.button = button;
            this.began = began;
        }
    }

    private static final class PageStroke {
        final long began;
        final List<Float> pts = new ArrayList<>();
        int does; // PEN, or ERASERS + which one
        int trail = -1; // the pen service's type for it (-1: not told yet)
        Mark mark; // once it's written
        PageStroke(long began, int does) {
            this.began = began;
            this.does = does;
        }
        boolean inks() { return does == PEN; }
        float[] points() {
            float[] p = new float[pts.size()];
            for (int i = 0; i < p.length; i++) p[i] = pts.get(i);
            return p;
        }
    }

    private final List<PagePoint> pageIn = new ArrayList<>(); // from the capture thread
    private boolean pageStepQueued = false;
    private PageStroke onPage; // being made now
    private final List<PageStroke> ended = new ArrayList<>(); // not told yet what they were
    private int pageNo = 0; // counts down
    private boolean trailsWork = false; // NOTE's log has told of a stroke, so it tells of every one
    int pageShown = 0, pageDropped = 0; // to look into problems

    /** A pen touch anywhere on the screen (on the capture thread). */
    void pagePen(MotionEvent ev, int a, int tool) {
        penSeenAt = SystemClock.uptimeMillis();
        if (a != MotionEvent.ACTION_DOWN && a != MotionEvent.ACTION_MOVE && a != MotionEvent.ACTION_UP && a != MotionEvent.ACTION_CANCEL) return;
        synchronized (pageIn) {
            for (int h = 0; h < ev.getHistorySize(); h++) {
                pageIn.add(new PagePoint(MotionEvent.ACTION_MOVE, tool, ev.getHistoricalX(h), ev.getHistoricalY(h), buttonHeld(ev), ev.getDownTime()));
            }
            pageIn.add(new PagePoint(a, tool, ev.getRawX(), ev.getRawY(), buttonHeld(ev), ev.getDownTime()));
            if (pageStepQueued) return;
            pageStepQueued = true;
        }
        main.postDelayed(pageStep, 50); // our own windows have noted the touch by then, if it's theirs
    }

    private final Runnable pageStep = this::followPagePen;

    private void followPagePen() {
        List<PagePoint> in;
        synchronized (pageIn) {
            in = new ArrayList<>(pageIn);
            pageIn.clear();
            pageStepQueued = false;
        }
        if (!attached || hidden) {
            onPage = null;
            return;
        }
        int from = onPage == null ? 0 : onPage.pts.size();
        for (PagePoint q : in) {
            if (q.action == MotionEvent.ACTION_DOWN) {
                boolean end = q.tool == MotionEvent.TOOL_TYPE_ERASER;
                int does = end ? ERASERS + endEraser : q.button ? ERASERS + buttonEraser : pageTool;
                onPage = does == NO_TOOL || blocks().contains((int) q.x, (int) q.y) || listener.boxWas((int) q.x, (int) q.y) ? null : new PageStroke(q.began, does);
                from = 0;
            }
            if (onPage == null || onPage.began != q.began) continue;
            if (OwnTouches.has(q.began) || listener.inkBlocked()) {
                dropOnPage();
                continue;
            }
            int n = onPage.pts.size();
            if (n < 2 || Math.hypot(q.x - onPage.pts.get(n - 2), q.y - onPage.pts.get(n - 1)) >= 0.7f) {
                onPage.pts.add(q.x);
                onPage.pts.add(q.y);
            }
            if (q.action == MotionEvent.ACTION_CANCEL) dropOnPage();
            else if (q.action == MotionEvent.ACTION_UP) endOnPage();
        }
        if (onPage != null && onPage.inks()) showOnPage(onPage, from);
    }

    /** Update the box where the line has new points. */
    private void showOnPage(PageStroke s, int from) {
        RectF r = null;
        for (int i = Math.max(0, from - 2); i + 1 < s.pts.size(); i += 2) {
            float x = s.pts.get(i), y = s.pts.get(i + 1);
            if (r == null) r = new RectF(x, y, x, y);
            else r.union(x, y);
        }
        if (r == null) return;
        r.inset(-penPx - 3, -penPx - 3);
        Rect v = new Rect((int) vx(r.left), (int) vy(r.top), (int) vx(r.right) + 1, (int) vy(r.bottom) + 1);
        if (v.intersect(0, barH, boxW, boxH)) invalidate(v);
    }

    private void dropOnPage() {
        PageStroke s = onPage;
        onPage = null;
        if (s != null && s.inks()) showOnPage(s, 0);
    }

    private void endOnPage() {
        final PageStroke s = onPage;
        onPage = null;
        if (s.inks()) {
            s.mark = new Mark(s.points(), penPx, penArgb, penMarker, --pageNo);
            s.mark.endedAt = System.currentTimeMillis();
            marks.add(s.mark);
            addFresh(s.mark);
            bake(s.mark);
            showOnPage(s, 0);
        }
        if (s.trail >= 0) {
            settle(s, s.trail);
            return;
        }
        ended.add(s);
        main.postDelayed(() -> {
            if (ended.remove(s)) settle(s, trailsWork ? -1 : -2);
        }, 1000);
    }

    /** NOTE's log: a stroke was made on the page, with this pen type (3 region, 9 stroke eraser, 4 lasso, 16 ink or spot eraser). */
    void pageTrail(int type) {
        trailsWork = true;
        followPagePen(); // a dot is over before its touches are looked at, and NOTE tells of it just before the pen lifts
        if (!attached) return;
        if (!ended.isEmpty()) settle(ended.remove(0), type);
        else if (onPage != null) onPage.trail = type; // told just before the pen lifted
    }

    /** What the stroke turned out to be. type: the pen service's; -1: no stroke at all; -2: can't be told. */
    private void settle(PageStroke s, int type) {
        if (!attached) return;
        int is = type == -2 ? s.does : type == 3 ? ERASERS + REGION : type == 9 ? ERASERS + STROKE
                : type == HostLog.Trails.SPOT || type == 16 && !s.inks() ? ERASERS + SPOT : type == 10 || type == 11 || type == 15 || type == 16 ? PEN : NO_TOOL;
        if (is != PEN) {
            if (type >= 0) freshGone(); // erased or lassoed: some of them may be changed
            else if (fresh.remove(s.mark) && freshOn) freshView.invalidate();
        }
        if (is != PEN && s.mark != null && marks.remove(s.mark)) {
            pageDropped++;
            redrawPart(s.mark.box);
        }
        if (is == PEN) {
            if (s.mark == null) return; // taken for an eraser: NOTE's picture will show it
            pageShown++;
            listener.onPageStroke(s.mark.no, s.points(), s.began);
        } else if (is >= ERASERS) {
            pageShown++;
            listener.onPageErase(s.points(), is - ERASERS, s.began);
        }
    }

    // The pen near the box: the page picture isn't renewed meanwhile (it would slow the writing).
    private boolean penNear = false;
    private final Runnable penLeft = () -> setPenNear(false);

    private void setPenNear(boolean on) {
        main.removeCallbacks(penLeft);
        if (on == penNear) return;
        penNear = on;
        // Fast screen updates all the while the pen is at the box: switching for each stroke held up its start.
        EinkFast.magNeeds = on;
        EinkFast.set(getContext(), on || frameDrag);
        if (listener != null) listener.onPenNear(on);
    }

    @Override
    public boolean onHoverEvent(MotionEvent ev) {
        penSeenAt = SystemClock.uptimeMillis();
        if (ev.getActionMasked() == MotionEvent.ACTION_HOVER_EXIT) {
            main.removeCallbacks(penLeft);
            main.postDelayed(penLeft, 600); // the pen may just be touching down
            if (penOnFrame) main.postDelayed(frameLeft, 400);
        } else {
            setPenNear(true);
            // Over any button: no ink on the whole page yet, so a tap that lands beside it or slides off leaves nothing.
            setPenOnFrame(buttonAt(ev.getX(), ev.getY()) >= 0);
        }
        return true;
    }

    private void addPoint(float x, float y, float p) {
        y = Math.max(barH, y);
        if (cur.isEmpty()) {
            live.moveTo(x, y);
            live.lineTo(x + 0.5f, y); // a dot shows too
        } else {
            live.lineTo(x, y);
        }
        cur.add(x);
        cur.add(y);
        curP.add(p);
    }

    private void finishStroke() {
        int n = curP.size();
        if (n == 0) return;
        float[] scr = new float[n * 2];
        for (int i = 0; i < n; i++) {
            scr[2 * i] = sx(cur.get(2 * i));
            scr[2 * i + 1] = sy(cur.get(2 * i + 1));
        }
        if (loops) {
            loopDrawn(scr);
            return;
        }
        if (strokeErases) {
            invalidate(); // the eraser's path goes; what it erased is painted out (erased())
            if (strokeByButton && HostLog.buttonDouble) listener.onLasso();
            else listener.onErase(scr, eraseMode);
            return;
        }
        float[] xyp = new float[n * 3];
        for (int i = 0; i < n; i++) {
            xyp[3 * i] = scr[2 * i];
            xyp[3 * i + 1] = scr[2 * i + 1];
            xyp[3 * i + 2] = curP.get(i);
        }
        float thin = thin();
        marks.add(new Mark(scr, penPx * thin, penArgb, penMarker, ++strokeNo));
        listener.onStroke(xyp, thin);
        bake(marks.get(marks.size() - 1));
        invalidate();
    }

    private void newLine() {
        fx = lineLeft;
        fy += frameH(); // placeFrame keeps it on the page
    }

    private void closeList() {
        openList = NO_LIST;
        invalidate();
    }

    private void setZoom(float z) {
        zoom = Math.max(ZOOM_MIN, Math.min(ZOOM_MAX, z));
        placeFrame();
        listener.onPrefs(zoom, realPen, height, vertical);
    }

    private void tapButton(int b) {
        int listWas = openList;
        if (listWas != NO_LIST) closeList(); // any button closes it
        if (b == B_COPY || b == B_DELETE) {
            selectionTapped(b == B_COPY);
            return;
        }
        if (b >= B_TOOL_ITEM) {
            useTool(b - B_TOOL_ITEM);
            return;
        }
        if (b >= B_ZOOM_ITEM) {
            setZoom(zoomOf(b - B_ZOOM_ITEM));
            return;
        }
        switch (b) {
            case B_ZOOM: openList = listWas == b ? NO_LIST : b; invalidate(); break;
            case B_TOOL:
                if (listWas == b) break; // it only closes the list
                useTool(toolNow() != T_PEN ? T_PEN : lastLasso ? T_LASSO : eraserItem());
                break;
            case B_UP:
            case B_LEFT:
            case B_RIGHT:
            case B_NEWLINE:
                keepRow = true;
                if (b == B_LEFT || b == B_RIGHT) {
                    step(b == B_LEFT ? -1 : 1);
                } else {
                    if (b == B_UP) fy -= frameH();
                    else newLine();
                    placeFrame();
                }
                keepRow = false;
                listener.onPlaced();
                break;
            case B_UNDO: dropSelection(); listener.onUndo(false); break;
            case B_REDO: dropSelection(); listener.onUndo(true); break;
            case B_SIZE: realPen = !realPen; invalidate(); listener.onPrefs(zoom, realPen, height, vertical); break;
            case B_MINUS: setZoom(zoom - ZOOM_STEP); break;
            case B_PLUS: setZoom(zoom + ZOOM_STEP); break;
            case B_HEIGHT: configure((height + 1) % 3, zoom, vertical); listener.onPrefs(zoom, realPen, height, vertical); break;
            case B_TURN: // the frame's top left corner stays, if there's room
                configure(height, zoom, !vertical);
                listener.onPrefs(zoom, realPen, height, vertical);
                listener.onPlaced();
                break;
            case B_CLOSE: listener.onCloseTapped(); break;
            default: break;
        }
    }

    /** The frame over the page: an outline, see-through, dragged from anywhere inside it. */
    private final class FrameView extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        FrameView(Context ctx) {
            super(ctx);
            p.setStyle(Paint.Style.STROKE);
        }

        @SuppressLint("ClickableViewAccessibility")
        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            OwnTouches.note(ev);
            return onFrameTouch(ev);
        }

        @Override
        public boolean onHoverEvent(MotionEvent ev) {
            return onFrameHover(ev);
        }

        @Override
        protected void onDraw(Canvas c) {
            // The line runs along the middle of the border; at the edge of the screen it stays in view.
            float half = FRAME_BORDER * dp / 2;
            Rect f = frameRect();
            float l = Math.max(0, f.left) - frameLp.x + half, t = Math.max(0, f.top) - frameLp.y + half;
            float r = Math.min(screenW, f.right) - frameLp.x - half, b = Math.min(screenH, f.bottom) - frameLp.y - half;
            p.setStrokeCap(Paint.Cap.BUTT);
            p.setColor(0xFFFFFFFF); // a white edge on both sides, so it stands out from ink and ruled lines
            p.setStrokeWidth(FRAME_BORDER * dp);
            c.drawRect(l, t, r, b, p);
            p.setColor(0xFF000000);
            p.setStrokeWidth(3 * dp);
            c.drawRect(l, t, r, b, p);
            // Heavy corners.
            float n = Math.min(24 * dp, Math.min(r - l, b - t) / 3);
            p.setStrokeCap(Paint.Cap.SQUARE);
            p.setStrokeWidth(6 * dp);
            for (int k = 0; k < 4; k++) {
                float x = k % 2 == 0 ? l : r, y = k < 2 ? t : b;
                c.drawLine(x, y, k % 2 == 0 ? x + n : x - n, y, p);
                c.drawLine(x, y, x, k < 2 ? y + n : y - n, p);
            }
            drawTab(c);
        }

        /** The tab, joined to the frame's line: black with white grip lines and a white edge. */
        private void drawTab(Canvas c) {
            Rect at = tabRect();
            // Drawn as on the top edge (w along it), then turned to the edge it's on.
            boolean aside = tabSide == LEFT || tabSide == RIGHT;
            float w = aside ? at.height() : at.width(), h = aside ? at.width() : at.height(), edge = 2 * dp, round = 7 * dp;
            c.save();
            c.translate(at.left - frameLp.x, at.top - frameLp.y);
            if (tabSide == BOTTOM) {
                c.scale(1, -1, w / 2, h / 2);
            } else if (tabSide == RIGHT) {
                c.translate(h, 0);
                c.rotate(90);
            } else if (tabSide == LEFT) {
                c.translate(0, w);
                c.rotate(-90);
            }
            c.clipRect(0, 0, w, h);
            // Rounded at the outer end only: the other end runs into the frame's line.
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFFFFFFFF);
            c.drawRoundRect(new RectF(0, 0, w, h - TAB_OVER * dp + 0.5f * dp), round, round, p);
            p.setColor(0xFF000000);
            c.drawRoundRect(new RectF(edge, edge, w - edge, h + round), round - edge, round - edge, p);
            p.setColor(0xFFFFFFFF);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeWidth(2 * dp);
            for (int i = 0; i < 3; i++) {
                float y = (7 + 5 * i) * dp;
                c.drawLine(w / 2 - 12 * dp, y, w / 2 + 12 * dp, y, p);
            }
            c.restore();
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            TouchRegion.limit(this, catches); // the page beside the tab can be written on
        }
    }
}
