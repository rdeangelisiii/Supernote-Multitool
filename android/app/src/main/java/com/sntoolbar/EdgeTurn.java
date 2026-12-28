package com.sntoolbar;

import android.graphics.PointF;
import android.graphics.Rect;

import java.util.ArrayList;
import java.util.List;

/**
 * Auto rotate for the User design (ToolbarModule) and for connected buttons in Freeform (FreeToolbar): how well buttons
 * arranged like this lie along the edge they're near, and which turn is best.
 */
final class EdgeTurn {
    private EdgeTurn() {}

    /** {left, right, top, bottom}: the edges a box on the screen s is near (within zone), or in the middle, the closest one or two. */
    static boolean[] edges(Rect r, int[] s, int topLine, int zone) {
        int dl = r.left, dr = s[0] - r.right, dt = r.top - topLine, db = s[1] - r.bottom;
        if (dl < zone || dr < zone || dt < zone || db < zone) return new boolean[]{dl < zone, dr < zone, dt < zone, db < zone};
        int dx = Math.min(dl, dr), dy = Math.min(dt, db);
        boolean corner = Math.abs(dx - dy) < zone * 2;
        boolean nl = dl <= dr, nt = dt <= db;
        boolean useX = corner || dx < dy, useY = corner || dy <= dx;
        return new boolean[]{useX && nl, useX && !nl, useY && nt, useY && !nt};
    }

    /** It's to lie along one of the sides, not along the top or bottom. */
    static boolean upright(boolean left, boolean right, boolean top, boolean bottom, boolean portrait) {
        return (left || right) && (portrait || !(top || bottom));
    }

    /** A quarter turn clockwise, t times; then mirrored, left to right. */
    static PointF[] turned(PointF[] c, int t, boolean mirror) {
        PointF[] out = new PointF[c.length];
        for (int i = 0; i < c.length; i++) {
            float x = c[i].x, y = c[i].y;
            for (int k = 0; k < (t & 3); k++) {
                float was = x;
                x = -y;
                y = was;
            }
            out[i] = new PointF(mirror ? -x : x, y);
        }
        return out;
    }

    /** The other way round: what turned() was given to get this. */
    static PointF[] unturned(PointF[] c, int t, boolean mirror) {
        return turned(mirror ? turned(c, 0, true) : c, 4 - (t & 3), false);
    }

    /**
     * The turn (0 to 3) for buttons arranged like this when they're near these edges, + 4 if they may be mirrored instead of
     * turned around: two opposite sides are equally long, or all four (then the turn is 0). As rotatedFixed and turnOrMirror do for
     * the User design.
     */
    static int best(PointF[] home, boolean[] e, boolean portrait) {
        float step = Float.MAX_VALUE;
        for (int i = 0; i < home.length; i++)
            for (int j = i + 1; j < home.length; j++) step = Math.min(step, (float) Math.hypot(home[i].x - home[j].x, home[i].y - home[j].y));
        float[] fits = new float[4];
        int t = 0;
        for (int k = 0; k < 4; k++) {
            fits[k] = along(turned(home, k, false), step, e[0], e[1], e[2], e[3], portrait);
            if (fits[k] > fits[t] + 0.01f) t = k; // as it is wins ties
        }
        boolean square = true;
        for (float f : fits) square &= Math.abs(f - fits[t]) < 0.02f;
        if (square) return 4;
        return upright(e[0], e[1], e[2], e[3], portrait) && Math.abs(fits[t] - fits[(t + 2) & 3]) < 0.02f ? t + 4 : t;
    }

    /**
     * How well the User design, turned like this, lies along the edge it's near (the screen's longer one in a
     * corner). First its length: along the edge (a T too: its stem). If it's as wide as it's tall, its
     * longest straight side goes against the edge; two lines side by side go along it, also a little further apart than they're
     * long. Then its smaller side, the one with fewer
     * buttons in its outer line, faces the middle of the screen; with as many on both, most of the buttons are on
     * the edge's side. No difference in that either: turnOrMirror in ToolbarModule, best above.
     */
    static float along(PointF[] c, float step, boolean left, boolean right, boolean top, boolean bottom, boolean portrait) {
        if (c.length < 2) return 0;
        float minX = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, minY = Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        for (PointF p : c) {
            minX = Math.min(minX, p.x); maxX = Math.max(maxX, p.x);
            minY = Math.min(minY, p.y); maxY = Math.max(maxY, p.y);
        }
        float x = 0, y = 0, dx = 0, dy = 0; // more buttons on the left, on the top
        for (PointF p : c) {
            if (p.x - minX < step * 0.45f) x += 10;
            if (maxX - p.x < step * 0.45f) x -= 10;
            if (p.y - minY < step * 0.45f) y += 10;
            if (maxY - p.y < step * 0.45f) y -= 10;
            dx += ((minX + maxX) / 2 - p.x) / step;
            dy += ((minY + maxY) / 2 - p.y) / step;
        }
        if (Math.abs(dx) > c.length * 0.1f) x += dx;
        if (Math.abs(dy) > c.length * 0.1f) y += dy;
        boolean upright = upright(left, right, top, bottom, portrait);
        float longer = (maxY - minY - (maxX - minX)) / step; // than it is wide
        if (Math.abs(longer) < 0.1f) longer = 0;
        float flat = 0;
        if (Math.abs(longer) < 0.5f) flat = sideOf(c, step, upright, upright ? left : top);
        else if (Math.abs(longer) < 1.05f) flat = Math.min(sideOf(c, step, upright, true), sideOf(c, step, upright, false));
        return flat * 100 + Math.signum(upright ? longer : -longer) * 400 + (upright ? (left ? x : -x) : (top ? y : -y)) / 2;
    }

    /**
     * The User design's straight side on the left (upright) or on the top (not upright), or the one across from it: how long its
     * longest row of touching buttons is, in tenths of a button times 20, and how many buttons are there.
     */
    private static float sideOf(PointF[] c, float step, boolean upright, boolean first) {
        float edge = Float.MAX_VALUE, long1 = 0;
        for (PointF p : c) edge = Math.min(edge, (upright ? p.x : p.y) * (first ? 1 : -1));
        List<Float> at = new ArrayList<>();
        for (PointF p : c) if ((upright ? p.x : p.y) * (first ? 1 : -1) - edge < step * 0.45f) at.add(upright ? p.y : p.x);
        java.util.Collections.sort(at);
        float from = at.get(0);
        for (int i = 1; i < at.size(); i++) {
            if (at.get(i) - at.get(i - 1) > step * 1.3f) from = at.get(i);
            long1 = Math.max(long1, at.get(i) - from);
        }
        return Math.round(long1 / step * 10) * 20 + at.size();
    }
}
