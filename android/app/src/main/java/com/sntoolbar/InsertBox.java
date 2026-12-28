package com.sntoolbar;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.os.Build;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;

import java.util.ArrayList;
import java.util.List;

/**
 * Insert's box for text files: first the question (how many pages, how long), then the progress with
 * Cancel; stopped halfway, the question whether to keep what's in or remove it. The window is see-through and covers the whole screen, so nobody writes on or turns a page
 * while text is going in: NOTE puts each text box on whatever page is open. Only the box is drawn.
 */
@SuppressLint("ViewConstructor")
final class InsertBox extends View {

    interface Listener {
        /** The first button (Insert). */
        void onYes();
        /** The other button (Cancel, Keep). */
        void onCancel();
        /** The box closed itself: nothing was heard from the insert for a long time. */
        void onGone();
    }

    /** With no news for this long the box goes away by itself, so the screen can't stay blocked. */
    static final long QUIET_MS = 30000, STOPPING_MS = 12000;

    private final Listener listener;
    private final WindowManager wm;
    private final WindowManager.LayoutParams lp;
    private final float dp;
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG), bold = new Paint(Paint.ANTI_ALIAS_FLAG),
            line = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Runnable quiet = this::gone;
    private boolean attached = false;
    private String title = "", body = "", yes = "", no = "";
    private boolean stopping = false;
    private int downOn = 0;

    InsertBox(Context ctx, Listener listener) {
        super(ctx);
        this.listener = listener;
        wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
        dp = ctx.getResources().getDisplayMetrics().density;
        text.setColor(0xFF000000);
        text.setTextSize(18 * dp);
        bold.setColor(0xFF000000);
        bold.setTextSize(20 * dp);
        bold.setFakeBoldText(true);
        line.setColor(0xFF000000);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(1.5f * dp);
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(0xFFFFFFFF);
        int type = Build.VERSION.SDK_INT >= 26
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
        lp = new WindowManager.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
    }

    boolean isOpen() {
        return attached;
    }

    /** yes and no: the buttons' names. Only no: progress that can be stopped; neither: it can't be. */
    void show(String title, String body, String yes, String no) {
        if (!stopping || !yes.isEmpty() || no.isEmpty()) { // once Cancel is tapped, it keeps saying it's stopping
            stopping = false;
            this.title = title;
            this.body = body;
            this.yes = yes;
            this.no = no;
        }
        if (!attached) {
            wm.addView(this, lp);
            attached = true;
        }
        removeCallbacks(quiet);
        if (!asking()) postDelayed(quiet, stopping ? STOPPING_MS : QUIET_MS);
        invalidate();
    }

    void close() {
        removeCallbacks(quiet);
        stopping = false;
        downOn = 0;
        if (!attached) return;
        attached = false;
        try {
            wm.removeView(this);
        } catch (Exception ignored) {
            // already gone
        }
    }

    private boolean asking() {
        return !yes.isEmpty();
    }

    private void gone() {
        close();
        listener.onGone();
    }

    // ------------------------------------------------------------------ layout: fixed sizes

    private static final int W = 460, PAD = 24, TITLE = 34, ROW = 26, BUTTON = 52, GAP = 16;

    /** The body, broken into rows that fit the box. */
    static List<String> rows(String s, Paint p, float width) {
        List<String> out = new ArrayList<>();
        for (String par : s.split("\n")) {
            String row = "";
            for (String word : par.split(" ")) {
                String more = row.isEmpty() ? word : row + " " + word;
                if (!row.isEmpty() && p.measureText(more) > width) {
                    out.add(row);
                    row = word;
                } else row = more;
            }
            out.add(row);
        }
        return out;
    }

    /** One line, cut with "…" when it's too long. */
    static String cut(String s, Paint p, float width) {
        if (p.measureText(s) <= width) return s;
        int n = s.length();
        while (n > 1 && p.measureText(s.substring(0, n) + "\u2026") > width) n--;
        return s.substring(0, n) + "\u2026";
    }

    private RectF box() {
        float w = W * dp, h = (no.isEmpty() ? PAD + TITLE + PAD - 8 : PAD + TITLE + GAP + BUTTON + PAD) * dp + rows(body, text, w - 2 * PAD * dp).size() * ROW * dp;
        float l = (getWidth() - w) / 2;
        // The question in the middle; the progress near the bottom, so the page can be seen filling.
        float t = asking() ? (getHeight() - h) / 2 : getHeight() - h - 40 * dp;
        return new RectF(l, t, l + w, t + h);
    }

    /** which: 1 the first button (only when asking), 2 the other one. */
    private RectF button(int which) {
        RectF b = box();
        float l = b.left + PAD * dp, r = b.right - PAD * dp, bottom = b.bottom - PAD * dp, top = bottom - BUTTON * dp;
        if (!asking()) return new RectF(l, top, r, bottom);
        float mid = (l + r) / 2, g = GAP * dp / 2;
        return which == 1 ? new RectF(l, top, mid - g, bottom) : new RectF(mid + g, top, r, bottom);
    }

    @Override
    protected void onDraw(Canvas c) {
        RectF b = box();
        c.drawRoundRect(b, 14 * dp, 14 * dp, fill);
        c.drawRoundRect(b, 14 * dp, 14 * dp, line);
        float x = b.left + PAD * dp, w = b.width() - 2 * PAD * dp, y = b.top + PAD * dp + 20 * dp;
        text.setTextAlign(Paint.Align.LEFT);
        c.drawText(cut(title, bold, w), x, y, bold);
        y += TITLE * dp;
        for (String row : rows(body, text, w)) {
            c.drawText(row, x, y, text);
            y += ROW * dp;
        }
        if (asking()) name(c, yes, button(1));
        if (!no.isEmpty()) name(c, stopping ? "Stopping\u2026" : no, button(2));
    }

    private void name(Canvas c, String s, RectF r) {
        c.drawRoundRect(r, 10 * dp, 10 * dp, line);
        text.setTextAlign(Paint.Align.CENTER);
        Paint.FontMetrics fm = text.getFontMetrics();
        c.drawText(s, r.centerX(), r.centerY() - (fm.ascent + fm.descent) / 2, text);
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        OwnTouches.note(ev);
        if (ev.getToolType(0) == MotionEvent.TOOL_TYPE_ERASER) return true;
        int a = ev.getActionMasked();
        float x = ev.getX(), y = ev.getY();
        int on = asking() && button(1).contains(x, y) ? 1 : !no.isEmpty() && button(2).contains(x, y) ? 2 : 0;
        if (a == MotionEvent.ACTION_DOWN) downOn = on;
        else if (a == MotionEvent.ACTION_CANCEL) downOn = 0;
        else if (a == MotionEvent.ACTION_UP) {
            int was = downOn;
            downOn = 0;
            if (on != 0 && on == was) tap(on);
        }
        return true; // nothing reaches the page under it
    }

    private void tap(int on) {
        if (on == 1) {
            listener.onYes();
            return;
        }
        if (asking()) {
            listener.onCancel();
            return;
        }
        if (stopping) return;
        stopping = true; // the page being filled is finished first
        removeCallbacks(quiet);
        postDelayed(quiet, STOPPING_MS);
        invalidate();
        listener.onCancel();
    }
}
