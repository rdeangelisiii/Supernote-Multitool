// Typed wrapper around the native FloatingToolbar module (android/.../ToolbarModule.java).
import { DeviceEventEmitter, NativeEventEmitter, NativeModules, requireNativeComponent, ViewStyle } from 'react-native';

interface NativeToolbar {
  configure(cfg: {
    size: number;
    showSettings: boolean;
    tools: string; // which of pen, lasso and eraser are on the toolbar, with commas between them
    moveMode: number; // 0 drag, 1 long press, 2 locked
    holdSettings: boolean; // a 3 s finger hold opens Settings
    tabSettings: boolean; // a double tap on the pull tab opens or closes Settings
    fixedShape: number; // a shape chosen in Settings (family * 4 + turn), or -1 for Automatic
    autoAlt: boolean; // Automatic uses the alternate shapes
    autoRotate: boolean; // a fixed shape or the User design turns to fit the edge or corner it's near
    autoTurn: number; // Automatic: the middle shape's quarter turns
    magnet: boolean; // a release near an edge or corner clicks against it
    topLine: number; // the toolbar stays below this (pixels), or 0
    dragTab: boolean; // pull tab under the toolbar while it's at the top
    pullTab: boolean; // pull tab always showing
    tabRotate: boolean; // a double tap on the pull tab with the pen turns the toolbar
    rotateTab: boolean; // a small handle that turns the toolbar
    rotateTabHover: boolean; // ... only when the pen hovers
    tabHover: boolean; // ... but only when the pen hovers
    shape: number; // the saved Automatic shape (family * 4 + turn), with x/y
    customs: string; // JSON list of the custom buttons turned on (see ToolbarView.setCustoms)
    userDesign: string; // JSON: the user's own shapes (see ToolbarView.setUserDesign)
    free: string; // JSON: the Freeform layout (see FreeToolbar.configure), or '' when it's not in use
    penLabel: string;
    penType: number;
    penColor: number;
    x: number;
    y: number;
  }): void;
  setPenDisplay(label: string, type: number, color: number): void;
  setActiveTool(tool: string): void;
  setEraserKind(kind: 'spot' | 'stroke' | 'region'): void; // named on the Eraser button
  watchHostTool(): void;
  /** Resolves after ms (JS timers don't run while the plugin is in the background). */
  delay(ms: number): Promise<void>;
  setEnabled(on: boolean): void;
  openPluginPage(pluginId: string): Promise<string>;
  isEnabled(): Promise<boolean>;
  canDrawOverlays(): Promise<boolean>;
  /** Rotate custom button on Automatic: 'middle' (JS turns it) or 'moved' (to the opposite edge/corner). */
  autoRotate(): Promise<string>;
  /** With Auto rotate on: a quarter turn, until the next drag. */
  turnToolbar(): void;
  setPen(type: number, width: number, color: number): Promise<boolean>; // NOTE's tool, or the Document app's while that's in front
  setDocs(on: boolean): void; // Settings > Show in PDFs: see HostApps.java
  showMenu(json: string): void;
  hideMenu(): void;
  getPrefs(): Promise<string | null>;
  setPrefs(json: string): void;
  /** Capture: start/stop the screen-wide input monitor; waitForDouble delays single clicks. */
  captureConfig(on: boolean, enabled: string): void;
  /** Quick use: report the next stroke on the page once it's finished (gesture "used"). */
  captureQuick(on: boolean): void;
  /** Pen tip taps count together within this time (ms, touch to touch) and distance (screen pixels, between any two). */
  captureTaps(gapMs: number, nearPx: number, eraserMs: number): void;
  /** Pen strokes made since the count was `before`; -1: not known, -2: the pen has touched again since the taps. */
  captureMarks(before: number): Promise<number>;
  /** Symbols drawn with three fingers: whether any are in use, and the wait for another line (ms): on the note, and for a new one. */
  fingerSymbols(on: boolean, pauseMs: number, drawMs: number): void;
  captureStats(): Promise<string>;
  /** Quick Tap: watch: a use of the page's tool has to be told (Quick use); times in ms; the most taps that do something. */
  quickTapConfig(watch: boolean, tapMs: number, pauseMs: number, topTaps: number): void;
  /** Clears what Quick Tap read, or shows "?" first if it isn't known. where: try is the circle in Settings. */
  quickTapDone(id: number, known: boolean, where: 'toolbar' | 'try'): void;
  deviceInfo(): Promise<{ model: string; board: string; density: number; width: number; height: number }>;
  /** Back: a full-screen picture of the page being opened, until previewHide (or 5 s). */
  previewShow(path: string): Promise<true | string>;
  previewHide(): void;
  /** Settings open: no ink anywhere on the note under it. */
  setSettingsInkBlock(on: boolean): void;
  /** Make folder dir if needed; the full path of name in it ('' if it can't be made). */
  picturePath(dir: string, name: string): Promise<string>;
  /** Copy a file (true when done). */
  copyFile(src: string, dst: string): Promise<boolean>;
  fileExists(path: string): Promise<boolean>;
  /** Insert: an image shrunk to fit and saved as PNG at dst (dst, or "error: …"). */
  prepareImage(src: string, dst: string, maxW: number, maxH: number): Promise<string>;
  prepareTiming(): Promise<string>;
  setPrepareJpeg(ok: boolean): void;
  injectDoubleTap(x: number, y: number): Promise<string>;
  pdfPageCount(path: string): Promise<number>;
  renderPdfPage(path: string, page: number, dst: string, maxW: number, maxH: number): Promise<string>;
  /** The words of a .txt or .docx file, at most max characters. */
  readDocText(path: string, max: number): Promise<string>;
  /** Insert's box for a text file: the question (yes and no: its buttons' names) or the progress (yes: ''; no: '' when it can't be stopped). Events: boxYes, boxCancel. */
  insertBoxShow(title: string, body: string, yes: string, no: string): void;
  insertBoxClose(): void;
  /** Text split into parts that each fit a box of widthPx x heightPx (NOTE's font and size). */
  splitText(text: string, fontPath: string, sizePx: number, widthPx: number, heightPx: number, maxParts: number): Promise<string[]>;
  /** Test: files under these folders (name, size, time), one per line. */
  /** The clipboard's text ("" when empty). */
  /** Insert's page chooser (events: onPickerEvent). */
  /** inkToo: offer Insert as handwriting beside Insert as picture. */
  pickerOpen(title: string, count: number, start: number, inkToo: boolean): void;
  pickerSetPicture(page: number, path: string): void;
  pickerClose(): void;
  // MagWrite (src/magwrite.ts): the frame on the page and the box that magnifies it.
  /** x, y: where the frame's center goes (-1: its usual place). realPen: see magRealPen in the settings. */
  magOpen(height: number, zoom: number, x: number, y: number, realPen: boolean, vertical: boolean): Promise<true | string>;
  magClose(): void;
  magIsOpen(): Promise<boolean>;
  /** Whether the touch that began at this time (its downTime) was on one of our own windows. */
  ownTouch(downTime: number): Promise<boolean>;
  magSetPen(mm: number, color: number, marker: boolean): void;
  /** Which finger gestures it answers to (events: magGesture). */
  magGestureConfig(on: boolean, two: boolean, three: boolean): void;
  /** Its height (0 small, 1 medium, 2 large), zoom or shape was changed while it's open. */
  magConfigure(height: number, zoom: number, vertical: boolean): void;
  /** Which eraser (0 spot, 1 stroke, 2 region) the stylus button and the eraser end are in the box. */
  magSetErasers(button: number, end: number): void;
  /** Settings > Clipboard: follow what changes on NOTE's page in its log. Events: onNoteChange. */
  noteChanges(on: boolean): void;
  /** Settings > Eraser: look for NOTE's command in its app (once): "yes" or "no", then what was found. */
  eraserFind(): Promise<string>;
  /** Settings > Eraser: tell the pen service what the eraser end is (0 spot, 1 stroke), as NOTE does. */
  eraserSend(type: number): Promise<boolean>;
  /** What was read in NOTE's app, when that wasn't enough to know the command. */
  /** The Multitool Clipboard's files (ClipStore.java). A new item's number. */
  clipNext(): Promise<string>;
  /** Copy a picture's file into item id, as its no-th. Its name there, or "". */
  clipFile(id: string, no: number, from: string): Promise<string>;
  /** Finish an item: what the list shows, what was erased, and what its small picture shows (all JSON). */
  clipSave(id: string, info: string, data: string, picture: string): Promise<null>;
  clipList(): Promise<string>;
  clipData(id: string): Promise<string>;
  /** Its small picture, a PNG in base64. */
  clipPicture(id: string): Promise<string>;
  /** An item drawn large (a PNG, base64), to fit in w x h pixels. */
  clipDraw(picture: string, w: number, h: number): Promise<string>;
  clipFileOut(name: string, to: string): Promise<boolean>;
  /** The lines that look like these outlines (x, y pairs, page pixels), and their width. wide: about how wide they are. */
  centerLines(parts: number[][], wide: number): Promise<{ width: number; lines: number[][] } | null>;
  /** Cut this part (page pixels) out of an image of a page of size w x h. False: couldn't. */
  cutPicture(image: string, w: number, h: number, part: { left: number; top: number; right: number; bottom: number }, dst: string): Promise<boolean>;
  /** To look into problems: whether there's a file, else whether its folder is there. No names. */
  whatIsAt(path: string): Promise<string>;
  /** Delete copies ("undo-…") in these folders that are older than this. */
  clipSweep(dirs: string[], before: number): void;
  /** Which other plugins get the touches on the page too, as JSON (read through src/otherplugins.ts). */
  otherPlugins(): Promise<string>;
  openSticker(): Promise<string>;
  /** Delete a copy made by clipFileOut (or by leftovers.ts). */
  clipFileDone(path: string): void;
  clipDelete(id: string): Promise<null>;
  clipClear(): Promise<null>;
  /** What the pen's tip does on the page: 0 writes, 10 / 11 / 12 erases (spot, stroke, region), -1 neither. */
  magSetPageTool(tool: number): void;
  /** A picture of the whole page; strokes numbered up to upTo (since the box opened) are in it, and what was written on the page before asOf. */
  magSetPage(path: string, upTo: number, asOf: number): void;
  /** The real shape of a line in the box: parts [x, y, x, y, …] in screen pixels (id: the stroke's number; below 0: written on the page). */
  magOutline(id: number, parts: number[][]): void;
  magNewPage(upTo: number): void;
  magMessage(m: string): void;
  /** Erased strokes, each [width, x, y, x, y, …] in screen pixels, painted out of the box. */
  magErased(strokes: number[][]): void;
  /** What lasso loop no holds (events: loop, put, remove): its box [left, top, right, bottom] and its strokes, in screen pixels. An empty box: nothing. */
  magSelect(no: number, box: number[], strokes: { width: number; color: number; marker: boolean; points: number[] }[]): void;
  /** Whether the box's Undo and Redo have something to do (gray if not). */
  magSetSteps(undo: boolean, redo: boolean): void;
  /** Undo took these off the page, each [id, width, x, y, …]: the box's line with that number goes; one it doesn't have is painted out. */
  magTakeBack(strokes: number[][]): void;
  /** Undo put these on the page again: their line (screen pixels), and their real shape if there are parts (as in magOutline). */
  magShow(strokes: { id: number; width: number; color: number; marker: boolean; points: number[]; parts: number[][] }[]): void;
  /** A short message in the box, for a few seconds. */
  magNotice(m: string): void;
}

export const Toolbar: NativeToolbar = NativeModules.FloatingToolbar;

export const emitter = new NativeEventEmitter(NativeModules.FloatingToolbar);


/**
 * A box to draw a symbol in (draw), a saved one's picture (show), or Quick Tap's button to try (try), at
 * the real size if it's given that. fingers, fingersDraw: a box to try finger symbols in, or to draw a new one (android/.../QuickPadView.java). strokes: JSON, for draw and show.
 */
export const QuickPad = requireNativeComponent<{ mode: 'draw' | 'show' | 'try' | 'fingers' | 'fingersDraw'; name?: string; strokes?: string; style?: ViewStyle }>('FTQuickPad');

/** What was drawn in a QuickPad so far, or what the one to try has read (with id and taps, as in onQuickTap). */
export function onQuickPad(cb: (e: { name: string; strokes: string; id?: number; taps?: number }) => void) {
  return DeviceEventEmitter.addListener('ftQuickPad', cb);
}

/** Quick Tap's button has read a number of taps, or a symbol (taps 0): JSON lines in hundredths of a millimeter. */
export function onQuickTap(cb: (e: { id: number; taps: number; strokes: string }) => void) {
  return emitter.addListener('ftQuickTap', cb);
}


/** Insert's page chooser: show a page, insert one, or cancel. */
export function onPickerEvent(cb: (e: { kind: 'page' | 'pick' | 'pickInk' | 'cancel' | 'boxYes' | 'boxCancel'; page: number }) => void) {
  return emitter.addListener('pkEvent', cb);
}

/** Capture: a screen-wide gesture (btnClick1, penDouble, fTap3; src/capture.ts lists them). */
/** A symbol drawn with fingers: JSON lines in hundredths of a millimeter. gesture, words: the swipe it is otherwise ('': none). */
export function onFingerSymbol(cb: (e: { strokes: string; gesture: string; words: string }) => void) {
  return emitter.addListener('ftFingerSymbol', cb);
}

export function onCapture(cb: (e: { gesture: string; words: string; taps?: string }) => void) {
  return emitter.addListener('ftCapture', cb);
}


export type ButtonId = 'pen' | 'lasso' | 'eraser' | 'settings' | 'settingsHold' | 'rotateTab' | 'custom1' | 'custom2' | 'custom3'
  /** The small square at the corner of a custom button with a menu. */
  | 'custom1List' | 'custom2List' | 'custom3List';

export function onTap(cb: (button: ButtonId) => void) {
  return emitter.addListener('ftTap', (e: { button: ButtonId }) => cb(e.button));
}

export function onMoved(cb: (x: number, y: number, shape: number) => void) {
  return emitter.addListener('ftMoved', (e: { x: number; y: number; shape?: number }) => cb(e.x, e.y, e.shape ?? 0));
}

/** Freeform: a button (P, L, E, S, 1, 2 or 3) was dragged on the note, with the others in `group` ("P,L"). Its middle, and the screen's size as it's held. */
export function onFreeMoved(cb: (e: { button: string; group: string; x: number; y: number; w: number; h: number }) => void) {
  return emitter.addListener('ftFreeMoved', cb);
}

/** Freeform with Auto rotate: connected buttons ("P,L") were dragged. places: x, y of each one's middle; turn: as in FreeLayout. */
export function onFreePlaced(cb: (e: { group: string; places: number[]; turn: number; w: number; h: number }) => void) {
  return emitter.addListener('ftFreePlaced', cb);
}

/** Freeform: these connected buttons ("P,L") are to turn a quarter turn. */
export function onFreeTurn(cb: (e: { group: string; w: number; h: number }) => void) {
  return emitter.addListener('ftFreeTurn', cb);
}

/** The pen was held on Pen, Lasso or Eraser (its touch came as a tap first). */
/** The pen is held on a button with a menu: Pen, Lasso, Eraser, or a custom button set to Insert. */
export type HoldButton = 'pen' | 'lasso' | 'eraser' | 'custom1' | 'custom2' | 'custom3';
export function onPenHold(cb: (button: HoldButton) => void) {
  return emitter.addListener('ftPenHold', (e: { button: HoldButton }) => cb(e.button));
}

/** slid: the pen came from the toolbar button without lifting, and was lifted on this one. */
export function onOption(cb: (id: string, slid: boolean) => void) {
  return emitter.addListener('ftOption', (e: { id: string; slid?: boolean }) => cb(e.id, !!e.slid));
}

export function onMenuClosed(cb: () => void) {
  return emitter.addListener('ftMenuClosed', () => cb());
}

export function onVisible(cb: (e: { visible: boolean; doc?: boolean; pkg: string; activity: string }) => void) {
  return emitter.addListener('ftVisible', cb);
}

/** Something changed on NOTE's page: see NoteChanges.java. */
export function onNoteChange(cb: (e: { kind: string; type: number }) => void) {
  return emitter.addListener('ftNoteChange', cb);
}

export interface HostToolEvent {
  kind: 'pen' | 'eraser' | 'lasso' | 'gesture' | 'penEnd' | 'penEraser' | 'docText'; // the last three: see HostLog.java; gesture: NOTE's two-finger hold, type 1 start / 0 end
  type?: number;
  size?: number;
  color?: number;
  line: string;
  doc?: boolean; // the Document app's, not NOTE's
  bar?: number[]; // where NOTE's own tool bar was last: left, top, width, height in px
}

/** NOTE changed tool (read from the system log). */
export function onHostTool(cb: (e: HostToolEvent) => void) {
  return emitter.addListener('ftHostTool', cb);
}

/** Menu entries for Toolbar.showMenu (see OptionMenu.java). */
export type MenuEntry =
  | { type: 'header'; label: string; note?: string; right?: string } // right: over the items' check boxes
  | { type: 'close'; id: string }
  | { type: 'note'; label: string }
  | { type: 'grip' }
  | { type: 'width'; dp: number } // the panel's width
  | { type: 'divider' }
  | { type: 'topbar'; id: string; label?: string; checked: boolean } // Keep open + drag half
  | { type: 'segments'; options: { id: string; label: string; checked?: boolean }[] }
  | { type: 'grid'; cols: number; rowH?: number; options: { id: string; label: string; checked?: boolean; enabled?: boolean; path?: number[] }[] } // path: a picture above the label
  | { type: 'stroke'; mm: number; color: number; minusId: string; plusId: string; taper?: boolean }
  | { type: 'item'; id: string; label: string; checked?: boolean; enabled?: boolean; path?: (number | null)[]; box?: { id: string; checked: boolean }; title?: boolean } // path: a small picture; box: a check box at the right; title: only the box takes a tap
  | { type: 'row'; options: { id: string; label: string; checked?: boolean; enabled?: boolean }[] }
  | { type: 'fixed'; key: string } // this panel never shrinks between updates (per key)
  | { type: 'check'; id: string; label: string; checked: boolean }
  | { type: 'keepOpen' } // touches outside don't close the panel
  | {
      type: 'favs';
      options: (
        | { id: string; label: string; empty: true }
        | { id: string; deleteId: string; label: string; penType: number; penColor: number; mm: number; checked?: boolean }
      )[];
    };

export function showMenu(entries: MenuEntry[]): void {
  Toolbar.showMenu(JSON.stringify(entries));
}
