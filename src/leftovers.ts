/**
 * Two things NOTE doesn't hand over whole when a page is read, made fit to be kept (Clear page, Erase All, the Multitool
 * Clipboard, Restore page):
 * - What Supernote's Spot Eraser left of a stroke: it comes without points, only with its outline (page pixels). A
 *   line is drawn through the middle of that (CenterLine.java).
 * - Pictures: NOTE names a file for them that may not be there (any more). They get a file of our own: a copy, or cut
 *   out of an image of the page (then with the writing over it).
 */
import { PluginFileAPI, PointUtils } from 'sn-plugin-lib';
import { Toolbar } from './native';
import { pagePicture, pictureFolders } from './pictures';

type Pt = { x: number; y: number };
type Place = { path: string; page: number };
type Size = { w: number; h: number };

export const leftDiag = { pictures: 'none yet', pieces: 'none yet' };

const PICTURE = 200;
const MOST_POINTS = 60000; // of one outline
/** Pens whose line has the same width all along: a piece keeps its pen. The others' become an even line. */
const EVEN = [10, 11];
const NEEDLE = 10;

/** A stroke's thickness (NOTE's number) in page pixels, on a page this wide; and back. */
export const wideOf = (thickness: number, pageW: number) => (thickness / 1200) * 11.8 * (pageW / 1404);
const thicknessOf = (px: number, pageW: number) => Math.max(1, Math.round((px * 1200) / (11.8 * (pageW / 1404))));

export async function sizeOf(at: Place): Promise<Size> {
  const res: any = await PluginFileAPI.getPageSize(at.path, at.page);
  const { width, height } = (res?.success && res.result) || {};
  return width > 0 && height > 0 ? { w: width, h: height } : { w: 1920, h: 2560 };
}

/** Whether this is a stroke that came without points. */
export async function isPiece(e: any): Promise<boolean> {
  if (e?.type !== 0 || !e.stroke?.points) return false;
  try {
    return !((await e.stroke.points.size()) > 0);
  } catch {
    return false;
  }
}

/** The lines (points in NOTE's units), pen and thickness that look like a piece. Empty: it has no outline either. */
export async function linesOf(e: any, { w, h }: Size): Promise<{ lines: Pt[][]; pen: number; thickness: number }> {
  const none = { lines: [], pen: NEEDLE, thickness: 0 };
  const n = (await e.contoursSrc?.size()) ?? 0;
  if (!(n > 0)) return none;
  const parts: number[][] = ((await e.contoursSrc.getRange(0, n)) as Pt[][]).map(r => r.flatMap(q => [q.x, q.y])).filter(r => r.length > 0);
  if (!parts.length || parts.reduce((a, r) => a + r.length, 0) > 2 * MOST_POINTS) return none;
  const own = wideOf(e.thickness ?? 400, w);
  const got = await Toolbar.centerLines(parts, own);
  if (!got?.lines.length) return none;
  const pen = EVEN.includes(e.stroke?.penType) ? e.stroke.penType : NEEDLE;
  const same = pen === e.stroke?.penType && Math.abs(got.width - own) < own * 0.35 + 0.5;
  const lines = got.lines.map(l => {
    const out: Pt[] = [];
    for (let i = 0; i + 1 < l.length; i += 2) out.push(PointUtils.androidPoint2Emr({ x: l[i], y: l[i + 1] }, { width: w, height: h }));
    return out;
  });
  return { lines, pen, thickness: same ? e.thickness : thicknessOf(got.width, w) };
}

let swept = false;
/** Copies from an earlier run (its Restore page is gone) are deleted. */
async function sweep(): Promise<void> {
  if (swept) return;
  swept = true;
  Toolbar.clipSweep(await pictureFolders(), Date.now() - 10 * 60000);
}

/**
 * Before the page is cleared: give each picture among these items a file of our own. files: to be deleted with
 * dropFiles() when they're not needed any more. lost: pictures that can't be kept.
 */
export async function keepPictures(els: any[], at: Place): Promise<{ files: string[]; lost: any[] }> {
  const files: string[] = [];
  const pics = els.filter(e => e?.type === PICTURE && e.picture);
  if (!pics.length) return { files, lost: [] };
  await sweep();
  const dirs = await pictureFolders(), when = Date.now();
  let no = 0;
  const place = async (ext: string, fill: (to: string) => Promise<boolean>): Promise<string | null> => {
    no++;
    for (const dir of dirs) {
      const to = await Toolbar.picturePath(dir, `undo-${when}-${no}${ext}`);
      if (to && (await fill(to))) {
        files.push(to);
        return to;
      }
    }
    return null;
  };
  const copy = async (e: any): Promise<boolean> => {
    const from = String(e.picture.picturePath ?? '');
    if (!from || !(await Toolbar.fileExists(from))) return false;
    const to = await place(/\.(png|jpe?g)$/i.exec(from)?.[0].toLowerCase() ?? '.png', dst => Toolbar.copyFile(from, dst));
    if (to) e.picture.picturePath = to;
    return !!to;
  };
  let missing: any[] = [];
  for (const e of pics) if (!(await copy(e))) missing.push(e);
  let told = '';
  if (missing.length) {
    told = `; the first missing one: ${await Toolbar.whatIsAt(String(missing[0].picture.picturePath ?? ''))}`;
    await Toolbar.delay(400); // NOTE may still be writing it
    const still: any[] = [];
    for (const e of missing) if (!(await copy(e))) still.push(e);
    if (still.length < missing.length) told += `; ${missing.length - still.length} came a moment later`;
    missing = still;
  }
  const copied = pics.length - missing.length;
  const lost: any[] = [];
  if (missing.length) {
    const { w, h } = await sizeOf(at);
    const page = await pagePicture(at.path, at.page, `undo-${when}-0.png`);
    if (!page.path) told += `; no image of the page (${page.error})`;
    for (const e of missing) {
      // Its place, in page pixels (unlike what the library's notes say); what hangs off the page isn't on the image.
      const r = e.picture.rect ?? {};
      const on = { left: Math.max(0, r.left), top: Math.max(0, r.top), right: Math.min(w, r.right), bottom: Math.min(h, r.bottom) };
      const to = page.path && on.right - on.left >= 2 && on.bottom - on.top >= 2 ? await place('.png', dst => Toolbar.cutPicture(page.path!, w, h, on, dst)) : null;
      if (to) {
        e.picture.picturePath = to;
        e.picture.rect = on;
      } else lost.push(e);
    }
    if (page.path) Toolbar.clipFileDone(page.path);
  }
  leftDiag.pictures = `${pics.length}: ${copied} copied, ${pics.length - copied - lost.length} cut out of the page's image, ${lost.length} lost${told}, in ${Date.now() - when} ms`;
  return { files, lost };
}

export function dropFiles(files: string[] | undefined): void {
  for (const f of files ?? []) Toolbar.clipFileDone(f);
}
