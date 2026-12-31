/**
 * Settings > Clipboard: keep what NOTE's own erasers and its lasso take, in the same list as what the plugin
 * erases (undoclip.ts). NOTE doesn't tell what went, so the open page is remembered: its items as the plugin library
 * holds them (elements.ts), each with a key. NOTE's log tells when something was erased, deleted, undone or written
 * (NoteChanges.java); then the page is read again in the next pause, and what is no longer there goes in the list.
 * All of it only while the switch is on.
 */
import { PluginCommAPI, PluginFileAPI, PluginNoteAPI } from 'sn-plugin-lib';
import { freeElements } from './elements';
import { Toolbar, onNoteChange } from './native';
import { withTimeout } from './notewait';
import { isNote } from './pageapp';
import { onOwnChange, onOwnWriting, wasOwnDelete } from './ownchange';
import { getSettings, subscribeSettings, type Settings } from './settings';
import { aboutToGo, each, keyOf, type Place } from './undoclip';

type Kept = { el: any; key: string; n: number };
type Page = Place & { list: Kept[] };

/** How long nothing must have happened before the page is read: after erasing, after writing, after turning the page. */
const ERASED_MS = 700, WROTE_MS = 1500, TURNED_MS = 600;
/** The plugin library has room for about 30 MB of items, for everything the plugin does: more than this isn't held. */
const MOST_POINTS = 70000, MOST_ITEMS = 2500;
const TAIL = 40; // with more new items than this the page is read whole

const LASSO = 4, REGION = 3, STROKE = 9, SPOT = 116;
const NAMES: Record<number, string> = { [REGION]: 'Region Eraser', [STROKE]: 'Stroke Eraser', [SPOT]: 'Spot Eraser' };

export const noteClipDiag = { state: 'off', last: 'nothing yet', reads: 'none yet', kept: 0 };

/** What NOTE's log has told since the page was last read. */
type News = { by: string; lassoed: boolean; undo: boolean; own: boolean; strokes: number; changes: number };
const none = (): News => ({ by: '', lassoed: false, undo: false, own: false, strokes: 0, changes: 0 });

let on = false;
let news = none();
let lasso = false; // the lasso was the last tool used on the page
let box = false, waiting = false; // the lasso's selection box is open; a look waits for it to close
let snap: Page | null = null;
let full = ''; // the page that has too much on it
let mayRead: () => Promise<boolean> = async () => true;
let job = 0; // the newest look asked for replaces one still waiting
let work: Promise<unknown> = Promise.resolve(); // one at a time

const nameOf = (p: Place) => `${p.page}|${p.path}`;

function lookIn(ms: number): void {
  const mine = ++job;
  waiting = false;
  void Toolbar.delay(ms).then(() => {
    if (mine !== job || !on) return;
    // What's selected isn't on the page meanwhile, and saving might close the box.
    if (box) {
      waiting = true;
      return;
    }
    work = work.then(look, look);
  });
}

function heard(kind: string, type: number): void {
  if (!on) return;
  if (kind === 'select') {
    box = type === 1;
    if (box) news.lassoed = true;
    else if (waiting) lookIn(ERASED_MS);
    return;
  }
  if (kind === 'delete' || kind === 'page' || (kind === 'trail' && type !== LASSO)) box = false; // it can't still be open
  if (kind === 'trail') {
    lasso = type === LASSO;
    if (NAMES[type]) news.by = NAMES[type];
    else if (!lasso) news.strokes++;
    lookIn(NAMES[type] ? ERASED_MS : WROTE_MS);
  } else if (kind === 'delete') {
    if (wasOwnDelete()) news.own = true;
    else news.by = 'Lasso';
    lookIn(ERASED_MS);
  } else if (kind === 'clear') {
    news.by = 'Page cleared';
    lookIn(ERASED_MS);
  } else if (kind === 'undo') {
    news.undo = true;
    lookIn(ERASED_MS);
  } else if (kind === 'change') {
    news.changes++;
    lookIn(news.by ? ERASED_MS : WROTE_MS);
  } else if (kind === 'page') lookIn(news.by ? 0 : TURNED_MS);
  // An eraser comes: what was just written is read now, not after the pause.
  else if (kind === 'near' && (!snap || news.strokes || news.changes)) lookIn(0);
}

/** Give back what is held. */
function drop(): void {
  if (snap) freeElements(snap.list.map(k => k.el));
  snap = null;
}

async function openPage(): Promise<Place | null> {
  const [path, page]: any[] = await Promise.all([PluginCommAPI.getCurrentFilePath(), PluginCommAPI.getCurrentPageNum()]);
  if (!path?.success || !isNote(path.result) || !page?.success || typeof page.result !== 'number') return null;
  return { path: String(path.result), page: page.result };
}

const save = () => withTimeout(PluginNoteAPI.saveCurrentNote() as Promise<any>, 5000, null);

const keyed = (els: any[]): Promise<Kept[]> => each(els, async el => ({ el, ...(await keyOf(el)) }));

/** The page as it is now. Null: it couldn't be read, or there's too much on it. */
async function read(at: Place): Promise<Page | null> {
  const t0 = Date.now();
  const res: any = await PluginFileAPI.getElements(at.page, at.path);
  const els: any[] | null = res?.success && Array.isArray(res.result) ? res.result : null;
  if (!els) {
    noteClipDiag.state = `the page couldn't be read (${res?.error ? `code ${res.error.code ?? '?'}` : 'no answer'})`;
    return null;
  }
  const t1 = Date.now();
  let list: Kept[] = [];
  try {
    if (els.length <= MOST_ITEMS) list = await keyed(els);
  } catch (e) {
    freeElements(els);
    throw e;
  }
  const points = list.reduce((n, k) => n + k.n, 0);
  noteClipDiag.reads = `${els.length} items, ${points} points in ${Date.now() - t0} ms (list ${t1 - t0})`;
  if (els.length > MOST_ITEMS || points > MOST_POINTS) {
    freeElements(els);
    full = nameOf(at);
    noteClipDiag.state = `this page has too much on it (${els.length} items)`;
    return null;
  }
  noteClipDiag.state = `following this page (${els.length} items)`;
  return { ...at, list };
}

/** Only writing was added since the page was read: read that. False: read the page whole. */
async function readNew(p: Page): Promise<boolean> {
  const res: any = await PluginFileAPI.getElementNumList(p.path, p.page);
  const nums: number[] | null = res?.success && Array.isArray(res.result) ? res.result : null;
  const more = nums ? nums.length - p.list.length : -1;
  if (more < 0 || more > TAIL || p.list.length + more > MOST_ITEMS) return false;
  // NOTE puts what's new at the end.
  const got: any[] = await Promise.all(nums!.slice(p.list.length).map(num => PluginFileAPI.getElement(p.path, p.page, num)));
  const els = got.map(g => (g?.success ? g.result : null));
  if (els.some(e => !e)) {
    freeElements(els.filter(Boolean));
    return false;
  }
  p.list.push(...(await keyed(els)));
  if (p.list.reduce((n, k) => n + k.n, 0) > MOST_POINTS) return false;
  noteClipDiag.state = `following this page (${p.list.length} items)`;
  return true;
}

/** Of these, the ones that aren't in the others. */
function missing(from: Kept[], others: Kept[]): Kept[] {
  const there = new Map<string, number>();
  for (const k of others) there.set(k.key, (there.get(k.key) ?? 0) + 1);
  return from.filter(k => {
    const n = there.get(k.key) ?? 0;
    if (n > 0) there.set(k.key, n - 1);
    return !(n > 0);
  });
}

/** Without what is still there, only moved, resized or changed: something of the same kind with as many points is new. */
function reallyGone(gone: Kept[], added: Kept[]): Kept[] {
  const kind = (k: Kept) => `${k.el.type}|${k.n}`;
  const there = new Map<string, number>();
  for (const k of added) there.set(kind(k), (there.get(kind(k)) ?? 0) + 1);
  return gone.filter(k => {
    const n = there.get(kind(k)) ?? 0;
    if (n > 0) there.set(kind(k), n - 1);
    return !(n > 0);
  });
}

/** Read the page again and keep what went from it. Answers the page as it is now. */
async function compare(was: Page, what: News): Promise<Page | null> {
  const now = await read(was);
  if (!now) return null;
  let gone = missing(was.list, now.list), by = what.by;
  if (!by && gone.length && (lasso || what.lassoed) && !what.undo && !what.own) {
    // The lasso took it in a way its log line isn't known for.
    gone = reallyGone(gone, missing(now.list, was.list));
    by = 'Lasso';
  }
  if (!gone.length || !by) {
    if (what.by) noteClipDiag.last = `${what.by}: nothing had gone`;
    return now;
  }
  const cut = by === NAMES[SPOT];
  const p = await aboutToGo(gone.map(k => ({ el: k.el, cut: cut && k.el.type === 0 })), by, was);
  p.keepIt();
  noteClipDiag.kept += gone.length;
  noteClipDiag.last = `${by}: ${gone.length} went`;
  return now;
}

async function look(): Promise<void> {
  if (!on) return;
  const what = news;
  news = none();
  try {
    if (!(await mayRead())) {
      noteClipDiag.state = 'no permission to read the page';
      return;
    }
    const at = await openPage();
    if (at) await save();
    if (snap && (!at || nameOf(snap) !== nameOf(at))) {
      // The page was turned: what was erased just before that.
      const next = what.by ? await compare(snap, what) : null;
      if (next) freeElements(next.list.map(k => k.el));
      drop();
      full = '';
    }
    if (!at) {
      noteClipDiag.state = 'no note is open';
      return;
    }
    if (full === nameOf(at)) return;
    full = '';
    if (!snap) {
      snap = await read(at);
      return;
    }
    const nothing = !what.by && !what.undo && !what.own && !lasso && !what.lassoed;
    if (nothing && what.changes <= what.strokes && (await readNew(snap))) return;
    const next = await compare(snap, what);
    drop();
    snap = next;
  } catch (e) {
    noteClipDiag.state = `failed (${String(e)})`;
    drop();
  } finally {
    if (!on) drop();
  }
}

function apply(s: Settings): void {
  if (!!s.clipNote === on) return;
  on = !!s.clipNote;
  Toolbar.noteChanges(on);
  news = none();
  full = '';
  box = waiting = false;
  if (on) {
    noteClipDiag.state = 'starting';
    lookIn(TURNED_MS);
  } else {
    noteClipDiag.state = 'off';
    job++;
    work = work.then(drop, drop);
  }
}

export function startNoteClip(canRead: () => Promise<boolean>): void {
  mayRead = canRead;
  onNoteChange(e => heard(e.kind, e.type));
  onOwnChange(() => {
    if (!on) return;
    news.own = true;
    lookIn(ERASED_MS);
  });
  onOwnWriting(() => {
    if (!on) return;
    news.strokes++;
    lookIn(WROTE_MS);
  });
  subscribeSettings(apply);
  apply(getSettings());
}
