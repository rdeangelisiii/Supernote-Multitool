package com.sntoolbar;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The pen lines inside an outline. What Supernote's Spot Eraser leaves of a stroke is a piece that a plugin gets only
 * the outline of, not its points, so it can't be put back on a page as it is. Here the outline is filled in, made thin
 * down to its middle line, and followed from end to end. Page pixels in and out.
 */
final class CenterLine {
    static final class Result {
        final List<float[]> lines = new ArrayList<>(); // x, y pairs
        float width; // how wide the outline is, on average
    }

    private static final float FINE = 7; // cells across the line
    private static final int MOST = 6_000_000; // cells

    /** parts: closed outlines (x, y pairs), holes included. wide: about how wide the line is. Null: nothing in it. */
    static Result of(List<float[]> parts, float wide) {
        float l = Float.MAX_VALUE, t = Float.MAX_VALUE, r = -Float.MAX_VALUE, b = -Float.MAX_VALUE;
        for (float[] p : parts) {
            for (int i = 0; i + 1 < p.length; i += 2) {
                l = Math.min(l, p[i]);
                r = Math.max(r, p[i]);
                t = Math.min(t, p[i + 1]);
                b = Math.max(b, p[i + 1]);
            }
        }
        if (!(r >= l) || !(b >= t)) return null;
        float k = Math.max(0.05f, Math.min(4, FINE / Math.max(0.5f, wide)));
        k = Math.min(k, (float) Math.sqrt(MOST / ((double) (r - l + 2) * (b - t + 2))));
        int w = (int) Math.ceil((r - l) * k) + 4, h = (int) Math.ceil((b - t) * k) + 4;
        boolean[] in = new boolean[w * h];
        fill(parts, in, w, h, l, t, k);
        int area = 0;
        for (boolean x : in) if (x) area++;
        Result out = new Result();
        if (area == 0) { // too small for the cells: a dot
            out.lines.add(new float[]{(l + r) / 2, (t + b) / 2});
            out.width = Math.max(0.5f, Math.min(r - l, b - t));
            return out;
        }
        thin(in, w, h);
        List<int[]> ways = follow(in, w, h, Math.round(FINE * 0.8f));
        double length = 0;
        for (int[] way : ways) {
            float[] q = new float[way.length * 2];
            for (int i = 0; i < way.length; i++) {
                // The average with its neighbors: no steps.
                float x = 0, y = 0;
                int from = i == 0 || i == way.length - 1 ? i : Math.max(0, i - 2), to = i == 0 || i == way.length - 1 ? i : Math.min(way.length - 1, i + 2);
                for (int n = from; n <= to; n++) {
                    x += way[n] % w;
                    y += way[n] / w;
                }
                q[2 * i] = (x / (to - from + 1) - 2 + 0.5f) / k + l;
                q[2 * i + 1] = (y / (to - from + 1) - 2 + 0.5f) / k + t;
                if (i > 0) length += Math.hypot(q[2 * i] - q[2 * i - 2], q[2 * i + 1] - q[2 * i - 1]);
            }
            out.lines.add(simple(q, 0.35f / k));
        }
        // Each line's round ends add about a quarter of pi times the width, squared.
        double a = area / (k * k), n = Math.max(1, out.lines.size()) * Math.PI / 4;
        out.width = (float) ((-length + Math.sqrt(length * length + 4 * n * a)) / (2 * n));
        return out;
    }

    /** Cells whose middle is inside an odd number of the outlines. */
    private static void fill(List<float[]> parts, boolean[] in, int w, int h, float l, float t, float k) {
        float[][] x = new float[h][8];
        int[] n = new int[h];
        for (float[] p : parts) {
            int m = p.length / 2;
            for (int i = 0; i < m; i++) {
                int j = (i + 1) % m;
                float x1 = (p[2 * i] - l) * k + 2, y1 = (p[2 * i + 1] - t) * k + 2, x2 = (p[2 * j] - l) * k + 2, y2 = (p[2 * j + 1] - t) * k + 2;
                if (y1 == y2) continue;
                if (y1 > y2) {
                    float s = x1;
                    x1 = x2;
                    x2 = s;
                    s = y1;
                    y1 = y2;
                    y2 = s;
                }
                for (int row = Math.max(0, (int) Math.ceil(y1 - 0.5f)); row < h && row + 0.5f < y2; row++) {
                    if (n[row] == x[row].length) x[row] = Arrays.copyOf(x[row], 2 * n[row]);
                    x[row][n[row]++] = x1 + (x2 - x1) * (row + 0.5f - y1) / (y2 - y1);
                }
            }
        }
        for (int row = 0; row < h; row++) {
            Arrays.sort(x[row], 0, n[row]);
            for (int i = 0; i + 1 < n[row]; i += 2) {
                for (int c = Math.max(0, (int) Math.ceil(x[row][i] - 0.5f)); c < w && c + 0.5f < x[row][i + 1]; c++) in[row * w + c] = true;
            }
        }
    }

    /** Take cells off the edges, a layer at a time, until only a line of single cells is left (Guo and Hall's way). */
    private static void thin(boolean[] in, int w, int h) {
        int[] now = new int[1024];
        int count = 0;
        for (int i = 0; i < in.length; i++) {
            if (!in[i]) continue;
            if (count == now.length) now = Arrays.copyOf(now, 2 * count);
            now[count++] = i;
        }
        int[] off = new int[count];
        for (boolean more = true; more; ) {
            more = false;
            for (int step = 0; step < 2; step++) {
                int gone = 0;
                for (int c = 0; c < count; c++) if (spare(in, w, now[c], step)) off[gone++] = now[c];
                for (int g = 0; g < gone; g++) in[off[g]] = false;
                if (gone > 0) more = true;
                int left = 0;
                for (int c = 0; c < count; c++) if (in[now[c]]) now[left++] = now[c];
                count = left;
            }
        }
        // Corners of a staircase: a cell whose two side neighbors touch each other is one too many.
        for (int c = 0; c < count; c++) {
            int i = now[c];
            boolean n = in[i - w], e = in[i + 1], s = in[i + w], v = in[i - 1];
            if (n && e && !in[i + w - 1] && !s && !v || e && s && !in[i - w - 1] && !n && !v || s && v && !in[i - w + 1] && !n && !e || v && n && !in[i + w + 1] && !s && !e) in[i] = false;
        }
    }

    /** On an edge (step: which ones), not an end, and without it the rest hangs together just the same. */
    private static boolean spare(boolean[] in, int w, int i, int step) {
        boolean n = in[i - w], ne = in[i - w + 1], e = in[i + 1], se = in[i + w + 1], s = in[i + w], sw = in[i + w - 1], v = in[i - 1], nw = in[i - w - 1];
        if (step == 0 ? (s || sw || !nw) && v : (n || ne || !se) && e) return false;
        if ((!n && (ne || e) ? 1 : 0) + (!e && (se || s) ? 1 : 0) + (!s && (sw || v) ? 1 : 0) + (!v && (nw || n) ? 1 : 0) != 1) return false;
        int one = (nw || n ? 1 : 0) + (ne || e ? 1 : 0) + (se || s ? 1 : 0) + (sw || v ? 1 : 0), two = (n || ne ? 1 : 0) + (e || se ? 1 : 0) + (s || sw ? 1 : 0) + (v || nw ? 1 : 0);
        int around = Math.min(one, two);
        return around >= 2 && around <= 3;
    }

    private static int[] beside(boolean[] in, int w, int i) {
        int[] out = new int[8];
        int n = 0;
        for (int d : new int[]{-w, 1, w, -1, -w + 1, w + 1, w - 1, -w - 1}) if (in[i + d]) out[n++] = i + d;
        return Arrays.copyOf(out, n);
    }

    /** The thin cells as lines, from an end or a crossing to the next. Side branches shorter than `twig` cells go. */
    private static List<int[]> follow(boolean[] in, int w, int h, int twig) {
        List<int[]> ways = trace(in, w);
        boolean cut = false;
        for (int[] way : ways) {
            boolean a = beside(in, w, way[0]).length == 1, b = beside(in, w, way[way.length - 1]).length == 1;
            if (way.length > twig || a == b) continue; // free at both ends: a line of its own
            for (int i = 0; i < way.length; i++) if (i != (a ? way.length - 1 : 0)) in[way[i]] = false;
            cut = true;
        }
        if (cut) ways = trace(in, w);
        return join(ways, w);
    }

    private static List<int[]> trace(boolean[] in, int w) {
        List<int[]> out = new ArrayList<>();
        boolean[] done = new boolean[in.length];
        java.util.Set<Long> begun = new java.util.HashSet<>();
        for (int i = 0; i < in.length; i++) {
            if (!in[i]) continue;
            int[] near = beside(in, w, i);
            if (near.length == 2) continue;
            if (near.length == 0) out.add(new int[]{i});
            for (int go : near) {
                if (done[go] || begun.contains((long) go * in.length + i)) continue;
                int[] way = walk(in, w, i, go, done);
                begun.add((long) way[way.length - 2] * in.length + way[way.length - 1]);
                begun.add((long) go * in.length + i);
                // The same way, begun from its other end:
                begun.add((long) i * in.length + go);
                out.add(way);
            }
        }
        for (int i = 0; i < in.length; i++) { // closed rings: no end and no crossing
            if (!in[i] || done[i] || beside(in, w, i).length != 2) continue;
            out.add(walk(in, w, i, beside(in, w, i)[0], done));
        }
        return out;
    }

    private static int[] walk(boolean[] in, int w, int from, int go, boolean[] done) {
        int[] way = new int[256];
        int n = 0;
        way[n++] = from;
        int was = from, at = go;
        while (true) {
            if (n == way.length) way = Arrays.copyOf(way, 2 * n);
            way[n++] = at;
            int[] near = beside(in, w, at);
            if (near.length != 2 || at == from || done[at]) break;
            done[at] = true;
            int next = near[0] == was ? near[1] : near[0];
            was = at;
            at = next;
        }
        return Arrays.copyOf(way, n);
    }

    /** At a crossing, lines that go straight on are one line again. */
    private static List<int[]> join(List<int[]> ways, int w) {
        List<int[]> out = new ArrayList<>(ways);
        while (true) {
            double best = 0.6; // nearly straight on
            int bi = -1, bj = -1, how = 0;
            for (int i = 0; i < out.size() && out.size() < 400; i++) {
                for (int j = i + 1; j < out.size(); j++) {
                    int[] a = out.get(i), b = out.get(j);
                    if (a.length < 2 || b.length < 2) continue;
                    for (int e = 0; e < 4; e++) {
                        int ea = (e & 1) == 0 ? a[a.length - 1] : a[0], eb = (e & 2) == 0 ? b[0] : b[b.length - 1];
                        if (Math.abs(ea % w - eb % w) > 1 || Math.abs(ea / w - eb / w) > 1) continue;
                        double s = straight(a, (e & 1) == 0, b, (e & 2) == 0, w);
                        if (s > best) {
                            best = s;
                            bi = i;
                            bj = j;
                            how = e;
                        }
                    }
                }
            }
            if (bi < 0) return out;
            int[] a = out.get(bi), b = out.get(bj);
            if ((how & 1) != 0) a = turned(a);
            if ((how & 2) != 0) b = turned(b);
            int skip = a[a.length - 1] == b[0] ? 1 : 0;
            int[] both = Arrays.copyOf(a, a.length + b.length - skip);
            System.arraycopy(b, skip, both, a.length, b.length - skip);
            out.set(bi, both);
            out.remove(bj);
        }
    }

    /** 1: b goes on just as a ended; -1: it comes straight back. */
    private static double straight(int[] a, boolean aEnd, int[] b, boolean bStart, int w) {
        int far = 10;
        int a1 = aEnd ? a[a.length - 1] : a[0], a0 = aEnd ? a[Math.max(0, a.length - 1 - far)] : a[Math.min(a.length - 1, far)];
        int b0 = bStart ? b[0] : b[b.length - 1], b1 = bStart ? b[Math.min(b.length - 1, far)] : b[Math.max(0, b.length - 1 - far)];
        double x1 = a1 % w - a0 % w, y1 = a1 / w - a0 / w, x2 = b1 % w - b0 % w, y2 = b1 / w - b0 / w, m = Math.hypot(x1, y1) * Math.hypot(x2, y2);
        return m == 0 ? -1 : (x1 * x2 + y1 * y2) / m;
    }

    private static int[] turned(int[] a) {
        int[] out = new int[a.length];
        for (int i = 0; i < a.length; i++) out[i] = a[a.length - 1 - i];
        return out;
    }

    /** Leave out points that are within `off` of the line between the ones that stay. */
    private static float[] simple(float[] q, float off) {
        int n = q.length / 2;
        if (n < 3) return q;
        boolean[] stay = new boolean[n];
        stay[0] = stay[n - 1] = true;
        java.util.ArrayDeque<int[]> todo = new java.util.ArrayDeque<>();
        todo.push(new int[]{0, n - 1});
        while (!todo.isEmpty()) {
            int[] s = todo.pop();
            double most = off;
            int at = -1;
            double dx = q[2 * s[1]] - q[2 * s[0]], dy = q[2 * s[1] + 1] - q[2 * s[0] + 1], m = Math.hypot(dx, dy);
            for (int i = s[0] + 1; i < s[1]; i++) {
                double ex = q[2 * i] - q[2 * s[0]], ey = q[2 * i + 1] - q[2 * s[0] + 1], d = m < 0.01 ? Math.hypot(ex, ey) : Math.abs(ex * dy - ey * dx) / m;
                if (d > most) {
                    most = d;
                    at = i;
                }
            }
            if (at < 0) continue;
            stay[at] = true;
            todo.push(new int[]{s[0], at});
            todo.push(new int[]{at, s[1]});
        }
        // NOTE's own strokes have points close together; a long straight bit gets some in between.
        List<Float> out = new ArrayList<>();
        for (int i = 0, last = 0; i < n; i++) {
            if (!stay[i]) continue;
            if (i > 0) {
                int steps = (int) (Math.hypot(q[2 * i] - q[2 * last], q[2 * i + 1] - q[2 * last + 1]) / 8);
                for (int s = 1; s <= steps; s++) {
                    float f = s / (steps + 1f);
                    out.add(q[2 * last] + (q[2 * i] - q[2 * last]) * f);
                    out.add(q[2 * last + 1] + (q[2 * i + 1] - q[2 * last + 1]) * f);
                }
            }
            out.add(q[2 * i]);
            out.add(q[2 * i + 1]);
            last = i;
        }
        float[] r = new float[out.size()];
        for (int i = 0; i < r.length; i++) r[i] = out.get(i);
        return r;
    }

    private CenterLine() {}
}
