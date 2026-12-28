/**
 * Insert > Shape: puts one of these on the open page as a real NOTE shape, in the middle, drawn with the
 * toolbar's pen (type, size, color). NOTE's lasso box is around it, so it can be moved and resized at once.
 */
import { PluginCommAPI, PluginFileAPI } from 'sn-plugin-lib';
import { Toolbar } from './native';
import { COLOR_DARK_GRAY, COLOR_LIGHT_GRAY } from './pens';

type P = [number, number];
/** In a box from -1 to 1 both ways (1: a quarter of the page's shorter side). `round`: a circle or oval with these radii. */
type Shape = { id: string; label: string; points?: P[]; round?: P; line?: boolean };

/** Equal sides and angles, corner up. */
const regular = (n: number, turn = 0): P[] =>
  Array.from({ length: n }, (_, i) => [Math.sin((2 * Math.PI * (i + turn)) / n), -Math.cos((2 * Math.PI * (i + turn)) / n)]);
const star: P[] = Array.from({ length: 10 }, (_, i) => {
  const r = i % 2 ? 0.382 : 1;
  return [r * Math.sin((Math.PI * i) / 5), -r * Math.cos((Math.PI * i) / 5)];
});

/** Alphabetical. */
export const SHAPES: Shape[] = [
  // One shape, so it moves as one: along the shaft, out to each side of the head and back.
  { id: 'arrow', label: 'Arrow', points: [[-1, 0], [1, 0], [0.65, -0.3], [1, 0], [0.65, 0.3], [1, 0]] },
  { id: 'circle', label: 'Circle', round: [1, 1] },
  { id: 'diamond', label: 'Diamond', points: [[0, -1], [0.75, 0], [0, 1], [-0.75, 0]] },
  { id: 'hexagon', label: 'Hexagon', points: regular(6, 0.5) },
  { id: 'line', label: 'Line', points: [[-1, 0], [1, 0]], line: true },
  { id: 'octagon', label: 'Octagon', points: regular(8, 0.5) },
  { id: 'oval', label: 'Oval', round: [1, 0.6] },
  { id: 'parallelogram', label: 'Parallelogram', points: [[-0.6, -0.55], [1, -0.55], [0.6, 0.55], [-1, 0.55]] },
  { id: 'pentagon', label: 'Pentagon', points: regular(5) },
  { id: 'rectangle', label: 'Rectangle', points: [[-1, -0.6], [1, -0.6], [1, 0.6], [-1, 0.6]] },
  { id: 'rightTriangle', label: 'Right triangle', points: [[-0.8, -0.8], [0.8, 0.8], [-0.8, 0.8]] },
  { id: 'square', label: 'Square', points: [[-0.85, -0.85], [0.85, -0.85], [0.85, 0.85], [-0.85, 0.85]] },
  { id: 'star', label: 'Star', points: star },
  { id: 'trapezoid', label: 'Trapezoid', points: [[-0.55, -0.6], [0.55, -0.6], [1, 0.6], [-1, 0.6]] },
  { id: 'triangle', label: 'Triangle', points: [[0, -0.866], [1, 0.866], [-1, 0.866]] },
];

/** The outline for the panel's little picture: x, y, x, y, ... */
export function outline(s: Shape): number[] {
  if (s.round) {
    const [a, b] = s.round;
    return Array.from({ length: 49 }, (_, i) => [a * Math.cos((Math.PI * i) / 24), b * Math.sin((Math.PI * i) / 24)]).flat();
  }
  const p = s.points!;
  return (s.line ? p : [...p, p[0]]).flat();
}

/** Last result, to look into problems. */
export const shapeDiag = { last: 'not used yet' };

function errText(res: any): string {
  if (!res) return 'no answer';
  if (res.error) return `code ${res.error.code ?? '?'}: ${res.error.message ?? 'no message'}`;
  return res.result === false ? 'it answered false' : 'it failed';
}

/** The library's own numbers for the grays (the pen service has others). */
const shapeColor = (c: number) => (c === COLOR_DARK_GRAY ? 157 : c === COLOR_LIGHT_GRAY ? 201 : c);

/** Returns null when done, or why it didn't work. The lasso should be in use already, so the shape can be dragged. */
export async function insertShape(
  id: string,
  pen: { type: number; width: number; color: number },
  here: { path: string; page: number },
  screen: { width: number; height: number },
): Promise<string | null> {
  const s = SHAPES.find(x => x.id === id);
  if (!s) return `there's no shape called ${id}`;
  let { width, height } = screen;
  try {
    const size: any = await PluginFileAPI.getPageSize(here.path, here.page);
    if (size?.success && size.result?.width > 0 && size.result?.height > 0) ({ width, height } = size.result);
  } catch {
    // the screen's size, then
  }
  if (!(width > 0 && height > 0)) return "couldn't tell the page size";
  const cx = Math.round(width / 2), cy = Math.round(height / 2), r = Math.round(Math.min(width, height) / 4);
  const at = ([x, y]: P) => ({ x: Math.round(cx + x * r), y: Math.round(cy + y * r) });
  const points = s.round ? [] : (s.line ? s.points! : [...s.points!, s.points![0]]).map(at);
  const a = s.round ? Math.round(s.round[0] * r) : 0, b = s.round ? Math.round(s.round[1] * r) : 0;
  const t0 = Date.now();
  const res: any = await PluginCommAPI.insertGeometry({
    showLassoAfterInsert: true,
    penColor: shapeColor(pen.color),
    penType: pen.type,
    penWidth: Math.max(100, pen.width),
    type: s.line ? 'straightLine' : !s.round ? 'GEO_polygon' : a === b ? 'GEO_circle' : 'GEO_ellipse',
    points,
    ellipseCenterPoint: s.round ? { x: cx, y: cy } : null,
    ellipseMajorAxisRadius: a,
    ellipseMinorAxisRadius: b,
    ellipseAngle: 0,
  });
  if (!res?.success || res.result === false) {
    shapeDiag.last = `${id}: refused (${errText(res)})`;
    return errText(res);
  }
  shapeDiag.last = `${id}: in after ${Date.now() - t0} ms`;
  await checkSize(s, cx, cy, a, b);
  return null;
}

/**
 * NOTE has mixed up a circle's radius and its width before (see reinsert.ts). The box around the new shape
 * shows how big it is: one of twice or half the size is set right through that box.
 */
async function checkSize(s: Shape, cx: number, cy: number, a: number, b: number): Promise<void> {
  try {
    await Toolbar.delay(400);
    const got: any = await PluginCommAPI.getLassoRect();
    const box = got?.success ? got.result : null;
    if (!box) {
      shapeDiag.last += `; no box (${errText(got)})`;
      return;
    }
    const w = box.right - box.left, h = box.bottom - box.top;
    shapeDiag.last += `; box ${Math.round(w)} x ${Math.round(h)}`;
    if (!s.round) return;
    const off = w / (2 * a);
    shapeDiag.last += `, meant ${2 * a} x ${2 * b}`;
    if (off < 1.7 && off > 0.6) return;
    const set: any = await PluginCommAPI.resizeLassoRect({ left: cx - a, top: cy - b, right: cx + a, bottom: cy + b });
    shapeDiag.last += set?.success && set.result !== false ? '; size set right' : `; couldn't set the size (${errText(set)})`;
  } catch (e) {
    shapeDiag.last += `; size not checked (${String(e)})`;
  }
}

/** Small pictures for the Insert menu, in the same box as the shapes. null, null: the next line starts elsewhere. */
const UP: (number | null)[] = [null, null];
const box = (l: number, t: number, r: number, b: number) => [l, t, r, t, r, b, l, b, l, t];
const ring = (cx: number, cy: number, r: number, from = 0, to = 2) =>
  Array.from({ length: 25 }, (_, i) => {
    const a = Math.PI * (from + ((to - from) * i) / 24);
    return [cx + r * Math.cos(a), cy + r * Math.sin(a)];
  }).flat();
export const INSERT_ICONS: Record<'file' | 'page' | 'shape' | 'sticker' | 'textBox', (number | null)[]> = {
  // A written sheet with its corner folded.
  file: [0.25, -0.95, -0.7, -0.95, -0.7, 0.95, 0.7, 0.95, 0.7, -0.5, 0.25, -0.95, 0.25, -0.5, 0.7, -0.5, ...UP, -0.35, 0, 0.35, 0, ...UP, -0.35, 0.45, 0.35, 0.45],
  // An empty sheet with a plus.
  page: [...box(-0.7, -0.95, 0.7, 0.95), ...UP, -0.35, 0, 0.35, 0, ...UP, 0, -0.35, 0, 0.35],
  // A circle and a square.
  shape: [...ring(-0.3, -0.3, 0.6), ...UP, ...box(-0.05, -0.05, 0.95, 0.95)],
  // A smiling sticker with a corner peeling off.
  sticker: [...ring(0, 0, 0.92, 0.5, 2), 0.35, 0.05, 0.05, 0.35, 0, 0.92, 0.92, 0, ...UP, -0.35, -0.4, -0.35, -0.2, ...UP, 0.3, -0.4, 0.3, -0.2, ...UP, ...ring(-0.1, 0, 0.42, 0.55, 0.95)],
  // A T in a box.
  textBox: [...box(-0.92, -0.75, 0.92, 0.75), ...UP, -0.4, -0.35, 0.4, -0.35, ...UP, 0, -0.35, 0, 0.42],
};
