/**
 * Insert (a custom button action): pick a file with Supernote's file chooser and put it on the
 * page.
 * - Pictures (PNG, JPG, WEBP, BMP, GIF's first frame, HEIC): straight onto the page as a picture,
 *   shrunk to fit it.
 * - PDF and note pages: a page chooser with a preview, then that page as a picture (a note page also
 *   as handwriting: its own items copied).
 * - Text files (.txt) and the words of Word files (.docx): text boxes from the top of the page,
 *   continuing on new pages after it (each page's part measured with NOTE's font, so no box runs off
 *   its page). When it needs new pages it says how many first; Cancel stops it between two pages.
 * NOTE only reads pictures from some folders, so they're written to the first folder that works.
 */
import { ours } from './ownchange';
import { freeElements } from './elements';
import { PluginCommAPI, PluginFileAPI, PluginManager, PluginNoteAPI, RattaFileSelector } from 'sn-plugin-lib';
import { onPickerEvent, Toolbar } from './native';
import { pagePicture, pictureFolders } from './pictures';
import { checkShapes, prepareForInsert } from './reinsert';
import { saveAndSettle, waitForNote } from './notewait';
import { useMainLayer } from './layers';
import { claimChooser, closeInsertScreen, insertCanceled } from './insertscreen';

const IMAGES = ['.png', '.jpg', '.jpeg', '.webp', '.bmp', '.gif', '.heic', '.heif'];
const ALL = [...IMAGES, '.pdf', '.note', '.txt', '.docx'];
// Supernote's own picture chooser lists its types without the dot; both forms are sent.
const SUFFIXES = [...ALL.map(x => x.slice(1)), ...ALL];

/** Last result, for Diagnostics. */
export const insertDiag: { last: string; pages?: number; copied?: string; hint?: string } = { last: 'not used yet' }; // hint: to show when it's done

/** The last inserts, newest first, to look into problems: the kind of file only, never its name. */
export const insertLog: string[] = [];

// ------------------------------------------------------------------ Remove last insert
// What the last insert added to its page (by item number), so the eraser panel can take it off
// again. Only while the page still has exactly what it had right after the insert. A picture put in
// with NOTE's own insert isn't kept: NOTE's undo takes that one off.

export type LastInsert = { path: string; page: number; nums: number[]; count: number; what: string };
let lastInsert: LastInsert | null = null;
let byNoteUndo = false;

async function numList(path: string, page: number): Promise<number[] | null> {
  const res: any = await PluginFileAPI.getElementNumList(path, page);
  return res?.success && Array.isArray(res.result) ? (res.result as number[]) : null;
}

/** Is the last insert one of the open page? Quick: whether it can still be taken off is only looked at then. */
export const insertedOn = (cur: { path: string; page: number } | null) => !!lastInsert && !!cur && cur.path === lastInsert.path && cur.page === lastInsert.page;
export const hasInsert = () => !!lastInsert;

/** The last insert, if it can still be taken off the open page. */
export async function removableInsert(cur: { path: string; page: number } | null): Promise<LastInsert | null> {
  const li = lastInsert;
  if (!li || !cur || cur.path !== li.path || cur.page !== li.page) return null;
  await saveAndSettle();
  const now = await numList(li.path, li.page);
  return now && now.length === li.count && li.nums.every(n => now.includes(n)) ? li : null;
}

/** Take the last insert off its page. Returns null when done, or why not. */
export async function removeLastInsert(cur: { path: string; page: number } | null): Promise<string | null> {
  const li = await removableInsert(cur);
  if (!li) return 'the page has changed since the insert, so it can no longer be told apart';
  const del: any = await ours(() => PluginCommAPI.deletePageElements(li.nums, li.page));
  if (!del?.success || del.result === false) return `NOTE refused the delete (${errText(del)})`;
  lastInsert = null;
  try {
    await saveAndSettle();
    await PluginCommAPI.reloadFile();
    await waitForNote(li.page, 2500);
  } catch {
    // shown at the next redraw
  }
  return null;
}

function errText(res: any): string {
  if (!res) return 'no answer';
  if (res.error) return `code ${res.error.code ?? '?'}: ${res.error.message ?? 'no message'}`;
  if (res.success && res.result === false) return 'it answered false';
  return JSON.stringify(res).slice(0, 120);
}

/**
 * Run Insert. Returns null when done or canceled, or why it didn't work. Settings, if it was open,
 * is closed (the chooser would open behind it).
 */
/** Adds a page after the given one (same background) and turns to it; null when done, or why not. */
export type AddPage = (cur: { path: string; page: number }) => Promise<string | null>;
/** The pages just added were taken out again. */
export type PagesGone = () => void;

export async function runInsert(screen: { width: number; height: number }, addPage?: AddPage, pagesGone?: PagesGone): Promise<string | null> {
  insertDiag.hint = undefined;
  let files: string[] | null | undefined;
  let how = 'file chooser';
  await claimChooser();
  try {
    // If the answer never comes back (dropped by NOTE), say so instead of doing nothing.
    const DROPPED = '\u0000dropped';
    const picked: any = await Promise.race([
      RattaFileSelector.selectFile({ selectType: 1, suffixList: SUFFIXES, maxNum: 1, title: 'Insert' }),
      insertCanceled().then(() => null),
      Toolbar.delay(5 * 60 * 1000).then(() => DROPPED),
    ]);
    if (picked === DROPPED) {
      insertDiag.last = 'the chooser never answered (dropped by NOTE)';
      await closeInsertScreen();
      return "the file chooser's answer never arrived. Try Insert again";
    }
    files = picked;
  } catch (e) {
    // Fall back to Supernote's picture chooser (pictures only).
    how = `picture chooser (the file chooser failed: ${String(e)})`;
    try {
      const one = await RattaFileSelector.selectImage();
      files = one ? [String(one)] : null;
    } catch (e2) {
      insertDiag.last = `both choosers failed (${String(e)}; ${String(e2)})`;
      await closeInsertScreen();
      return `the file chooser didn't open (${String(e)})`;
    }
  }
  // The chooser brings up the plugin's own screen behind it: back to the note.
  await closeInsertScreen();
  const path = files?.[0];
  if (!path) {
    insertDiag.last = `canceled (${how})`;
    return null;
  }
  const ext = (path.match(/\.[^./]+$/)?.[0] ?? '').toLowerCase();
  const w = Math.max(1, screen.width), h = Math.max(1, screen.height);
  let why: string | null;
  // Before: what the page has, to tell the insert's items apart afterwards.
  let start: { path: string; page: number; nums: number[] } | null = null;
  try {
    const [pr, pg]: any[] = await Promise.all([PluginCommAPI.getCurrentFilePath(), PluginCommAPI.getCurrentPageNum()]);
    if (pr?.success && typeof pg?.result === 'number') {
      await saveAndSettle();
      const nums = await numList(String(pr.result), pg.result);
      if (nums) start = { path: String(pr.result), page: pg.result, nums };
    }
  } catch {
    // no Remove last insert this time
  }
  byNoteUndo = false;
  if (IMAGES.includes(ext)) why = await insertImageFile(path, w, h);
  else if (ext === '.pdf') why = await insertFromPages(path, 'pdf', w, h);
  else if (ext === '.note') why = await insertFromPages(path, 'note', w, h);
  else if (ext === '.txt' || ext === '.docx') why = await insertTextFile(path, w, h, addPage, pagesGone);
  else why = `${ext || 'this kind of'} files can't be inserted`;
  insertDiag.last = `${path.split('/').pop()}: ${why ?? 'inserted'}${!why && insertDiag.pages ? ` over ${insertDiag.pages} pages` : ''}${insertDiag.copied ? ` (${insertDiag.copied})` : ''}`;
  const now = new Date();
  insertLog.unshift(`${now.toTimeString().slice(0, 8)}  ${insertDiag.last.replace(path.split('/').pop() ?? '', ext || 'file')}`);
  insertLog.length = Math.min(insertLog.length, 10);
  lastInsert = null;
  if (!why && start && !byNoteUndo) {
    try {
      await saveAndSettle();
      const after = await numList(start.path, start.page);
      const added = after ? after.filter(n => !start!.nums.includes(n)) : [];
      if (after && added.length) {
        lastInsert = { path: start.path, page: start.page, nums: added, count: after.length, what: path.split('/').pop() ?? 'insert' };
      }
    } catch {
      // not kept
    }
  }
  insertDiag.pages = undefined;
  insertDiag.copied = undefined;
  return why;
}

/** Shrink a picture file to fit the page (90%) and insert it, trying each folder NOTE may accept. */
async function insertImageFile(src: string, w: number, h: number): Promise<string | null> {
  let last = 'no folder';
  // NOTE puts the picture on the layer in use: make that Main (a picture on Background can't be
  // selected or cleared from Main).
  try {
    const [pathRes, pageRes]: any[] = await Promise.all([PluginCommAPI.getCurrentFilePath(), PluginCommAPI.getCurrentPageNum()]);
    if (pathRes?.success && typeof pageRes?.result === 'number' && (await useMainLayer(String(pathRes.result), pageRes.result))) {
      await waitForNote(pageRes.result, 3000);
    }
  } catch {
    // insert on the layer in use
  }
  for (const dir of await pictureFolders()) {
    const dst = await Toolbar.picturePath(dir, 'insert-picture.png');
    if (!dst) continue;
    const t0 = Date.now();
    const made = await Toolbar.prepareImage(src, dst, Math.round(w * 0.9), Math.round(h * 0.9));
    if (made.startsWith('error')) return made.replace(/^error: /, '');
    const t1 = Date.now();
    const res: any = await PluginNoteAPI.insertImage(made);
    insertDiag.copied = `picture: prepare ${t1 - t0} ms (${await Toolbar.prepareTiming()}), insert ${Date.now() - t1} ms`;
    if (res?.success && res.result !== false) {
      byNoteUndo = true;
      return null;
    }
    last = errText(res);
    if (made.endsWith('.jpg')) {
      // NOTE refused the JPEG copy: PNG from now on, and try this one again.
      Toolbar.setPrepareJpeg(false);
      const png = await Toolbar.prepareImage(src, dst, Math.round(w * 0.9), Math.round(h * 0.9));
      const again: any = png.startsWith('error') ? null : await PluginNoteAPI.insertImage(png);
      insertDiag.copied += `; JPEG refused (${last}), PNG ${again?.success && again.result !== false ? 'worked' : `refused (${errText(again)})`}`;
      if (again?.success && again.result !== false) {
        byNoteUndo = true;
        return null;
      }
    }
    if (res?.error?.code !== 1204) break; // not a folder problem
  }
  return `NOTE refused the picture (${last})`;
}

// ------------------------------------------------------------------ PDF and note pages

let pickerWaiter: ((page: number, ink: boolean) => void) | null = null;
let pickerSource: { path: string; kind: 'pdf' | 'note'; w: number; h: number } | null = null;

onPickerEvent(e => {
  if (e.kind === 'page') void showPickerPage(e.page);
  else if (e.kind === 'boxYes' || e.kind === 'boxCancel') onBox(e.kind === 'boxYes');
  else if (e.kind === 'pick' || e.kind === 'pickInk' || e.kind === 'cancel') {
    const done = pickerWaiter;
    pickerWaiter = null;
    done?.(e.kind === 'cancel' ? -1 : e.page, e.kind === 'pickInk');
  }
});

/** A picture of one page of the chosen file, at most maxW x maxH. Its path, or '' on failure. */
async function pageImage(page: number, name: string, maxW: number, maxH: number): Promise<string> {
  const src = pickerSource;
  if (!src) return '';
  if (src.kind === 'pdf') {
    for (const dir of await pictureFolders()) {
      const dst = await Toolbar.picturePath(dir, name);
      if (!dst) continue;
      const made = await Toolbar.renderPdfPage(src.path, page, dst, maxW, maxH);
      return made.startsWith('error') ? '' : made;
    }
    return '';
  }
  const res = await pagePicture(src.path, page, name);
  return res.path ?? '';
}

async function showPickerPage(page: number) {
  if (!pickerSource) return;
  const path = await pageImage(page, 'insert-preview.png', pickerSource.w, pickerSource.h);
  Toolbar.pickerSetPicture(page, path);
}

async function insertFromPages(path: string, kind: 'pdf' | 'note', w: number, h: number): Promise<string | null> {
  let count = 1;
  if (kind === 'pdf') count = await Toolbar.pdfPageCount(path);
  else {
    const res: any = await PluginFileAPI.getNoteTotalPageNum(path);
    count = res?.success && typeof res.result === 'number' ? res.result : 0;
  }
  if (count < 1) return kind === 'pdf' ? "the PDF couldn't be opened" : "the note couldn't be read";
  pickerSource = { path, kind, w, h };
  let ink = false;
  const picked = await new Promise<number>(resolve => {
    pickerWaiter = (p, asInk) => {
      ink = asInk;
      resolve(p);
    };
    // Only a note page can go in as handwriting: its own items are copied.
    Toolbar.pickerOpen(path.split('/').pop() ?? 'Insert', count, 0, kind === 'note');
  });
  Toolbar.pickerClose();
  if (picked < 0) {
    pickerSource = null;
    return null; // canceled
  }
  if (ink && kind === 'note') {
    pickerSource = null;
    return copyNotePage(path, picked);
  }
  // The page at full size, then shrunk to fit the page like any picture.
  const full = await pageImage(picked, 'insert-page.png', w, h);
  pickerSource = null;
  if (!full) return "that page couldn't be made into a picture";
  return insertImageFile(full, w, h);
}

/**
 * Insert as handwriting: the chosen note page's items (strokes, shapes, text boxes, pictures) copied
 * onto the open page's main layer, still editable. Links are left out (they point elsewhere). Both
 * pages must be the same size. NOTE's undo can't remove the copy.
 */
async function copyNotePage(srcPath: string, srcPage: number): Promise<string | null> {
  const [pathRes, pageRes]: any[] = await Promise.all([PluginCommAPI.getCurrentFilePath(), PluginCommAPI.getCurrentPageNum()]);
  if (!pathRes?.success || typeof pageRes?.result !== 'number') return "couldn't tell which page is open";
  const cur = { path: String(pathRes.result), page: pageRes.result as number };
  const [a, b]: any[] = await Promise.all([PluginFileAPI.getPageSize(srcPath, srcPage), PluginFileAPI.getPageSize(cur.path, cur.page)]);
  const sa = a?.result, sb = b?.result;
  if (sa?.width > 0 && sb?.width > 0 && (sa.width !== sb.width || sa.height !== sb.height)) {
    return `the pages are different sizes (${sa.width}×${sa.height} and ${sb.width}×${sb.height}); insert it as a picture instead`;
  }
  const t0 = Date.now();
  const steps: string[] = [];
  const step = (name: string, since: number) => steps.push(`${name} ${Date.now() - since} ms`);
  // Save first, so NOTE has written out anything just erased (else it can come back with the copy).
  let t = Date.now();
  await saveAndSettle();
  step('save', t);
  t = Date.now();
  const res: any = await PluginFileAPI.getElements(srcPage, srcPath);
  step('read', t);
  if (!res?.success || !Array.isArray(res.result)) return `that page couldn't be read (${errText(res)})`;
  const raw = (res.result as any[]).filter(e => e && e.type !== 600 && e.type !== 501 && e.type !== 502);
  if (raw.length === 0) return 'that page has nothing on it to copy';
  const prep = await prepareForInsert(raw, cur.page, 0);
  const items = prep.list;
  if (items.length === 0) return 'the pictures on that page are missing their files';
  let put = 0, failed = 0, last = '';
  t = Date.now();
  const all: any = await PluginCommAPI.insertPageElements(items, cur.page, 0);
  if (all?.success && all.result !== false) put = items.length;
  else {
    last = errText(all);
    for (const e of items) {
      const one: any = await PluginCommAPI.insertPageElements([e], cur.page, 0);
      if (one?.success && one.result !== false) put++;
      else {
        failed++;
        last = errText(one);
      }
    }
  }
  step('insert', t);
  let shapes = 'no circles or ellipses, so no size check';
  t = Date.now();
  // One save (needed before the reload either way); the circle-size check only when there are some.
  await saveAndSettle();
  if (put > 0 && prep.shapes.length > 0) {
    try {
      shapes = await checkShapes(cur.path, cur.page, prep.shapes);
    } catch (e) {
      shapes = `shape check failed (${String(e)})`;
    }
  }
  step('save/check', t);
  freeElements(res.result);
  t = Date.now();
  try {
    await PluginCommAPI.reloadFile();
    await waitForNote(cur.page, 2500);
  } catch {
    // shown at the next redraw
  }
  step('reload', t);
  const missing = prep.missingPictures ? `; ${prep.missingPictures} pictures left out (file missing)` : '';
  insertDiag.copied = `copied ${put} of ${items.length} items${failed ? ` (${failed} refused: ${last})` : ''}${missing}; ${shapes}; ${steps.join(', ')}, total ${Date.now() - t0} ms`;
  if (put === 0) return `NOTE refused the copy (${last})`;
  return failed ? `copied ${put} items; ${failed} couldn't be (${last})` : null;
}

// ------------------------------------------------------------------ text files

const TEXT_FONT = '/system/fonts/DroidSansFallbackFull.ttf';
const TEXT_SIZE = 32;
const MAX_TEXT_PAGES = 30;
/** More than MAX_TEXT_PAGES full pages can hold. */
const MAX_TEXT_CHARS = 400000;
/** From this many pages on, the box warns that it's a long one. */
const LONG_TEXT_PAGES = 10;
/** About what one page took in the last log with a long text file. */
const PAGE_SECONDS = 4;

let boxAnswer: ((yes: boolean) => void) | null = null;
let stopText = false;

/** A button on Insert's box: the answer to its question, or Cancel while the text goes in. */
function onBox(yes: boolean) {
  const answer = boxAnswer;
  boxAnswer = null;
  if (answer) answer(yes);
  else if (!yes) stopText = true;
}

function askBox(title: string, body: string, button: string, no: string): Promise<boolean> {
  return new Promise(resolve => {
    boxAnswer = resolve;
    Toolbar.insertBoxShow(title, body, button, no);
  });
}

function aboutTime(seconds: number): string {
  if (seconds < 55) return `about ${Math.max(5, Math.round(seconds / 5) * 5)} seconds`;
  const min = Math.round(seconds / 30) / 2; // to the half minute
  return min === 1 ? 'about a minute' : `about ${min} minutes`;
}

/** What the box says before a text that needs new pages. more: it doesn't fit in MAX_TEXT_PAGES. */
export function longTextQuestion(pages: number, more: boolean): { body: string; button: string } {
  const time = aboutTime(pages * PAGE_SECONDS);
  const added = pages === 2 ? '1 new page' : `${pages - 1} new pages`;
  if (more) {
    return {
      body: `This text is too long to insert all of it: it needs more than ${pages} pages. Only the first ${pages} pages of it would go in.\nThat adds ${added} to this note and takes ${time}. NOTE may get slow, or even close, with this much text. You can stop it with Cancel.`,
      button: `Insert first ${pages}`,
    };
  }
  const start = `It needs ${pages} pages, so ${added} will be added after this one. That takes ${time}.`;
  return {
    body: pages >= LONG_TEXT_PAGES ? `This is a long text. ${start}\nNOTE may get slow, or even close, with this much text. You can stop it with Cancel.` : start,
    button: 'Insert',
  };
}

async function pageCount(path: string): Promise<number> {
  const res: any = await PluginFileAPI.getNoteTotalPageNum(path);
  return res?.success && typeof res.result === 'number' ? res.result : 0;
}

/** The text box holding `part` (its number on the page, and its layer); alone: there must be nothing else on the page. */
async function findBox(path: string, page: number, part: string, alone: boolean): Promise<{ num: number; layer: number } | null> {
  const res: any = await PluginFileAPI.getElements(page, path);
  if (!res?.success || !Array.isArray(res.result)) return null;
  const list = res.result as any[];
  const start = (s: unknown) => String(s ?? '').replace(/\s+/g, '').slice(0, 200);
  const hits = list.filter(e => e?.textBox && start(e.textBox.textContentFull) === start(part)).map(e => ({ num: e.numInPage, layer: typeof e.layerNum === 'number' ? e.layerNum : 0 }));
  const others = list.length - hits.length;
  freeElements(list);
  // (The same text put in twice: the later one is this insert's.)
  if (!hits.length || (alone && (others > 0 || hits.length > 1))) return null;
  const n = hits[hits.length - 1];
  return typeof n.num === 'number' ? n : null;
}

/**
 * Take a stopped text off again: its box on the page it started from, and the pages added after it.
 * Everything is looked at first, and nothing is removed unless each added page holds that text and
 * nothing else. Returns null when done, or why not.
 */
async function takeTextOff(cur: { path: string; page: number }, parts: string[], pagesBefore: number, pagesGone?: PagesGone): Promise<string | null> {
  const added = parts.length - 1;
  await saveAndSettle();
  const total = await pageCount(cur.path);
  if (pagesBefore < 1 || total !== pagesBefore + added) return "the note's pages have changed, so nothing was removed";
  for (let i = 1; i <= added; i++) {
    if ((await findBox(cur.path, cur.page + i, parts[i], true)) === null) {
      return `new page ${i} has something else on it, so nothing was removed`;
    }
  }
  const box = await findBox(cur.path, cur.page, parts[0], false);
  if (box === null) return "its text on the first page couldn't be found, so nothing was removed";
  if (added > 0) {
    const j: any = await PluginCommAPI.jumpToPage(cur.page);
    if (!j?.success || j.result === false) return `turning back to the first page didn't work (${errText(j)})`;
  }
  if (!(await waitForNote(cur.page, 4000))) return "NOTE didn't get back to the first page in time, so nothing was removed";
  const del: any = await ours(() => PluginCommAPI.deletePageElements([box.num], cur.page, box.layer || null));
  if (!del?.success || del.result === false) return `NOTE refused (${errText(del)})`;
  await saveAndSettle();
  // From the last one back, so the others keep their numbers. NOTE reads the note again afterwards.
  let why: string | null = null;
  let left = total;
  for (let i = added; i > 0 && !why; i--) {
    const res: any = await PluginFileAPI.removeNotePage(cur.path, cur.page + i);
    const now = await pageCount(cur.path);
    if (res?.success && res.result !== false && now === left - 1) left = now;
    else why = `${i === 1 ? '1 page' : `${i} pages`} of it stayed (${res?.success && res.result !== false ? `the note has ${now} pages` : errText(res)})`;
  }
  try {
    await PluginCommAPI.reloadFile();
    await waitForNote(cur.page, 3000);
  } catch {
    // shown at the next redraw
  }
  if (left < total) pagesGone?.();
  return why;
}

async function insertTextFile(path: string, w: number, h: number, addPage?: AddPage, pagesGone?: PagesGone): Promise<string | null> {
  stopText = false;
  try {
    return await textOntoPages(path, w, h, addPage, pagesGone);
  } finally {
    boxAnswer = null;
    Toolbar.insertBoxClose();
  }
}

async function textOntoPages(path: string, w: number, h: number, addPage?: AddPage, pagesGone?: PagesGone): Promise<string | null> {
  let text = '';
  try {
    text = await Toolbar.readDocText(path, MAX_TEXT_CHARS);
  } catch (e) {
    return `the file couldn't be read (${String(e)})`;
  }
  text = text.replace(/^\uFEFF/, '').replace(/\r\n?/g, '\n').trim();
  if (!text) return 'the file is empty';
  // The page's real size, if NOTE tells it (else the screen's).
  let pw = w, ph = h;
  const [pathRes, pageRes]: any[] = await Promise.all([PluginCommAPI.getCurrentFilePath(), PluginCommAPI.getCurrentPageNum()]);
  const cur = pathRes?.success && typeof pageRes?.result === 'number' ? { path: String(pathRes.result), page: pageRes.result as number } : null;
  if (cur) {
    const size: any = await PluginFileAPI.getPageSize(cur.path, cur.page);
    if (size?.success && size.result?.width > 0) {
      pw = size.result.width;
      ph = size.result.height;
    }
  }
  // From the top margin to the bottom margin, most of the page wide.
  const left = Math.round(pw * 0.06), right = Math.round(pw * 0.94);
  const top = Math.round(ph * 0.05), bottom = Math.round(ph * 0.95);
  // Measured a little narrower and shorter than the box, so NOTE's own layout never runs longer.
  // One page more than goes in, to know when there's more.
  const all = await Toolbar.splitText(text, TEXT_FONT, TEXT_SIZE, (right - left) - 40, (bottom - top) * 0.92, MAX_TEXT_PAGES + 1);
  const parts = all.slice(0, MAX_TEXT_PAGES);
  if (!parts.length) return 'the file is empty';
  if (parts.length > 1 && (!cur || !addPage)) return "the text needs more than one page, and new pages can't be added here";
  const name = path.split('/').pop() ?? 'Text';
  const many = parts.length > 1;
  if (many) {
    const q = longTextQuestion(parts.length, all.length > parts.length);
    if (!(await askBox(`Insert ${name}?`, q.body, q.button, 'Cancel'))) {
      insertDiag.copied = `text: canceled before it started (${parts.length} pages)`;
      return null;
    }
  }
  const pagesBefore = many && cur ? await pageCount(cur.path) : 0;
  let done = 0;
  let place = cur;
  const pageTimes: number[] = [];
  const tStart = Date.now();
  for (let i = 0; i < parts.length; i++) {
    if (i > 0 && stopText) break; // between two pages: the last one is complete
    if (many) Toolbar.insertBoxShow('Inserting text', `Page ${i + 1} of ${parts.length}`, '', 'Cancel');
    if (i > 0) {
      // (Adding the page saves the note first.)
      const tp = Date.now();
      const why = await addPage!(place!);
      if (why) return `page ${i} was filled, but the next page couldn't be added (${why})`;
      place = { path: place!.path, page: place!.page + 1 };
      // NOTE crashes if the new page is written to while it is still loading it.
      await waitForNote(place.page, 4000);
      pageTimes.push(Date.now() - tp);
    }
    const res: any = await PluginNoteAPI.insertText({
      fontSize: TEXT_SIZE,
      fontPath: TEXT_FONT,
      textContentFull: parts[i],
      textRect: { left, top, right, bottom },
      textAlign: 0,
      textBold: 0,
      textItalics: 0,
      textFrameWidthType: 0,
      textFrameStyle: 0,
      textEditable: 0,
    });
    if (!res?.success || res.result === false) return `NOTE refused the text box${i ? ` on page ${i + 1} of the text` : ''} (${errText(res)})`;
    done++;
  }
  // One refresh at the end (reloading after every page also crashed NOTE).
  try {
    await saveAndSettle();
    await PluginCommAPI.reloadFile();
    if (place) await waitForNote(place.page, 3000);
  } catch {
    // shown at the next redraw
  }
  if (done > 1) insertDiag.pages = done;
  if (done < parts.length && cur) {
    const where = done === 1 ? 'on this page' : `on the page you started from and ${done === 2 ? '1 new page' : `${done - 1} new pages`} after it`;
    const body = `The first ${done === 1 ? 'page' : `${done} pages`} of the text went in, ${where}.\nKeep that, or remove it again? Your own writing isn't touched.`;
    if (await askBox('Insert stopped', body, 'Remove', 'Keep')) {
      Toolbar.insertBoxShow('Removing the text', 'One moment\u2026', '', '');
      const tr = Date.now();
      const why = await takeTextOff(cur, parts.slice(0, done), pagesBefore, pagesGone);
      insertDiag.pages = undefined;
      insertDiag.copied = `text: ${done} of ${parts.length} pages, stopped with Cancel, ${why ? `not removed: ${why}` : 'removed again'} (${Date.now() - tr} ms)`;
      insertDiag.hint = why ? `The text couldn't be removed: ${why}.` : undefined;
      return null;
    }
  }
  insertDiag.copied = `text: ${done} page${done === 1 ? '' : 's'}${done < parts.length ? ` of ${parts.length} (stopped with Cancel)` : ''} in ${Date.now() - tStart} ms${pageTimes.length ? ` (adding each page: ${pageTimes.join(', ')} ms)` : ''}`;
  return null;
}
