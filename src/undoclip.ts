/**
 * The Multitool Clipboard (in the toolbar's Eraser menu): what the plugin itself erased, kept in files on the tablet
 * (ClipStore.java) so it can be put back later, also on another page or after a restart. At most 100 items or 50 MB.
 *
 * Kept: what is erased in MagWrite's zoom window; Clear
 * page; Erase All; what NOTE's own erasers and lasso take (noteclip.ts). With Settings > Clipboard off, nothing is.
 */
import { PluginCommAPI, PluginFileAPI, PluginNoteAPI, PointUtils } from 'sn-plugin-lib';
import { freeElements, holdElements, letGo } from './elements';
import { layerInUse } from './layers';
import { dropFiles, isPiece, keepPictures, leftDiag, linesOf, sizeOf, wideOf } from './leftovers';
import { Toolbar } from './native';
import { saveAndSettle, waitForNote, withTimeout } from './notewait';
import { argbOf } from './pens';
import { pictureFolders } from './pictures';
import { checkShapes, prepareForInsert, type KeptShape } from './reinsert';
import { getSettings } from './settings';

type Pt = { x: number; y: number };
export type Place = { path: string; page: number };

/** What the list shows of an item. items: how many it holds; left: how many couldn't be kept; whole: how many may come back whole (see `cut`); drawn: how many are drawn from their outline (see `o`). */
export type Clip = {
  id: string;
  bytes: number;
  at: number;
  how: string;
  note: string;
  path: string;
  page: number;
  w: number;
  h: number;
  items: number;
  left: number;
  whole: number;
  drawn?: number;
};

/**
 * One erased thing. A stroke (t 0): thickness, page size in NOTE's units, pen, its points, pressures and directions; cut: NOTE's
 * own Spot Eraser had cut it before (its points don't show where, so it comes back whole); o: a piece
 * that eraser left, which had only an outline: lines through the middle of it (the first of them has o). Anything else: its own fields.
 */
type Saved = {
  t: number;
  l: number;
  w: number;
  mx: number;
  my: number;
  u?: string;
  pt?: number;
  pc?: number;
  p?: number[];
  r?: number[];
  d?: number[];
  cut?: 1;
  o?: 1;
  textBox?: any;
  geometry?: any;
  fiveStar?: any;
  picture?: any;
  file?: string; // the picture's copy, in the clipboard's folder
};

/** What is about to go. cut: NOTE's Spot Eraser took a part of it. go (a stroke the Spot or Region Eraser cuts): the runs of it that go, by its points. */
export type Going = { el: any; cut?: boolean; go?: (pts: Pt[]) => { at: number; p: Pt }[][] };

const HEADING = 100, LINK = 600;
const STROKE = 0, PICTURE = 200, TEXT = 500, GEO = 700, STAR = 800;
const FIELD: Record<number, 'picture' | 'textBox' | 'geometry' | 'fiveStar'> = { [PICTURE]: 'picture', [TEXT]: 'textBox', [GEO]: 'geometry', [STAR]: 'fiveStar' };
const AT_ONCE = 24; // items read or made at the same time
const GROUP = 96; // items put on the page at a time (the library's room is limited)

export const clipDiag = { saved: 'nothing yet', put: 'not used yet' };

let work: Promise<unknown> = Promise.resolve();
/** Saving goes on in the background, one item after the other. */
function later(job: () => Promise<unknown>): Promise<unknown> {
  work = work.then(job, job);
  return work;
}

const round = (v: number) => Math.round(v * 100) / 100;
const flat = (pts: Pt[]) => pts.flatMap(q => [round(q.x), round(q.y)]);

async function all<T>(list: any): Promise<T[]> {
  try {
    const n = (await list?.size()) ?? 0;
    return n > 0 ? await list.getRange(0, n) : [];
  } catch {
    return [];
  }
}

/** Do something for each of a list, a number at a time. */
export async function each<A, B>(list: A[], job: (a: A) => Promise<B>): Promise<B[]> {
  const out: B[] = [];
  for (let i = 0; i < list.length; i += AT_ONCE) out.push(...(await Promise.all(list.slice(i, i + AT_ONCE).map(job))));
  return out;
}

const layerOf = (e: any) => (typeof e?.layerNum === 'number' && e.layerNum >= 0 ? e.layerNum : 0);

/** What can be noted at once: everything but a stroke's points. Null: it can't be kept (a heading or link belongs to its page). */
function plain(e: any): Saved | null {
  const s: Saved = { t: e?.type, l: layerOf(e), w: e?.thickness ?? 0, mx: e?.maxX ?? 0, my: e?.maxY ?? 0 };
  if (e?.userData) s.u = String(e.userData);
  if (s.t === STROKE && e.stroke) return { ...s, pt: e.stroke.penType, pc: e.stroke.penColor ?? 0 };
  const field = FIELD[s.t];
  if (!field || !e[field]) return null;
  s[field] = JSON.parse(JSON.stringify(e[field]));
  return s;
}

/** A stroke's points, as one or (cut by the eraser) more strokes. Empty: they couldn't be read. */
async function withPoints(g: Going, s: Saved, size: () => Promise<{ w: number; h: number }>): Promise<Saved[]> {
  const st = g.el.stroke;
  const [pts, press, dirs, cuts] = await Promise.all([all<Pt>(st.points), all<number>(st.pressures), all<Pt>(st.markPenDirection), all<number>(st.eraseLineTrailNums)]);
  if (!pts.length) return g.go ? [] : piece(g.el, s, await size());
  const n = pts.length;
  const one = (p: Pt[], r: number[], d: Pt[]): Saved => ({ ...s, p: flat(p), ...(r.length ? { r } : {}), ...(d.length ? { d: flat(d) } : {}), ...(cuts.length || g.cut ? { cut: 1 as const } : {}) });
  if (!g.go) return [one(pts, press.length === n ? press : [], dirs.length === n ? dirs : [])];
  return g.go(pts).map(run => {
    const at = run.map(q => Math.round(q.at));
    return one(run.map(q => q.p), press.length === n ? at.map(i => press[i]) : [], dirs.length === n ? at.map(i => dirs[i]) : []);
  });
}

/** A piece Supernote's Spot Eraser left, as strokes that look like it. Empty: it can't be done. */
async function piece(el: any, s: Saved, size: { w: number; h: number }): Promise<Saved[]> {
  const { lines, pen, thickness } = await linesOf(el, size);
  return lines.map((l, i) => ({ ...s, w: thickness, pt: pen, p: flat(l), r: l.map(() => 2000), ...(i ? {} : { o: 1 as const }) }));
}

type Box = [number, number, number, number];

/** What ClipPicture.java draws. fine: for the large picture, with more of the lines' points. */
function pictureOf(list: Saved[], w: number, h: number, fine = false): string {
  const box: Box = [Infinity, Infinity, -Infinity, -Infinity];
  const reach = (x: number, y: number, by = 0) => {
    box[0] = Math.min(box[0], x - by);
    box[1] = Math.min(box[1], y - by);
    box[2] = Math.max(box[2], x + by);
    box[3] = Math.max(box[3], y + by);
  };
  const toPage = (x: number, y: number): Pt => PointUtils.emrPoint2Android({ x, y }, { width: w, height: h });
  const wide = (t: number) => wideOf(t, w);
  const out: any[] = [];
  const most = Math.max(12, Math.min(fine ? 1000 : 120, Math.floor((fine ? 200000 : 40000) / Math.max(1, list.length)))); // points for one line
  for (const s of list) {
    if (s.p) {
      const n = s.p.length / 2, step = Math.max(1, Math.ceil(n / most)), p: number[] = [];
      for (let i = 0; i < n; i = i === n - 1 ? n : Math.min(n - 1, i + step)) {
        const q = toPage(s.p[2 * i], s.p[2 * i + 1]);
        p.push(Math.round(q.x * 10) / 10, Math.round(q.y * 10) / 10);
        reach(q.x, q.y, wide(s.w) / 2);
      }
      if (p.length === 2) p.push(p[0] + 0.5, p[1]);
      // White writing would be invisible on the small picture.
      out.push({ k: 'line', w: wide(s.w), c: s.pc === 254 ? 0xffd8d8d8 | 0 : colorOf(s.pt, s.pc), p });
    } else if (s.geometry) {
      const g = s.geometry, c = g.ellipseCenterPoint;
      const pen = { w: wide(g.penWidth || s.w || 400), c: colorOf(g.penType, g.penColor) };
      if (String(g.type).startsWith('GEO_c') || String(g.type).startsWith('GEO_e')) {
        if (!c) continue;
        const r = Math.max(g.ellipseMajorAxisRadius, g.ellipseMinorAxisRadius);
        reach(c.x, c.y, r);
        out.push({ k: 'oval', ...pen, x: c.x, y: c.y, a: g.ellipseMajorAxisRadius, b: g.ellipseMinorAxisRadius, turn: g.ellipseAngle || 0 });
      } else if (Array.isArray(g.points) && g.points.length) {
        const pts: Pt[] = g.type === 'GEO_polygon' ? [...g.points, g.points[0]] : g.points;
        pts.forEach(q => reach(q.x, q.y, pen.w));
        out.push({ k: 'line', ...pen, p: flat(pts) });
      }
    } else if (s.fiveStar) {
      const pts: Pt[] = (s.fiveStar.points ?? []).map((q: Pt) => toPage(q.x, q.y));
      if (!pts.length) continue;
      pts.forEach(q => reach(q.x, q.y, 3));
      out.push({ k: 'line', w: 3, c: 0xff000000 | 0, p: flat([...pts, pts[0]]) });
    } else {
      const r = s.textBox?.textRect ?? s.picture?.rect;
      if (!r) continue;
      const at: Box = [r.left, r.top, r.right, r.bottom]; // page pixels, a picture's too
      reach(at[0], at[1]);
      reach(at[2], at[3]);
      out.push(s.picture ? { k: 'picture', file: s.file ?? '', r: at } : { k: 'text', s: String(s.textBox.textContentFull ?? ''), size: s.textBox.fontSize || 40, r: at });
    }
  }
  if (!out.length) box.splice(0, 4, 0, 0, 1, 1);
  return JSON.stringify({ box, list: out });
}

/** An item's picture, drawn to fit in wide x high (pixels): a PNG, base64. */
export async function largePicture(c: Clip, wide: number, high: number): Promise<string> {
  return Toolbar.clipDraw(pictureOf(JSON.parse(await Toolbar.clipData(c.id)), c.w, c.h, true), Math.round(wide), Math.round(high));
}

/** A pen color as the note has it (a marker's are one higher), for the screen. */
function colorOf(type: number | undefined, color: number | undefined): number {
  const c = color ?? 0;
  if (c === 0x9e || c === 0x9d) return 0xff5a5a5a | 0;
  if (c === 0xca || c === 0xc9) return 0xffaaaaaa | 0;
  return type === 11 && c === 1 ? 0xff000000 | 0 : argbOf(c);
}

const noteName = (path: string) => (path.split('/').pop() ?? '').replace(/\.[^.]*$/, '');

/** Something is about to be erased: its item for the clipboard. Then keepIt() once it's gone, or forgetIt() if it stayed. */
export type Pending = { keepIt: (only?: (e: any) => boolean, left?: number) => void; forgetIt: () => void };

/**
 * Call it before the erase when pictures may be among them (their files are copied now; NOTE may drop them), and
 * wait for it; else just after. The items may be given back (freeElements) from then on.
 */
export async function aboutToGo(list: Going[], how: string, at: Place & { w?: number; h?: number }): Promise<Pending> {
  if (!getSettings().clipNote) {
    clipDiag.saved = `${how}: not kept, Settings > Clipboard is off`;
    return { keepIt: () => {}, forgetIt: () => {} };
  }
  const when = Date.now();
  holdElements(list.map(g => g.el));
  let done = false;
  let id = '';
  const saved = list.map(g => {
    try {
      return plain(g.el);
    } catch {
      return null;
    }
  });
  const end = () => {
    if (!done) letGo(list.map(g => g.el));
    done = true;
  };
  try {
    let no = 0;
    for (const s of saved) {
      const from = s?.picture?.picturePath;
      if (!s || !from) continue;
      if (!id) id = await Toolbar.clipNext();
      s.file = (await Toolbar.clipFile(id, ++no, String(from))) || undefined;
    }
  } catch {
    // those pictures can't be kept
  }
  const forgetIt = () => {
    if (id && !done) Toolbar.clipDelete(id).catch(() => {});
    end();
  };
  const keepIt = (only?: (e: any) => boolean, left = 0) => {
    void later(async () => {
      const t0 = Date.now();
      try {
        const went = list.map((g, i) => ({ g, s: saved[i] })).filter(x => !only || only(x.g.el));
        if (!went.length) {
          clipDiag.saved = `${how}: nothing had gone`;
          return forgetIt();
        }
        let { w, h } = at;
        const size = async () => {
          if (!w || !h) ({ w, h } = await sizeOf(at));
          return { w: w!, h: h! };
        };
        await size();
        const got = await each(went, async ({ g, s }) => {
          if (!s || (s.t === PICTURE && !s.file)) return null;
          if (s.t !== STROKE) return [s];
          const parts = await withPoints(g, s, size).catch(() => []);
          return parts.length ? parts : null;
        });
        const items = got.flatMap(x => x ?? []);
        left += got.filter(x => !x).length;
        if (!items.length) {
          clipDiag.saved = `${how}: ${left} couldn't be kept`;
          return forgetIt();
        }
        if (!id) id = await Toolbar.clipNext();
        const info: Omit<Clip, 'id' | 'bytes'> = {
          at: when,
          how,
          note: noteName(at.path),
          path: at.path,
          page: at.page,
          w: w!,
          h: h!,
          items: got.filter(Boolean).length,
          left,
          whole: items.filter(s => s.cut).length,
          drawn: items.filter(s => s.o).length,
        };
        if (info.drawn) leftDiag.pieces = `${how}: ${info.drawn} kept as ${items.length - (info.items - info.drawn)} lines`;
        await Toolbar.clipSave(id, JSON.stringify(info), JSON.stringify(items), pictureOf(items, w!, h!));
        changes++;
        clipDiag.saved = `${how}: ${info.items} kept${left ? `, ${left} not` : ''}${info.drawn ? `, ${info.drawn} from their outlines` : ''}, in ${Date.now() - t0} ms`;
      } catch (e) {
        clipDiag.saved = `${how}: failed (${String(e)})`;
        forgetIt();
      } finally {
        end();
      }
    });
  };
  return { keepIt, forgetIt };
}

/** How many of these items belong to their page (headings, links): neither kept nor sure to come back. */
export function belonging(els: any[]): { headings: number; links: number; others: number } {
  const n = { headings: 0, links: 0, others: 0 };
  for (const e of els) {
    if (e?.type === HEADING) n.headings++;
    else if (e?.type === LINK) n.links++;
    else {
      let s: Saved | null = null;
      try {
        s = plain(e);
      } catch {
        // can't be read
      }
      if (!s) n.others++;
    }
  }
  return n;
}

/**
 * For Restore page: these items, with the pieces Supernote's Spot Eraser left (which have no points) made into strokes.
 * made: those strokes, to be given back afterwards; the pieces themselves stay as they are.
 */
export async function withPiecesDrawn(els: any[], at: Place): Promise<{ list: any[]; made: any[] }> {
  const which = await each(els, isPiece), made: any[] = [], list: any[] = [];
  let size: { w: number; h: number } | null = null, pieces = 0, lost = 0;
  for (let i = 0; i < els.length; i++) {
    if (!which[i]) {
      list.push(els[i]);
      continue;
    }
    pieces++;
    size = size ?? (await sizeOf(at));
    const s = plain(els[i]);
    const got = s ? await piece(els[i], s, size).catch(() => []) : [];
    const strokes = (await each(got, x => make(x, at.page, x.l, []))).filter(Boolean);
    if (!strokes.length) lost++;
    made.push(...strokes);
    list.push(...strokes);
  }
  if (pieces) leftDiag.pieces = `Restore page: ${pieces - lost} of ${pieces} drawn, as ${made.length} lines`;
  return { list, made };
}

// ------------------------------------------------------------------ Erase All: NOTE deletes what its lasso selected

/** Read a page's items (saved first). Null: couldn't. */
async function readItems(at: Place): Promise<any[] | null> {
  await withTimeout(PluginNoteAPI.saveCurrentNote() as Promise<any>, 5000, null);
  const res: any = await PluginFileAPI.getElements(at.page, at.path);
  return res?.success && Array.isArray(res.result) ? res.result : null;
}

/** What an item is like, to tell whether it's still there (the numbers change when others go). */
async function likeness(e: any): Promise<string> {
  const s = plain(e);
  if (!s) return JSON.stringify([e?.type, layerOf(e), e?.link, e?.title]);
  if (s.t !== STROKE) return JSON.stringify({ ...s, picture: s.picture?.rect });
  const n = await e.stroke.points.size();
  if (!(n > 0)) {
    // A piece left by Supernote's Spot Eraser: by its outline.
    const parts = await e.contoursSrc?.size();
    return JSON.stringify([s, parts, parts > 0 ? await e.contoursSrc.get(0) : null]);
  }
  const [a, b, c] = await Promise.all([0, n >> 1, n - 1].map(i => e.stroke.points.get(i)));
  return JSON.stringify([s, n, a, b, c]);
}

/**
 * A key by which an item on a page is known again when the page is read anew, and how many points it has. Quicker than
 * likeness: for a stroke only where it begins, and whether NOTE's Spot Eraser has cut it.
 */
export async function keyOf(e: any): Promise<{ key: string; n: number }> {
  if (e?.type !== STROKE || !e.stroke) return { key: await likeness(e), n: 0 };
  const st = e.stroke;
  const n = Math.max(0, (await st.points.size()) ?? 0);
  if (!n) {
    const parts = Math.max(0, (await e.contoursSrc?.size()) ?? 0);
    return { key: JSON.stringify(['piece', layerOf(e), e.thickness, st.penType, st.penColor, parts, parts ? (await e.contoursSrc.get(0))?.slice?.(0, 3) : null]), n: 40 };
  }
  const [first, cuts] = await Promise.all([st.points.get(0), st.eraseLineTrailNums.size()]);
  return { key: JSON.stringify([layerOf(e), e.thickness, st.penType, st.penColor, n, first?.x, first?.y, Math.max(0, cuts ?? 0)]), n };
}

/** What tells whether a kept item is on its page again (NOTE's undo brought it back, or it was put back before). */
function placeKey(s: Saved, n: number, first: Pt | null): string {
  if (s.t === STROKE) return JSON.stringify([s.l, s.pt, s.pc, s.w, Math.max(2, n), Math.round(first?.x ?? 0), Math.round(first?.y ?? 0)]);
  const g = s.geometry;
  return JSON.stringify([s.t, s.l, s.textBox?.textRect, s.textBox?.textContentFull, s.picture?.rect, g && [g.type, g.points, g.ellipseCenterPoint, g.ellipseAngle], s.fiveStar?.points]);
}

/** Of these items, the ones that aren't on that page now. */
async function notThere(list: Saved[], at: Place): Promise<Saved[]> {
  const els = (await readItems(at).catch(() => null)) ?? [];
  try {
    const there = new Set(
      await each(els, async e => {
        const s = plain(e);
        if (!s) return '';
        const n = s.t === STROKE ? await e.stroke.points.size() : 0;
        return n < 1 && s.t === STROKE ? '' : placeKey(s, n, s.t === STROKE ? await e.stroke.points.get(0) : null);
      }),
    );
    return list.filter(s => !there.has(placeKey(s, (s.p?.length ?? 0) / 2, s.p ? { x: s.p[0], y: s.p[1] } : null)));
  } finally {
    freeElements(els);
  }
}

/** Before Erase All: read the page. Answers what to do afterwards: with true it looks up what went and keeps that. */
export async function beforeEraseAll(at: Place): Promise<(erased: boolean) => void> {
  if (!getSettings().clipNote) {
    clipDiag.saved = 'Erase All: not kept, Settings > Clipboard is off';
    return () => {};
  }
  let was: any[] | null = null;
  try {
    was = await readItems(at);
  } catch {
    // told below
  }
  if (!was) {
    clipDiag.saved = "Erase All: the page couldn't be read, so it isn't kept";
    return () => {};
  }
  const list = was;
  const { files } = await keepPictures(list, at).catch(() => ({ files: [] as string[] }));
  const p = await aboutToGo(list.map(el => ({ el })), 'Erase All', at);
  dropFiles(files); // the clipboard has its own copies now
  return erased => {
    if (!erased) {
      p.forgetIt();
      freeElements(list);
      return;
    }
    void later(async () => {
      const now = await readItems(at).catch(() => null);
      try {
        if (!now) throw new Error("the page couldn't be read afterwards");
        const still = new Map<string, number>();
        for (const k of now.length ? await each(now, likeness) : []) still.set(k, (still.get(k) ?? 0) + 1);
        const stays = new Set<any>();
        const were = now.length ? await each(list, likeness) : [];
        were.forEach((k, i) => {
          const n = still.get(k) ?? 0;
          if (n > 0) stays.add(list[i]);
          still.set(k, n - 1);
        });
        p.keepIt(e => !stays.has(e));
      } catch (e) {
        clipDiag.saved = `Erase All: failed (${String(e)})`;
        p.forgetIt();
      } finally {
        freeElements(now ?? []);
        freeElements(list);
      }
    });
  };
}

// ------------------------------------------------------------------ the list, and putting back

/** The items, newest first (after what is still being saved). */
let changes = 0;
/** Goes up whenever something was added, so a list that's still open can tell (clipscreen.tsx). */
export const clipChanges = () => changes;

export async function clips(): Promise<Clip[]> {
  const until = Date.now() + 8000;
  for (let w = null as unknown; w !== work && Date.now() < until; ) await withTimeout((w = work) as Promise<unknown>, 8000, null); // one may add another
  return JSON.parse(await Toolbar.clipList());
}

async function make(s: Saved, page: number, layer: number, files: string[]): Promise<any> {
  const made: any = await PluginCommAPI.createElement(s.t);
  const el = made?.success ? made.result : null;
  if (!el) return null;
  try {
    el.type = s.t;
    el.pageNum = page;
    el.layerNum = layer;
    el.thickness = s.w;
    el.maxX = s.mx;
    el.maxY = s.my;
    if (s.u) el.userData = s.u;
    if (s.t !== STROKE) {
      const field = FIELD[s.t];
      el[field] = JSON.parse(JSON.stringify(s[field]));
      if (s.t === PICTURE) {
        const to = await pictureFor(s.file ?? '', files);
        if (!to) throw new Error('its file is missing');
        el.picture.picturePath = to;
      }
      return el;
    }
    const pairs = (l: number[]) => Array.from({ length: l.length / 2 }, (_, i) => ({ x: l[2 * i], y: l[2 * i + 1] }));
    const pts = pairs(s.p!), r = [...(s.r ?? [])], d = pairs(s.d ?? []);
    if (pts.length === 1) {
      // NOTE wants two.
      pts.push({ x: pts[0].x + 1, y: pts[0].y });
      if (r.length) r.push(r[0]);
      if (d.length) d.push(d[0]);
    }
    el.stroke.penType = s.pt;
    el.stroke.penColor = s.pc;
    if (!(await el.stroke.points.setRange(0, pts.length, pts))) throw new Error('its points were refused');
    if (r.length) await el.stroke.pressures.setRange(0, r.length, r);
    if (d.length) await el.stroke.markPenDirection.setRange(0, d.length, d);
    return el;
  } catch {
    freeElements([el]);
    return null;
  }
}

/**
 * New strokes (or a shape) that look like this one, this far away (page pixels), for MagWrite's lasso. One, but for a stroke NOTE's Spot
 * Eraser has cut: its points don't show where, so what's left of it is drawn from its outline. Null: it can't be done.
 */
export async function shifted(el: any, at: { page: number; w: number; h: number }, dx: number, dy: number): Promise<any[] | null> {
  const s = plain(el), size = { width: at.w, height: at.h };
  if (s?.t === GEO) {
    const g = s.geometry, move = (q: Pt) => ({ ...q, x: q.x + dx, y: q.y + dy });
    if (Array.isArray(g.points)) g.points = g.points.map(move);
    if (g.ellipseCenterPoint) g.ellipseCenterPoint = move(g.ellipseCenterPoint);
    const one = await make(s, at.page, s.l, []);
    return one ? [one] : null;
  }
  if (!s || s.t !== STROKE) return null;
  const cut = ((await el.stroke.eraseLineTrailNums?.size()) ?? 0) > 0;
  const parts = cut ? await piece(el, s, at) : await withPoints({ el }, s, async () => at);
  if (!parts.length) return null;
  const from = PointUtils.androidPoint2Emr({ x: 0, y: 0 }, size), to = PointUtils.androidPoint2Emr({ x: dx, y: dy }, size);
  const by = [to.x - from.x, to.y - from.y];
  const made = await Promise.all(parts.map(x => make({ ...x, p: x.p!.map((v, i) => round(v + by[i % 2])) }, at.page, x.l, [])));
  if (made.every(Boolean)) return made;
  freeElements(made.filter(Boolean));
  return null;
}

/** Copy a kept picture to where NOTE can read it. */
async function pictureFor(name: string, files: string[]): Promise<string | null> {
  if (!name) return null;
  for (const dir of await pictureFolders()) {
    const to = await Toolbar.picturePath(dir, `undo-${name}`);
    if (to && (await Toolbar.clipFileOut(name, to))) {
      files.push(to);
      return to;
    }
  }
  return null;
}

const ok = (res: any) => !!res?.success && res.result !== false;
const errText = (res: any) => (!res ? 'no answer' : res.error ? `code ${res.error.code ?? '?'}: ${res.error.message ?? 'no message'}` : 'it answered false');

/**
 * Put an item on the page showing now, where it was on its own page. It stays in the clipboard. Null when all of it is
 * there, or what to tell.
 */
export async function putBack(c: Clip, to: Place): Promise<string | null> {
  const t0 = Date.now();
  const size: any = await PluginFileAPI.getPageSize(to.path, to.page);
  const { width: w, height: h } = (size?.success && size.result) || {};
  if (w > 0 && h > 0 && (w !== c.w || h !== c.h)) return 'This page has another size than the one it was erased from, so it was not put back.';
  let list: Saved[] = JSON.parse(await Toolbar.clipData(c.id));
  const own = to.path === c.path && to.page === c.page; // its own page: every item on its own layer
  const use = own ? null : ((await layerInUse(to.path, to.page)) ?? 0);
  await saveAndSettle();
  if (own) {
    // Not twice: some of it may be back already, through NOTE's undo.
    list = await notThere(list, to);
    if (!list.length) {
      clipDiag.put = `${c.how}: all of it was there already`;
      return "It's already there on the page, so nothing was added.";
    }
  }
  const files: string[] = [], shapes: KeptShape[] = [];
  let put = 0, failed = 0, last = '';
  const byLayer = new Map<number, Saved[]>();
  for (const s of list) {
    const l = own ? s.l : s.t === STROKE ? Math.max(0, use!) : 0; // NOTE has other things than writing on Main
    byLayer.set(l, [...(byLayer.get(l) ?? []), s]);
  }
  for (const [layer, items] of byLayer) {
    for (let i = 0; i < items.length; i += GROUP) {
      const part = items.slice(i, i + GROUP);
      const els = (await each(part, s => make(s, to.page, layer, files))).filter(Boolean);
      failed += part.length - els.length;
      if (!els.length) continue;
      try {
        const prep = await prepareForInsert(els, to.page, layer);
        shapes.push(...prep.shapes);
        failed += prep.missingPictures;
        if (!prep.list.length) continue;
        const res: any = await PluginCommAPI.insertPageElements(prep.list, to.page, layer);
        if (ok(res)) {
          put += prep.list.length;
          continue;
        }
        last = errText(res);
        // One bad item mustn't lose the others; and its layer may be gone: then on Main.
        for (const e of prep.list) {
          let one: any = await PluginCommAPI.insertPageElements([e], to.page, layer);
          if (!ok(one) && layer) {
            e.layerNum = 0;
            one = await PluginCommAPI.insertPageElements([e], to.page, 0);
          }
          if (ok(one)) put++;
          else {
            failed++;
            last = errText(one);
          }
        }
      } finally {
        freeElements(els);
      }
    }
  }
  let sizes = '';
  if (put) {
    try {
      await saveAndSettle();
      if (shapes.length) sizes = `, ${await checkShapes(to.path, to.page, shapes)}`;
      await PluginCommAPI.reloadFile();
      await waitForNote(undefined, 3000);
      await PluginCommAPI.jumpToPage(to.page);
      await waitForNote(to.page, 3000);
    } catch {
      // shown at the next redraw
    }
  }
  for (const f of files) Toolbar.clipFileDone(f);
  clipDiag.put = `${c.how}: put back ${put}, failed ${failed}${last ? ` (${last})` : ''}${sizes}, in ${Date.now() - t0} ms`;
  if (!put) return `Nothing could be put back${last ? ` (${last})` : ''}.`;
  return failed ? `Put back ${put}; ${failed} couldn't be${last ? ` (${last})` : ''}.` : null;
}
