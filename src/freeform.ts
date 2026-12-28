// The Freeform layout: buttons anywhere on the screen (Settings > Layouts > Freeform), each with a border
// around it. With Connect buttons, those side by side share one border and move together.
// Everything here is in screen pixels, and a place is the middle of a button. A saved layout keeps the
// screen and button size it was made with, so it can be fitted to another size or a turned screen.
import type { SizeLevel } from './settings';

export type XY = [number, number];
export interface FreeLayout {
  w: number; // the screen
  h: number;
  d: number; // a button's diameter
  e?: number; // the space from a button to the screen's edge, in diameters (0.07 if it isn't there)
  s?: number; // from one button to the next side by side, in diameters (see stepOf)
  t?: number; // the borders don't go above this (Supernote's pull-down menu starts there)
  at: Record<string, XY>; // by name: P, L, E, S, 1, 2, 3
  // Auto rotate: how each button's clump was turned since the user arranged it: quarter turns clockwise, + 4 if mirrored after
  // that, + 8 if it was arranged on the right half of the screen. Not there: it's as arranged. (Turn in FreeToolbar.java.)
  turn?: Record<string, number>;
}

export const FREE_IDS = ['P', 'L', 'E', 'S', '1', '2', '3'];

/** A button's diameter, as ToolbarView draws it. */
export const freeSize = (size: SizeLevel, density: number) => 46 * density * [0.8, 1, 1.25][size];

type Screen = Pick<FreeLayout, 'w' | 'h' | 'd' | 'e' | 's' | 't'>;

/** The border is this far outside each button, as ToolbarView draws it. */
export const PAD = 5 / 46;
const EDGE = PAD + 0.07;
/** Side by side: connected (inside one border, as in the other layouts), or each with its own (the borders touch). */
export const STEP_JOINED = 50 / 46;
export const STEP_APART = 1 + 2 * PAD;
const LEAST = 0.98; // of a step: the closest two can be, with room for rounding
/** What a button let go close by clicks against: another button (Magnet in Layouts), the screen's edges (Magnet in Settings). */
export type Magnets = { buttons: boolean; edges: boolean };

const PULL_STEP = 0.38; // how near the magnet takes a button to a spot beside another one
const PULL_EDGE = 0.5; // ... and to an edge

/** The nearest a button's middle comes to an edge. */
const low = (l: Pick<Screen, 'd' | 'e'>) => l.d * (0.5 + (l.e ?? 0.07));
/** From one button to the next. Layouts from before the borders had 1.13 (0.5.57, 0.5.58), then 1 (0.5.59). */
const stepOf = (l: Pick<Screen, 'd' | 'e' | 's'>) => l.d * (l.s ?? (l.e === undefined ? 1.13 : 1));
/** The same for the top, with the border right against the line it stays under. */
const topOf = (l: Pick<Screen, 'd' | 'e' | 't'>) => Math.max(low(l), l.t ? l.t + l.d * (0.5 + PAD) : 0);
/** The first and last place across (0) or down (1) the screen. */
const from = (l: Screen, axis: number) => (axis ? topOf(l) : low(l));
const till = (l: Screen, axis: number) => (axis ? l.h : l.w) - low(l);
const clamp = (v: number, l: Screen, axis: number) => Math.max(from(l, axis), Math.min(till(l, axis), v));
const far = (a: XY, b: XY) => Math.hypot(a[0] - b[0], a[1] - b[1]);

/** Pen, Lasso, Eraser and Settings down the right edge from the top; 1, 2 and 3 up from the bottom, side by side. */
export function defaultFree(w: number, h: number, d: number, s = STEP_APART, t = 0): FreeLayout {
  const e = EDGE, x = w - low({ d, e }), end = Math.max(topOf({ d, e, t }), h * 0.078), step = d * s;
  const at: Record<string, XY> = {};
  ['P', 'L', 'E', 'S'].forEach((id, i) => (at[id] = [x, end + i * step]));
  ['1', '2', '3'].forEach((id, i) => (at[id] = [x, h - end - (2 - i) * step]));
  return { w, h, d, e, s, t, at };
}

const isFree = (p: XY, others: XY[], l: Screen) => others.every(o => far(o, p) >= stepOf(l) * LEAST);
const inside = (p: XY, l: Screen) =>
  [0, 1].every(axis => Math.abs(clamp(p[axis], l, axis) - p[axis]) < 0.5);

/** Spots beside a button: in 16 directions, against the screen's edges, and (`two`) beside two buttons at once. */
function touching(others: XY[], l: Screen): { q: XY; two?: boolean }[] {
  const out: { q: XY; two?: boolean }[] = [], d = stepOf(l), e = low(l);
  others.forEach((o, n) => {
    for (let i = 0; i < 16; i++) out.push({ q: [o[0] + d * Math.cos((i * Math.PI) / 8), o[1] + d * Math.sin((i * Math.PI) / 8)] });
    for (const x of [e, l.w - e]) {
      const a = d * d - (x - o[0]) ** 2;
      if (a >= 0) out.push({ q: [x, o[1] + Math.sqrt(a)] }, { q: [x, o[1] - Math.sqrt(a)] });
    }
    for (const y of [topOf(l), l.h - e]) {
      const a = d * d - (y - o[1]) ** 2;
      if (a >= 0) out.push({ q: [o[0] + Math.sqrt(a), y] }, { q: [o[0] - Math.sqrt(a), y] });
    }
    for (const b of others.slice(n + 1)) {
      const c = far(o, b);
      if (c > 2 * d || c < 1) continue;
      const t = Math.sqrt(d * d - (c * c) / 4) / c, mx = (o[0] + b[0]) / 2, my = (o[1] + b[1]) / 2;
      const vx = (b[1] - o[1]) * t, vy = (b[0] - o[0]) * t;
      out.push({ q: [mx + vx, my - vy], two: true }, { q: [mx - vx, my + vy], two: true });
    }
  });
  return out;
}

/** Buttons that partly cover one of the others, moved off it together until they're side by side. Null: too far over. */
function pushOff(list: XY[], others: XY[], l: Screen): XY[] | null {
  let at = list;
  for (let i = 0; i < 4; i++) {
    let from: XY | null = null, to: XY | null = null;
    for (const p of at) for (const o of others) if (far(p, o) < stepOf(l) * LEAST && (!from || far(p, o) < far(from, to!))) [from, to] = [p, o];
    if (!from || !to) return at.every(p => inside(p, l)) ? at : null;
    const c = far(from, to);
    if (c < stepOf(l) / 2) return null;
    const by = stepOf(l) / c - 1, x = (from[0] - to[0]) * by, y = (from[1] - to[1]) * by;
    at = at.map(p => [p[0] + x, p[1] + y] as XY);
  }
  return null;
}

/** The nearest place to `want` that is on the screen and doesn't overlap the others. */
function nearest(want: XY, others: XY[], l: Screen): XY {
  const p: XY = [clamp(want[0], l, 0), clamp(want[1], l, 1)];
  if (isFree(p, others, l)) return p;
  let best: XY | null = null;
  const look = (list: XY[]) => {
    for (const q of list) if (inside(q, l) && isFree(q, others, l) && (!best || far(q, p) < far(best, p))) best = q;
  };
  look(touching(others, l).map(t => t.q));
  if (best) return best;
  const grid: XY[] = []; // surrounded on all sides
  for (let y = topOf(l); y <= l.h - low(l); y += l.d / 2) for (let x = low(l); x <= l.w - low(l); x += l.d / 2) grid.push([x, y]);
  look(grid);
  return best ?? p;
}

/**
 * Where a dragged button goes, or null if it would cover another. With the magnets it clicks into a spot
 * beside another button, or against the edges and corners, when it's close to one. Without it, a
 * button pushed a little over another one stops beside it.
 */
export function placeFree(want: XY, others: XY[], l: Screen, magnet: Magnets): XY | null {
  const p: XY = [clamp(want[0], l, 0), clamp(want[1], l, 1)];
  if (magnet.buttons) {
    let best: XY | null = null, len = Infinity;
    for (const { q, two } of touching(others, l)) {
      const by = far(q, p), score = by - (two ? l.d * 0.15 : 0);
      if (by <= l.d * PULL_STEP && score < len && inside(q, l) && isFree(q, others, l)) [best, len] = [q, score];
    }
    if (best) return best;
  }
  if (magnet.edges) {
    const e: XY = [edge(p[0], l, 0), edge(p[1], l, 1)];
    if (isFree(e, others, l)) return e;
  }
  return pushOff([p], others, l)?.[0] ?? null;
}

const edge = (v: number, l: Screen, axis: number) =>
  v - from(l, axis) <= l.d * PULL_EDGE ? from(l, axis) : till(l, axis) - v <= l.d * PULL_EDGE ? till(l, axis) : v;

/** How far places `vs` can go of `by`, all of them on the screen. */
const keep = (vs: number[], l: Screen, axis: number, by: number) =>
  Math.max(from(l, axis) - Math.min(...vs), Math.min(till(l, axis) - Math.max(...vs), by));

/** Buttons dragged together by dx, dy, kept on the screen. Null: one would cover a button left behind. */
export function shiftFree(group: XY[], others: XY[], l: Screen, dx: number, dy: number): XY[] | null {
  const xs = group.map(p => p[0]), ys = group.map(p => p[1]);
  const kx = keep(xs, l, 0, dx), ky = keep(ys, l, 1, dy);
  return pushOff(group.map(p => [p[0] + kx, p[1] + ky] as XY), others, l);
}

/** Buttons moved together, let go with a magnet on: all shift alike, to a button left behind or to the edges. */
export function snapFree(moved: XY[], others: XY[], l: Screen, magnet: Magnets, pull = l.d * PULL_STEP): XY[] {
  const shift = (dx: number, dy: number) => moved.map(p => [p[0] + dx, p[1] + dy] as XY);
  const fits = (list: XY[]) => list.every(p => inside(p, l) && isFree(p, others, l));
  let best: XY[] | null = null, len = pull;
  for (const p of magnet.buttons ? moved : []) {
    for (const { q } of touching(others, l)) {
      if (far(p, q) > len) continue;
      const list = shift(q[0] - p[0], q[1] - p[1]);
      if (!fits(list)) continue;
      best = list;
      len = far(p, q);
    }
  }
  if (best || !magnet.edges) return best ?? moved;
  const toEdge = (axis: number) => {
    const vs = moved.map(p => p[axis]), min = Math.min(...vs), max = Math.max(...vs);
    return edge(min, l, axis) === from(l, axis) ? from(l, axis) - min : edge(max, l, axis) === till(l, axis) ? till(l, axis) - max : 0;
  };
  const list = shift(toEdge(0), toEdge(1));
  return fits(list) ? list : moved;
}

/**
 * The layout for another button size, spacing or screen. Buttons side by side move as one group: they keep
 * their pattern with the new spacing, starting from the edge they're nearest to.
 */
export function fitFree(l: FreeLayout, w: number, h: number, d: number, s = STEP_APART, t = 0): FreeLayout {
  const ids = FREE_IDS.filter(id => l.at[id]);
  if (l.w === w && l.h === h && Math.abs(l.d - d) < 0.01 && l.e === EDGE && l.s === s && (l.t ?? 0) === t) return l;
  const e = EDGE, to_: Screen = { w, h, d, e, s, t };
  const at: Record<string, XY> = {};
  const left = new Set(ids);
  const done: XY[] = [];
  while (left.size) {
    const group = [[...left][0]];
    left.delete(group[0]);
    for (const a of group) for (const b of [...left]) {
      if (far(l.at[a], l.at[b]) <= stepOf(l) * 1.04) {
        group.push(b);
        left.delete(b);
      }
    }
    const side = (axis: 0 | 1) => {
      const was = axis ? l.h : l.w, to = axis ? h : w, first = from(to_, axis), last = till(to_, axis);
      const vs = group.map(id => l.at[id][axis]);
      const min = Math.min(...vs), max = Math.max(...vs);
      const before = min - from(l, axis), after = till(l, axis) - max; // the room at both ends
      const k = (d * s) / stepOf(l);
      let old = (min + max) / 2, now = (old * to) / was; // what stays put: the middle ...
      if (before < after / 2) [old, now] = [min, before < 2 ? first : (min * to) / was]; // ... or the end at an edge
      else if (after < before / 2) [old, now] = [max, after < 2 ? last : (max * to) / was];
      let out = vs.map(v => now + (v - old) * k);
      out = out.map(v => v + Math.max(0, first - Math.min(...out)));
      out = out.map(v => v - Math.max(0, Math.max(...out) - last));
      return out;
    };
    const xs = side(0), ys = side(1);
    group.forEach((id, i) => done.push((at[id] = nearest([xs[i], ys[i]], done, to_))));
  }
  return { w, h, d, e, s, t, at, ...(l.turn ? { turn: l.turn } : null) };
}

/** Connect buttons: which of them share a border, in pairs. */
export function joinsOf(pts: XY[], l: Screen): [number, number][] {
  const out: [number, number][] = [];
  if (l.s !== STEP_JOINED) return out;
  pts.forEach((p, i) => pts.forEach((q, j) => i < j && far(p, q) < l.d * STEP_APART && out.push([i, j])));
  return out;
}

/** All that's connected to button i, itself first. links: pairs that are connected; `without`: as if that one weren't there. */
export function clumpOf(links: [number, number][], i: number, without = -1): number[] {
  const out = [i];
  for (const a of out) for (const [x, y] of links) {
    const b = x === a ? y : y === a ? x : -1;
    if (b >= 0 && b !== without && !out.includes(b)) out.push(b);
  }
  return out;
}

/**
 * Taking connected buttons apart: `held` stays, with what's still connected to it without `pulled`. This is the
 * rest: pulled, and what's connected to held only through it. FreeToolbar.java does the same on the note.
 */
export function pulledWith(links: [number, number][], held: number, pulled: number): number[] {
  const stay = clumpOf(links, held, pulled);
  return clumpOf(links, pulled).filter(j => !stay.includes(j));
}

/** The buttons that move together (`ids`: the ones that are on): connected ones, or each on its own. */
export function groupsOf(l: FreeLayout, ids: string[]): string[][] {
  const joins = joinsOf(ids.map(id => l.at[id]), l);
  const left = new Set(ids.keys());
  const out: string[][] = [];
  while (left.size) {
    const group = [[...left][0]];
    left.delete(group[0]);
    for (const a of group) for (const [x, y] of joins) {
      const b = x === a ? y : y === a ? x : -1;
      if (left.delete(b)) group.push(b);
    }
    out.push(group.map(i => ids[i]));
  }
  return out;
}

/** The same turn for a whole clump, or undefined: it's as the user arranged it, or put together from others. */
const turnOf = (l: FreeLayout, group: string[]) => {
  const t = l.turn?.[group[0]];
  return group.every(o => l.turn?.[o] === t) ? t : undefined;
};
const withTurn = (l: FreeLayout, group: string[], turn: number | undefined): Record<string, number> => {
  const out = { ...(l.turn ?? {}) };
  for (const o of group) {
    if (turn === undefined) delete out[o];
    else out[o] = turn;
  }
  return out;
};

/**
 * The layout after a button was dragged on the note. `on`: the buttons that show there; `with_`: those that moved together (else all
 * that's connected to it). `auto`: with Auto rotate, where each of those is now and their turn; `want` isn't used then.
 */
export function dropFree(l: FreeLayout, id: string, want: XY, on: string[], magnet: Magnets, with_?: string[], auto?: { places: XY[]; turn: number }): FreeLayout {
  const at = { ...l.at };
  let turn = l.turn;
  const group = with_ ?? groupsOf(l, on.filter(o => at[o])).find(g => g.includes(id)) ?? [id];
  const others = on.filter(o => !group.includes(o) && at[o]).map(o => at[o]);
  if (group.length === 1) {
    at[id] = placeFree(want, others, l, magnet) ?? nearest(want, others, l);
    turn = withTurn(l, group, undefined); // on its own it has no turn
  } else {
    const was = group.map(o => at[o]), old = auto?.places ?? was;
    const dx = auto ? 0 : want[0] - at[id][0], dy = auto ? 0 : want[1] - at[id][1];
    let to = shiftFree(old, others, l, dx, dy);
    if (to) to = snapFree(to, others, l, magnet);
    if (!to) {
      // On top of others: the nearest place beside them, else back where it was.
      const there = old.map(p => [p[0] + dx, p[1] + dy] as XY);
      const near = snapFree(there, others, l, { buttons: true, edges: true }, Infinity);
      to = near.every(p => inside(p, l) && isFree(p, others, l)) ? near : was;
    }
    if (auto && to !== was) turn = withTurn(l, group, auto.turn);
    group.forEach((o, i) => (at[o] = to![i]));
  }
  // One that's turned off makes room, so it's not under another when it's turned on.
  for (const o of FREE_IDS) {
    if (on.includes(o) || !at[o]) continue;
    at[o] = nearest(at[o], FREE_IDS.filter(x => x !== o && at[x]).map(x => at[x]), l);
  }
  return { ...l, at, turn };
}

/**
 * A clump turned a quarter turn clockwise on the note, around its middle, or against the edge it's at. It stays off the
 * others, with enough room between them not to connect; where that's not to be had, it moves to the nearest place.
 * Null: there's none. `auto`: Auto rotate is on, so how they were arranged is kept for the next drag.
 */
export function turnFree(l: FreeLayout, group: string[], on: string[], auto = false): FreeLayout | null {
  const old = group.map(o => l.at[o]), others = on.filter(o => !group.includes(o) && l.at[o]).map(o => l.at[o]);
  const xs = old.map(p => p[0]), ys = old.map(p => p[1]);
  const x0 = Math.min(...xs), x1 = Math.max(...xs), y0 = Math.min(...ys), y1 = Math.max(...ys);
  const cx = (x0 + x1) / 2, cy = (y0 + y1) / 2, turned = old.map(([x, y]) => [cx - (y - cy), cy + (x - cx)] as XY);
  // The turned one is as wide as it was tall: how far its middle goes for the same end to stay at the edge.
  const stay = (a: number, b: number, half: number, axis: number) => {
    const before = a - from(l, axis), after = till(l, axis) - b;
    if (Math.min(before, after) > l.d * PULL_EDGE) return 0;
    return before <= after ? a + half - (a + b) / 2 : b - half - (a + b) / 2;
  };
  const dx = stay(x0, x1, (y1 - y0) / 2, 0), dy = stay(y0, y1, (x1 - x0) / 2, 1);
  const apart = { ...l, s: STEP_APART * 1.03 };
  const fits = (list: XY[]) => list.every(p => inside(p, l) && isFree(p, others, apart));
  const kx = keep(turned.map(p => p[0]), l, 0, dx), ky = keep(turned.map(p => p[1]), l, 1, dy);
  const there = turned.map(([x, y]) => [x + kx, y + ky] as XY);
  let to = fits(there) ? there : null;
  for (let r = l.d / 8; !to && r < Math.max(l.w, l.h); r += l.d / 8) {
    for (let i = 0; i < 24 && !to; i++) {
      const list = there.map(([x, y]) => [x + r * Math.cos((i * Math.PI) / 12), y + r * Math.sin((i * Math.PI) / 12)] as XY);
      if (fits(list)) to = list;
    }
  }
  if (!to) return null;
  const at = { ...l.at };
  group.forEach((o, i) => (at[o] = to![i]));
  for (const o of FREE_IDS) if (!on.includes(o) && at[o]) at[o] = nearest(at[o], FREE_IDS.filter(x => x !== o && at[x]).map(x => at[x]), l);
  const was = turnOf(l, group) ?? (cx > l.w / 2 ? 8 : 0);
  const now = (was & 12) + (((was & 3) + (was & 4 ? 3 : 1)) & 3); // mirrored, it's a turn back
  return { ...l, at, turn: withTurn(l, group, auto ? now : undefined) };
}

/** The same places, give or take a pixel. */
export const sameFree = (a: FreeLayout | null | undefined, b: FreeLayout) =>
  !!a && FREE_IDS.every(id => a.at[id] && far(a.at[id], b.at[id]) < 1.5);
