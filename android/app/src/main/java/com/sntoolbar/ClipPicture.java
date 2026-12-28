package com.sntoolbar;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The picture of an item in the Multitool Clipboard: a small one, kept with it, and a large one, drawn when it's asked for. What to draw comes as JSON, in page pixels:
 * {box: [left, top, right, bottom], list: [{k: "line", w, c, p: [x, y, ...]}, {k: "oval", w, c, x, y, a, b, turn},
 * {k: "text", s, size, r: [l, t, r, b]}, {k: "picture", file, r}]}.
 */
final class ClipPicture {
    static final int WIDTH = 840, HEIGHT = 300;
    private static final int PAD = 12;

    static Bitmap draw(String json, java.io.File dir) throws JSONException {
        return draw(json, dir, WIDTH, HEIGHT, 1.5f);
    }

    /** As large as fits in wide x high (pixels), but at most `most` times its size on the page. */
    static Bitmap draw(String json, java.io.File dir, int wide, int high, float most) throws JSONException {
        JSONObject o = new JSONObject(json);
        RectF box = rect(o.getJSONArray("box"));
        float w = Math.max(1, box.right - box.left), h = Math.max(1, box.bottom - box.top);
        float k = Math.min(most, Math.min((wide - 2 * PAD) / w, (high - 2 * PAD) / h));
        Bitmap out = Bitmap.createBitmap(Math.max(1, Math.round(w * k) + 2 * PAD), Math.max(1, Math.round(h * k) + 2 * PAD), Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        c.drawColor(0xffffffff);
        c.translate(PAD - box.left * k, PAD - box.top * k);
        c.scale(k, k);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        JSONArray list = o.getJSONArray("list");
        for (int i = 0; i < list.length(); i++) {
            JSONObject x = list.getJSONObject(i);
            String kind = x.getString("k");
            p.setColor(x.optInt("c", 0xff000000));
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max((float) x.optDouble("w", 2), 1.2f / k)); // thin lines stay visible when small
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
            if (kind.equals("line")) {
                JSONArray q = x.getJSONArray("p");
                Path path = new Path();
                for (int n = 0; n + 1 < q.length(); n += 2) {
                    float a = (float) q.getDouble(n), b = (float) q.getDouble(n + 1);
                    if (n == 0) path.moveTo(a, b);
                    else path.lineTo(a, b);
                }
                c.drawPath(path, p);
            } else if (kind.equals("oval")) {
                c.save();
                float a = (float) x.getDouble("a"), b = (float) x.getDouble("b");
                c.translate((float) x.getDouble("x"), (float) x.getDouble("y"));
                c.rotate((float) x.optDouble("turn", 0));
                c.drawOval(new RectF(-a, -b, a, b), p);
                c.restore();
            } else if (kind.equals("text")) {
                RectF r = rect(x.getJSONArray("r"));
                float size = Math.max(8, (float) x.optDouble("size", 40)), y = r.top + size;
                p.setStyle(Paint.Style.FILL);
                p.setTextSize(size);
                for (String line : x.getString("s").split("\n")) {
                    String rest = line;
                    do {
                        if (y > r.bottom + size) break;
                        int fit = Math.max(1, p.breakText(rest, true, Math.max(size, r.right - r.left), null));
                        if (fit < rest.length()) { // at a space if there's one
                            int space = rest.lastIndexOf(' ', fit);
                            if (space > 0) fit = space;
                        } else fit = rest.length();
                        c.drawText(rest.substring(0, fit), r.left, y, p);
                        rest = rest.substring(fit).trim();
                        y += size * 1.25f;
                    } while (!rest.isEmpty());
                }
            } else if (kind.equals("picture")) {
                RectF r = rect(x.getJSONArray("r"));
                String file = x.optString("file", "");
                BitmapFactory.Options small = new BitmapFactory.Options();
                small.inSampleSize = Math.max(1, (int) (1 / k) / 2);
                Bitmap b = file.matches("[0-9]+-[0-9]+\\.[a-z0-9]+") ? BitmapFactory.decodeFile(new java.io.File(dir, file).getPath(), small) : null;
                if (b != null) c.drawBitmap(b, null, r, p);
                else c.drawRect(r, p);
            }
        }
        return out;
    }

    private static RectF rect(JSONArray a) throws JSONException {
        return new RectF((float) a.getDouble(0), (float) a.getDouble(1), (float) a.getDouble(2), (float) a.getDouble(3));
    }

    private ClipPicture() {}
}
