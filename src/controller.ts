// What the toolbar buttons do. Runs in the plugin's background JS runtime.
import { ours, ownChange, ownDelete } from './ownchange';
import { docText, inDoc, isNote, NOTES_ONLY, setDocText, setInDoc, worksInDoc } from './pageapp';
import { magWriteOpen, setPageTool, magPageChanged, magPageCheck, magPageTouch, toggleMagWrite } from './magwrite';
import { noteSetEnd, noteUsedEnd } from './eraserend';
import { dropInsert } from './insertscreen';
import { dropClipScreen, openClipOverSettings, openClipScreen } from './clipscreen';
import { aboutToGo, beforeEraseAll, belonging, putBack, withPiecesDrawn, type Clip } from './undoclip';
import { dropFiles, keepPictures } from './leftovers';
import { freeElements } from './elements';
import { pagePicture, templatePicture } from './pictures';
import { hasInsert, insertDiag, insertedOn, removableInsert, removeLastInsert, runInsert } from './insert';
import { INSERT_ICONS, insertShape, outline, SHAPES, shapeDiag } from './shapes';
import { checkShapes, prepareForInsert, undoPrepare } from './reinsert';
import { saveAndSettle, waitForNote } from './notewait';
import { cleanUpTextBox, insertTextBox, textBoxDiag, textBoxPending } from './textbox';
import { describe, moveOnto, offPageDiag, scanOffPage, shrinkable, shrinkOnto, slideAllOnto, type OffPageItem, type OffPageScan } from './offpage';
import { eraseTapSpots } from './tapspots';
import { layerDiag, otherLayersHint } from './layers';
import { PluginCommAPI, PluginDocAPI, PluginFileAPI, PluginManager, PluginNoteAPI } from 'sn-plugin-lib';
import {
  Toolbar,
  onHostTool,
  onMenuClosed,
  onFreeMoved,
  onFreePlaced,
  onFreeTurn,
  onMoved,
  onNoteChange,
  onOption,
  onPenHold,
  type HoldButton,
  onTap,
  onVisible,
  showMenu,
  type ButtonId,
  type MenuEntry,
} from './native';
import {
  COLORS,
  ERASER,
  LASSO,
  REGION_ERASER,
  STROKE_ERASER,
  PEN_TYPES,
  defaultPen,
  setDevice,
  sizeLabel,
  sizesFor,
  snapWidth,
  toolOf,
  widthFromLog,
  argbOf,
  PEN_INK,
  PEN_MARKER,
  PEN_NEEDLE,
  PEN_CALLIGRAPHY,
  isKnownPen,
  type Tool,
} from './pens';
import { dropFree, turnFree, groupsOf, type XY } from './freeform';
import {
  getSettings,
  loadSettings,
  MAX_FAVORITES,
  shapeNumber,
  toolsOn,
  subscribeSettings,
  magnetsOf,
  updateSettings,
  userLayoutOf,
  activeIds,
  freeLayoutOf,
  topLineOf,
  type CustomAction,
  type CustomButton,
  type InsertKind,
  type PenState,
  type Settings,
  tabCanOpenSettings,
} from './settings';

const FILE_READ = 'plugin.permission.FILE:READ';
const FILE_WRITE = 'plugin.permission.FILE:WRITE';

/** A tool button: Pen, Lasso, Eraser, or a custom button set to a pen, eraser or favorite. */
type ToolId = Tool | CustomId;
type CustomId = 'custom1' | 'custom2' | 'custom3';
let activeTool: ToolId | null = null;

/** Remember the tool in use and ring its button. */
function setActive(tool: ToolId | null) {
  if (tool !== activeTool) {
    activeTool = tool;
    Toolbar.setActiveTool(tool ?? '');
  }
  nameEraser();
}

/** The name on the Eraser button: the eraser in use while it's selected (a shortcut or NOTE may have picked another), else the one it selects. */
function nameEraser() {
  Toolbar.setEraserKind(activeTool === 'eraser' && eraserNow ? eraserNow : getSettings().eraserMode);
}
let openMenu: 'pen' | 'lasso' | 'eraser' | 'eraseConfirm' | 'insert' | 'shapes' | 'note' | 'shrink' | null = null;
let shown = false; // what the user asked for: toolbar on or off
/** Whether the Settings screen is open (App.tsx reports it when it opens and closes). */
let settingsOpen = false;
export function setSettingsOpen(open: boolean) {
  // Closing Settings brings NOTE back, and NOTE then re-sends its own tool: don't follow that.
  if (settingsOpen && !open) refreshUntil = Date.now() + REFRESH_WINDOW_MS;
  if (settingsOpen && !open) magPageCheck(); // touches on Settings weren't followed
  settingsOpen = open;
  touches = [];
  Toolbar.setSettingsInkBlock(open); // hides MagWrite's windows too
  applyVisibility();
}

/** Show the toolbar if the user turned it on, unless Settings is open and set to hide it. */
let appliedVisible: boolean | null = null;
function applyVisibility() {
  const want = shown && !(settingsOpen && getSettings().hideDuringSettings);
  if (want === appliedVisible) return; // settings change often (pen tracking, position)
  appliedVisible = want;
  Toolbar.setEnabled(want);
}

const moveNumber = (s: Settings) => (s.moveMode === 'longPress' ? 1 : s.moveMode === 'locked' ? 2 : 0);

/** Screen size in pixels, used as the page size when the page can't be read. */
const screen = { width: 0, height: 0 };

function log(...args: unknown[]) {
  console.log('[toolbar]', ...args);
}

function pen(): PenState {
  return getSettings().lastPen ?? defaultPen();
}

/** Freeform, for FreeToolbar: each button's place, and which ones are in one window (connected). */
function freeForToolbar(s: Settings): string {
  const tall = freeLayoutOf(s), wide = freeLayoutOf(s, s.freeLayout, true), on = [...activeIds(s)];
  return JSON.stringify({ tall: tall.at, wide: wide.at, tallGroups: groupsOf(tall, on), wideGroups: groupsOf(wide, on), auto: !!s.autoRotate && !!s.freeJoin, turn: tall.turn ?? {} });
}

function pushConfig(s: Settings = getSettings()) {
  const p = pen();
  Toolbar.configure({
    size: s.size,
    showSettings: s.showSettingsButton,
    tools: toolsOn(s).join(),
    moveMode: moveNumber(s),
    holdSettings: s.holdForSettings,
    tabSettings: !!s.tabForSettings && tabCanOpenSettings(s),
    fixedShape: s.layout === 'user' ? shapeNumber('user', s.userTurn) : s.shapeChoice === 'auto' ? -1 : shapeNumber(s.shapeChoice, s.shapeTurn),
    autoAlt: s.autoAlt,
    autoRotate: !!s.autoRotate && (s.layout === 'user' || (s.layout === 'shapes' && s.shapeChoice !== 'auto')),
    autoTurn: s.autoTurn ?? 0,
    magnet: s.magnet,
    topLine: topLineOf(s),
    dragTab: s.dragTab,
    pullTab: !!s.pullTab,
    tabHover: !!s.tabHover,
    tabRotate: !!s.tabRotate,
    rotateTab: !!s.rotateTab,
    rotateTabHover: !!s.rotateTabHover,
    shape: s.shape,
    customs: customsForToolbar(s),
    userDesign: JSON.stringify(userLayoutOf(s)),
    free: s.layout === 'free' ? freeForToolbar(s) : '',
    penLabel: sizeLabel(p.type, p.width),
    penType: p.type,
    penColor: p.color,
    x: s.x,
    y: s.y,
  });
}

// What the plugin last learned about NOTE's tools, shown in Settings > Diagnostics.
const diag = { log: 'no tool line seen yet', sdk: 'not read yet' };

/** True once NOTE's tool changes have been seen in the system log (the reliable source). */
let logWorks = false;

function rememberPen(p: PenState) {
  const last = getSettings().lastPen;
  if (!last || last.type !== p.type || last.width !== p.width || last.color !== p.color) {
    // A pen chosen in NOTE: stop editing the selected favorite, so NOTE never changes it.
    updateSettings({ lastPen: p });
  }
  Toolbar.setPenDisplay(sizeLabel(p.type, p.width), p.type, p.color);
}

/*
 * NOTE re-sends its own tool whenever it refreshes (after Settings closes, for example). That must
 * not undo a tool chosen on this toolbar. A NOTE line counts as such a refresh, and the toolbar's
 * own tool is put back, when the toolbar's tool is in use and NOTE repeats the tool it last sent
 * without a touch just before it (so it isn't the user tapping NOTE's toolbar), or when it comes
 * right after Settings closes.
 */
const REFRESH_WINDOW_MS = 3000;
const TOUCH_WINDOW_MS = 1500;
let refreshUntil = 0; // until then, NOTE lines are taken as a refresh
let lastTouchAt = 0; // last finger or pen down anywhere
let noteSig: string | null = null; // the tool NOTE last sent
let toolbarToolInUse = false; // the pen does what this toolbar chose, not what NOTE shows
let restoring = false;
let refreshesUndone = 0;

function isNoteRefresh(sig: string): boolean {
  const prev = noteSig;
  noteSig = sig;
  if (!toolbarToolInUse || !activeTool) return false;
  const now = Date.now();
  if (now < refreshUntil) return true;
  return sig === prev && now - lastTouchAt > TOUCH_WINDOW_MS;
}

/*
 * NOTE has a pen of its own, and says so again and again: when a note opens, when any plugin's screen closes, after its
 * own lasso. Only a pen other than the last one it said is a new choice, or the same one right after a touch on NOTE's
 * tool bar. Any other time the toolbar's pen stays (the last one is in the settings, so also when the plugin starts).
 */
const BAR_MS = 5000;
let touches: { t: number; x: number; y: number }[] = []; // the last few seconds', on the note

/** Whether NOTE's own tool bar was touched just now. bar: its left, top, width and height. The square at its start is no tool (Back). */
function noteBarTouched(bar: number[] = [0, 0, 116, screen.height]): boolean {
  const [l, t, w, h] = bar, now = Date.now(), first = Math.min(w, h);
  return touches.some(p => now - p.t < BAR_MS && p.x >= l && p.x <= l + w && p.y >= t && p.y <= t + h && (h > w ? p.y - t : p.x - l) > first);
}

/** Whether NOTE only said its own pen again, and nobody chose it. */
function sameNotePen(e: { type?: number; size?: number; color?: number; bar?: number[]; doc?: boolean; picked?: boolean }): boolean {
  const s = getSettings(), said = `${e.type}|${e.size}|${e.color}`, key = e.doc ? 'docPen' : 'notePen', before = s[key]; // the Document app has its own
  if (said !== before) updateSettings({ [key]: said });
  if (!s.lastPen) return false; // the first start: the toolbar begins with NOTE's pen
  if (e.doc) return !e.picked; // it tells, see HostLog
  return (before === undefined || said === before) && !noteBarTouched(e.bar);
}

/** The pen a line in the system log tells of. NOTE gives the width as a step of its list, the Document app as the pen service has it. */
function toldPen(e: { type?: number; size?: number; color?: number; doc?: boolean }): PenState {
  const mine = pen(), type = e.type ?? mine.type;
  const width = typeof e.size !== 'number' ? mine.width : e.doc ? snapWidth(type, e.size) : widthFromLog(type, e.size);
  return { type, width, color: e.color ?? mine.color };
}

/** NOTE said its own pen again: the toolbar's tool goes on. false: there's nothing to put back. */
function keepToolbarPen(p: PenState): boolean {
  if (toolbarToolInUse && activeTool) {
    restoreToolbarTool().catch(err => log('restore tool failed', err));
    return true;
  }
  const mine = pen();
  if (mine.type === p.type && mine.width === p.width && mine.color === p.color) return false;
  eraserNow = null;
  if (!shown) {
    // NOTE's own pen is in use, without the toolbar. Its Pen button, once it's back, selects its own.
    toolPicked();
    setPageTool(0);
    setActive(null);
    return true;
  }
  refreshesUndone++;
  selectTool('pen').catch(err => log('keep pen failed', err));
  return true;
}

/** Put the toolbar's tool back after NOTE refreshed over it. */
async function restoreToolbarTool(): Promise<void> {
  if (restoring || !activeTool) return;
  restoring = true;
  try {
    refreshesUndone++;
    await selectTool(activeTool);
  } finally {
    restoring = false;
  }
}


// NOTE's two-finger hold (a palm resting on the screen can trigger it) switches to NOTE's eraser,
// and when it ends NOTE puts back the tool it last picked itself (its side bar), not the toolbar's.
// The toolbar's tool in use when the hold started goes back after it ends.
let gestureTool: ToolId | null = null;
let gestureActiveSince = 0;
let gestureEndedAt = 0;
const GESTURE_RESTORE_MS = 1500;

function onNoteGesture(start: boolean) {
  const now = Date.now();
  if (start) {
    if (!gestureActiveSince) gestureTool = toolbarToolInUse && activeTool ? activeTool : null;
    gestureActiveSince = now;
    return;
  }
  if (!gestureActiveSince) gestureTool = toolbarToolInUse && activeTool ? activeTool : null;
  gestureActiveSince = 0;
  gestureEndedAt = now;
}

/** What the stylus erases with in NOTE, for MagWrite: with its eraser end, and with its button held. */
function onNoteEraser(e: { kind: string; type?: number; size?: number }) {
  if (e.kind === 'penEnd') {
    const mode = e.type === 1 ? 'stroke' : 'spot', s = getSettings();
    if (s.stylusEnd !== mode || s.noteEnd !== mode) updateSettings({ stylusEnd: mode, noteEnd: mode });
    noteSetEnd();
    return;
  }
  // A stroke just made on the page with the eraser end or the button held: go by what NOTE used.
  const mode = e.type === 3 ? 'region' : e.type === 9 ? 'stroke' : e.type === PEN_INK ? 'spot' : null;
  if (!mode || (mode === 'spot' && e.size === 2 && pen().type === PEN_INK)) return; // plain ink with the button held
  if (e.size === 1) {
    noteUsedEnd(mode);
    if (getSettings().endOn) return; // Settings > Eraser made it that, not NOTE
  }
  const key = e.size === 1 ? 'stylusEnd' : 'stylusButton';
  if (getSettings()[key] !== mode) updateSettings({ [key]: mode });
}

/** NOTE sent a tool (from the system log): follow it, unless it is only NOTE refreshing. */
function onNoteTool(e: { kind: Tool | 'gesture' | 'penEnd' | 'penEraser' | 'docText'; type?: number; size?: number; color?: number; line: string; bar?: number[]; doc?: boolean; picked?: boolean }) {
  if (e.kind === 'docText') {
    setDocText(e.type === 1);
    return;
  }
  if (!!e.doc !== inDoc()) {
    // The app that's coming to the front, or the one going, telling of its own tool: the toolbar's goes in once it's there (movedTo).
    if (e.kind === 'pen') sameNotePen(e);
    if (e.kind !== 'penEnd') return;
  }
  if (e.kind === 'penEnd' || e.kind === 'penEraser') {
    onNoteEraser(e);
    return;
  }
  logWorks = true;
  if (e.kind === 'gesture') {
    onNoteGesture(e.type === 1);
    return;
  }
  const now = Date.now();
  if (gestureActiveSince && now - gestureActiveSince < 30000 && gestureTool) {
    noteSig = `${e.kind}|${e.type}|${e.size}|${e.color}`;
    return; // NOTE's temporary eraser during the hold: the toolbar's tool comes back after it
  }
  if (gestureEndedAt && now - gestureEndedAt < GESTURE_RESTORE_MS && gestureTool) {
    const t = gestureTool;
    gestureTool = null;
    gestureEndedAt = 0;
    noteSig = `${e.kind}|${e.type}|${e.size}|${e.color}`;
    actionDiag.twoFingerHold = `NOTE switched to ${e.kind} after a two-finger hold; put back ${t}`;
    selectTool(t).catch(err => log('gesture restore failed', err));
    return;
  }
  diag.log = e.line.replace(/^.*HandWriteClient[^:]*:\s*/, '');
  const sig = `${e.kind}|${e.type}|${e.size}|${e.color}`;
  if (e.kind === 'lasso' && Date.now() < ownLassoUntil) {
    // Erase All's own lasso work, not the user picking the lasso.
    noteSig = sig;
    return;
  }
  if (e.kind === 'pen' && typeof e.type === 'number' && isKnownPen(e.type) && typeof e.size === 'number' && typeof e.color === 'number') {
    noteSig = sig;
    if (sameNotePen(e) && keepToolbarPen(toldPen(e))) return;
  } else if (e.doc ? !e.picked && toolbarToolInUse && activeTool : isNoteRefresh(sig)) {
    // The Document app says whichever tool it has again and again, not only a pen.
    restoreToolbarTool().catch(err => log('restore tool failed', err));
    return;
  }
  toolbarToolInUse = false; // the user picked a tool in NOTE: NOTE's tool is the one in use now
  toolPicked();
  eraserNow = e.type === 0 ? 'spot' : e.type === 1 ? 'stroke' : e.type === 2 ? 'region' : null;
  setPageTool(e.kind === 'pen' ? 0 : e.kind === 'eraser' && typeof e.type === 'number' && e.type >= 0 && e.type <= 2 ? 10 + e.type : -1);
  if (e.kind === 'pen') {
    if (typeof e.type === 'number' && isKnownPen(e.type)) {
      rememberPen(toldPen(e));
    }
    setActive('pen');
  } else {
    setActive(e.kind);
  }
}

function num(v: unknown): number | undefined {
  const n = typeof v === 'string' ? Number(v) : v;
  return typeof n === 'number' && Number.isFinite(n) ? n : undefined;
}

/**
 * Fallback when the system log can't be read: NOTE's pen settings through the SDK. This does NOT
 * tell which tool is in use (it reports the pen even while the lasso or eraser is active).
 */
let sdkPen: string | null = null; // its last answer
async function readHostPen(): Promise<void> {
  if (logWorks || inDoc()) return;
  try {
    const res: any = await PluginCommAPI.getPenInfo();
    diag.sdk = JSON.stringify(res);
    const info = res && typeof res === 'object' && 'result' in res ? res.result : res;
    const type = num(info?.type), width = num(info?.width), color = num(info?.color);
    if (type === undefined || width === undefined || !isKnownPen(type) || color === 255) return;
    // The first reading is only NOTE's own pen: the toolbar keeps its own, unless it has none yet.
    const said = `${type}|${width}|${color}`, before = sdkPen;
    sdkPen = said;
    if (said === before || (before === null && getSettings().lastPen)) return;
    rememberPen({ type, width: snapWidth(type, width), color: color ?? 0 });
  } catch (e) {
    diag.sdk = `failed: ${String(e)}`;
    log('getPenInfo failed', e);
  }
}

/*
 * From a note to a document, or back. Each app has a tool of its own, so the toolbar's is put in there: what its ring shows is
 * what the pen does. The app says its own as it opens, before or after this (after: keepToolbarPen).
 */
const ARRIVE_MS = 500;
let arrivals = 0;
function movedTo(isDoc: boolean): void {
  if (!setInDoc(isDoc)) return;
  const mine = ++arrivals;
  closeMenu();
  noteSig = null;
  touches = [];
  pushConfig(); // the custom buttons that do nothing in a document are gray there
  if (!shown) return;
  void Toolbar.delay(ARRIVE_MS).then(async () => {
    if (mine === arrivals && shown) await selectTool(activeTool ?? 'pen');
  });
}

/** A tool was tapped while the Document app selects text: say why nothing happened. */
function textToolOn(): boolean {
  if (!docText()) return false;
  showNote("Text selection is on in this PDF. Pick a pen on Supernote's own side bar first.");
  return true;
}

let toolPicks = 0; // counts the tools chosen, here and in NOTE
let onPick: (() => void) | null = null;
function toolPicked() {
  toolPicks++;
  touches = []; // a touch on NOTE's bar before this has nothing to do with what comes next
  onPick?.();
}
/** Told at once when a tool is chosen (src/capture.ts: what a Quick use shortcut still waited for is dropped). */
export function watchPicks(cb: () => void) {
  onPick = cb;
}
let eraserNow: 'spot' | 'stroke' | 'region' | null = null; // which eraser is in use, when it's an eraser

async function selectTool(tool: ToolId): Promise<void> {
  if (!restoring) toolPicked();
  const t = tool === 'pen' ? pen() : tool === 'lasso' ? LASSO : tool === 'eraser' ? eraserPen() : customTool(tool);
  if (!t) return;
  const ok = await Toolbar.setPen(t.type, t.width, t.color);
  log('select', tool, ok);
  if (ok) {
    tellPageTool(t);
    setActive(tool);
    toolbarToolInUse = true;
  }
}

/** The pen-service values of the eraser chosen in the eraser panel. */
/** Tell MagWrite what the pen does on the page now, so its box can show it at once. */
function tellPageTool(t: { type: number }) {
  eraserNow = t === ERASER ? 'spot' : t === STROKE_ERASER ? 'stroke' : t === REGION_ERASER ? 'region' : null;
  setPageTool(t === ERASER ? 10 : t === STROKE_ERASER ? 11 : t === REGION_ERASER ? 12 : t === LASSO ? -1 : 0);
}

function eraserPen() {
  return eraserFor(getSettings().eraserMode);
}

function eraserFor(mode: 'spot' | 'stroke' | 'region') {
  return mode === 'region' ? REGION_ERASER : mode === 'stroke' ? STROKE_ERASER : ERASER;
}

// ------------------------------------------------------------------ custom buttons
// Three buttons the user sets up in Settings. A pen, eraser or favorite button selects that tool
// (and gets the ring, like Pen/Lasso/Eraser); the others run an action at once. They have no
// options panel.

function customOf(id: CustomId): CustomButton | undefined {
  return getSettings().customButtons?.[Number(id.slice(6)) - 1];
}

/** Pen-service values for a custom button that selects a tool, or null (not a tool, or empty). */
function customTool(id: CustomId) {
  const c = customOf(id);
  if (!c) return null;
  if (c.action === 'eraser') return eraserFor(c.eraser);
  if (c.action === 'favorite') {
    const f = (getSettings().favorites ?? [])[c.slot];
    return f ? { ...f, width: snapWidth(f.type, f.width) } : null;
  }
  return null;
}

/** What the toolbar shows on the custom buttons that are turned on (sent to ToolbarView). */
function customsForToolbar(s: Settings): string {
  const symbols: Record<string, string> = {
    prevPage: '\u25C0', nextPage: '\u25B6', firstPage: '|\u25C0', lastPage: '\u25B6|',
    backPage: '\u21B6',
  };
  const list = (s.customButtons ?? []).flatMap<Record<string, unknown>>((c, i) => {
    if (!c.enabled) return [];
    const off = inDoc() && !worksInDoc(c.action);
    const base = { id: `custom${i + 1}`, ...(off ? { off } : {}) };
    if (c.action === 'favorite') {
      const p = (s.favorites ?? [])[c.slot];
      if (!p) return [{ ...base, icon: 'text', text: `\u2606${c.slot + 1}` }]; // empty favorite slot
      return [{ ...base, icon: 'pen', penType: p.type, penColor: p.color, label: sizeLabel(p.type, p.width) }];
    }
    if (c.action === 'eraser') return [{ ...base, icon: 'eraser', eraser: c.eraser }];
    if (c.action === 'rotate') return [{ ...base, icon: 'rotate' }];
    if (c.action === 'backPage') return [{ ...base, icon: 'back' }];
    if (c.action === 'insert') return [{ ...base, icon: 'tray', menu: !off, menuFirst: !off && c.insert === 'all' }];
    if (c.action === 'magwrite') return [{ ...base, icon: 'magnify' }];
    if (c.action === 'quickTap') return [{ ...base, icon: 'quicktap' }];
    return [{ ...base, icon: 'text', text: symbols[c.action] ?? '?' }];
  });
  return JSON.stringify(list);
}

/** A short message in a panel beside the toolbar (a custom action that didn't work). */
function showNote(text: string) {
  showMenu([{ type: 'note', label: text }]);
  openMenu = 'note';
}

async function onCustom(id: CustomId): Promise<void> {
  const c = customOf(id);
  if (!c?.enabled) return;
  if (c.action === 'eraser' || c.action === 'favorite') {
    if (activeTool === id) return; // a second tap does nothing
    if (!customTool(id)) {
      showNote(`Favorite slot ${c.slot + 1} is empty. Save a pen there in the pen panel first.`);
      return;
    }
    if (textToolOn()) return;
    await selectTool(id);
    return;
  }
  if (inDoc() && !worksInDoc(c.action)) return showNote(NOTES_ONLY);
  if (c.action === 'quickTap') return; // the pen's taps and symbols come by onQuickTap; a finger's do nothing
  if (c.action === 'insert') return c.insert === 'all' ? showInsertMenu(id) : insertKind(c.insert ?? 'file');
  await runAction(c.action);
  if (c.action !== 'magwrite') pageChanged();
}

/** What the Insert button puts in: its menu's choice, or what a tap is set to. */
async function insertKind(kind: Exclude<InsertKind, 'all'>): Promise<void> {
  if (kind === 'shape') return showShapeMenu();
  if (kind === 'sticker') return openSticker();
  closeMenu();
  await runAction(kind === 'page' ? 'insertPage' : kind === 'textBox' ? 'textBox' : 'insert');
  pageChanged();
}

/** A custom button's action that isn't a tool. */
async function runAction(action: Exclude<CustomAction, 'eraser' | 'favorite' | 'quickTap'>): Promise<void> {
  if (inDoc() && !worksInDoc(action)) return showNote(NOTES_ONLY);
  if (action === 'magwrite') {
    if (!getSettings().magOn) {
      showNote('MagWrite is off. Turn it on in Settings > MagWrite.');
      return;
    }
    const go = async () => {
      closeMenu();
      const why = await toggleMagWrite();
      if (why) showNote(why);
    };
    if (!magWriteOpen() && advise('magwrite', "NOTE's undo can't bring back what you erase in MagWrite's zoom window (the window has its own undo).", go)) return;
    const why = await toggleMagWrite();
    if (why) showNote(why);
    return;
  }
  if (action === 'insert') {
    closeMenu();
    let why: string | null;
    try {
      if (settingsOpen) setSettingsOpen(false); // Insert closes it: the chooser opens behind an open screen
      const was = { here, prevPlace };
      why = await runInsert(screen, insertPageAfter, () => {
        // A stopped text's pages are gone again: Back and the page background mustn't point at them.
        ({ here, prevPlace } = was);
        pendingPlace = null;
        lastTemplate = null;
      });
    } catch (e) {
      why = String(e instanceof Error ? e.message : e);
    }
    actionDiag.custom = `insert: ${insertDiag.last}`;
    if (why) showNote(`Insert didn't work: ${why}`);
    else if (insertDiag.hint) showNote(insertDiag.hint);
    return;
  }
  if (action === 'textBox') {
    closeMenu();
    const cur = await currentPage();
    if (!cur) {
      showNote(`Text box didn't work: ${pageError}`);
      return;
    }
    let why: string | null;
    try {
      why = await insertTextBox(screen, cur);
    } catch (e) {
      why = String(e instanceof Error ? e.message : e);
    }
    actionDiag.custom = `textBox: ${textBoxDiag.last}`;
    if (why) showNote(`Text box didn't work: ${why}`);
    else if (textBoxDiag.hint) showNote(textBoxDiag.hint);
    return;
  }
  if (action === 'rotate') {
    // Fixed shape: a quarter turn clockwise. Automatic: in the middle a quarter turn; along an edge
    // it jumps to the opposite edge, in a corner to the other corner on the same edge (native).
    const s = getSettings();
    if (s.layout === 'free') showNote('Rotate toolbar does nothing with the Freeform layout.');
    else if (s.layout === 'user') {
      if (s.autoRotate) Toolbar.turnToolbar();
      else updateSettings({ userTurn: (s.userTurn + 1) % 4 });
    }
    else if (s.shapeChoice === 'auto') {
      const r = await Toolbar.autoRotate();
      if (r === 'middle') updateSettings({ autoTurn: ((s.autoTurn ?? 0) + 1) % 4 });
    } else if (s.autoRotate) Toolbar.turnToolbar();
    else updateSettings({ shapeTurn: (s.shapeTurn + 1) % 4 });
    return;
  }
  let why: string | null;
  try {
    why = await runPageAction(action);
  } catch (e) {
    why = String(e instanceof Error ? e.message : e);
  }
  actionDiag.custom = `${action}: ${why ?? 'done'}`;
  if (why) showNote(`${ACTION_NAMES[action] ?? action} didn't work: ${why}`);
}

/** Quick Tap: a custom button's action (not a tool: see switchTo in src/capture.ts). */
export async function quickAction(action: Parameters<typeof runAction>[0]): Promise<void> {
  closeMenu();
  await runAction(action);
  if (action !== 'magwrite') pageChanged();
}

/** Quick Tap: close an open panel before a tool is chosen; says so if it's an empty favorite slot. */
export function quickToolReady(tool: string): boolean {
  closeMenu();
  const slot = tool.startsWith('fav') ? Number(tool.slice(3)) : 0;
  if (slot === 0 || (getSettings().favorites ?? [])[slot - 1]) return true;
  showNote(`Favorite slot ${slot} is empty. Save a pen there in the pen panel first.`);
  return false;
}

const ACTION_NAMES: Record<string, string> = {
  prevPage: 'Previous page', nextPage: 'Next page', firstPage: 'First page', lastPage: 'Last page',
  backPage: 'Back', insertPage: 'Insert page', insert: 'Insert', textBox: 'Text box', eraseAll: 'Erase All', clearPage: 'Clear page', magwrite: 'MagWrite', rotate: 'Rotate',
};

// An empty text box made by the Text box button is deleted once you move on: a tap on another
// toolbar button, or another page or note (checked every 1.5 s while it may still be empty).
let textBoxTimer: ReturnType<typeof setInterval> | null = null;
let textBoxSince = 0;
function watchTextBox() {
  textBoxSince = Date.now();
  if (textBoxTimer) return;
  textBoxTimer = setInterval(async () => {
    if (!textBoxPending()) {
      if (textBoxTimer) clearInterval(textBoxTimer);
      textBoxTimer = null;
      return;
    }
    try {
      const [pathRes, pageRes]: any[] = await Promise.all([PluginCommAPI.getCurrentFilePath(), PluginCommAPI.getCurrentPageNum()]);
      const cur = pathRes?.success && typeof pageRes?.result === 'number' ? { path: String(pathRes.result), page: pageRes.result } : null;
      if (cur && !textBoxHere(cur)) await movedOnFromTextBox(cur);
    } catch {
      // not in a note right now
    }
  }, 1500);
}
let textBoxPlace: { path: string; page: number } | null = null;
function textBoxHere(cur: { path: string; page: number }): boolean {
  if (!textBoxPlace) textBoxPlace = cur;
  return textBoxPlace.path === cur.path && textBoxPlace.page === cur.page;
}
async function movedOnFromTextBox(cur?: { path: string; page: number } | null) {
  if (!textBoxPending()) return;
  if (Date.now() - textBoxSince < 1500) return; // NOTE is still showing it
  textBoxPlace = null;
  await cleanUpTextBox(cur === undefined ? await currentPage().catch(() => null) : cur);
  actionDiag.custom = `textBox: ${textBoxDiag.last}`;
}

/** Page actions through the plugin SDK. Returns null when done, or why it didn't work. */
async function runPageAction(action: CustomButton['action']): Promise<string | null> {
  if (inDoc()) return turnDocPage(action);
  const cur = await currentPage();
  if (!cur) return pageError;
  notePage(cur.path, cur.page, true);
  if (action === 'backPage') return goBack(cur);
  if (action === 'insertPage') return insertPageAfter(cur);
  const totalRes: any = await PluginFileAPI.getNoteTotalPageNum(cur.path);
  const total = totalRes?.success && typeof totalRes.result === 'number' ? totalRes.result : -1;
  let to = cur.page;
  if (action === 'prevPage') to = cur.page - 1;
  else if (action === 'nextPage') to = cur.page + 1;
  else if (action === 'firstPage') to = 0;
  else if (action === 'lastPage') {
    if (total < 1) return `couldn't tell how many pages there are (${sdkError(totalRes)})`;
    to = total - 1;
  }
  if (to < 0) return 'This is the first page.';
  if (total > 0 && to >= total) return 'This is the last page.';
  if (to === cur.page) return null;
  const res: any = await PluginCommAPI.jumpToPage(to);
  if (!res?.success || res.result === false) return sdkError(res);
  notePage(cur.path, to, true);
  return null;
}

/** The page buttons over a document. */
async function turnDocPage(action: CustomButton['action']): Promise<string | null> {
  const [pageRes, totalRes]: any[] = await Promise.all([PluginCommAPI.getCurrentPageNum(), PluginDocAPI.getCurrentTotalPages()]);
  if (!pageRes?.success || typeof pageRes.result !== 'number') return `couldn't tell which page is open (${sdkError(pageRes)})`;
  const page = pageRes.result, total = totalRes?.success && typeof totalRes.result === 'number' ? totalRes.result : -1;
  if (action === 'lastPage' && total < 1) return `couldn't tell how many pages there are (${sdkError(totalRes)})`;
  const to = action === 'prevPage' ? page - 1 : action === 'nextPage' ? page + 1 : action === 'firstPage' ? 0 : total - 1;
  if (to < 0) return 'This is the first page.';
  if (total > 0 && to >= total) return 'This is the last page.';
  if (to === page) return null;
  const res: any = await PluginCommAPI.jumpToPage(to);
  return !res?.success || res.result === false ? sdkError(res) : null;
}

/**
 * Insert page: save the note, add a page after this one with the same background, reload the
 * note so NOTE shows it, and turn to it. NOTE wants the background as a file, so these are tried
 * in turn until one is accepted: a picture of this page's background, the page's template name,
 * then the matching built-in template (its name, then its picture).
 */
/** The background that worked for the page added last, reused for the page after it (long text inserts). */
let lastTemplate: { path: string; page: number; template: string } | null = null;

async function insertPageAfter(cur: { path: string; page: number }): Promise<string | null> {
  if (!(await ensureWrite())) return NO_PERMISSION;
  await PluginNoteAPI.saveCurrentNote();
  const tries: string[] = [];
  const reuse = lastTemplate && lastTemplate.path === cur.path && lastTemplate.page === cur.page ? lastTemplate.template : null;
  if (reuse) {
    const r: any = await PluginFileAPI.insertNotePage({ notePath: cur.path, page: cur.page + 1, template: reuse });
    if (r?.success && r.result !== false) {
      lastTemplate = { path: cur.path, page: cur.page + 1, template: reuse };
      await PluginCommAPI.reloadFile();
      const j: any = await PluginCommAPI.jumpToPage(cur.page + 1);
      if (!j?.success || j.result === false) return `the page was added, but turning to it failed (${sdkError(j)})`;
      notePage(cur.path, cur.page + 1, true);
      return null;
    }
  }
  const bg = await templatePicture(cur.path, cur.page, 'insert-template.png');
  if (bg.path) tries.push(bg.path);
  let name = '';
  try {
    const t: any = await PluginFileAPI.getNotePageTemplate(cur.path, cur.page);
    if (t?.success && t.result?.name) name = String(t.result.name);
  } catch {
    // no template name
  }
  if (name) tries.push(name);
  try {
    const sys: any = await PluginCommAPI.getNoteSystemTemplates();
    const list: any[] = Array.isArray(sys) ? sys : Array.isArray(sys?.result) ? sys.result : [];
    const base = name.replace(/\.[a-z]+$/i, '').toLowerCase();
    const match = list.find(x => String(x?.name ?? '').replace(/\.[a-z]+$/i, '').toLowerCase() === base) ?? list[0];
    if (match) for (const v of [match.name, match.vUri]) if (v && !tries.includes(String(v))) tries.push(String(v));
  } catch {
    // no built-in list
  }
  let res: any = null;
  const failed: string[] = [];
  for (const template of tries) {
    res = await PluginFileAPI.insertNotePage({ notePath: cur.path, page: cur.page + 1, template });
    if (res?.success && res.result !== false) {
      lastTemplate = { path: cur.path, page: cur.page + 1, template };
      break;
    }
    failed.push(`${template.split('/').pop()}: ${sdkError(res)}`);
    res = null;
  }
  if (!res) return tries.length ? `couldn't add the page (${failed.join('; ')})` : `couldn't read the page's background (${bg.error})`;
  await PluginCommAPI.reloadFile();
  const j: any = await PluginCommAPI.jumpToPage(cur.page + 1);
  if (!j?.success || j.result === false) return `the page was added, but turning to it failed (${sdkError(j)})`;
  notePage(cur.path, cur.page + 1, true);
  return null;
}

// ------------------------------------------------------------------ page history (Back)
// NOTE doesn't tell plugins when the page turns, so while the toolbar shows and a custom button
// is set to Back, the page is checked every second. A place (note and page) counts as "where you
// came from" once you've stayed on it for a check (about a second); the toolbar's own page actions
// count at once. One history for all notes: Back can switch notes too.

type Place = { path: string; page: number };
let here: Place | null = null;
let prevPlace: Place | null = null;
let pendingPlace: Place | null = null;
const samePlace = (a: Place | null, b: Place | null) => !!a && !!b && a.path === b.path && a.page === b.page;

/** Record that `page` of `path` is showing. now: count it at once (the toolbar went there). */
function notePage(path: string, page: number, now: boolean) {
  const p = { path, page };
  if (!here) {
    here = p;
    return;
  }
  if (samePlace(here, p)) {
    pendingPlace = null;
    return;
  }
  if (!now && !samePlace(pendingPlace, p)) {
    pendingPlace = p; // seen once: count it if it's still showing at the next check
    return;
  }
  const left = here;
  prevPlace = left;
  here = p;
  pendingPlace = null;
  if (left.path !== p.path) preparePreview(left);
}

// Instant preview: a picture of the other note's page, made soon after you leave it, shown while
// NOTE opens that note again.
let previewFor: Place | null = null;
let previewPath = '';
let previewTimer: ReturnType<typeof setTimeout> | null = null;

function preparePreview(place: Place) {
  previewFor = null;
  if (previewTimer) clearTimeout(previewTimer);
  // Wait a moment: NOTE saves the note it closed.
  previewTimer = setTimeout(async () => {
    previewTimer = null;
    try {
      const res = await pagePicture(place.path, place.page, 'back-preview.png');
      if (res.path) previewPath = res.path;
      if (res.path && samePlace(prevPlace, place)) previewFor = place;
      else log('back preview failed', res);
    } catch (e) {
      log('back preview failed', e);
    }
  }, 1500);
}

async function goBack(cur: Place): Promise<string | null> {
  const target = prevPlace;
  if (!target) return 'No previous page yet.';
  if (target.path === cur.path) {
    const res: any = await PluginCommAPI.jumpToPage(target.page);
    if (!res?.success || res.result === false) return sdkError(res);
    notePage(cur.path, target.page, true);
    return null;
  }
  // Another note: save this one, show the preview, and open the other at its page.
  try {
    await PluginNoteAPI.saveCurrentNote();
  } catch (e) {
    log('save before Back failed', e);
  }
  const preview = samePlace(previewFor, target) ? await Toolbar.previewShow(previewPath) : false;
  const res: any = await PluginFileAPI.openFile(target.path, target.page);
  if (!res?.success || res.result === false) {
    Toolbar.previewHide();
    const why = sdkError(res);
    return /not.?(found|exist)/i.test(why) ? "That note can't be found." : `couldn't open that note (${why})`;
  }
  notePage(target.path, target.page, true);
  if (preview === true) void hidePreviewWhenShown(target);
  return null;
}

/** Take the preview away once NOTE shows the page (checked often), or after 5 s at most. */
async function hidePreviewWhenShown(target: Place) {
  const until = Date.now() + 5000;
  while (Date.now() < until) {
    await Toolbar.delay(150);
    try {
      const [pathRes, pageRes]: any[] = await Promise.all([
        PluginCommAPI.getCurrentFilePath(),
        PluginCommAPI.getCurrentPageNum(),
      ]);
      if (pathRes?.result === target.path && pageRes?.result === target.page) {
        await Toolbar.delay(250); // let NOTE draw the page first
        break;
      }
    } catch {
      // still loading
    }
  }
  Toolbar.previewHide();
}

function backInUse(): boolean {
  const s = getSettings();
  const on = (s.customButtons ?? []).filter(c => c.enabled).map(c => c.action);
  if (on.includes('backPage')) return true;
  if (s.captureOn && s.fingerSymbolsOn && (s.fingerSymbols ?? []).some(r => r.action === 'backPage')) return true;
  return on.includes('quickTap') && [...Object.values(s.quickTaps ?? {}), ...(s.quickSymbols ?? [])].some(r => r.action === 'backPage');
}

async function checkPage() {
  if (inDoc() || !backInUse()) return;
  try {
    const [pathRes, pageRes]: any[] = await Promise.all([
      PluginCommAPI.getCurrentFilePath(),
      PluginCommAPI.getCurrentPageNum(),
    ]);
    if (pathRes?.success && isNote(pathRes.result) && pageRes?.success && typeof pageRes.result === 'number') {
      notePage(pathRes.result, pageRes.result, false);
    }
  } catch {
    // not in a note right now
  }
}

function closeMenu() {
  Toolbar.hideMenu();
  openMenu = null;
}

// ------------------------------------------------------------------ menus

// Set panel widths (dp at toolbar size 1.0; scaled with the toolbar). The panels never measure
// their contents to decide how wide to be.
const PEN_PANEL_DP = 300;
const SMALL_PANEL_DP = 260;

function showPenMenu() {
  const p = pen();
  const favs = getSettings().favorites ?? [];
  // Favorites: MAX_FAVORITES fixed slots. A filled slot switches to its pen (it is never edited;
  // changes in this panel only change the pen in use) and has an x to empty it. An empty slot
  // shows a + and saves the pen in use there. The pen that matches the one in use is outlined.
  const same = (f: PenState) =>
    f.type === p.type && f.color === p.color && snapWidth(f.type, f.width) === snapWidth(p.type, p.width);
  const keep = !!getSettings().penKeepOpen;
  const entries: MenuEntry[] = [
    { type: 'close', id: 'menuClose' }, // the pen panel stays open after a choice: a visible way to close it
    // Keep open: writing on the page doesn't close the panel (✕ or the Pen button still do).
    { type: 'topbar', id: 'keepOpen', label: 'Keep open', checked: keep },
    ...(keep ? [{ type: 'keepOpen' as const }] : []),
    { type: 'header', label: 'Favorites', note: '(toolbar only)' },
    {
      type: 'favs',
      options: Array.from({ length: MAX_FAVORITES }, (_, i) => {
        const f = favs[i];
        if (!f) return { id: `favAdd:${i}`, label: '', empty: true };
        return {
          id: `fav:${i}`,
          deleteId: `favDel:${i}`,
          label: sizeLabel(f.type, f.width),
          penType: f.type,
          penColor: f.color,
          mm: Number(sizeLabel(f.type, f.width)) || (f.type === PEN_MARKER ? 3.0 : 0.3),
          checked: same(f),
        };
      }),
    },
  ];
  entries.push(
    { type: 'header', label: 'Pen' },
    { type: 'segments', options: PEN_TYPES.map(t => ({ id: `type:${t.type}`, label: t.label, checked: t.type === p.type })) },
  );
  const sizes = sizesFor(p.type);
  const current = snapWidth(p.type, p.width);
  if (p.type === PEN_MARKER) {
    // The marker has one size. Keep the size section, grayed out and laid out like the needle's
    // sizes, so the panel stays the same size and doesn't blink when switching to the marker.
    entries.push({ type: 'header', label: 'Size', note: '(Marker has one size)' });
    entries.push({ type: 'grid', cols: 6, options: sizesFor(PEN_NEEDLE).map(s => ({ id: '', label: s.label, enabled: false })) });
  } else if (sizes.length > 1) {
    entries.push({ type: 'header', label: 'Size' });
    entries.push({ type: 'grid', cols: 6, options: sizes.map(s => ({ id: `size:${s.width}`, label: s.label, checked: s.width === current })) });
  }
  // Wavy line at the pen's thickness and color, with - / + to step the size.
  const idx = Math.max(0, sizes.findIndex(z => z.width === current));
  entries.push({
    type: 'stroke',
    mm: Number(sizes[idx]?.label) || (p.type === PEN_MARKER ? 3.0 : 0.3),
    color: argbOf(p.color),
    minusId: idx > 0 ? `size:${sizes[idx - 1].width}` : '',
    plusId: idx < sizes.length - 1 ? `size:${sizes[idx + 1].width}` : '',
    taper: p.type === PEN_CALLIGRAPHY,
  });
  entries.push({ type: 'header', label: 'Color' });
  entries.push({ type: 'segments', options: COLORS.map(c => ({ id: `color:${c.color}`, label: c.label.replace('Dark ', 'Dk ').replace('Light ', 'Lt '), checked: c.color === p.color })) });
  // The pen panel keeps one size whatever is chosen in it (the native side never lets it shrink).
  entries.unshift({ type: 'fixed', key: 'pen' }, { type: 'width', dp: PEN_PANEL_DP });
  showMenu(entries);
  openMenu = 'pen';
}

// A message for the next time a panel opens (an action that failed). Shown once.
let lassoNote = '';
let eraserNote = '';

function showLassoMenu() {
  if (inDoc()) {
    lassoNote = '';
    showMenu([
      { type: 'width', dp: SMALL_PANEL_DP },
      { type: 'item', id: '', label: 'Select All', enabled: false },
      { type: 'item', id: '', label: 'Move off-page items onto the page', enabled: false },
      { type: 'note', label: 'The gray ones only work in notes.' },
    ]);
    openMenu = 'lasso';
    return;
  }
  showMenu([
    { type: 'width', dp: SMALL_PANEL_DP },
    { type: 'item', id: 'selectAll', label: 'Select All' },
    { type: 'item', id: 'fixOffPage', label: 'Move off-page items onto the page' },
    ...(lassoNote ? [{ type: 'note' as const, label: lassoNote }] : []),
  ]);
  lassoNote = '';
  openMenu = 'lasso';
}

/** The pen held on a custom button set to Insert: what there is to insert (alphabetical). Also a tap, if it's set to that. */
let menuAsked = 0;
function showInsertMenu(id: CustomId) {
  const mine = ++menuAsked;
  if (!hasInsert()) return drawInsertMenu(id, false);
  // Remove last insert is only there on the page that has it.
  void currentPage()
    .catch(() => null)
    .then(cur => {
      if (mine === menuAsked) drawInsertMenu(id, insertedOn(cur));
    });
}

function drawInsertMenu(id: CustomId, removable: boolean) {
  const tap = customOf(id)?.insert ?? 'file';
  const item = (kind: Exclude<InsertKind, 'all'>, label: string) => ({
    type: 'item' as const, id: `insert:${kind}`, label, path: INSERT_ICONS[kind], box: { id: `insertTap:${kind}`, checked: tap === kind },
  });
  showMenu([
    { type: 'width', dp: SMALL_PANEL_DP },
    { type: 'header', label: '', right: 'Default' },
    { type: 'item', id: '', label: 'Insert menu', title: true, box: { id: 'insertTap:all', checked: tap === 'all' } },
    item('file', 'File'),
    item('page', 'Page'),
    item('shape', 'Shape'),
    item('sticker', 'Sticker'),
    item('textBox', 'Text box'),
    ...(removable ? [{ type: 'item' as const, id: 'removeInsert', label: 'Remove last insert' }] : []),
  ]);
  openMenu = 'insert';
  insertOf = id;
}

let insertOf: CustomId = 'custom1'; // the button whose menu that is

/** A check box in the Insert menu: what a tap on that button inserts, or (all) that it opens the menu. */
function setInsertTap(kind: InsertKind) {
  const at = Number(insertOf.slice(6)) - 1;
  updateSettings({
    customButtons: getSettings().customButtons.map((c, i) => (i === at ? { ...c, insert: kind } : c)),
  });
  showInsertMenu(insertOf);
}

/** Insert > Shape: a picture of each. */
function showShapeMenu() {
  showMenu([
    { type: 'width', dp: SMALL_PANEL_DP },
    { type: 'header', label: 'Shape' },
    { type: 'grid', cols: 3, rowH: 56, options: SHAPES.map(s => ({ id: `shape:${s.id}`, label: s.label, path: outline(s) })) },
  ]);
  openMenu = 'shapes';
}

/** One of SHAPES, drawn with the toolbar's pen. The lasso is picked, so its box can be used to move and resize it. */
// A new shape is selected with the lasso, to be moved and resized. Once it's let go of, the tool from before is back:
// with the lasso still in use, NOTE would paste at the next small tap.
let shapeBack: { to: ToolId } | null = null;
let boxGone: (() => void) | null = null; // NOTE's log told that the selection box closed

async function backAfterShape(to: ToolId): Promise<void> {
  const mine = (shapeBack = { to });
  const picks = toolPicks;
  const over = () => shapeBack !== mine || toolPicks !== picks; // another shape, or a tool was chosen
  const selected = async () => {
    const got: any = await PluginCommAPI.getLassoRect().catch(() => null);
    return !!(got?.success && got.result);
  };
  try {
    for (let n = 0; ; n++) {
      await Promise.race([Toolbar.delay(n < 150 ? 400 : 2000), new Promise<void>(r => (boxGone = r))]);
      if (over()) return;
      if (await selected()) continue;
      await Toolbar.delay(100); // not just an answer that failed
      if (over()) return;
      if (await selected()) continue;
      if (over()) return;
      await selectTool(to);
      return;
    }
  } finally {
    if (shapeBack === mine) shapeBack = null;
  }
}

async function addShape(id: string): Promise<void> {
  closeMenu();
  const was = shapeBack?.to ?? activeTool;
  let why: string | null;
  try {
    const cur = await currentPage();
    if (cur) {
      await selectTool('lasso');
      ownLassoUntil = Date.now() + 1500;
      why = await insertShape(id, pen(), cur, screen);
      if (why && was) await selectTool(was);
      else if (was && was !== 'lasso') void backAfterShape(was);
    } else why = pageError;
  } catch (e) {
    why = String(e instanceof Error ? e.message : e);
  }
  actionDiag.custom = `shape: ${shapeDiag.last}`;
  pageChanged();
  if (why) showNote(`Inserting the shape didn't work: ${why}`);
}

const STICKER_WHY: Record<string, string> = {
  missing: "Supernote's Sticker plugin isn't running.",
  off: "Supernote's Sticker plugin is turned off.",
  blocked: "Supernote doesn't let this plugin open the Sticker page.",
};

/** Insert > Sticker: Supernote's own Sticker page (StickerPage.java). */
async function openSticker(): Promise<void> {
  closeMenu();
  let why: string | null, how = '';
  try {
    if (settingsOpen) {
      setSettingsOpen(false);
      await PluginManager.closePluginView();
      await Toolbar.delay(300);
    }
    ({ why, how } = JSON.parse(await Toolbar.openSticker()));
  } catch (e) {
    why = 'failed';
    how = String(e);
  }
  actionDiag.sticker = `${why ?? 'asked for'}: ${how}`;
  if (why) showNote(`${STICKER_WHY[why] ?? "The Sticker page didn't open."} Use Sticker on NOTE's side bar instead.`);
}

function showEraserMenu(restore = false, removable = false, checked = false) {
  const mode = getSettings().eraserMode;
  if (inDoc()) {
    eraserNote = '';
    showMenu([
      { type: 'width', dp: SMALL_PANEL_DP },
      { type: 'item', id: 'spot', label: 'Spot Eraser', checked: mode === 'spot' },
      { type: 'item', id: 'stroke', label: 'Stroke Eraser', checked: mode === 'stroke' },
      { type: 'item', id: 'region', label: 'Region Eraser', checked: mode === 'region' },
      { type: 'divider' },
      { type: 'item', id: '', label: 'Erase All (undoable)', enabled: false },
      { type: 'item', id: '', label: 'Clear page', enabled: false },
      { type: 'item', id: '', label: 'Multitool Clipboard', enabled: false },
      { type: 'note', label: 'The gray ones only work in notes.' },
    ]);
    openMenu = 'eraser';
    return;
  }
  const note = eraserNote;
  showMenu([
    { type: 'width', dp: SMALL_PANEL_DP },
    { type: 'item', id: 'spot', label: 'Spot Eraser', checked: mode === 'spot' },
    { type: 'item', id: 'stroke', label: 'Stroke Eraser', checked: mode === 'stroke' },
    { type: 'item', id: 'region', label: 'Region Eraser', checked: mode === 'region' },
    { type: 'divider' },
    { type: 'item', id: 'eraseAll', label: 'Erase All (undoable)' },
    { type: 'item', id: 'clearPage', label: 'Clear page' },
    ...(removable ? [{ type: 'item' as const, id: 'removeInsert', label: 'Remove last insert' }] : []),
    ...(restore ? [{ type: 'item' as const, id: 'restorePage', label: 'Restore page' }] : []),
    { type: 'item', id: 'secretUndo', label: 'Multitool Clipboard' },
    ...(note ? [{ type: 'note' as const, label: note }] : []),
  ]);
  eraserNote = '';
  openMenu = 'eraser';
  // Restore page and Remove last insert show once they're found to apply (checked after the panel opens).
  if (!checked) {
    void (async () => {
      const cur = await currentPage();
      if (!cur || openMenu !== 'eraser') return;
      const [hasBackup, li] = await Promise.all([backupFor(cur), removableInsert(cur)]);
      if (openMenu !== 'eraser' || (!hasBackup && !li)) return;
      eraserNote = note;
      showEraserMenu(!!hasBackup, !!li, true);
    })();
  }
}

// ------------------------------------------------------------------ Clear page backup (Restore page)
// Before Clear page, the page's elements are kept in memory (until the plugin restarts). Restore
// page puts them back. One backup per page: the last Clear page of it.

/** files: its pictures' copies (leftovers.ts). */
const memoryBackups = new Map<string, { els: any[]; files: string[] }>();
const pageKey = (cur: { path: string; page: number }) => `${cur.path}#${cur.page}`;

/** 'memory' or null: whether a backup exists for this page. */
async function backupFor(cur: { path: string; page: number }): Promise<'memory' | null> {
  return memoryBackups.has(pageKey(cur)) ? 'memory' : null;
}

/** Everything on the page, saved first; or why it couldn't be read. */
async function readPage(cur: { path: string; page: number }): Promise<any[] | string> {
  await PluginNoteAPI.saveCurrentNote();
  if (!(await ensureRead())) return 'no permission to read the page';
  const res: any = await PluginFileAPI.getElements(cur.page, cur.path);
  if (!res?.success || !Array.isArray(res.result)) return `reading the page failed (${sdkError(res)})`;
  return res.result;
}

function dropBackup(key: string): void {
  const b = memoryBackups.get(key);
  memoryBackups.delete(key);
  freeElements(b?.els);
  dropFiles(b?.files);
}

/** Shapes (circles, ellipses, lines, polygons) in a list of elements, in words, for Diagnostics. */
function geoSummary(elements: any[]): string {
  const r = (v: unknown) => (typeof v === 'number' ? Math.round(v * 10) / 10 : String(v));
  const out = elements
    .filter(e => e?.geometry)
    .slice(0, 4)
    .map(e => {
      const g = e.geometry;
      const c = g.ellipseCenterPoint;
      const pts = Array.isArray(g.points) ? g.points : [];
      return `${g.type} center ${c ? `${r(c.x)},${r(c.y)}` : '-'} radii ${r(g.ellipseMajorAxisRadius)}/${r(g.ellipseMinorAxisRadius)} angle ${r(g.ellipseAngle)} width ${g.penWidth} points ${pts.length}${pts[0] ? ` first ${r(pts[0].x)},${r(pts[0].y)}` : ''}`;
    });
  return out.length ? out.join('; ') : 'no shapes';
}

/** Restore page: put the kept elements back on the page. */
async function restorePage(): Promise<string | null> {
  const cur = await currentPage();
  if (!cur) return pageError;
  const which = await backupFor(cur);
  if (!which) return 'No backup of this page.';
  const elements: any[] = memoryBackups.get(pageKey(cur))?.els ?? [];
  const files = memoryBackups.get(pageKey(cur))?.files;
  if (elements.length === 0) return 'The backup of this page is empty.';
  if (!(await ensureWrite())) return NO_PERMISSION;
  actionDiag.restoreShapes = `kept: ${geoSummary(elements)}`;
  await saveAndSettle();
  // Every item gets this page (pictures come back with page -1); circles and ellipses are halved
  // (NOTE doubles them); pictures whose file is gone are left out.
  // Pieces left by Supernote's Spot Eraser have no points: strokes drawn from their outlines instead.
  const { list: whole, made } = await withPiecesDrawn(elements, cur);
  const prep = await prepareForInsert(whole, cur.page);
  // One insert per layer; if a layer's insert is refused, its elements go one at a time.
  const byLayer = new Map<number, any[]>();
  for (const e of prep.list) {
    const l = typeof e?.layerNum === 'number' ? e.layerNum : 0;
    if (!byLayer.has(l)) byLayer.set(l, []);
    byLayer.get(l)!.push(e);
  }
  let put = 0, failed = 0, lastErr = '';
  for (const [layer, list] of byLayer) {
    const res: any = await PluginCommAPI.insertPageElements(list, cur.page, layer);
    if (res?.success && res.result !== false) {
      put += list.length;
      continue;
    }
    lastErr = sdkError(res);
    for (const e of list) {
      const one: any = await PluginCommAPI.insertPageElements([e], cur.page, layer);
      if (one?.success && one.result !== false) put++;
      else {
        failed++;
        lastErr = sdkError(one);
      }
    }
  }
  log('restore page', which, put, failed, lastErr);
  actionDiag.restore = `${which}: put back ${put}, failed ${failed}${failed ? ` (${lastErr})` : ''}${prep.missingPictures ? `, ${prep.missingPictures} pictures missing their file` : ''}`;
  freeElements(made);
  if (put === 0) {
    undoPrepare(prep);
    return `nothing could be put back (${lastErr})`;
  }
  memoryBackups.delete(pageKey(cur));
  freeElements(elements);
  try {
    await saveAndSettle();
    actionDiag.restoreShapes += ` | ${await checkShapes(cur.path, cur.page, prep.shapes)}`;
    const after: any = await PluginFileAPI.getElements(cur.page, cur.path);
    if (after?.success && Array.isArray(after.result)) {
      actionDiag.restoreShapes += ` | now: ${geoSummary(after.result)}`;
      freeElements(after.result);
    }
  } catch (e) {
    actionDiag.restoreShapes += ` | check failed (${String(e)})`;
  }
  try {
    await PluginCommAPI.reloadFile();
    await waitForNote(undefined, 3000);
    await PluginCommAPI.jumpToPage(cur.page);
    await waitForNote(cur.page, 3000);
  } catch {
    // shown at the next redraw
  }
  dropFiles(files);
  const gone = failed + prep.missingPictures;
  return gone ? `Put back ${put}; ${gone} couldn't be${lastErr ? ` (${lastErr})` : ''}.` : null;
}

// ------------------------------------------------------------------ lasso helpers (Erase All, Select All)

/** NOTE's lasso log lines up to this time come from Erase All's own lasso work. */
let ownLassoUntil = 0;

/** After an erase, make sure the lasso box is gone (NOTE treats pen strokes in a box as moving it). */
async function clearLassoBox(): Promise<void> {
  try {
    await PluginCommAPI.setLassoBoxState(2);
  } catch (e) {
    log('clear lasso box failed', e);
  }
}

/** What goes on once the recommendation below is answered. */
let adviceDone: { kind: string; then: () => void | Promise<void> } | null = null;

/**
 * Before the toolbar does something NOTE's undo can't take back: recommend turning Settings > Clipboard back on, once
 * for each kind, and only while it's off. True: it's asking, and `then` runs after either answer. Only for what the
 * clipboard keeps: a removed insert or something shrunk to fit isn't in it.
 */
function advise(kind: string, what: string, then: () => void | Promise<void>): boolean {
  const s = getSettings();
  if (s.clipNote || !shown || (s.clipAdvised ?? []).includes(kind)) return false;
  adviceDone = { kind, then };
  showMenu([
    { type: 'header', label: 'Turn on the Multitool Clipboard?' },
    { type: 'note', label: `${what} The Multitool Clipboard keeps a copy on this tablet, so you can put it back. You can change it in Settings > Clipboard.` },
    { type: 'item', id: 'clipOn', label: 'Turn on (recommended)' },
    { type: 'item', id: 'clipSkip', label: 'Continue without it' },
  ]);
  openMenu = 'eraseConfirm';
  return true;
}

function showEraseConfirm(clear = false) {
  if (clear) {
    showMenu([
      { type: 'header', label: 'Clear everything on this page?' },
      { type: 'note', label: "Includes hidden and off-page items. NOTE's undo can't bring it back; Restore page in the eraser panel can (until the plugin restarts), and it's kept in the Multitool Clipboard." },
      { type: 'item', id: 'clearPageYes', label: 'Clear page' },
      { type: 'item', id: 'eraseAllNo', label: 'Cancel' },
    ]);
  } else {
    showMenu([
      { type: 'header', label: 'Erase everything on this page?' },
      { type: 'note', label: "NOTE's undo brings it back. The selection box shows for a moment." },
      { type: 'item', id: 'eraseAllYes', label: 'Erase page' },
      { type: 'item', id: 'eraseAllNo', label: 'Cancel' },
    ]);
  }
  openMenu = 'eraseConfirm';
}

// ------------------------------------------------------------------ actions

/**
 * A file permission (declared in PluginConfig.json "uses-permissions"): checks it, and asks the
 * user once if it isn't granted yet.
 */
async function hasPerm(perm: string): Promise<boolean> {
  const has = await PluginManager.hasPermission(perm);
  return has === 1 || has === 2;
}

/*
 * NOTE shows the permission prompt only while the plugin has a screen of its own open. So when a
 * permission is missing and Settings is closed, the plugin opens its screen just to ask (App.tsx
 * sees the request, asks for both permissions, then closes itself again).
 */
const PERMS = [
  { perm: FILE_READ, why: 'The toolbar reads the open page for Select All and Erase All.', key: 'permission' as const },
  { perm: FILE_WRITE, why: 'The toolbar deletes handwriting for Erase All.', key: 'writePermission' as const },
];
let permissionAsk: { resolve: () => void } | null = null;
const permissionAskListeners = new Set<() => void>();
/** App.tsx listens, in case its screen was already mounted when the ask comes. */
export function onPermissionAsk(cb: () => void): () => void {
  permissionAskListeners.add(cb);
  return () => permissionAskListeners.delete(cb);
}
let permissionAskTaken = false;
let firstRunChecked = false;

/** App.tsx, when it opens: true if it was opened only to ask for permissions. */
export function takePermissionAsk(): boolean {
  if (!permissionAsk || permissionAskTaken) return false;
  permissionAskTaken = true;
  return true;
}

/** Ask for every permission that is missing (the plugin's screen must be open). */
export async function askMissingPermissions(): Promise<void> {
  for (const p of PERMS) {
    try {
      if (await hasPerm(p.perm)) {
        actionDiag[p.key] = 'granted';
        continue;
      }
      const got = await PluginManager.requestPermission(p.perm, p.why);
      actionDiag[p.key] = `asked, answer ${got}`;
    } catch (e) {
      actionDiag[p.key] = `check failed: ${String(e)}`;
    }
  }
}

/** App.tsx finished asking. */
export function permissionAskDone() {
  const ask = permissionAsk;
  permissionAsk = null;
  permissionAskTaken = false;
  ask?.resolve();
}

/** Open the plugin's screen to ask for the missing permissions; resolves once it is done. */
async function askThroughScreen(): Promise<void> {
  if (settingsOpen) {
    await askMissingPermissions();
    return;
  }
  if (permissionAsk) return; // already asking
  const done = new Promise<void>(resolve => {
    permissionAsk = { resolve };
  });
  closeMenu();
  permissionAskListeners.forEach(l => l());
  try {
    await PluginManager.showPluginView();
  } catch (e) {
    log('could not open the permission screen', e);
    permissionAskDone();
  }
  // Give up after a minute, so a feature never waits forever.
  await Promise.race([done, Toolbar.delay(60000)]);
}

/** First time the toolbar shows in a note: ask for any missing permission straight away. */
async function checkPermissionsOnce(): Promise<void> {
  if (firstRunChecked) return;
  firstRunChecked = true;
  try {
    const missing = !(await hasPerm(FILE_READ)) || !(await hasPerm(FILE_WRITE));
    if (missing) await askThroughScreen();
  } catch (e) {
    log('permission check failed', e);
  }
}

async function ensurePermission(perm: string, why: string, key: 'permission' | 'writePermission'): Promise<boolean> {
  void why;
  try {
    if (await hasPerm(perm)) {
      actionDiag[key] = 'granted';
      return true;
    }
    await askThroughScreen();
    const ok = await hasPerm(perm);
    if (ok) actionDiag[key] = 'granted';
    return ok;
  } catch (e) {
    actionDiag[key] = `check failed: ${String(e)}`;
    log('permission check failed', perm, e);
    return false;
  }
}

function ensureRead(): Promise<boolean> {
  return ensurePermission(FILE_READ, 'The toolbar reads the open page for Select All and Erase All.', 'permission');
}

/** Needed to delete strokes by number (Erase All on pages with pictures or text boxes, or in Direct mode). */
function ensureWrite(): Promise<boolean> {
  return ensurePermission(FILE_WRITE, 'The toolbar deletes handwriting for Erase All.', 'writePermission');
}

/** "code N: message" from an SDK response that failed. */
function sdkError(res: any): string {
  if (!res) return 'no answer';
  const e = res.error;
  if (e) return `code ${e.code ?? '?'}: ${e.message ?? 'no message'}`;
  if (res.success && res.result === false) return 'it answered false';
  return JSON.stringify(res).slice(0, 120);
}

/** Last result of Select All, Erase All and others. */
const actionDiag = {
  custom: 'not used yet',
  selectAll: 'not used yet',
  eraseAll: 'not used yet',
  offPage: 'not checked yet',
  restore: 'not used yet',
  restoreShapes: 'not used yet',
  permission: 'not asked yet',
  writePermission: 'not asked yet',
  twoFingerHold: 'nothing put back yet',
  sticker: 'not used yet',
};

let pageError = '';
async function currentPage(): Promise<{ path: string; page: number } | null> {
  const [pathRes, pageRes]: any[] = await Promise.all([
    PluginCommAPI.getCurrentFilePath(),
    PluginCommAPI.getCurrentPageNum(),
  ]);
  if (!pathRes?.success || !pathRes.result) {
    pageError = `couldn't tell which note is open (${sdkError(pathRes)})`;
    return null;
  }
  if (!isNote(pathRes.result)) {
    pageError = NOTES_ONLY;
    return null;
  }
  if (!pageRes?.success || typeof pageRes.result !== 'number') {
    pageError = `couldn't tell which page is open (${sdkError(pageRes)})`;
    return null;
  }
  return { path: pathRes.result, page: pageRes.result };
}

const NO_PERMISSION =
  "the plugin isn't allowed to read notes. Allow it in Settings > Apps > Plugins > Multitool.";

// ------------------------------------------------------------------ off-page items
// The lasso fails when something runs past the page's edge. Text boxes and pictures are moved back
// onto the page; ones bigger than the page are shrunk, after asking. Anything else: a warning.

/** Returned instead of a reason when a question panel is showing (nothing more to show). */
const ASKED = '\u0000asked';
const OFFPAGE_HINT = 'Something on this page may run past its edge: tap it to shorten it, or use Clear page in the eraser panel.';

/** The question waiting for an answer: shrink these items, then run that action again. */
let shrinkAsk: { cur: { path: string; page: number }; scan: OffPageScan; list: OffPageItem[]; then: 'selectAll' | 'eraseAll' | null } | null = null;

/**
 * Fix what blocks the lasso. Returns null when items were moved (try the lasso again), ASKED when
 * the shrink question is showing, or a message for the user.
 */
async function lassoRescue(then: 'selectAll' | 'eraseAll' | null): Promise<string | null> {
  const cur = await currentPage();
  if (!cur) return pageError;
  if (!(await ensureRead())) return NO_PERMISSION;
  const scan = await scanOffPage(cur);
  if (scan.error) return `NOTE refused the lasso, and the page couldn't be checked (${scan.error}).`;
  actionDiag.offPage = scan.items.length ? scan.items.map(i => `${i.kind} past ${i.side}${i.tooBig ? ' (bigger than the page)' : ''}`).join('; ') : 'nothing off the page';
  if (scan.items.length === 0) {
    if (then) {
      const other = await otherLayersHint(cur.path, cur.page);
      return other ? `NOTE refused the lasso, and nothing runs off this layer.${other}` : `NOTE refused the lasso. ${OFFPAGE_HINT}`;
    }
    // Maybe writing (strokes) runs off: slide everything onto the page together.
    const r = await slideAllOnto(cur, scan.w, scan.h);
    actionDiag.offPage += `; ${r}`;
    return r === 'writing: slid onto the page' ? 'Moved the writing onto the page.' : `Nothing runs off this layer that can be moved.${await otherLayersHint(cur.path, cur.page)}`;
  }
  const moved = await moveOnto(cur, scan);
  actionDiag.offPage += ` | ${offPageDiag.route}`;
  if (moved.error) return `${describe(scan.items)}, and moving it failed: ${moved.error}`;
  const { ok, tooSmall } = shrinkable(scan);
  if (ok.length) {
    shrinkAsk = { cur, scan, list: ok, then };
    showMenu([
      { type: 'header', label: `${describe(ok)}, and it's bigger than the page.` },
      { type: 'note', label: `Shrink it to fit${ok.some(i => i.kind === 'text box') ? ' (smaller text)' : ''}? NOTE's undo can't reverse this.` },
      { type: 'item', id: 'shrinkYes', label: 'Shrink to fit' },
      { type: 'item', id: 'shrinkNo', label: 'Cancel' },
    ]);
    openMenu = 'shrink';
    return ASKED;
  }
  if (tooSmall.length) return `${describe(tooSmall)}; it's too long to shrink onto the page. Tap it to shorten it, or use Clear page.`;
  if (!then) {
    const r = await slideAllOnto(cur, scan.w, scan.h);
    actionDiag.offPage += `; ${r}`;
    return `Moved ${moved.moved} item${moved.moved === 1 ? '' : 's'} onto the page${r === 'writing: slid onto the page' ? ', and the writing' : ''}.`;
  }
  return null;
}

/** "Move off-page items onto the page" in the lasso panel. Returns a message, or ASKED. */
async function fixOffPage(): Promise<string> {
  const r = await lassoRescue(null);
  return r ?? 'Done.';
}

/** Select everything on the page with NOTE's lasso. Returns null when done, or why it failed. */
async function selectAll(): Promise<string | null> {
  const canRead = await ensureRead();
  const cur = await currentPage();
  if (!cur) return pageError;
  let width = screen.width;
  let height = screen.height;
  if (canRead) {
    const countRes: any = await PluginFileAPI.getElementCounts(cur.path, cur.page);
    if (countRes?.success && countRes.result === 0) return `Nothing on this layer to select.${await otherLayersHint(cur.path, cur.page)}`;
    const sizeRes: any = await PluginFileAPI.getPageSize(cur.path, cur.page);
    if (sizeRes?.success && sizeRes.result?.width > 0 && sizeRes.result?.height > 0) {
      width = sizeRes.result.width;
      height = sizeRes.result.height;
    } else {
      log('page size unknown, using the screen size', sizeRes);
    }
  }
  if (!(width > 0 && height > 0)) return "couldn't tell the page size.";
  await Toolbar.delay(150); // let the panel close first
  const rect = { left: 0, top: 0, right: Math.max(1, Math.floor(width)), bottom: Math.max(1, Math.floor(height)) };
  let res: any = await PluginCommAPI.lassoElements(rect);
  log('select all', rect, res);
  if (!res?.success || res.result === false) {
    if (!canRead) return `NOTE refused the lasso (${sdkError(res)}); also, ${NO_PERMISSION}`;
    const r = await lassoRescue('selectAll');
    if (r === ASKED) return ASKED;
    if (r) return r;
    res = await PluginCommAPI.lassoElements(rect);
    if (!res?.success || res.result === false) return `NOTE refused the lasso (${sdkError(res)}). ${OFFPAGE_HINT}`;
  }
  const show: any = await PluginCommAPI.setLassoBoxState(0);
  if (show && !show.success) log('select all: could not show the box', show);
  return null;
}

/** Erase All (undoable): NOTE's lasso selects the whole page and deletes it; NOTE's undo works. */
async function eraseAll(): Promise<string | null> {
  eraseAllRoute = '';
  return eraseAllByLasso();
}

/**
 * Clear page: every item on the page deleted by number, including hidden and off-page ones, with
 * no selection on screen. Kept in memory first, for Restore page. NOTE's undo can't bring it back.
 */
async function clearPage(anyway = false): Promise<string | null> {
  const cur = await currentPage();
  if (!cur) return pageError;
  if (!(await ensureRead())) return NO_PERMISSION;
  const els = await readPage(cur);
  if (typeof els === 'string') return `the backup failed (${els}), so nothing was cleared`;
  const nums = els.map(e => e?.numInPage).filter((n): n is number => typeof n === 'number' && n >= 0);
  if (nums.length === 0) {
    freeElements(els); // an earlier backup of this page stays
    return `Nothing on this layer to clear.${await otherLayersHint(cur.path, cur.page)}`;
  }
  await ensureWrite();
  // The pictures' files, while the pictures are still on the page.
  const pics = await keepPictures(els, cur).catch(() => ({ files: [] as string[], lost: els.filter(e => e?.type === 200) }));
  let cleared = false;
  try {
    const risk = atRisk(pics.lost.length, belonging(els));
    if (risk && !anyway) {
      showClearWarning(risk);
      return ASKED;
    }
    const clip = await aboutToGo(els.map(el => ({ el })), 'Clear page', cur);
    let del: any = null;
    try {
      del = await ours(() => PluginCommAPI.deletePageElements(nums, cur.page));
    } finally {
      cleared = !!del?.success && del.result !== false;
      if (cleared) clip.keepIt();
      else clip.forgetIt();
    }
    log('clear page', nums.length, del);
    if (!cleared) return `NOTE refused the delete (${sdkError(del)})`;
    return null;
  } finally {
    if (cleared) {
      dropBackup(pageKey(cur));
      memoryBackups.set(pageKey(cur), { els, files: pics.files });
    } else {
      freeElements(els);
      dropFiles(pics.files);
    }
  }
}

/** What Clear page can't keep, in words; '' when it's all kept. */
function atRisk(pictures: number, n: { headings: number; links: number; others: number }): string {
  const some = (k: number, one: string) => (k ? [`${k} ${one}${k === 1 ? '' : 's'}`] : []);
  const l = [...some(pictures, 'picture'), ...some(n.headings, 'heading'), ...some(n.links, 'link'), ...some(n.others, 'other item')];
  return l.length > 1 ? `${l.slice(0, -1).join(', ')} and ${l[l.length - 1]}` : l[0] ?? '';
}

function showClearWarning(risk: string): void {
  showMenu([
    { type: 'header', label: 'Not everything can be saved' },
    { type: 'note', label: `${risk} can't be saved first, so Restore page may not bring ${/^1 [a-z ]+$/.test(risk) ? 'it' : 'them'} back. Nothing has been cleared yet. After Erase All, NOTE's undo brings everything back.` },
    { type: 'item', id: 'eraseAll', label: 'Erase All (undoable)' },
    { type: 'item', id: 'clearPageAnyway', label: 'Clear page anyway' },
    { type: 'item', id: 'eraseAllNo', label: 'Cancel' },
  ]);
  openMenu = 'eraseConfirm';
}

/** How the last Erase All went about it, for Diagnostics. */
let eraseAllRoute = '';

/** Erase All: lasso the whole page and delete the handwriting in it. */
async function eraseAllByLasso(): Promise<string | null> {
  // For the Multitool Clipboard.
  const on = (await ensureRead()) ? await currentPage() : null;
  const afterwards = on ? await beforeEraseAll(on) : () => {};
  let erased = false;
  // The lasso calls need NOTE's lasso tool; the eraser comes back afterwards.
  ownLassoUntil = Date.now() + 3000;
  await Toolbar.setPen(LASSO.type, LASSO.width, LASSO.color);
  try {
    const rect = { left: 0, top: 0, right: Math.max(1, screen.width), bottom: Math.max(1, screen.height) };
    let sel: any = await PluginCommAPI.lassoElements(rect);
    if (!sel?.success || sel.result === false) {
      const r = await lassoRescue('eraseAll');
      if (r === ASKED) return ASKED;
      if (r) return r;
      sel = await PluginCommAPI.lassoElements(rect);
      if (!sel?.success || sel.result === false) return `NOTE refused the lasso (${sdkError(sel)}). ${OFFPAGE_HINT}`;
    }
    // Hide the selection box and the selected strokes ("for custom toolbars"), so nothing flashes.
    const hide: any = await PluginCommAPI.setLassoBoxState(3);
    const hidden = !!hide?.success && hide.result !== false;
    const res: any = await PluginCommAPI.getLassoElementTypeCounts();
    const counts = res?.success ? res.result : null;
    const total = counts ? Object.values(counts).reduce<number>((a, v) => a + (typeof v === 'number' ? v : 0), 0) : 0;
    if (!counts || total === 0) {
      await PluginCommAPI.setLassoBoxState(2);
      const cur = await currentPage();
      return `Nothing on this layer to erase.${cur ? await otherLayersHint(cur.path, cur.page) : ''}`;
    }
    // Everything selected, deleted the way NOTE's lasso deletes: NOTE's undo brings it back.
    const del: any = await ownDelete(() => PluginCommAPI.deleteLassoElements());
    if (!del?.success || del.result === false) throw new Error(`delete refused: ${sdkError(del)}`);
    erased = true;
    eraseAllRoute = `with the lasso (undoable; box ${hidden ? 'hidden' : `not hidden: ${sdkError(hide)}`})`;
    return null;
  } catch (e) {
    return String(e instanceof Error ? e.message : e);
  } finally {
    await selectTool('eraser');
    afterwards(erased);
  }
}

/** The plugin changed the page: for MagWrite's box, and for Settings > Clipboard. */
function pageChanged(): void {
  magPageChanged();
  ownChange();
}

/** Settings > Clipboard's button: the same screen the toolbar opens. */
export function openClipboard(): void {
  openClipOverSettings({ opened: setSettingsOpen, putBack: c => void putClipBack(c) });
}

export const canReadNotes = () => hasPerm(FILE_READ);

/** The Multitool Clipboard's Put back (its screen has closed). */
async function putClipBack(c: Clip): Promise<void> {
  let why: string | null;
  try {
    const cur = (await ensureWrite()) ? await currentPage() : null;
    why = cur ? await putBack(c, cur) : `Put back didn't work: ${pageError || NO_PERMISSION}`;
  } catch (e) {
    why = `Put back didn't work: ${String(e)}`;
  }
  pageChanged();
  if (why && inDoc()) showNote(why);
  else if (why) {
    eraserNote = why;
    showEraserMenu();
  }
}

async function onButton(button: ButtonId): Promise<void> {
  // An empty text box stays until the next one is made (a toolbar tap no longer deletes it).
  if (button === 'rotateTab') {
    closeMenu();
    await runAction('rotate');
    return;
  }
  if (button === 'settingsHold') {
    // A 3 s finger hold on the toolbar: open Settings (never closes it).
    closeMenu();
    if (!settingsOpen) {
      dropInsert();
      dropClipScreen();
      setSettingsOpen(true);
      await PluginManager.showPluginView();
    }
    return;
  }
  if (button === 'custom1List' || button === 'custom2List' || button === 'custom3List') {
    const id = button.slice(0, 7) as CustomId;
    const open = openMenu === 'insert' && insertOf === id; // a second tap closes it
    closeMenu();
    if (!open) showInsertMenu(id);
    return;
  }
  if (button === 'custom1' || button === 'custom2' || button === 'custom3') {
    const did = customOf(button)?.action;
    if (did === 'quickTap') return;
    const listed = (openMenu === 'insert' || openMenu === 'shapes') && did === 'insert'; // a tap on Insert only closes its menu
    closeMenu();
    if (listed) return;
    await onCustom(button);
    return;
  }
  if (button === 'settings') {
    closeMenu();
    // The gear opens Settings, and closes it again when it's already open (like Done).
    if (settingsOpen) {
      setSettingsOpen(false);
      await PluginManager.closePluginView();
      await Toolbar.delay(300);
      dropClipScreen(); // out of sight now
    } else {
      dropInsert();
      dropClipScreen();
      setSettingsOpen(true);
      await PluginManager.showPluginView();
    }
    return;
  }
  // A tap on the button whose panel is open just closes it.
  if (openMenu && (openMenu === button || (openMenu === 'eraseConfirm' && button === 'eraser'))) {
    closeMenu();
    return;
  }
  closeMenu();
  // First tap engages the tool; only a tap on the tool this toolbar already selected opens options.
  if (activeTool !== button) {
    if (textToolOn()) return;
    if (button === 'pen') await readHostPen(); // pick up pen changes made in NOTE's own panel
    await selectTool(button);
    return;
  }
  // Second tap on the active tool: its options.
  await showToolMenu(button);
}

async function showToolMenu(button: 'pen' | 'lasso' | 'eraser') {
  if (button === 'pen') {
    await readHostPen(); // show NOTE's current pen
    showPenMenu();
  } else if (button === 'lasso') showLassoMenu();
  else showEraserMenu();
}

let toolTap: Promise<void> = Promise.resolve();

/**
 * The pen is held on a tool's button: its options, also when the tool wasn't in use. The touch itself was a tap,
 * which has selected the tool, or opened its options (they stay) or closed them (they open again).
 */
async function onHold(button: HoldButton): Promise<void> {
  await toolTap;
  if (button === 'custom1' || button === 'custom2' || button === 'custom3') {
    // Already open: it stays as it is (the pen may be on it).
    if (customOf(button)?.action === 'insert' && !inDoc() && !(openMenu === 'insert' && insertOf === button)) showInsertMenu(button);
    return;
  }
  if (openMenu !== button) await showToolMenu(button);
}

/** Panel items that change what's on the page. */
const CHANGES_PAGE = new Set(['eraseAllYes', 'clearPageYes', 'clearPageAnyway', 'restorePage', 'removeInsert', 'shrinkYes']);

/** The choice that waited for the recommendation. */
async function again(id: string): Promise<void> {
  try {
    await onMenuOption(id);
  } finally {
    if (CHANGES_PAGE.has(id)) pageChanged();
  }
}

async function onMenuOption(id: string, slid = false): Promise<void> {
  // The pen panel stays open after a tap on a choice, like NOTE's. Picked by lifting the pen there (held on the Pen
  // button first), that was all: it goes at once, also with Keep open on.
  if (id === 'menuClose') {
    closeMenu();
    return;
  }
  if (id.startsWith('insert:')) return insertKind(id.slice(7) as Exclude<InsertKind, 'all'>);
  if (id.startsWith('insertTap:')) return setInsertTap(id.slice(10) as InsertKind);
  if (id.startsWith('shape:')) return addShape(id.slice(6));
  if (id === 'keepOpen') {
    updateSettings({ penKeepOpen: !getSettings().penKeepOpen });
    showPenMenu();
    return;
  }
  if (id.startsWith('type:') || id.startsWith('size:') || id.startsWith('color:')) {
    if (slid) closeMenu();
    const p = { ...pen() };
    const v = Number(id.split(':')[1]);
    if (id.startsWith('type:')) {
      p.type = v;
      p.width = snapWidth(v, p.width);
    } else if (id.startsWith('size:')) p.width = v;
    else p.color = v;
    updateSettings({ lastPen: p });
    Toolbar.setPenDisplay(sizeLabel(p.type, p.width), p.type, p.color);
    await selectTool('pen');
    if (!slid) showPenMenu();
    return;
  }
  if (id.startsWith('fav:')) {
    // Use a favorite: switch to its pen. The favorite itself never changes here.
    const f = (getSettings().favorites ?? [])[Number(id.slice(4))];
    if (f) {
      const cur = pen();
      if (slid) closeMenu();
      // Tapping the favorite that's already in use closes the panel with that pen (not with Keep open on).
      if ((slid || !getSettings().penKeepOpen) && f.type === cur.type && f.color === cur.color && snapWidth(f.type, f.width) === snapWidth(cur.type, cur.width)) {
        closeMenu();
        return;
      }
      const p = { type: f.type, width: snapWidth(f.type, f.width), color: f.color };
      updateSettings({ lastPen: p });
      Toolbar.setPenDisplay(sizeLabel(p.type, p.width), p.type, p.color);
      await selectTool('pen');
      if (slid) return; // closed already
    }
    showPenMenu();
    return;
  }
  if (id.startsWith('favAdd:') || id.startsWith('favDel:')) {
    // + saves the pen in use into that empty slot; x empties the slot again.
    const i = Number(id.split(':')[1]);
    const favs = [...(getSettings().favorites ?? [])];
    const p = pen();
    favs[i] = id.startsWith('favAdd:') ? { ...p, width: snapWidth(p.type, p.width) } : null;
    updateSettings({ favorites: favs });
    showPenMenu();
    return;
  }
  switch (id) {
    case 'selectAll': {
      closeMenu();
      let why: string | null;
      try {
        why = await selectAll();
      } catch (e) {
        why = `it failed: ${String(e)}`;
      }
      if (why === ASKED) return;
      actionDiag.selectAll = why ?? 'selected the page';
      if (why) {
        lassoNote = why.startsWith('Nothing') ? why : `Select All didn't work: ${why}`;
        showLassoMenu();
      }
      return;
    }
    case 'spot':
    case 'stroke':
    case 'region':
      updateSettings({ eraserMode: id });
      nameEraser();
      closeMenu();
      await selectTool('eraser');
      return;
    case 'eraseAll':
      showEraseConfirm(false);
      return;
    case 'clipOn':
    case 'clipSkip': {
      const a = adviceDone;
      adviceDone = null;
      if (!a) {
        closeMenu();
        return;
      }
      updateSettings({ clipAdvised: [...(getSettings().clipAdvised ?? []), a.kind], ...(id === 'clipOn' ? { clipNote: true } : {}) });
      await a.then();
      return;
    }
    case 'clearPage': {
      const ask = () => {
        showEraseConfirm(true);
        openMenu = 'eraseConfirm';
      };
      if (!advise('clear', "NOTE's undo can't bring back what Clear page removes.", ask)) showEraseConfirm(true);
      return;
    }
    case 'clearPageYes':
    case 'clearPageAnyway': {
      closeMenu();
      let why: string | null;
      try {
        why = await clearPage(id === 'clearPageAnyway');
      } catch (e) {
        why = `it failed: ${String(e)}`;
      }
      actionDiag.eraseAll = `Clear page: ${why === ASKED ? 'asked first, not everything can be saved' : why ?? 'cleared the page (kept in memory)'}`;
      if (why === ASKED) return;
      if (why) {
        eraserNote = why.startsWith('Nothing') ? why : `Clear page didn't work: ${why}`;
        showEraserMenu();
      }
      return;
    }
    case 'fixOffPage': {
      closeMenu();
      let msg: string;
      try {
        msg = await fixOffPage();
      } catch (e) {
        msg = `It didn't work: ${String(e)}`;
      }
      if (msg === ASKED) return;
      lassoNote = msg;
      showLassoMenu();
      return;
    }
    case 'shrinkNo':
      shrinkAsk = null;
      closeMenu();
      return;
    case 'shrinkYes': {
      closeMenu();
      const ask = shrinkAsk;
      shrinkAsk = null;
      if (!ask) return;
      const why = await shrinkOnto(ask.cur, ask.scan, ask.list).catch(e => String(e));
      actionDiag.offPage += why ? ` | shrink failed: ${why}` : ' | shrunk to fit';
      if (why) {
        lassoNote = `Shrinking didn't work: ${why}`;
        showLassoMenu();
        return;
      }
      if (ask.then) await onMenuOption(ask.then === 'selectAll' ? 'selectAll' : 'eraseAllYes');
      else {
        lassoNote = 'Shrunk to fit the page.';
        showLassoMenu();
      }
      return;
    }
    case 'secretUndo':
      closeMenu();
      dropInsert();
      await openClipScreen({ opened: setSettingsOpen, putBack: c => void putClipBack(c) });
      return;
    case 'removeInsert': {
      const fromInsert = openMenu === 'insert';
      closeMenu();
      let why: string | null;
      try {
        why = await removeLastInsert(await currentPage());
      } catch (e) {
        why = `it failed: ${String(e)}`;
      }
      actionDiag.custom = `remove last insert: ${why ?? 'removed'}`;
      if (why && fromInsert) showNote(`Remove last insert didn't work: ${why}`);
      else if (why) {
        eraserNote = `Remove last insert didn't work: ${why}`;
        showEraserMenu();
      }
      return;
    }
    case 'restorePage': {
      closeMenu();
      let why: string | null;
      try {
        why = await restorePage();
      } catch (e) {
        why = `it failed: ${String(e)}`;
      }
      if (why) {
        eraserNote = why.startsWith('Put back') || why.startsWith('No backup') ? why : `Restore page didn't work: ${why}`;
        showEraserMenu();
      }
      return;
    }
    case 'eraseAllYes': {
      closeMenu();
      let why: string | null;
      try {
        why = await eraseAll();
      } catch (e) {
        why = `it failed: ${String(e)}`;
      }
      if (why === ASKED) return;
      actionDiag.eraseAll = (why ?? 'erased the page') + (eraseAllRoute ? `, ${eraseAllRoute}` : '');
      if (!why) await clearLassoBox();
      if (why) {
        eraserNote = why.startsWith('Nothing') ? why : `Erase All didn't work: ${why}`;
        showEraserMenu();
      }
      return;
    }
    default:
      closeMenu();
  }
}

// ------------------------------------------------------------------ show / hide

export function setShown(on: boolean) {
  shown = on;
  if (!on) closeMenu();
  applyVisibility();
}

export function toggleShown() {
  setShown(!shown);
}

export function isShown() {
  return shown;
}

// ------------------------------------------------------------------ three/four-finger double tap

let motionSub: { remove: () => void } | null = null;
let gestureFingers = 0; // most fingers on the screen at once in the current touch
let lastTap = { fingers: 0, at: 0 };

let tapFingers = new Set<number>(); // finger counts whose double tap toggles the toolbar


// ------------------------------------------------------------------ Capture (Settings > Shortcuts)

/**
 * Capture: switch NOTE's tool. tool: pen, lasso, eraser (the toolbar's), spot, region, stroke, fav1-fav5, or a toolbar
 * tool from before (null: the Pen). Returns the tool in use before, for "previous".
 */
export async function captureSelect(tool: string | null): Promise<ToolId | null> {
  const before = activeTool;
  const t = tool ?? 'pen';
  if (t === 'pen' || t === 'lasso' || t === 'eraser' || t === 'custom1' || t === 'custom2' || t === 'custom3') {
    await selectTool(t);
  } else if (t === 'spot' || t === 'region' || t === 'stroke') {
    const e = eraserFor(t);
    toolPicked();
    if (await Toolbar.setPen(e.type, e.width, e.color)) {
      tellPageTool(e);
      setActive('eraser');
      toolbarToolInUse = true;
    }
  } else if (t.startsWith('fav')) {
    const f = (getSettings().favorites ?? [])[Number(t.slice(3)) - 1];
    if (!f) return before; // an empty favorite slot does nothing
    const p = { type: f.type, width: snapWidth(f.type, f.width), color: f.color };
    updateSettings({ lastPen: p });
    Toolbar.setPenDisplay(sizeLabel(p.type, p.width), p.type, p.color);
    await selectTool('pen');
  }
  return before;
}

/** Erase the ink spots of a pen tip double or triple tap (src/tapspots.ts). Returns what happened, in words. */
export async function eraseSpots(taps: string, penWidth: number): Promise<string> {
  if (inDoc()) return "tap spots left: erasing them doesn't work in PDFs";
  ownLassoUntil = Date.now() + 1500; // the lasso isn't the user's
  try {
    const direct = getSettings().tapDirect === true;
    if (direct && !((await hasPerm(FILE_READ)) && (await hasPerm(FILE_WRITE)))) return `tap spots left: ${NO_PERMISSION}`;
    return await eraseTapSpots(taps, penWidth, screen, direct);
  } finally {
    ownLassoUntil = Date.now() + 200;
  }
}

/** The tool in use now, exactly: which eraser, and the pen's type, width and color. */
export type ToolNow = { tool: ToolId | null; eraser: 'spot' | 'stroke' | 'region' | null; pen: PenState };
export function toolNow(): ToolNow {
  return { tool: activeTool, eraser: eraserNow, pen: pen() };
}

/** Changes whenever a tool is chosen, on the toolbar, by a shortcut or in NOTE. */
export function toolPick(): number {
  return toolPicks;
}

/** Capture's Quick use: back to exactly the tool from before. */
export async function captureBack(t: ToolNow): Promise<void> {
  const last = pen();
  if (last.type !== t.pen.type || last.width !== t.pen.width || last.color !== t.pen.color) {
    // A favorite pen was used: the pen from before is the toolbar's again.
    updateSettings({ lastPen: t.pen });
    Toolbar.setPenDisplay(sizeLabel(t.pen.type, t.pen.width), t.pen.type, t.pen.color);
  }
  if (t.tool !== 'eraser' || !t.eraser) {
    await selectTool(t.tool ?? 'pen');
    return;
  }
  const e = eraserFor(t.eraser);
  toolPicked();
  if (await Toolbar.setPen(e.type, e.width, e.color)) {
    tellPageTool(e);
    setActive('eraser');
    toolbarToolInUse = true;
  }
}

function setFingerTaps(s: Settings) {
  tapFingers = new Set<number>();
  if (s.threeFingerToggle) tapFingers.add(3);
  if (s.fourFingerToggle) tapFingers.add(4);
}

/**
 * A finger touch has ended; it used `fingers` fingers at most. Only an exact count that is turned
 * on counts, so a four-finger tap never sets off the three-finger option, and two taps in a row
 * must use the same number of fingers.
 */
function fingerTapEnded(fingers: number) {
  if (!tapFingers.has(fingers)) {
    lastTap = { fingers: 0, at: 0 };
    return;
  }
  const now = Date.now();
  if (lastTap.fingers === fingers && now - lastTap.at < 600) {
    lastTap = { fingers: 0, at: 0 };
    toggleShown();
  } else {
    lastTap = { fingers, at: now };
  }
}

/** One touch listener: the three/four-finger double taps and the last-touch time. */
let touchOnSettings = false; // the touch began while Settings was open

function listenToTouches() {
  if (!motionSub) {
    motionSub = PluginManager.registerMotionListener(1, {
      onMsg(ev: any) {
        const action = (ev?.action ?? -1) & 0xff;
        if (action === 0) lastTouchAt = Date.now();
        if (action === 0 && !settingsOpen) touches = [...touches.filter(t => lastTouchAt - t.t < BAR_MS), { t: lastTouchAt, x: ev?.x ?? -1, y: ev?.y ?? -1 }];
        if (action === 0) touchOnSettings = settingsOpen;
        if (!touchOnSettings) magPageTouch(action, ev?.toolType === 1, ev?.downTime ?? 0);
        if (tapFingers.size === 0 || ev?.toolType !== 1) return;
        if (action === 0) gestureFingers = 0; // first finger down: new touch
        gestureFingers = Math.max(gestureFingers, ev?.pointerCount ?? 0);
        if (action === 1) {
          // Last finger up: the touch is over, so its finger count is final.
          const fingers = gestureFingers;
          gestureFingers = 0;
          fingerTapEnded(fingers);
        }
      },
    });
  }
}

// ------------------------------------------------------------------ start

export async function startToolbar(): Promise<void> {
  try {
    PluginCommAPI.clearElementCache(); // items left from an earlier run (see elements.ts)
  } catch {
    // nothing kept
  }
  const info = await Toolbar.deviceInfo();
  setDevice(info.model, info.board);
  // Pages are portrait: use the short side as the width.
  screen.width = Math.min(info.width, info.height);
  screen.height = Math.max(info.width, info.height);
  log('device', info);
  let s = await loadSettings();
  // Default Eraser: start on the chosen eraser, or keep the last one used.
  if (s.defaultEraser && s.defaultEraser !== 'last' && s.defaultEraser !== s.eraserMode) {
    s = updateSettings({ eraserMode: s.defaultEraser });
  }
  pushConfig(s);
  nameEraser();
  subscribeSettings(next => {
    pushConfig(next);
    applyVisibility(); // "Hide toolbar while Settings is open" takes effect at once
    setFingerTaps(next);
  });
  setFingerTaps(s);
  listenToTouches();

  onTap(b => {
    toolTap = onButton(b).catch(e => log('tap failed', e));
  });
  onPenHold(b => {
    onHold(b).catch(e => log('pen hold failed', e));
  });
  onOption((id, slid) => {
    onMenuOption(id, slid)
      .catch(e => {
        log('option failed', e);
      })
      .then(() => {
        if (CHANGES_PAGE.has(id)) pageChanged();
      });
  });
  onMenuClosed(() => {
    openMenu = null;
  });
  onMoved((x, y, shape) => updateSettings({ x, y, shape }));
  onFreeMoved(e => {
    const s = getSettings();
    const l = freeLayoutOf(s, s.freeLayout, e.w > e.h);
    updateSettings({ freeLayout: dropFree(l, e.button, [e.x, e.y], [...activeIds(s)], magnetsOf(s), e.group.split(',')) });
  });
  onFreePlaced(e => {
    const s = getSettings(), group = e.group.split(',');
    const l = freeLayoutOf(s, s.freeLayout, e.w > e.h), places = group.map((_, i) => [e.places[2 * i], e.places[2 * i + 1]] as XY);
    updateSettings({ freeLayout: dropFree(l, group[0], places[0], [...activeIds(s)], magnetsOf(s), group, { places, turn: e.turn }) });
  });
  onFreeTurn(e => {
    const s = getSettings();
    closeMenu();
    const l = turnFree(freeLayoutOf(s, s.freeLayout, e.w > e.h), e.group.split(','), [...activeIds(s)], !!s.autoRotate);
    if (l) updateSettings({ freeLayout: l });
    else showNote("There's no room to turn these buttons here.");
  });
  onHostTool(onNoteTool);
  onNoteChange(e => {
    if (e.kind === 'select' && e.type === 0) boxGone?.();
  });
  Toolbar.watchHostTool();
  let docs = false;
  const applyDocs = (now: Settings) => {
    if (!!now.docsOn === docs) return;
    docs = !!now.docsOn;
    Toolbar.setDocs(docs);
  };
  applyDocs(s);
  subscribeSettings(applyDocs);

  // Keep the pen size label current while the toolbar is on screen.
  let pollTimer: ReturnType<typeof setInterval> | null = null;
  let pageTimer: ReturnType<typeof setInterval> | null = null;
  onVisible(e => {
    movedTo(!!e.doc);
    if (e.visible && !pageTimer) pageTimer = setInterval(() => void checkPage(), 1000);
    else if (!e.visible && pageTimer) {
      clearInterval(pageTimer);
      pageTimer = null;
    }
    if (e.visible) checkPermissionsOnce().catch(err => log('permission check failed', err));
    if (e.visible && !pollTimer) {
      readHostPen();
      pollTimer = setInterval(() => {
        readHostPen();
      }, 3000);
    } else if (!e.visible) {
      if (pollTimer) clearInterval(pollTimer);
      pollTimer = null;
      // Without the log we can't follow NOTE meanwhile: start unselected, first tap engages.
      if (!logWorks) {
        setActive(null);
      }
      openMenu = null;
    }
  });

  setShown(s.showAtStartup);
}
