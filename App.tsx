// Plugin view: the toolbar's Settings (from the gear button or the plugin's settings entry).
import React, { createContext, useCallback, useContext, useEffect, useRef, useState } from 'react';
import { Dimensions, Image, PanResponder, Pressable, ScrollView, StyleSheet, Text, View, type GestureResponderEvent } from 'react-native';
import { PluginManager } from 'sn-plugin-lib';
import { clumpOf, defaultFree, FREE_IDS, joinsOf, PAD, placeFree, pulledWith, sameFree, shiftFree, snapFree, type FreeLayout, type XY } from './src/freeform';
import {
  activeIds,
  freeLayoutOf,
  getSettings,
  subscribeSettings,
  toolCount,
  toolsOn,
  magnetsOf,
  updateSettings,
  userLayoutOf,
  USER_IDS,
  type CaptureTool,
  type CustomAction,
  type CustomButton,
  type InsertKind,
  type QuickAction,
  type QuickRule,
  type QuickSymbol,
  type Settings,
  type ShapeChoice,
  type SizeLevel,
  tabCanOpenSettings,
} from './src/settings';
import { SHAPE_PICTURES } from './src/shapePictures';
import { shapeSpots } from './src/shapelayout';
import {
  askMissingPermissions,
  isShown,
  onPermissionAsk,
  permissionAskDone,
  openClipboard,
  setSettingsOpen,
  setShown,
  takePermissionAsk,
} from './src/controller';
import { onQuickPad, QuickPad, Toolbar } from './src/native';
import { tooAlike, tooSmall, uneven, compact, oneDirection, withArrows, type Drawing } from './src/quickmatch';
import { isTool, MAX_SYMBOLS, QUICK_ACTIONS, QUICK_TIMES, quickTapOn, readQuick, ruleWords, TAP_WORDS } from './src/quicktap';
import { useEndDiag } from './src/eraserend';
import { versionName } from './PluginConfig.json';
import { cancelInsert, insertScreenOn, onInsertScreen } from './src/insertscreen';
import { saveLogFile } from './src/startlog';
import { ClipScreen, clipScreenOn, onClipScreen } from './src/clipscreen';
import { noteClipDiag } from './src/noteclip';
import { readFingerSymbol, standardSwipe } from './src/fingersymbols';
import { otherPlugins, pluginWarning } from './src/otherplugins';
import { DP_PER_MM, joinTaps, TAPS, type Tap, CAPTURE_EVENTS, CAPTURE_SECTIONS, CAPTURE_TOOL_NAMES, groupTitle, captureRule, resetShortcuts, setAllQuick, experimentalOn, sectionOn, usedBy, inSection, isQuick } from './src/capture';

const CAPTURE_GROUPS = [...new Set(CAPTURE_EVENTS.map(c => c.group))];
/** The Shortcuts tab's sub-tabs: its sections (each lists its groups). */
const CAPTURE_SUBS: { key: string; title: string; groups: string[] }[] = [
  ...CAPTURE_SECTIONS.map(t => ({ key: t.key, title: t.title, groups: CAPTURE_GROUPS.filter(g => inSection(t, g)) })),
];

// Must match pluginID in PluginConfig.json.
const PLUGIN_ID = 'ftbar7k2q9xw4m1c';

function useSettings(): Settings {
  const [s, setS] = useState(getSettings());
  useEffect(() => subscribeSettings(setS), []);
  return s;
}

/** Layouts shows its explanations whole; elsewhere a long one is cut short (Hint). */
const WholeHints = createContext(false);

/** An explanation under a label. A long one shows its first sentence and "More", and opens with a tap on it. */
function Hint({ text, full }: { text: React.ReactNode; full?: boolean }) {
  const [all, setAll] = useState(false);
  const whole = useContext(WholeHints) || full;
  const end = typeof text === 'string' && !whole && text.length > 125 ? text.search(/\. (?=["(A-Z])/) + 1 : 0;
  if (end === 0) return <Text style={styles.hint}>{text}</Text>;
  return (
    <Text style={styles.hint} onPress={() => setAll(!all)}>
      {all ? text : (text as string).slice(0, end)} <Text style={styles.more}>{all ? 'Less' : 'More'}</Text>
    </Text>
  );
}

/** A section that folds: its heading opens and closes it, and that's remembered (Settings.folds). Closed, it says in short what's set. */
function Fold({ id, title, sum, open: first, children }: {
  id: string;
  title: string;
  sum?: string;
  open?: boolean; // open at first
  children: React.ReactNode;
}) {
  const s = useSettings();
  const open = s.folds?.[id] ?? !!first;
  return (
    <View>
      <Pressable style={[styles.fold, open && styles.foldOpen]} onPress={() => updateSettings({ folds: { ...(getSettings().folds ?? {}), [id]: !open } })}>
        <Text style={styles.foldTitle}>{title}</Text>
        <Text style={styles.foldSum} numberOfLines={1}>{open ? '' : sum ?? ''}</Text>
        <View style={[styles.caret, open ? styles.caretUp : styles.caretDown]} />
      </Pressable>
      {open ? children : null}
    </View>
  );
}

/** Over a list of pull-downs with Quick use switches. */
function ColumnHeads({ aside }: { aside?: boolean }) {
  return (
    <View style={styles.heads}>
      <View style={{ flex: 1 }} />
      <Text style={[styles.headText, { width: PICK_W }]}>Switch to</Text>
      <Text style={[styles.headText, { width: QUICK_W, textAlign: 'right' }]}>Quick use</Text>
      {aside ? <View style={{ width: SYMBOL_BTNS }} /> : null}
    </View>
  );
}

const PICK_W = 320, QUICK_W = 100, SYMBOL_BTNS = 196; // dp: a row's pull-down, its Quick use switch, and a symbol's buttons

function Toggle({
  label,
  hint,
  value,
  onChange,
  disabled,
  stacked,
  joined,
  sub,
  full,
}: {
  label: string;
  hint?: string;
  value: boolean;
  onChange: (v: boolean) => void;
  disabled?: boolean; // grayed out and can't be changed
  stacked?: boolean; // for a narrow column: the hint goes below, over the whole width
  joined?: boolean; // an option of this one follows: no line between them
  full?: boolean; // the whole hint always shows (a warning)
  sub?: boolean; // an option of the one above (joined): smaller, set in beside a line
}) {
  const button = (
    <View style={[styles.switch, value && styles.switchOn]}>
      <Text style={[styles.switchText, value && styles.switchTextOn]}>{value ? 'On' : 'Off'}</Text>
    </View>
  );
  if (stacked) {
    return (
      <Pressable style={[styles.rowBlock, disabled && { opacity: 0.4 }]} disabled={disabled} onPress={() => onChange(!value)}>
        <View style={{ flexDirection: 'row', alignItems: 'center' }}>
          <Text style={[styles.label, { flex: 1, paddingRight: 8 }]}>{label}</Text>
          {button}
        </View>
        {hint ? <Hint text={hint} full={full} /> : null}
      </Pressable>
    );
  }
  if (sub) {
    return (
      <View style={[styles.row, { paddingTop: 0 }]}>
        <Pressable style={styles.subRow} disabled={disabled} onPress={() => onChange(!value)}>
          <View style={[styles.rowText, disabled && { opacity: 0.4 }]}>
            <Text style={[styles.label, { fontSize: 18 }]}>{label}</Text>
            {hint ? <Hint text={hint} full={full} /> : null}
          </View>
          <View style={disabled && { opacity: 0.4 }}>{button}</View>
        </Pressable>
      </View>
    );
  }
  return (
    <Pressable style={[styles.row, joined && { borderBottomWidth: 0 }, disabled && { opacity: 0.4 }]} disabled={disabled} onPress={() => onChange(!value)}>
      <View style={styles.rowText}>
        <Text style={styles.label}>{label}</Text>
        {hint ? <Hint text={hint} full={full} /> : null}
      </View>
      {button}
    </Pressable>
  );
}

/** A row with a label, an optional hint and a choice of buttons, one of them selected. */
function Choice<T extends string | number>({
  label,
  hint,
  options,
  value,
  onChange,
  disabled,
}: {
  label: string;
  hint?: React.ReactNode;
  options: { value: T; label: string }[];
  value: T;
  onChange: (v: T) => void;
  disabled?: boolean; // grayed out and can't be changed
}) {
  return (
    <View style={[styles.row, disabled && { opacity: 0.4 }]}>
      <View style={styles.rowText}>
        <Text style={styles.label}>{label}</Text>
        {hint ? <Hint text={hint} /> : null}
      </View>
      <View style={styles.segment}>
        {options.map(o => (
          <Pressable key={String(o.value)} style={[styles.segBtn, value === o.value && styles.segOn]} disabled={disabled} onPress={() => onChange(o.value)}>
            <Text style={[styles.segText, value === o.value && styles.segTextOn]}>{o.label}</Text>
          </Pressable>
        ))}
      </View>
    </View>
  );
}

/** A small heading over a group of related settings. */
function Section({ title }: { title: string }) {
  return <Text style={styles.section}>{title}</Text>;
}


// Shape families for Settings > Layouts > Shapes; each tile has a Rotate button for its quarter turns.
const SHAPE_LIST: { value: Exclude<ShapeChoice, 'auto'>; label: string }[] = [
  { value: 'diamond', label: 'Diamond' },
  { value: 'diamondWide', label: 'Long diamond' },
  { value: 'block', label: 'Block' },
  { value: 'line', label: 'Line' },
  { value: 'corner', label: 'Full corner' },
  { value: 'l', label: 'L' },
  { value: 'j', label: 'J' },
  { value: 'tetris', label: 'Tetris' },
];

/** The Automatic tile's two small pictures: Normal (6-button Diamond) and Alternate (4-button Tetris). */
const AUTO_MINIS = [
  { alt: false, key: 'diamond_0_S12' },
  { alt: true, key: 'tetris_0_S' },
];

/**
 * Which extra buttons a picture shows, as in the picture keys: S Settings, then 1, 2 and 3 for the
 * custom buttons in the order they're turned on. Your own setup first; for another number of
 * buttons (preview), Settings and then custom buttons are added, or custom buttons and then
 * Settings left out.
 */
function extrasFor(s: Settings, k: number): string {
  let hasS = !!s.showSettingsButton;
  let c = (s.customButtons ?? []).filter(b => b.enabled).length;
  const want = k - toolsOn(s).length;
  while ((hasS ? 1 : 0) + c > want) {
    if (c > 0) c--;
    else hasS = false;
  }
  while ((hasS ? 1 : 0) + c < want) {
    if (!hasS) hasS = true;
    else c++;
  }
  return (hasS ? 'S' : '') + '123'.slice(0, c);
}

/**
 * Settings > Layouts > Shapes: a tile with a picture and name for each shape. Tapping a tile picks the
 * shape; its Rotate button turns it a quarter turn. Tapping the Automatic tile again switches
 * Normal/Alternate; its Rotate turns the middle shape (and the preview).
 */
// Shapes tiles: 5 across, sized from the width the tile area really has.
const TILES_ACROSS = 5;
const TILE_GAP = 8; // between neighbouring tiles
const TILE_PAD = 6;
const NARROW_TILE = 165; // on a tile smaller than this (Nomad, A5 X, A6 X) Rotate goes under the name, or it would cover the picture
const TILES_SIDE = 8;

const LAYOUTS: { value: Settings['layout']; label: string }[] = [
  { value: 'shapes', label: 'Shapes' },
  { value: 'user', label: 'User design' },
  { value: 'free', label: 'Freeform' },
];

/** Settings > Layouts: a sub-tab for each kind of layout; one of them is in use. */
function LayoutsTab({ s }: { s: Settings }) {
  const [sub, setSub] = useState(s.layout); // opens on the one in use
  const [areaW, setAreaW] = useState(Dimensions.get('window').width);
  const tileW = Math.max(120, Math.floor((areaW - 2 * TILES_SIDE) / TILES_ACROSS) - TILE_GAP - 1);
  const inUse = s.layout === sub;
  return (
    <View onLayout={e => setAreaW(e.nativeEvent.layout.width)}>
      <View style={styles.subBar}>
        {LAYOUTS.map((l, i) => (
          <Pressable key={l.value} style={[styles.subBtn, i > 0 && styles.tabDivider]} onPress={() => setSub(l.value)}>
            <Text style={[styles.subText, sub === l.value && styles.subTextOn]}>{l.label}</Text>
          </Pressable>
        ))}
      </View>
      <Toggle
        key={sub}
        label="Use this layout"
        hint={
          inUse
            ? 'The toolbar uses it now. To change that, turn on another one.'
            : `The toolbar uses ${LAYOUTS.find(l => l.value === s.layout)?.label} now. You can look around and change things here first.`
        }
        value={inUse}
        onChange={v => {
          if (v) updateSettings({ layout: sub });
        }}
      />
      {sub === 'shapes' ? <ShapesTab s={s} tileW={tileW} /> : sub === 'user' ? <UserDesignEditor s={s} tileW={tileW} /> : <FreeformEditor s={s} areaW={areaW} tileW={tileW} />}
    </View>
  );
}

function ShapesTab({ s, tileW }: { s: Settings; tileW: number }) {
  const n = toolCount(s);
  const rotate = (value: ShapeChoice) => {
    if (value === 'auto') updateSettings({ shapeChoice: 'auto', autoTurn: ((s.autoTurn ?? 0) + 1) % 4 });
    else if (s.shapeChoice !== value) updateSettings({ shapeChoice: value, shapeTurn: 1 });
    else updateSettings({ shapeTurn: (s.shapeTurn + 1) % 4 });
  };
  const tile = (value: ShapeChoice, label: string) => {
    const on = s.shapeChoice === value;
    const picW = tileW - 2 * TILE_PAD, picH = Math.round(picW * 0.8);
    const key = `${value}_${on ? s.shapeTurn : 0}_${extrasFor(s, n)}`;
    const pic = value === 'auto' || toolsOn(s).length < 3 ? null : SHAPE_PICTURES[key];
    return (
      <Pressable
        key={value}
        style={[styles.tile, { width: tileW }, on && styles.tileOn]}
        onPress={() =>
          updateSettings(
            value === 'auto'
              ? on
                ? { autoAlt: !s.autoAlt } // the Automatic tile is a switch: Normal / Alternate
                : { shapeChoice: 'auto' }
              : on
                ? {}
                : { shapeChoice: value, shapeTurn: 0 },
          )
        }>
        <View style={[styles.tilePic, { width: picW, height: picH }]}>
          {pic ? (
            <Image source={{ uri: pic.uri }} style={{ width: pic.w, height: pic.h, maxWidth: picW - 8, maxHeight: picH - 8 }} resizeMode="contain" />
          ) : value !== 'auto' ? (
            <ShapeDrawing s={s} shape={key} w={picW - 8} h={picH - 8} />
          ) : (
            <View style={{ alignItems: 'center', marginTop: tileW < NARROW_TILE ? 0 : 18 /* clear of Rotate */ }}>
              <Text style={styles.autoPic}>Morphing</Text>
              <View style={{ flexDirection: 'row', marginTop: 6 }}>
                {AUTO_MINIS.map(m => {
                  const p = SHAPE_PICTURES[m.key];
                  const box = Math.min(64, Math.floor(picW / 2) - 6); // two side by side, also on a narrow screen
                  const k = Math.min(1, (box - 8) / p.w, (box - 8) / p.h);
                  return (
                    <View key={m.key} style={[styles.autoMini, { width: box, height: box }, s.autoAlt === m.alt && styles.autoMiniOn]}>
                      <Image source={{ uri: p.uri }} style={{ width: p.w * k, height: p.h * k }} resizeMode="contain" />
                    </View>
                  );
                })}
              </View>
            </View>
          )}
        </View>
        <Text style={styles.tileText}>{label}</Text>
        <Pressable style={[styles.rotateBtn, tileW < NARROW_TILE && styles.rotateUnder]} onPress={() => rotate(value)}>
          <Text style={styles.rotateText}>Rotate</Text>
        </Pressable>
      </Pressable>
    );
  };
  return (
    <View>
      <Text style={styles.tabHint}>
        Pick a shape and tap Rotate to turn it. P Pen, L Lasso, E Eraser, S Settings, 1 to 3 your custom buttons.{' '}
        {toolCount(s) === 1 ? 'The pictures show the 1 you have on.' : `The pictures show the ${toolCount(s)} you have on.`}
      </Text>
      <Text style={styles.tabHint}>
        {'Automatic changes the shape near the edges of the screen. Tap its tile again for Alternate.\n' +
          '• Normal: Diamond in the middle, a row or column at an edge, Full corner in a corner.\n' +
          '• Alternate: Long diamond in the middle, Tetris at an edge, L or J in a corner.\n' +
          'Rotate only turns the shape in the middle.'}
      </Text>
      <View style={styles.tiles}>
        {tile('auto', 'Automatic')}
        {SHAPE_LIST.map(o => tile(o.value, o.label))}
      </View>
      <ShapePreview s={s} />
    </View>
  );
}

// ------------------------------------------------------------------ User design
// One arrangement for all 7 buttons (P, L, E, S, 1, 2, 3), in button steps (the distance between
// touching buttons). Buttons that aren't turned on keep their place for when they are.

type Pos = [number, number];

const BTN_FILL: Record<string, string> = { P: '#969696', L: '#cdcdcd', E: '#cdcdcd', S: '#ebebeb' };

/** A small picture of the design with the buttons that are on. */
function UserMini({ s, w, h, turn, layout }: { s: Settings; w: number; h: number; turn: number; layout?: Record<string, Pos> }) {
  const lay = layout ?? userLayoutOf(s);
  const on = activeIds(s);
  const ids = USER_IDS.filter(id => on.has(id));
  let pts = ids.map(id => lay[id]);
  for (let t = 0; t < turn; t++) pts = pts.map(([x, y]) => [-y, x] as Pos);
  return <ButtonsDrawing ids={ids} pts={pts} w={w} h={h} />;
}

/** A small picture of a shape with some of Pen, Lasso and Eraser turned off. shape: a key as in SHAPE_PICTURES. */
function ShapeDrawing({ s, shape, w, h }: { s: Settings; shape: string; w: number; h: number }) {
  const [fam, turn, extras] = shape.split('_');
  const spots = shapeSpots(
    fam as Parameters<typeof shapeSpots>[0],
    Number(turn),
    toolsOn(s).map(t => t[0].toUpperCase()),
    extras.includes('S'),
    extras.replace('S', '').split(''),
  );
  return <ButtonsDrawing ids={spots.map(p => p.id)} pts={spots.map(p => [p.x, p.y] as Pos)} w={w} h={h} />;
}

/** Buttons as lettered circles, fitted into w x h. pts in button steps. */
function ButtonsDrawing({ ids, pts, w, h }: { ids: readonly string[]; pts: Pos[]; w: number; h: number }) {
  const xs = pts.map(p => p[0]), ys = pts.map(p => p[1]);
  const minX = Math.min(...xs), minY = Math.min(...ys);
  const spanX = Math.max(...xs) - minX + 1, spanY = Math.max(...ys) - minY + 1;
  const u = Math.min(w / spanX, h / spanY, 40);
  return (
    <View style={{ width: spanX * u, height: spanY * u }}>
      {pts.map(([x, y], i) => (
        <View
          key={ids[i]}
          style={[
            styles.udBtn,
            { left: (x - minX) * u + u * 0.04, top: (y - minY) * u + u * 0.04, width: u * 0.92, height: u * 0.92, borderRadius: u * 0.46 },
            { backgroundColor: BTN_FILL[ids[i]] ?? '#fff' },
          ]}>
          <Text style={{ fontSize: Math.max(8, u * 0.4), color: '#000' }}>{ids[i]}</Text>
        </View>
      ))}
    </View>
  );
}

/** The 16 compass directions (every 22.5°), as unit steps. */
const COMPASS: Pos[] = Array.from({ length: 16 }, (_, i) => [Math.cos((i * Math.PI) / 8), Math.sin((i * Math.PI) / 8)] as Pos);
/** The magnet pulls a button into a compass spot once it's this close (in button steps). */
const SNAP = 1 / 3;

/**
 * Where a dragged button may go near `want`. With the magnet it clicks into the nearest of the 16
 * spots touching another button when it's within a third of a step of it; farther away it's
 * free. Never overlapping another button. null: it can't go there.
 */
function placeButton(pts: Pos[], i: number, want: Pos, magnet: boolean, blocked: (p: Pos) => boolean = () => false): Pos | null {
  const others = pts.filter((_, j) => j !== i);
  const free = (p: Pos) => !blocked(p) && others.every(o => Math.hypot(o[0] - p[0], o[1] - p[1]) >= 0.98);
  if (magnet) {
    let best: Pos | null = null;
    let bestD = Infinity;
    for (const o of others) {
      for (const [cx, cy] of COMPASS) {
        const p: Pos = [o[0] + cx, o[1] + cy];
        const d = Math.hypot(p[0] - want[0], p[1] - want[1]);
        if (d < bestD && free(p)) {
          best = p;
          bestD = d;
        }
      }
    }
    if (best && bestD <= SNAP) return best;
  }
  return free(want) ? want : null;
}

const UD_W = 11, UD_H = 7; // the editing area, in button steps
// The two saved-layout cards sit beside the area, on the right, so the whole area is free for buttons.
const CARDS_LEFT = UD_W, CARDS_TOP = UD_H;
/** Whether a button at area position (x, y) (its top-left, in steps) would cover the cards. */
const onCards = (x: number, y: number) => x + 0.96 > CARDS_LEFT && y + 0.96 > CARDS_TOP;
/** The free area's offset that centers a design in it (left of the cards, full height). */
function centerOff(list: Pos[]): Pos {
  const xs = list.map(p => p[0]), ys = list.map(p => p[1]);
  const w = Math.max(...xs) - Math.min(...xs) + 1, h = Math.max(...ys) - Math.min(...ys) + 1;
  // Narrow enough: center left of the cards; else above them, else the whole box.
  if (w <= CARDS_LEFT) return [(CARDS_LEFT - w) / 2 - Math.min(...xs), (UD_H - h) / 2 - Math.min(...ys)];
  if (h <= CARDS_TOP) return [(UD_W - w) / 2 - Math.min(...xs), (CARDS_TOP - h) / 2 - Math.min(...ys)];
  return [(UD_W - w) / 2 - Math.min(...xs), (UD_H - h) / 2 - Math.min(...ys)];
}
const sameLayout = (a: Record<string, Pos> | null | undefined, b: Record<string, Pos>) =>
  !!a && USER_IDS.every(id => a[id] && Math.abs(a[id][0] - b[id][0]) < 1e-3 && Math.abs(a[id][1] - b[id][1]) < 1e-3);

/**
 * Magnet turned on: buttons that nearly touch another (but aren't joined) click into the nearest
 * touching spot. Buttons far from all others stay where they are.
 */
function snapNear(list: Pos[], blocked: (p: Pos) => boolean): Pos[] {
  const out = list.map(p => [p[0], p[1]] as Pos);
  for (let pass = 0; pass < 3; pass++) {
    let moved = false;
    out.forEach((p, i) => {
      const d = Math.min(...out.filter((_, j) => j !== i).map(o => Math.hypot(o[0] - p[0], o[1] - p[1])));
      if (d <= 1.02 || d > 1.5) return; // already touching, or on its own
      const q = placeButton(out, i, p, true, blocked);
      if (q && (q[0] !== p[0] || q[1] !== p[1]) && Math.hypot(q[0] - p[0], q[1] - p[1]) <= 0.6) {
        out[i] = q;
        moved = true;
      }
    });
    if (!moved) break;
  }
  return out;
}
/**
 * Magnet for a lassoed group: if one of its buttons is within the snap distance of a spot touching
 * a button left behind, the whole group shifts by that much. Otherwise it stays where it was let go.
 */
function snapGroup(list: Pos[], group: number[]): Pos[] {
  const rest = list.filter((_, j) => !group.includes(j));
  let best: Pos | null = null;
  let bestD = Infinity;
  for (const j of group) {
    const p = list[j];
    for (const o of rest) {
      for (const [cx, cy] of COMPASS) {
        const d: Pos = [o[0] + cx - p[0], o[1] + cy - p[1]];
        const len = Math.hypot(d[0], d[1]);
        if (len >= bestD || len > SNAP) continue;
        const moved = list.map((q, k) => (group.includes(k) ? ([q[0] + d[0], q[1] + d[1]] as Pos) : q));
        const ok = group.every(k => rest.every(r => Math.hypot(moved[k][0] - r[0], moved[k][1] - r[1]) >= 0.98));
        if (ok) {
          best = d;
          bestD = len;
        }
      }
    }
  }
  return best ? list.map((q, k) => (group.includes(k) ? ([q[0] + best![0], q[1] + best![1]] as Pos) : q)) : list;
}
const round3 = (v: number) => Math.round(v * 1000) / 1000;
const lineLayout = (): Record<string, Pos> => Object.fromEntries(USER_IDS.map((id, i) => [id, [i, 0] as Pos]));

/**
 * Dragging the buttons in the User design and Freeform pictures, as on the note. One finger (or the pen) moves a
 * button with all that's connected to it. While it holds a button still, a second finger on another one of
 * them takes that one away, with what's connected to the held one only through it. Lassoed buttons move by themselves.
 */
function useButtonDrag(now: {
  pts: XY[];
  links: [number, number][]; // which ones are connected
  all?: boolean; // every button moves
  lassoOn: boolean;
  sel: number[];
  setSel: (sel: number[]) => void;
  move: (last: XY[], start: XY[], group: number[], dx: number, dy: number) => XY[] | null; // null: it can't go there
  drop: (last: XY[], group: number[]) => void;
}) {
  const [drag, setDrag] = useState<{ group: number[]; pts: XY[] } | null>(null);
  const ref = useRef(now);
  ref.current = now;
  type Touch = { identifier: string | number; pageX: number; pageY: number };
  // The gesture: the button under the first finger, what moves, and the finger that moves it (null: none any more).
  const g = useRef<{ i: number; group: number[]; start: XY[]; last: XY[]; finger: Touch | null; two: boolean; moved: boolean } | null>(null);
  const finish = () => {
    const t = g.current, cur = ref.current;
    if (!t?.finger) return;
    t.finger = null;
    setDrag(null);
    // A tap in lasso mode adds the button to the selection or takes it out.
    if (cur.lassoOn && !t.moved) cur.setSel(cur.sel.includes(t.i) ? cur.sel.filter(j => j !== t.i) : [...cur.sel, t.i]);
    else if (t.last !== t.start) cur.drop(t.last, t.group);
  };
  const touchOf = (e: Touch): Touch => ({ identifier: e.identifier, pageX: e.pageX, pageY: e.pageY });
  const responders = useRef<Record<number, ReturnType<typeof PanResponder.create>>>({}).current;
  const handlers = (i: number) => {
    responders[i] ??= PanResponder.create({
      onStartShouldSetPanResponder: () => true,
      onPanResponderTerminationRequest: () => false,
      onPanResponderGrant: e => {
        const cur = ref.current;
        const group = cur.all ? cur.pts.map((_, j) => j) : cur.sel.includes(i) ? cur.sel : clumpOf(cur.links, i);
        g.current = { i, group, start: cur.pts, last: cur.pts, finger: touchOf(e.nativeEvent), two: false, moved: false };
        setDrag({ group, pts: cur.pts });
      },
      onPanResponderMove: e => {
        const t = g.current, cur = ref.current;
        const f = t?.finger && (e.nativeEvent.touches as Touch[]).find(q => q.identifier === t.finger!.identifier);
        if (!t || !f) return;
        const dx = f.pageX - t.finger!.pageX, dy = f.pageY - t.finger!.pageY;
        // A finger that only holds is never quite still.
        const slop = !t.two && t.group.length > 1 ? 10 : cur.lassoOn || t.two ? 6 : 0;
        if (!t.moved && Math.hypot(dx, dy) < slop) return;
        t.moved = true;
        const next = cur.move(t.last, t.start, t.group, dx, dy);
        if (!next) return; // it would cover another one: it waits where it is
        t.last = next;
        setDrag({ group: t.group, pts: next });
      },
      // One of the fingers is lifted. The first one is the responder's: without it all ends (see release).
      onPanResponderEnd: e => {
        const t = g.current;
        if (t?.two && t.finger && !(e.nativeEvent.touches as Touch[]).some(q => q.identifier === t.finger!.identifier)) finish();
      },
      onPanResponderRelease: () => {
        finish();
        g.current = null;
      },
      onPanResponderTerminate: () => {
        g.current = null;
        setDrag(null);
      },
    });
    return {
      ...responders[i].panHandlers,
      // Every finger that comes down on it, also while another button has the gesture.
      onTouchStart: (e: GestureResponderEvent) => {
        const t = g.current, cur = ref.current;
        if (!t || t.i === i || cur.all || cur.lassoOn || e.nativeEvent.touches.length !== 2) return;
        if (t.finger && (t.two || t.moved)) return; // they're on their way already
        if (!clumpOf(cur.links, t.i).includes(i)) return;
        const group = pulledWith(cur.links, t.i, i);
        g.current = { i: t.i, group, start: cur.pts, last: cur.pts, finger: touchOf(e.nativeEvent), two: true, moved: false };
        setDrag({ group, pts: cur.pts });
      },
    };
  };
  return { drag, handlers };
}

/**
 * Settings > Layouts > User design: all 7 buttons in one box; drag them with a finger or the pen.
 * Buttons that aren't turned on have an X but can still be placed. Those that touch move together
 * (useButtonDrag). Magnet: a button near a spot
 * touching another clicks into it. Move all drags the whole design. Reset puts them in a Line. Rotate
 * turns the design on the note, not in the box (a wide one wouldn't fit it).
 */
function UserDesignEditor({ s, tileW }: { s: Settings; tileW: number }) {
  const [areaW, setAreaW] = useState(600);
  const u = Math.floor(Math.min(areaW / UD_W, 64));
  const magnet = s.buttonMagnet;
  const [moveAll, setMoveAll] = useState(false);
  // Lasso: drag a box around buttons to select them; dragging any selected button moves them all.
  const [lassoOn, setLassoOn] = useState(false);
  const [sel, setSel] = useState<number[]>([]);
  const [box, setBox] = useState<{ x0: number; y0: number; x1: number; y1: number } | null>(null);
  const lay = userLayoutOf(s);
  const saved: Pos[] = USER_IDS.map(id => lay[id]);
  const on = activeIds(s);
  // Centered when the editor opens, then fixed (it doesn't jump while you arrange the buttons).
  const [off, setOff] = useState<Pos>(() => centerOff(saved));
  const save = (list: Pos[]) => {
    const out: Record<string, [number, number]> = {};
    USER_IDS.forEach((id, i) => {
      out[id] = [round3(list[i][0]), round3(list[i][1])];
    });
    updateSettings({ userLayout: out });
  };
  const { drag, handlers } = useButtonDrag({
    pts: saved,
    links: saved.flatMap((p, i) => saved.flatMap((q, j) => (i < j && Math.hypot(p[0] - q[0], p[1] - q[1]) < 1.02 ? [[i, j] as [number, number]] : []))),
    all: moveAll,
    lassoOn,
    sel,
    setSel,
    move: (last, start, group, px, py) => {
      const [ox, oy] = off;
      const blocked = (p: Pos) => onCards(p[0] + ox, p[1] + oy);
      // Kept inside the area.
      const xs = group.map(j => start[j][0]), ys = group.map(j => start[j][1]);
      const dx = Math.max(-ox - Math.min(...xs), Math.min(UD_W - 1 - ox - Math.max(...xs), px / u));
      const dy = Math.max(-oy - Math.min(...ys), Math.min(UD_H - 1 - oy - Math.max(...ys), py / u));
      if (group.length === 1) {
        const [i] = group;
        const p = placeButton(last, i, [start[i][0] + dx, start[i][1] + dy], magnet, blocked);
        return p && last.map((q, j) => (j === i ? p : q));
      }
      const next = start.map(([x, y], j) => (group.includes(j) ? [x + dx, y + dy] : [x, y]) as Pos);
      // A group never overlaps the buttons left behind.
      const rest = next.filter((_, j) => !group.includes(j));
      return next.some(blocked) || group.some(j => rest.some(q => Math.hypot(next[j][0] - q[0], next[j][1] - q[1]) < 0.98)) ? null : next;
    },
    drop: (last, group) => save(group.length > 1 && magnet ? snapGroup(last, group) : last),
  });
  const pts = drag?.pts ?? saved;
  const stateRef = useRef({ pts, off, u, lassoOn });
  stateRef.current = { pts, off, u, lassoOn };
  // The lasso box, dragged on the empty part of the area (lasso mode only).
  const lassoStart = useRef<Pos>([0, 0]);
  const areaResponder = useRef(
    PanResponder.create({
      onStartShouldSetPanResponder: () => stateRef.current.lassoOn,
      onMoveShouldSetPanResponder: () => stateRef.current.lassoOn,
      onPanResponderTerminationRequest: () => false,
      onPanResponderGrant: e => {
        lassoStart.current = [e.nativeEvent.locationX, e.nativeEvent.locationY];
        const [x, y] = lassoStart.current;
        setBox({ x0: x, y0: y, x1: x, y1: y });
      },
      onPanResponderMove: (_e, g) => {
        const [x, y] = lassoStart.current;
        setBox({ x0: x, y0: y, x1: x + g.dx, y1: y + g.dy });
      },
      onPanResponderRelease: (_e, g) => {
        const cur = stateRef.current;
        const [x, y] = lassoStart.current;
        const l = Math.min(x, x + g.dx), r = Math.max(x, x + g.dx), t = Math.min(y, y + g.dy), b = Math.max(y, y + g.dy);
        const [ox2, oy2] = cur.off;
        const inside = cur.pts
          .map((p, j) => ({ j, cx: (p[0] + ox2 + 0.5) * cur.u, cy: (p[1] + oy2 + 0.5) * cur.u }))
          .filter(c => c.cx >= l && c.cx <= r && c.cy >= t && c.cy <= b)
          .map(c => c.j);
        setSel(inside);
        setBox(null);
      },
      onPanResponderTerminate: () => setBox(null),
    }),
  ).current;
  const [ox, oy] = off;
  return (
    <View>
      <Text style={styles.tabHint}>
        {'Drag the buttons to arrange them. On the note they move together as one toolbar. An X means the button is turned off; you can still place it.\n' +
          '• Separate: hold one button and pull another away with a second finger. Buttons that touch move together.\n' +
          '• Lasso: drag a box around buttons, or tap them, then drag them as a group.\n' +
          '• Magnet: buttons snap together when they are close.\n' +
          '• Slots 1 and 2: save a layout and load it later.\n' +
          '• Rotate: a quarter turn on the note. The picture here stays as it is.'}
      </Text>
      <View style={{ flexDirection: 'row', flexWrap: 'wrap', alignItems: 'center', paddingHorizontal: 16 }}>
        <Pressable
          style={[styles.udCount, moveAll && styles.udCountOn]}
          onPress={() => {
            setMoveAll(!moveAll);
            setLassoOn(false);
            setSel([]);
          }}>
          <Text style={styles.rotateText}>Move all{moveAll ? ' (on)' : ''}</Text>
        </Pressable>
        <Pressable
          style={[styles.udCount, lassoOn && styles.udCountOn]}
          onPress={() => {
            setLassoOn(!lassoOn);
            setMoveAll(false);
            if (lassoOn) setSel([]);
          }}>
          <Text style={styles.rotateText}>Lasso{lassoOn ? ` (on${sel.length ? `, ${sel.length} selected` : ''})` : ''}</Text>
        </Pressable>
        <Pressable
          style={[styles.udCount, magnet && styles.udCountOn]}
          onPress={() => {
            updateSettings({ buttonMagnet: !magnet });
            if (magnet) return;
            const snapped = snapNear(saved, p => onCards(p[0] + ox, p[1] + oy));
            if (snapped.some((p, i) => p[0] !== saved[i][0] || p[1] !== saved[i][1])) save(snapped);
          }}>
          <Text style={styles.rotateText}>Magnet{magnet ? ' (on)' : ''}</Text>
        </Pressable>
        <Pressable
          style={styles.udCount}
          onPress={() => {
            const line = lineLayout();
            updateSettings({ userLayout: line });
            setOff(centerOff(USER_IDS.map(id => line[id])));
          }}>
          <Text style={styles.rotateText}>Reset</Text>
        </Pressable>
        <Pressable style={styles.udCount} onPress={() => setOff(centerOff(saved))}>
          <Text style={styles.rotateText}>Center in the box</Text>
        </Pressable>
        <Pressable style={styles.udCount} onPress={() => (s.autoRotate ? Toolbar.turnToolbar() : updateSettings({ userTurn: (s.userTurn + 1) % 4 }))}>
          <Text style={styles.rotateText}>Rotate{s.userTurn && !s.autoRotate ? ` (turned ${s.userTurn * 90}°)` : ''}</Text>
        </Pressable>
      </View>
      <View style={{ flexDirection: 'row', alignItems: 'flex-start' }}>
        <View
          style={[styles.udArea, { height: UD_H * u, flex: 1 }]}
          onLayout={e => setAreaW(e.nativeEvent.layout.width)}
          {...areaResponder.panHandlers}>
        {pts.map(([x, y], i) => {
          const id = USER_IDS[i];
          const off2 = !on.has(id);
          return (
            <View
              key={id}
              {...handlers(i)}
              style={[
                styles.udBtn,
                {
                  left: (x + ox) * u + u * 0.04,
                  top: (y + oy) * u + u * 0.04,
                  width: u * 0.92,
                  height: u * 0.92,
                  borderRadius: u * 0.46,
                  backgroundColor: BTN_FILL[id] ?? '#fff',
                  borderWidth: drag?.group.includes(i) || sel.includes(i) ? 3 : 1.2,
                  borderStyle: sel.includes(i) ? 'dashed' : 'solid',
                },
              ]}>
              <Text style={{ fontSize: u * 0.38, color: '#000' }}>{id}</Text>
              {off2 ? (
                <>
                  <View style={[styles.udX, { width: u * 0.9, transform: [{ rotate: '45deg' }] }]} />
                  <View style={[styles.udX, { width: u * 0.9, transform: [{ rotate: '-45deg' }] }]} />
                </>
              ) : null}
            </View>
          );
        })}
          {box ? (
            <View
              pointerEvents="none"
              style={[
                styles.udLasso,
                { left: Math.min(box.x0, box.x1), top: Math.min(box.y0, box.y1), width: Math.abs(box.x1 - box.x0), height: Math.abs(box.y1 - box.y0) },
              ]}
            />
          ) : null}
        </View>
        <LayoutCards
          slots={s.userSlots ?? [null, null]}
          tileW={tileW}
          now={lay}
          same={sameLayout}
          picture={(k, w, h) => <UserMini s={s} w={w} h={h} turn={0} layout={k} />}
          onSlots={userSlots => updateSettings({ userSlots })}
          onLoad={k => {
            updateSettings({ userLayout: { ...k } });
            setOff(centerOff(USER_IDS.map(id => k[id] ?? [0, 0])));
          }}
        />
      </View>
    </View>
  );
}

/**
 * The two saved layouts beside an editor, each a card with Save, Load and an X to empty it. A fixed one
 * can come first: it can only be loaded. Asks before anything that isn't saved is lost.
 */
function LayoutCards<T>({ slots, fixed, tileW, now, same, picture, onSlots, onLoad }: {
  slots: (T | null)[];
  fixed?: { label: string; layout: T };
  tileW: number;
  now: T; // the layout in the editor
  same: (a: T | null, b: T) => boolean;
  picture: (layout: T, w: number, h: number) => React.ReactNode;
  onSlots: (slots: (T | null)[]) => void;
  onLoad: (layout: T) => void;
}) {
  // A card waiting for a yes: replace a saved layout, load over unsaved changes, or empty it.
  const [ask, setAsk] = useState<{ slot: number; what: 'save' | 'load' | 'clear' } | null>(null);
  const unsaved = ![...slots, fixed?.layout ?? null].some(k => same(k, now));
  const picW = tileW - 2 * TILE_PAD, picH = Math.round(picW * 0.8);
  const card = (slot: number, label: string, kept: T | null) => {
    const asking = ask?.slot === slot ? ask.what : null;
    const own = slot >= 0; // not the fixed one
    const put = (v: T | null) => {
      onSlots([0, 1].map(k => (k === slot ? v : slots[k] ?? null)));
      setAsk(null);
    };
    const doLoad = () => {
      if (kept) onLoad(kept);
      setAsk(null);
    };
    return (
      <View key={label} style={[styles.tile, { width: tileW }]}>
        <View style={[styles.tilePic, { width: picW, height: picH }]}>
          {asking ? (
            <View style={{ alignItems: 'center' }}>
              <Text style={styles.udCardText}>
                {asking === 'save' ? 'Replace this layout?' : asking === 'load' ? 'Your changes aren’t saved. Load anyway?' : 'Empty this slot?'}
              </Text>
              <View style={{ flexDirection: 'row' }}>
                <Pressable style={styles.udCardBtn} onPress={asking === 'save' ? () => put(now) : asking === 'load' ? doLoad : () => put(null)}>
                  <Text style={styles.udCardText}>Yes</Text>
                </Pressable>
                <Pressable style={styles.udCardBtn} onPress={() => setAsk(null)}>
                  <Text style={styles.udCardText}>No</Text>
                </Pressable>
              </View>
            </View>
          ) : kept ? (
            picture(kept, picW - 8, picH - 8)
          ) : (
            <Text style={styles.tileText}>Empty</Text>
          )}
        </View>
        <Text style={styles.tileText}>{label}</Text>
        {asking ? null : (
          <>
            {own ? (
              <Pressable style={[styles.cardCorner, { left: 6 }]} onPress={() => (kept ? setAsk({ slot, what: 'save' }) : put(now))}>
                <Text style={styles.rotateText}>Save</Text>
              </Pressable>
            ) : null}
            <Pressable
              style={[styles.cardCorner, { right: 6 }, !kept && { borderColor: '#ccc' }]}
              onPress={() => (kept ? (unsaved ? setAsk({ slot, what: 'load' }) : doLoad()) : undefined)}>
              <Text style={[styles.rotateText, !kept && { color: '#bbb' }]}>Load</Text>
            </Pressable>
            {kept && own ? (
              <Pressable style={styles.udCardX} hitSlop={10} onPress={() => setAsk({ slot, what: 'clear' })}>
                <Text style={{ fontSize: 14, color: '#000' }}>✕</Text>
              </Pressable>
            ) : null}
          </>
        )}
      </View>
    );
  };
  return (
    <View style={{ marginLeft: 6, marginTop: 8 - TILE_GAP / 2 }}>
      {fixed ? card(-1, fixed.label, fixed.layout) : null}
      {[0, 1].map(k => card(k, `Slot ${k + 1}`, slots[k] ?? null))}
    </View>
  );
}

// ------------------------------------------------------------------ Freeform

/** A small picture of the screen with the buttons that are on. */
function FreeMini({ s, layout, w, h }: { s: Settings; layout: FreeLayout; w: number; h: number }) {
  const l = freeLayoutOf(s, layout);
  const k = Math.min(w / l.w, h / l.h), on = activeIds(s);
  const d = l.d * k;
  return (
    <View style={{ width: l.w * k, height: l.h * k, borderWidth: 1, borderColor: '#8c8c8c', borderRadius: 3 }}>
      {FREE_IDS.filter(id => on.has(id)).map(id => (
        <View
          key={id}
          style={[styles.udBtn, { left: l.at[id][0] * k - d / 2 - 1, top: l.at[id][1] * k - d / 2 - 1, width: d, height: d, borderRadius: d / 2, borderWidth: 1, backgroundColor: BTN_FILL[id] ?? '#fff' }]}
        />
      ))}
    </View>
  );
}

/** The borders in the picture, around the buttons that are on. All black first, then white inside. */
function FreeOutline({ pts, k, l }: { pts: XY[]; k: number; l: FreeLayout }) {
  const links = joinsOf(pts, l);
  const layer = (r: number, color: string) => (
    <>
      {pts.map(([x, y], i) => (
        <View key={i} style={{ position: 'absolute', left: x * k - r, top: y * k - r, width: r * 2, height: r * 2, borderRadius: r, backgroundColor: color }} />
      ))}
      {links.map(([a, b]) => {
        const [x, y] = pts[a], [u, v] = pts[b], len = Math.hypot(u - x, v - y) * k;
        return (
          <View
            key={`${a}-${b}`}
            style={{
              position: 'absolute',
              left: ((x + u) / 2) * k - len / 2,
              top: ((y + v) / 2) * k - r,
              width: len,
              height: r * 2,
              backgroundColor: color,
              transform: [{ rotate: `${Math.atan2(v - y, u - x)}rad` }],
            }}
          />
        );
      })}
    </>
  );
  const r = l.d * (0.5 + PAD) * k;
  return (
    <View pointerEvents="none" style={StyleSheet.absoluteFill}>
      {layer(r + 0.6, '#000')}
      {layer(r - 0.6, '#fff')}
    </View>
  );
}

/**
 * Settings > Layouts > Freeform: the whole screen in small, with all 7 buttons to scale. Drag them with a
 * finger or the pen; those that aren't turned on have an X. They never overlap (src/freeform.ts).
 */
function FreeformEditor({ s, areaW, tileW }: { s: Settings; areaW: number; tileW: number }) {
  const lay = freeLayoutOf(s);
  // As big as fits beside the cards, and low enough to see all of it at once.
  const k = Math.min((areaW - tileW - TILE_GAP - 40) / lay.w, (Dimensions.get('window').height * 0.64) / lay.h);
  const [lassoOn, setLassoOn] = useState(false);
  const [sel, setSel] = useState<number[]>([]);
  const [box, setBox] = useState<{ x0: number; y0: number; x1: number; y1: number } | null>(null);
  const saved = FREE_IDS.map(id => lay.at[id]);
  const on = activeIds(s);
  const shown = FREE_IDS.flatMap((id, i) => (on.has(id) ? [i] : [])); // the ones with a border
  const magnet = magnetsOf(s);
  const { drag, handlers } = useButtonDrag({
    pts: saved,
    links: joinsOf(shown.map(i => saved[i]), lay).map(([a, b]) => [shown[a], shown[b]]),
    lassoOn,
    sel,
    setSel,
    move: (_last, start, group, dx, dy) => {
      const rest = start.filter((_, j) => !group.includes(j)), [i] = group;
      const one = group.length === 1 ? placeFree([start[i][0] + dx / k, start[i][1] + dy / k], rest, lay, magnet) : null;
      const next = group.length === 1 ? one && [one] : shiftFree(group.map(j => start[j]), rest, lay, dx / k, dy / k);
      return next && start.map((p, j) => (group.includes(j) ? next[group.indexOf(j)] : p));
    },
    drop: (last, group) => {
      const rest = last.filter((_, j) => !group.includes(j));
      const to = group.length > 1 ? snapFree(group.map(j => last[j]), rest, lay, magnet) : group.map(j => last[j]);
      const at = last.map((p, j) => (group.includes(j) ? to[group.indexOf(j)] : p));
      updateSettings({ freeLayout: { ...lay, turn: undefined, at: Object.fromEntries(FREE_IDS.map((id, j) => [id, [Math.round(at[j][0]), Math.round(at[j][1])] as XY])) } });
    },
  });
  const pts = drag?.pts ?? saved;
  const ref = useRef({ pts, k, lassoOn });
  ref.current = { pts, k, lassoOn };
  // The lasso box, dragged on the empty part of the screen (lasso mode only).
  const from = useRef<XY>([0, 0]);
  const areaResponder = useRef(
    PanResponder.create({
      onStartShouldSetPanResponder: () => ref.current.lassoOn,
      onMoveShouldSetPanResponder: () => ref.current.lassoOn,
      onPanResponderTerminationRequest: () => false,
      onPanResponderGrant: e => {
        const [x, y] = (from.current = [e.nativeEvent.locationX, e.nativeEvent.locationY]);
        setBox({ x0: x, y0: y, x1: x, y1: y });
      },
      onPanResponderMove: (_e, g) => {
        const [x, y] = from.current;
        setBox({ x0: Math.min(x, x + g.dx), y0: Math.min(y, y + g.dy), x1: Math.max(x, x + g.dx), y1: Math.max(y, y + g.dy) });
      },
      onPanResponderRelease: (_e, g) => {
        const cur = ref.current, [x, y] = from.current;
        const between = (v: number, a: number, b: number) => v * cur.k >= Math.min(a, b) && v * cur.k <= Math.max(a, b);
        setSel(cur.pts.flatMap((p, j) => (between(p[0], x, x + g.dx) && between(p[1], y, y + g.dy) ? [j] : [])));
        setBox(null);
      },
      onPanResponderTerminate: () => setBox(null),
    }),
  ).current;
  const d = lay.d * k;
  return (
    <View>
      <Text style={styles.tabHint}>
        {'This box is the whole screen. Drag each button where you want it. An X means the button is turned off; you can still place it.\n' +
          '• Lasso: drag a box around buttons, or tap them, then drag them as a group.\n' +
          '• Magnet: buttons snap together when they are close. For the edges of the screen, use Magnet in the Settings tab.'}
      </Text>
      <Toggle
        label="Connect buttons"
        hint="Buttons that touch share one outline and drag together. To separate them, hold one and pull another away with a second finger or, on the note, the pen."
        value={!!s.freeJoin}
        onChange={v => updateSettings({ freeJoin: v })}
      />
      <View style={{ flexDirection: 'row', alignItems: 'center', paddingHorizontal: 16, paddingTop: 8 }}>
        <Pressable
          style={[styles.udCount, lassoOn && styles.udCountOn]}
          onPress={() => {
            setLassoOn(!lassoOn);
            if (lassoOn) setSel([]);
          }}>
          <Text style={styles.rotateText}>Lasso{lassoOn ? ` (on${sel.length ? `, ${sel.length} selected` : ''})` : ''}</Text>
        </Pressable>
        <Pressable
          style={[styles.udCount, magnet.buttons && styles.udCountOn]}
          onPress={() => {
            updateSettings({ buttonMagnet: !magnet.buttons });
          }}>
          <Text style={styles.rotateText}>Magnet{magnet.buttons ? ' (on)' : ''}</Text>
        </Pressable>
      </View>
      <View style={{ flexDirection: 'row', alignItems: 'flex-start', justifyContent: 'space-between', paddingLeft: 24, paddingRight: 4 }}>
        <View style={[styles.udArea, { borderRadius: 4, width: lay.w * k + 2.4, height: lay.h * k + 2.4 }]} {...areaResponder.panHandlers}>
          {lay.t ? <View pointerEvents="none" style={{ position: 'absolute', left: 0, right: 0, top: lay.t * k - 1, height: 1, backgroundColor: '#8c8c8c' }} /> : null}
          <FreeOutline pts={pts.filter((_, i) => on.has(FREE_IDS[i]))} k={k} l={lay} />
          {FREE_IDS.map((id, i) => (
            <View
              key={id}
              hitSlop={4}
              {...handlers(i)}
              style={[
                styles.udBtn,
                {
                  left: pts[i][0] * k - d / 2,
                  top: pts[i][1] * k - d / 2,
                  width: d,
                  height: d,
                  borderRadius: d / 2,
                  backgroundColor: BTN_FILL[id] ?? '#fff',
                  borderWidth: drag?.group.includes(i) || sel.includes(i) ? 3 : 1.2,
                  borderStyle: sel.includes(i) ? 'dashed' : 'solid',
                },
              ]}>
              <Text style={{ fontSize: d * 0.55, lineHeight: d * 0.72, color: '#000' }}>{id}</Text>
              {on.has(id) ? null : (
                <>
                  <View style={[styles.udX, { height: 1.8, width: d * 0.95, transform: [{ rotate: '45deg' }] }]} />
                  <View style={[styles.udX, { height: 1.8, width: d * 0.95, transform: [{ rotate: '-45deg' }] }]} />
                </>
              )}
            </View>
          ))}
          {box ? (
            <View pointerEvents="none" style={[styles.udLasso, { left: box.x0, top: box.y0, width: box.x1 - box.x0, height: box.y1 - box.y0 }]} />
          ) : null}
        </View>
        <LayoutCards
          slots={s.freeSlots ?? [null, null]}
          fixed={{ label: 'Default', layout: defaultFree(lay.w, lay.h, lay.d, lay.s, lay.t) }}
          tileW={tileW}
          now={lay}
          same={(a, b) => !!a && sameFree(freeLayoutOf(s, a), b)}
          picture={(l, w, h) => <FreeMini s={s} layout={l} w={w} h={h} />}
          onSlots={freeSlots => updateSettings({ freeSlots })}
          onLoad={l => updateSettings({ freeLayout: l })}
        />
      </View>
    </View>
  );
}

/**
 * Preview under the shape tiles: how the shape looks with 3 to 7 buttons (in its current
 * turn). Automatic: a grid, one row each for the shape it uses in the middle, along an edge and in
 * a corner (Normal or Alternate). The column for your own number of buttons gets a thick border.
 */
function ShapePreview({ s }: { s: Settings }) {
  const n = toolCount(s);
  const fewest = Math.max(1, toolsOn(s).length);
  const at = s.autoTurn ?? 0; // Automatic preview turn
  const rows: { label: string; key: (k: number) => string }[] =
    s.shapeChoice === 'auto'
      ? s.autoAlt
        ? [
            { label: 'Middle', key: k => `diamondWide_${at}_${extrasFor(s, k)}` },
            { label: 'Edge', key: k => `tetris_${at}_${extrasFor(s, k)}` },
            { label: 'Corner', key: k => `l_${at}_${extrasFor(s, k)}` },
          ]
        : [
            { label: 'Middle', key: k => `diamond_${at}_${extrasFor(s, k)}` },
            { label: 'Edge', key: k => `line_${at}_${extrasFor(s, k)}` },
            { label: 'Corner', key: k => `corner_${at}_${extrasFor(s, k)}` },
          ]
      : [{ label: '', key: k => `${s.shapeChoice}_${s.shapeTurn}_${extrasFor(s, k)}` }];
  const auto = s.shapeChoice === 'auto';
  const size = auto ? 100 : 130;
  return (
    <View>
      <Section title={auto ? `Preview: Automatic (${s.autoAlt ? 'Alternate' : 'Normal'})` : 'Preview'} />
      {rows.map(r => (
        <View key={r.label || 'one'} style={styles.previewRow}>
          {auto ? <Text style={styles.previewLabel}>{r.label}</Text> : null}
          {[0, 1, 2, 3, 4].map(i => fewest + i).filter(k => k <= toolsOn(s).length + 4).map(k => {
            const pic = toolsOn(s).length === 3 ? SHAPE_PICTURES[r.key(k)] : null;
            return (
              <View key={k} style={[styles.previewCell, k === n && styles.previewCellOn]}>
                <View style={{ width: size, height: size, alignItems: 'center', justifyContent: 'center' }}>
                  {pic ? (
                    <Image source={{ uri: pic.uri }} style={{ width: pic.w, height: pic.h, maxWidth: size, maxHeight: size }} resizeMode="contain" />
                  ) : (
                    <ShapeDrawing s={s} shape={r.key(k)} w={size} h={size} />
                  )}
                </View>
                <Text style={styles.previewText}>{k === 1 ? '1 button' : `${k} buttons`}</Text>
              </View>
            );
          })}
        </View>
      ))}
    </View>
  );
}

// ------------------------------------------------------------------ custom buttons

// Alphabetical, Off first.
const CUSTOM_ACTIONS: { value: CustomAction | 'off'; label: string }[] = [
  { value: 'off', label: 'Off' },
  { value: 'backPage', label: 'Back (previous page you were on)' },
  { value: 'eraser', label: 'Eraser' },
  { value: 'favorite', label: 'Favorite slot' },
  { value: 'firstPage', label: 'First page' },
  { value: 'insert', label: 'Insert (file, page, shape, sticker or text box)' },
  { value: 'lastPage', label: 'Last page' },
  { value: 'magwrite', label: 'MagWrite (open/close)' },
  { value: 'nextPage', label: 'Next page' },
  { value: 'prevPage', label: 'Previous page' },
  { value: 'quickTap', label: 'Quick Tap (tap or write a symbol)' },
  { value: 'rotate', label: 'Rotate toolbar' },
];

/** What a tap on the Insert button does. Alphabetical. */
const INSERT_KINDS: { value: InsertKind; label: string }[] = [
  { value: 'all', label: 'Insert menu (all the options)' },
  { value: 'file', label: 'File' },
  { value: 'page', label: 'Page' },
  { value: 'shape', label: 'Shape' },
  { value: 'sticker', label: 'Sticker' },
  { value: 'textBox', label: 'Text box' },
];

/**
 * One custom button's settings: on/off, what it does, and its eraser or favorite slot. Shown in a column
 * a third of the screen wide, so text takes the whole width and buttons go below it (ChoiceGrid, stacked).
 */
function CustomEditor({ s, index }: { s: Settings; index: number }) {
  const c = s.customButtons[index];
  const [error, setError] = useState(false);
  useEffect(() => {
    if (toolCount(s) > 1) setError(false);
  }, [s]);
  const set = (patch: Partial<CustomButton>) => {
    const list = s.customButtons.map((b, i) => (i === index ? { ...b, ...patch } : b));
    updateSettings({ customButtons: list });
  };
  return (
    <View>
      <Dropdown
        label={`Custom button ${index + 1}`}
        options={CUSTOM_ACTIONS}
        value={c.enabled ? c.action : 'off'}
        onChange={v => {
          const last = v === 'off' && c.enabled && toolCount(s) <= 1;
          setError(last);
          if (!last) set(v === 'off' ? { enabled: false } : { enabled: true, action: v });
        }}
      />
      {error && toolCount(s) <= 1 ? <Text style={[styles.tabHint, { color: '#000', fontWeight: 'bold' }]}>{ONE_BUTTON}</Text> : null}
      {c.enabled ? (
        <>
          {c.action === 'eraser' ? (
            <ChoiceGrid
              label="Eraser"
              options={[
                { value: 'region' as const, label: 'Region' },
                { value: 'spot' as const, label: 'Spot' },
                { value: 'stroke' as const, label: 'Stroke' },
              ]}
              value={c.eraser}
              onChange={v => set({ eraser: v })}
            />
          ) : null}
          {c.action === 'favorite' ? (
            <ChoiceGrid
              label="Favorite slot"
              hint="Uses whichever pen is saved in that slot of the pen panel's favorites."
              options={[0, 1, 2, 3, 4].map(i => ({ value: String(i), label: String(i + 1) }))}
              value={String(c.slot)}
              onChange={v => set({ slot: Number(v) })}
            />
          ) : null}
          {c.action === 'backPage' ? (
            <Text style={styles.tabHint}>Goes back to the last page you were on, even in another note. Tap again to return.</Text>
          ) : null}
          {c.action === 'insert' ? (
            <>
              <Dropdown
                label="A tap inserts"
                hint="For all the options, tap the small square on the button, or hold the pen on it, slide to one and lift."
                options={INSERT_KINDS}
                value={c.insert ?? 'file'}
                onChange={v => set({ insert: v })}
              />
              <Text style={styles.tabHint}>
                File: a picture, PDF page, note page, .txt or .docx. Page: a new one after this, with its template if possible. Text box: deleted if you leave it empty. NOTE's undo takes off a picture; Remove last insert, in the eraser panel, takes off handwriting.
              </Text>
            </>
          ) : null}
          {c.action === 'quickTap' ? (
            <Text style={styles.tabHint}>A clear space on the toolbar: tap it or write a symbol in it with the pen. Set it up in the Quick Tap tab.</Text>
          ) : null}
          {c.action === 'rotate' ? (
            <Text style={styles.tabHint}>Each tap is a quarter turn. The Automatic shape jumps to the other side instead when it's at an edge or corner.</Text>
          ) : null}
        </>
      ) : null}
    </View>
  );
}

/** A label and hint above a wrapping set of choice buttons (for long lists). */
/**
 * A pull-down menu: a box with the current choice and an arrow. Tapping it opens the list just
 * below (inside the page, which shows reliably on e-ink); tapping a choice picks it and closes it.
 */
function Dropdown<T extends string>({
  label,
  hint,
  options,
  value,
  onChange,
  disabled,
  beside,
  noLine,
}: {
  label: string;
  hint?: string;
  options: { value: T; label: string }[];
  value: T;
  onChange: (v: T) => void;
  disabled?: boolean; // grayed out and can't be changed
  beside?: React.ReactNode; // its Quick use switch: then it's all on one line, under ColumnHeads
  noLine?: boolean;
}) {
  const [opened, setOpen] = useState(false);
  const open = opened && !disabled;
  const current = options.find(o => o.value === value)?.label ?? '';
  return (
    <View style={[styles.rowBlock, beside ? { paddingVertical: 9 } : null, noLine && { borderBottomWidth: 0 }, disabled && { opacity: 0.4 }]}>
      {beside ? (
        <View style={{ flexDirection: 'row', alignItems: 'center' }}>
          <View style={{ flex: 1, paddingRight: 14 }}>
            <Text style={styles.label}>{label}</Text>
            {hint ? <Hint text={hint} /> : null}
          </View>
          <Pressable style={[styles.dropBox, { width: PICK_W, marginTop: 0, paddingVertical: 8 }]} disabled={disabled} onPress={() => setOpen(!open)}>
            <Text style={[styles.dropText, { flex: 1 }]} numberOfLines={1}>{current}</Text>
            <Text style={styles.dropText}>{open ? '\u25B2' : '\u25BC'}</Text>
          </Pressable>
          <View style={{ width: QUICK_W, alignItems: 'flex-end' }}>{beside}</View>
        </View>
      ) : (
        <>
          <Text style={styles.label}>{label}</Text>
          {hint ? <Hint text={hint} /> : null}
          <Pressable style={styles.dropBox} disabled={disabled} onPress={() => setOpen(!open)}>
            <Text style={styles.dropText}>{current}</Text>
            <Text style={styles.dropText}>{open ? '\u25B2' : '\u25BC'}</Text>
          </Pressable>
        </>
      )}
      {open ? (
        <View style={[styles.dropList, beside ? { width: PICK_W, alignSelf: 'flex-end', marginRight: QUICK_W } : null]}>
          {options.map((o, i) => (
            <Pressable
              key={o.value}
              style={[styles.dropItem, i > 0 && styles.dropItemLine, o.value === value && styles.segOn]}
              onPress={() => {
                setOpen(false);
                onChange(o.value);
              }}>
              <Text style={[styles.dropText, o.value === value && styles.segTextOn]}>{o.label}</Text>
            </Pressable>
          ))}
        </View>
      ) : null}
    </View>
  );
}

function ChoiceGrid<T extends string>({
  label,
  hint,
  options,
  value,
  onChange,
}: {
  label: string;
  hint?: string;
  options: { value: T; label: string }[];
  value: T;
  onChange: (v: T) => void;
}) {
  return (
    <View style={styles.rowBlock}>
      <Text style={styles.label}>{label}</Text>
      {hint ? <Hint text={hint} /> : null}
      <View style={styles.grid}>
        {options.map(o => (
          <Pressable key={o.value} style={[styles.gridBtn, value === o.value && styles.segOn]} onPress={() => onChange(o.value)}>
            <Text style={[styles.segText, value === o.value && styles.segTextOn]}>{o.label}</Text>
          </Pressable>
        ))}
      </View>
    </View>
  );
}

const END_A: { value: Settings['endA']; label: string }[] = [
  { value: 'spot', label: 'Spot' },
  { value: 'stroke', label: 'Stroke' },
  { value: 'region', label: 'Region' },
];
/** The Eraser tab: what the pen's eraser end does on the page (src/eraserend.ts). */
function EraserTab({ s }: { s: Settings }) {
  const d = useEndDiag();
  return (
    <>
      <Section title="Pen's eraser end" />
      <Toggle
        label="Choose what the eraser end does"
        hint="Off: the tablet decides (Stroke in notes with real-time recognition, Spot in standard ones). On: your choice below."
        value={s.endOn}
        onChange={v => updateSettings({ endOn: v })}
      />
      <Choice
        label="Eraser end"
        hint="NOTE's undo works with these. They stay gray if the tablet's eraser setting can't be found."
        options={END_A}
        value={s.endA}
        onChange={v => updateSettings({ endA: v })}
        disabled={!s.endOn || d.found !== true}
      />
      {s.endOn && d.found !== true ? <Text style={styles.diag}>{d.found === null ? 'Looking for the eraser setting…' : "The tablet's eraser setting can't be found. A Supernote update may have changed it."}</Text> : null}
    </>
  );
}

/** Under a switch for something NOTE's undo can't take back, while Settings > Clipboard is off. */
function ClipAdvice({ s, what }: { s: Settings; what: string }) {
  if (s.clipNote) return null;
  return (
    <View style={[styles.rowBlock, { flexDirection: 'row', alignItems: 'center' }]}>
      <Text style={[styles.hint, { flex: 1, marginRight: 16 }]}>{`Recommended: turn the Multitool Clipboard on, to keep a copy you can put back. ${what}`}</Text>
      <Pressable style={styles.segBtn} onPress={() => updateSettings({ clipNote: true })}>
        <Text style={styles.label}>Turn on</Text>
      </Pressable>
    </View>
  );
}

/** The Clipboard tab: a button for the clipboard's screen, the switch for keeping it, and what relies on that (src/undoclip.ts, noteclip.ts). */
function ClipboardTab({ s }: { s: Settings }) {
  const [, again] = useState(0);
  useEffect(() => {
    const t = setInterval(() => again(n => n + 1), 1000);
    return () => clearInterval(t);
  }, []);
  return (
    <>
      <View style={[styles.rowBlock, { flexDirection: 'row' }]}>
        <Pressable style={[styles.segBtn, { marginLeft: 0 }]} onPress={openClipboard}>
          <Text style={styles.label}>Open clipboard</Text>
        </Pressable>
      </View>
      <Toggle
        label="Keep what's erased and cut"
        hint="Keeps what you erase, delete or cut, so you can put it back. It can miss headings, links, things on very full pages, and what you erase right after opening a page. What the Spot Eraser cut may come back whole."
        value={!!s.clipNote}
        onChange={v => updateSettings({ clipNote: v })}
      />
      {s.clipNote ? <Text style={styles.diag}>{`Now: ${noteClipDiag.state}`}</Text> : null}
      <Section title="What relies on it" />
      <Text style={styles.tabHint}>
        {'• Clear page: NOTE can\'t undo it, and Restore page only works until the plugin restarts.\n' +
          '• MagWrite: its undo ends when you close the zoom window or turn the page.\n' +
          '• Direct erase (a choice under Auto-erase tap spots, in Shortcuts > Pen tip): it resets NOTE\'s undo.\n' +
          '• Erase All, NOTE\'s erasers and lasso: for when NOTE\'s undo doesn\'t go back far enough.'}
      </Text>
      <Text style={styles.tabHint}>
        Leave it on unless you don't want copies of erased writing kept on this tablet, or the tablet gets slow. Turning it off doesn't empty the list; Clear all does.
      </Text>
    </>
  );
}

const DEFAULT_ERASERS: { value: Settings['defaultEraser']; label: string }[] = [
  { value: 'last', label: 'Last used' },
  { value: 'region', label: 'Region' },
  { value: 'spot', label: 'Spot' },
  { value: 'stroke', label: 'Stroke' },
];

const MOVE_MODES: { value: Settings['moveMode']; label: string }[] = [
  { value: 'drag', label: 'Drag' },
  { value: 'locked', label: 'Locked' },
  { value: 'longPress', label: 'Long press' },
];

const SIZES: { value: SizeLevel; label: string }[] = [
  { value: 0, label: 'Small' },
  { value: 1, label: 'Medium' },
  { value: 2, label: 'Large' },
];

/** Scrolling on e-ink: little coasting after the finger lifts, so there are fewer redraws. */
const SCROLL_PROPS = { decelerationRate: 'fast' as const, overScrollMode: 'never' as const };

/** The plugin's screen: Settings, or a short permission request when opened just for that. */
export default function App(): React.JSX.Element {
  const [asking, setAsking] = useState(() => takePermissionAsk());
  useEffect(
    () =>
      onPermissionAsk(() => {
        if (takePermissionAsk()) setAsking(true);
      }),
    [],
  );
  const [inserting, setInserting] = useState(insertScreenOn);
  useEffect(() => onInsertScreen(setInserting), []);
  const [clipboard, setClipboard] = useState(clipScreenOn);
  useEffect(() => onClipScreen(setClipboard), []);
  // Set once this screen was opened only to ask for permissions: it closes when that's done.
  const onlyAsked = useRef(false);
  const asked = useCallback(() => {
    onlyAsked.current = true;
    setAsking(false);
  }, []);
  if (asking) return <PermissionScreen onDone={asked} />;
  // Over Settings, not instead of it: Settings starting anew would count as Settings being open.
  return (
    <View style={{ flex: 1 }}>
      <SettingsScreen closing={onlyAsked.current} />
      {inserting ? <InsertScreen /> : null}
      {clipboard ? <ClipScreen /> : null}
    </View>
  );
}

/** Covers Settings whenever Insert brings the plugin screen up. Cancel always leads back to the note. */
function InsertScreen(): React.JSX.Element {
  return (
    <View style={[styles.root, StyleSheet.absoluteFill]}>
      <View style={styles.titleBar}>
        <Text style={styles.title}>Insert</Text>
        <View style={{ flex: 1 }} />
        <Pressable style={styles.close} onPress={cancelInsert}>
          <Text style={styles.closeText}>Cancel</Text>
        </Pressable>
      </View>
      <Text style={styles.permText}>Opening the file chooser…</Text>
    </View>
  );
}

/** What the log file gets besides the start and the system log (ToolbarLog.java): how things are set, and no names or drawings. */
async function logText(s: Settings): Promise<string> {
  const set = Object.entries(s).filter(([, v]) => typeof v === 'boolean' || typeof v === 'number').map(([k, v]) => `${k}=${v}`);
  const out = ['===== Settings =====', set.join(', '), `pen: ${JSON.stringify(s.lastPen)}, NOTE's: ${s.notePen ?? '?'}, eraser: ${s.eraserMode}`];
  out.push(`custom buttons: ${s.customButtons.map(c => (c.enabled ? c.action : 'off')).join(', ')}`);
  try {
    out.push('', '===== Pen, touch and side bar =====', await Toolbar.captureStats());
    out.push(`Can draw over other apps: ${await Toolbar.canDrawOverlays()}`);
  } catch (e) {
    out.push(`couldn't be read: ${String(e)}`);
  }
  return out.join('\n');
}

function LogFile({ s }: { s: Settings }): React.JSX.Element {
  const [said, setSaid] = useState('');
  return (
    <Fold id="settings:Help" title="Help" sum="Create debug log file">
      <View style={styles.row}>
        <View style={styles.rowText}>
          <Text style={styles.label}>Create debug log file</Text>
          <Text style={styles.hint}>
            If something doesn't work, send this file to the person who makes Multitool. Nothing is sent by itself.{'\n'}
            • In it: tablet model, system version, your Multitool settings, error messages, and what Multitool did and when.{'\n'}
            • Not in it: your writing, file names, symbols, passwords, accounts or the names of other apps.{'\n'}
            • Sensitive? It shows when you used the tablet, and an error message could hold something unexpected. It's plain
            text, so read it before you share it.{'\n'}
            • Where: the EXPORT folder, as Multitool-log-(date).txt. Get it by USB or by syncing EXPORT, then upload it.
          </Text>
          {said ? <Text style={styles.hint}>{said}</Text> : null}
        </View>
        <Pressable
          style={styles.segBtn}
          onPress={async () => {
            setSaid('Working on it…');
            setSaid(await saveLogFile(await logText(s)));
          }}>
          <Text style={styles.segText}>Create</Text>
        </Pressable>
      </View>
    </Fold>
  );
}

function PermissionScreen({ onDone }: { onDone: () => void }): React.JSX.Element {
  useEffect(() => {
    let live = true;
    (async () => {
      setSettingsOpen(true); // closing then counts as NOTE refreshing, so the toolbar keeps its tool
      await askMissingPermissions();
      if (!live) return;
      permissionAskDone();
      onDone();
      setSettingsOpen(false);
      PluginManager.closePluginView();
    })();
    return () => {
      live = false;
    };
  }, [onDone]);
  return (
    <View style={styles.root}>
      <View style={styles.titleBar}>
        <Text style={styles.title}>Multitool</Text>
      </View>
      <Text style={styles.permText}>
        The toolbar needs to read and change files for Select All, Erase All, Clear page and Insert. Please allow
        both when asked.{'\n\n'}
        Choose "Always allow" so you aren't asked again. This screen closes by itself.
      </Text>
    </View>
  );
}

// ------------------------------------------------------------------ Shortcuts

const CAPTURE_TOOLS: { value: CaptureTool; label: string }[] = (Object.keys(CAPTURE_TOOL_NAMES) as CaptureTool[]).map(v => ({
  value: v,
  label: CAPTURE_TOOL_NAMES[v],
}));

/**
 * Settings > Shortcuts (called Capture in the code): screen-wide gestures, seen by an
 * input monitor, switch NOTE's tool, whether the toolbar is shown or not (src/capture.ts).
 */
/** A number changed in steps by − and +. picture: shown under it. */
function Stepper({ label, hint, value, unit, limits, onChange, picture, disabled }: {
  label: string;
  hint: string;
  value: number;
  unit: (v: number) => string;
  limits: readonly [number, number, number]; // least, most, step
  onChange: (v: number) => void;
  picture?: React.ReactNode; // shown right under the buttons, so it's seen while pressing them
  disabled?: boolean; // all of it gray
}) {
  const [least, most, step] = limits;
  const button = (sign: string, v: number) => (
    <Pressable style={[styles.stepBtn, !disabled && (v < least || v > most) && { opacity: 0.4 }]} disabled={disabled || v < least || v > most} onPress={() => onChange(v)}>
      <Text style={styles.stepText}>{sign}</Text>
    </Pressable>
  );
  return (
    <View style={[styles.rowBlock, disabled && { opacity: 0.4 }]}>
      <View style={{ flexDirection: 'row', alignItems: 'center' }}>
        <View style={{ flex: 1, paddingRight: 16 }}>
          <Text style={styles.label}>{label}</Text>
          <Hint text={hint} />
        </View>
        <View style={{ alignItems: 'center' }}>
          <View style={{ flexDirection: 'row', alignItems: 'center' }}>
            {button('\u2212', value - step)}
            <Text style={styles.stepValue}>{unit(value)}</Text>
            {button('+', value + step)}
          </View>
          {picture}
        </View>
      </View>
    </View>
  );
}

const seconds = (ms: number) => `${(ms / 1000).toFixed(2)} s`;
const TRY_DOT = 3; // small: the taps can be set to be 0.25 mm (1.6 dp) apart

/** The pen tip's tap settings, and a small window to try them. */
function TapSettings({ s, off }: { s: Settings; off: boolean }) {
  const [taps, setTaps] = useState<Tap[]>([]); // the ones that count together so far
  const [said, setSaid] = useState('Tap here with the pen.');
  const [measured, setMeasured] = useState(' '); // the speed and distance, whether they counted or not
  const down = useRef<(Tap & { far: number }) | null>(null);
  const apart = s.tapMm * DP_PER_MM;
  useEffect(() => {
    setTaps([]);
    setSaid('Tap here with the pen.');
    setMeasured(' ');
  }, [s.tapMs, s.tapMm]);

  const tapped = (tap: Tap) => {
    const j = taps.length > 0 ? joinTaps(taps, tap, s) : null;
    if (!j || j.ms > 2000) {
      setTaps([tap]);
      setSaid('One tap');
      setMeasured('Tap again to see the speed and distance.');
      return;
    }
    if (taps.length >= 3) {
      setTaps([tap]);
      setSaid('One tap (a new count, after three)');
      setMeasured(`Speed: ${seconds(j.ms)}`);
      return;
    }
    // Every speed, and the farthest any two are apart.
    const all = [...taps, tap];
    const speeds = all.slice(1).map((t, i) => seconds(t.t - all[i].t)).join(', then ');
    const widest = Math.max(...all.slice(1).map((t, i) => joinTaps(all.slice(0, i + 1), t, s).mm));
    setMeasured(`Speed: ${speeds}. Distance: ${widest.toFixed(2)} mm`);
    if (j.slow || j.far) {
      setTaps([tap]);
      setSaid(`${taps.length === 2 ? 'Third tap not counted' : 'Not a double tap'}: ${[j.slow && 'too slow', j.far && 'too far apart'].filter(Boolean).join(' and ')}`);
    } else {
      setTaps(all);
      setSaid(all.length === 2 ? 'Double tap' : 'Triple tap');
    }
  };
  const dot = (x: number, y: number, key?: number) => (
    <View key={key} pointerEvents="none" style={[styles.tryDot, { left: x - TRY_DOT / 2, top: y - TRY_DOT / 2 }]} />
  );
  return (
    <Fold id="shortcuts:taps" title="Double and triple tap" sum={`${seconds(s.tapMs)}, ${s.tapMm.toFixed(2)} mm`}>
      <Stepper
        label="Time between taps"
        hint="The longest time between taps. Shorter: fewer dots in your writing count as taps."
        value={s.tapMs}
        unit={seconds}
        limits={TAPS.ms}
        disabled={off}
        onChange={v => updateSettings({ tapMs: v })}
      />
      <Stepper
        label="Distance between taps"
        hint="The farthest any two of the taps can be from each other. The dots below show it at real size."
        value={s.tapMm}
        unit={v => `${v.toFixed(2)} mm`}
        limits={TAPS.mm}
        disabled={off}
        onChange={v => updateSettings({ tapMm: v })}
        picture={
          <View style={{ height: 20, width: apart, marginTop: 6 }}>
            <View style={{ position: 'absolute', left: 0, top: 9.5, width: apart, height: 1, backgroundColor: '#999' }} />
            {dot(0, 10)}
            {dot(apart, 10)}
          </View>
        }
      />
      <Toggle
        label="Auto-erase tap spots"
        full
        hint="Erases the dots a double or triple tap leaves. A colon written that fast can go too. Turn this off if it interferes with undo or redo."
        value={s.tapErase !== false}
        disabled={off}
        onChange={v => updateSettings({ tapErase: v })}
        joined
      />
      <Toggle
        label="Direct erase"
        full
        hint="Erases the dots without showing NOTE's selection box. Warning: this resets NOTE's undo each time, so you can't undo anything from before the taps. Use at your own risk."
        value={s.tapDirect === true}
        disabled={off || s.tapErase === false}
        onChange={v => updateSettings({ tapDirect: v })}
        sub
      />
      {!off && s.tapErase !== false && s.tapDirect === true ? <ClipAdvice s={s} what="Direct erase resets NOTE's undo." /> : null}
      <View style={[styles.rowBlock, off && { opacity: 0.4 }]} pointerEvents={off ? 'none' : 'auto'}>
        <Text style={styles.label}>Try it</Text>
        <Text style={styles.hint}>Tap here as you would on a note. Each tap has to land inside every circle from the taps before it.</Text>
        <View
          style={styles.tryBox}
          onStartShouldSetResponder={() => true}
          onResponderTerminationRequest={() => false}
          onResponderGrant={({ nativeEvent: e }) => {
            down.current = { t: e.timestamp, x: e.locationX, y: e.locationY, far: 0 };
          }}
          onResponderMove={({ nativeEvent: e }) => {
            const d = down.current;
            if (d) d.far = Math.max(d.far, Math.hypot(e.locationX - d.x, e.locationY - d.y));
          }}
          onResponderRelease={({ nativeEvent: e }) => {
            const d = down.current;
            down.current = null;
            if (!d) return;
            if (e.timestamp - d.t < TAPS.longest && d.far < TAPS.still * DP_PER_MM) tapped({ t: d.t, x: d.x, y: d.y });
            else {
              setTaps([]);
              setSaid('That was a line or a press, not a tap.');
              setMeasured(' ');
            }
          }}
          onResponderTerminate={() => {
            down.current = null;
          }}>
          {taps.length < 3
            ? taps.map((t, i) => (
                <View key={`c${i}`} pointerEvents="none" style={{ position: 'absolute', left: t.x - apart, top: t.y - apart, width: 2 * apart, height: 2 * apart, borderRadius: apart, borderWidth: 1, borderColor: '#999' }} />
              ))
            : null}
          {taps.map((t, i) => dot(t.x, t.y, i))}
        </View>
        <Text style={[styles.label, { marginTop: 10 }]}>{said}</Text>
        <Text style={styles.label}>{measured}</Text>
      </View>
    </Fold>
  );
}

const ONE_BUTTON = 'At least 1 button must be turned on.';

/** Settings > Toolbar: which buttons are on it. The last one can't be turned off (custom buttons count too). */
function ToolbarButtons({ s }: { s: Settings }) {
  const [error, setError] = useState(false);
  useEffect(() => {
    if (toolCount(s) > 1) setError(false);
  }, [s]);
  const hidden = s.hiddenTools ?? [];
  const item = (label: string, on: boolean, set: (v: boolean) => void) => (
    <Pressable
      key={label}
      style={{ flexDirection: 'row', alignItems: 'center', marginTop: 12, marginRight: 36 }}
      onPress={() => {
        const last = on && toolCount(s) <= 1;
        setError(last);
        if (!last) set(!on);
      }}>
      <Text style={[styles.label, { marginRight: 12 }]}>{label}</Text>
      <View style={[styles.switch, on && styles.switchOn]}>
        <Text style={[styles.switchText, on && styles.switchTextOn]}>{on ? 'On' : 'Off'}</Text>
      </View>
    </Pressable>
  );
  const tool = (t: (typeof hidden)[number], label: string) =>
    item(label, !hidden.includes(t), v => updateSettings({ hiddenTools: v ? hidden.filter(x => x !== t) : [...hidden, t] }));
  return (
    <View style={styles.rowBlock}>
      <Text style={styles.label}>Toolbar buttons</Text>
      <Text style={styles.hint}>Turn each button on the toolbar on or off. Custom buttons have their own section below.</Text>
      <View style={{ flexDirection: 'row', flexWrap: 'wrap' }}>
        {tool('pen', 'Pen')}
        {tool('lasso', 'Lasso')}
        {tool('eraser', 'Eraser')}
        {item('Settings', s.showSettingsButton, v => updateSettings({ showSettingsButton: v }))}
      </View>
      {error && toolCount(s) <= 1 ? <Text style={[styles.label, { fontWeight: 'bold', marginTop: 12 }]}>{ONE_BUTTON}</Text> : null}
    </View>
  );
}

/** The Quick use switch beside a pull-down; ColumnHeads says what it is. */
function QuickUse({ on, disabled, gray, onPress }: { on: boolean; disabled: boolean; gray: boolean; onPress: () => void }) {
  return (
    <Pressable style={gray && { opacity: 0.4 }} disabled={disabled} onPress={onPress}>
      <View style={[styles.switch, on && styles.switchOn]}>
        <Text style={[styles.switchText, on && styles.switchTextOn]}>{on ? 'On' : 'Off'}</Text>
      </View>
    </Pressable>
  );
}

/** Settings > Shortcuts > Fingers > Symbols: symbols drawn on the page with fingers (src/fingersymbols.ts). */
function FingerSymbolSettings({ s, off }: { s: Settings; off: boolean }) {
  const [tried, setTried] = useState('');
  const [drawing, setDrawing] = useState(false); // a symbol: what's below it is hidden until it's saved or canceled
  useEffect(() => {
    const sub = onQuickPad(e => {
      if (e.name !== 'tryFingers') return;
      const r = readFingerSymbol(e.strokes, getSettings());
      setTried(r.known ? `${r.what}: ${ruleWords(r.rule)}` : r.what);
    });
    return () => sub.remove();
  }, []);
  const gray = off || !s.fingerSymbolsOn;
  return (
    <Fold id="shortcuts:Symbols" title="Symbols" sum={s.fingerSymbolsOn ? `On, ${s.fingerSymbols.length} saved` : 'Off'}>
      <Toggle
        full
        label="Symbols drawn with fingers"
        hint={
          'Hold three fingers together and draw anywhere on the page to switch to a tool or do an action. ' +
          "Why three: NOTE already uses one finger to turn pages and two for its eraser or lasso, and that can't be turned off. " +
          '' +
          "A single straight line can't be a symbol: set those under Swipes."
        }
        value={s.fingerSymbolsOn}
        disabled={off}
        onChange={v => updateSettings({ fingerSymbolsOn: v })}
      />
      <View style={gray && { opacity: 0.4 }} pointerEvents={gray ? 'none' : 'auto'}>
        <SymbolList symbols={s.fingerSymbols} onChange={fingerSymbols => updateSettings({ fingerSymbols })} fingers onDrawing={setDrawing} />
        {drawing ? null : (
          <>
            <Stepper
              label="Wait before reading a symbol"
              hint="How long to wait for another line after you lift your fingers."
              value={s.fingerPauseMs}
              unit={seconds}
              limits={QUICK_TIMES.pause}
              onChange={v => updateSettings({ fingerPauseMs: v })}
            />
            <View style={styles.rowBlock}>
              <Text style={styles.label}>Try it</Text>
              <Text style={styles.hint}>Draw in the box with three fingers. It shows what it read, without doing it.</Text>
              <View style={{ flexDirection: 'row', marginTop: 10 }}>
                <View style={styles.drawBox}>
                  <QuickPad mode="fingers" name="tryFingers" style={screenShape(FINGER_BOX)} />
                </View>
                <Text style={[styles.label, { flex: 1, marginLeft: 20 }]}>{tried || ' '}</Text>
              </View>
            </View>
          </>
        )}
      </View>
    </Fold>
  );
}

/** A shortcut's name in the list: "If double tap, switch to" is Double tap. */
function shortName(label: string) {
  const t = label.replace(/^If /, '').replace(/, switch to$/, '');
  return t[0].toUpperCase() + t.slice(1);
}

/** What else to know about a section of Shortcuts. */
const SECTION_NOTES: Record<string, string> = {
  tip: ' Taps leave ink; Auto-erase tap spots, below, removes it.',
  eraser: ' With Quick use, the tool before comes back once the eraser end leaves the screen.',
  sidebar: ' Supernote keeps its own swipes there (undo, redo, refresh and its side menu).',
};

const USED_BY = {
  toolbar: 'In use: it shows and hides the toolbar (Settings tab).',
  MagWrite: 'In use: it opens or closes MagWrite (MagWrite tab).',
};

/** Under "Multitool shortcuts" while it's on: other plugins one gesture may set off too. Nothing when there are none. */
function OtherPluginsNote() {
  const [text, setText] = useState('');
  useEffect(() => {
    let gone = false;
    const look = () => otherPlugins().then(o => gone || setText(pluginWarning(o)));
    look();
    // Again now and then: a plugin may have been turned on or off meanwhile.
    const t = setInterval(look, 15000);
    return () => {
      gone = true;
      clearInterval(t);
    };
  }, []);
  if (!text) return null;
  return (
    <View style={styles.pluginNote}>
      <Text style={styles.pluginNoteText}>{text}</Text>
    </View>
  );
}

/** The warning before all shortcuts are reset, over the whole Settings screen. */
function ResetBox({ close }: { close: () => void }) {
  return (
    <View style={[StyleSheet.absoluteFill, styles.askBack]}>
      <View style={styles.askBox}>
        <Text style={styles.askTitle}>Reset all shortcuts?</Text>
        <Text style={styles.askText}>
              Sets every shortcut to Off and turns off all the shortcut sections. Your finger symbols keep their drawings, but no longer do anything. This can't be undone.
            </Text>
        <View style={styles.askRow}>
          <Pressable style={styles.askBtn} onPress={close}>
            <Text style={styles.askBtnText}>Cancel</Text>
          </Pressable>
          <Pressable
            style={[styles.askBtn, { backgroundColor: '#000' }]}
            onPress={() => {
              resetShortcuts();
              close();
            }}>
            <Text style={[styles.askBtnText, { color: '#fff' }]}>Yes, reset all</Text>
          </Pressable>
        </View>
      </View>
    </View>
  );
}

function CaptureTab({ s, askReset }: { s: Settings; askReset: () => void }) {
  const [stats, setStats] = useState('Input monitor: not read yet');
  const sub = CAPTURE_SUBS.find(t => t.key === s.captureSub) ?? CAPTURE_SUBS[0];
  useEffect(() => {
    const read = () => Toolbar.captureStats().then(setStats, () => {});
    read();
    const t = setInterval(read, 2000);
    return () => clearInterval(t);
  }, []);
  const experimental = experimentalOn(s, sub.key);
  const off = !sectionOn(s, sub.key); // the whole section: gray, its choices still showing
  const risky = CAPTURE_EVENTS.filter(c => c.risky && sub.groups.includes(c.group));
  /** The Quick use switch beside a shortcut. Gray while the shortcut is Off (nothing to go back from). */
  const quickUse = (id: string, rowOff: boolean) => {
    const on = isQuick(s, id), none = rowOff || captureRule(s, id, true) === 'off';
    return <QuickUse on={on} disabled={none} gray={none && !rowOff} onPress={() => updateSettings({ captureQuick: { ...(s.captureQuick ?? {}), [id]: !on } })} />;
  };
  const setCount = (l: typeof CAPTURE_EVENTS) => {
    const n = l.filter(c => captureRule(s, c.id, true) !== 'off').length;
    return n === 0 ? 'None set' : `${n} of ${l.length} set`;
  };
  const shortcut = (c: (typeof CAPTURE_EVENTS)[number], disabled: boolean) => {
    const inUse = usedBy(s, c.id);
    const gray = disabled || !!inUse;
    return (
      <Dropdown
        key={c.id}
        label={shortName(c.label)}
        hint={inUse ? USED_BY[inUse] : c.hint || undefined}
        options={CAPTURE_TOOLS}
        value={captureRule(s, c.id, true)}
        disabled={gray}
        beside={quickUse(c.id, gray)}
        onChange={v => updateSettings({ captureMap: { ...(s.captureMap ?? {}), [c.id]: v } })}
      />
    );
  };
  return (
    <View>
      <View style={styles.row}>
        <View style={styles.rowText}>
          <Text style={styles.label}>Reset all shortcuts</Text>
          <Text style={styles.hint}>Turns off every shortcut and section. It asks first.</Text>
        </View>
        <Pressable style={styles.segBtn} onPress={askReset}>
          <Text style={styles.segText}>Reset all…</Text>
        </Pressable>
      </View>
      <Toggle
        label="Multitool shortcuts"
        value={!!s.captureOn}
        onChange={v => updateSettings({ captureOn: v })}
      />
      {s.captureOn ? <OtherPluginsNote /> : null}
      <View style={styles.row}>
        <View style={styles.rowText}>
          <Text style={styles.label}>Quick use toggle</Text>
          <Text style={styles.hint}>Quick use: after one use, the pen goes back to the tool before. This sets it for every shortcut at once.</Text>
        </View>
        <View style={styles.segment}>
          {[true, false].map(on => (
            <Pressable key={String(on)} style={styles.segBtn} onPress={() => setAllQuick(on)}>
              <Text style={styles.segText}>{on ? 'All on' : 'All off'}</Text>
            </Pressable>
          ))}
        </View>
      </View>
      {/not available/.test(stats) ? <Text style={styles.diag}>Shortcuts can't notice gestures on this tablet.</Text> : null}
      <View style={styles.subBar}>
        {CAPTURE_SUBS.map((t, i) => (
          <Pressable
            key={t.key}
            style={[styles.subBtn, i > 0 && styles.tabDivider]}
            onPress={() => updateSettings({ captureSub: t.key })}>
            <Text style={[styles.subText, sub.key === t.key && styles.subTextOn]}>{t.title}</Text>
          </Pressable>
        ))}
      </View>
      {(
        <View key={`${sub.key}${off}`}>
          {sub.key === 'eraser' ? (
            <Text style={styles.tabHint}>Note: these shortcuts don't change what the stylus eraser does; the Eraser tab does that. They switch the tool the pen is using.</Text>
          ) : null}
          <Toggle
            label={`${sub.title} shortcuts`}
            hint={`Turns this whole section on or off. What's set below is kept.${SECTION_NOTES[sub.key] ?? ''}`}
            full
            value={!off}
            onChange={v => updateSettings({ captureOff: { ...(s.captureOff ?? {}), [sub.key]: !v } })}
          />
          {sub.groups.map(g => {
            const list = CAPTURE_EVENTS.filter(c => c.group === g && !c.risky);
            return list.length === 0 ? null : (
              <Fold key={g} id={`shortcuts:${g}`} title={groupTitle(g)} open={sub.groups.length < 3} sum={setCount(list)}>
                <ColumnHeads />
                {list.map(c => shortcut(c, off))}
              </Fold>
            );
          })}
          {sub.key === 'tip' ? <TapSettings s={s} off={off} /> : null}
          {sub.key === 'fingers' ? <FingerSymbolSettings s={s} off={off} /> : null}
          {risky.length > 0 ? (
            <Fold id={`shortcuts:risky:${sub.key}`} title="Experimental" sum={experimental ? `On, ${setCount(risky).toLowerCase()}` : 'Off'}>
            <Toggle
              label="Use experimental shortcuts"
                full
              hint="Easier to set off by accident, and may get in the way of how the tablet normally works. Use with caution."
              value={experimental}
              disabled={off}
              onChange={v => updateSettings({ captureExperimental: { ...(s.captureExperimental ?? {}), [sub.key]: v } })}
            />
            <ColumnHeads />
            {risky.map((c, i) => (
              <View key={c.id}>
                {sub.key === 'sidebar' && risky[i - 1]?.group !== c.group ? <Section title={c.group} /> : null}
                {shortcut(c, off || !experimental)}
                {c.id === 'eraserNear' ? (
                  <Stepper
                    label="Time held close"
                    hint="How long to hold the eraser end near the screen, without touching, before it switches."
                    value={s.eraserNearMs}
                    unit={v => (v > 0 ? seconds(v) : 'At once')}
                    limits={[0, 2000, 250]}
                    disabled={off || !experimental || captureRule(s, c.id, true) === 'off'}
                    onChange={v => updateSettings({ eraserNearMs: v })}
                  />
                ) : null}
              </View>
            ))}
            </Fold>
          ) : null}
        </View>
      )}
      <View style={{ height: 40 }} />
    </View>
  );
}

/** Settings > MagWrite: write big in a box, small on the page (src/magwrite.ts). */
function MagWriteTab({ s }: { s: Settings }) {
  return (
    <View>
      <Toggle label="MagWrite" hint="Write big in a zoom window, and it lands small on the page. Also turns on its custom button and the finger gestures below." value={!!s.magOn} onChange={v => updateSettings({ magOn: v })} />
      {s.magOn ? <ClipAdvice s={s} what="NOTE's undo can't bring back what you erase in the zoom window." /> : null}
      <Toggle
        label="Three fingers"
        hint="Spread three fingers to open MagWrite there. Pinch them to close it."
        value={s.magThree !== false}
        onChange={v => updateSettings({ magThree: v })}
      />
      <Toggle
        label="Two fingers"
        hint="The same with two fingers. NOTE may use two-finger pinches itself."
        value={!!s.magTwo}
        onChange={v => updateSettings({ magTwo: v })}
      />
      <Choice
        label="Zoom window height"
        hint="The S, M or L button on the zoom window changes this too."
        options={[
          { value: '0', label: 'Small' },
          { value: '1', label: 'Medium' },
          { value: '2', label: 'Large' },
        ]}
        value={String(s.magSize ?? 1)}
        onChange={v => updateSettings({ magSize: Number(v) as 0 | 1 | 2 })}
      />
      <Fold id="magwrite:how" title="How to use it">
        <Text style={[styles.tabHint, { paddingBottom: 14 }]}>
          {'• Frame: drag it, by its tab or anywhere inside, to where you want to write.\n' +
            '• Zoom window: write in it with the pen, and it lands in the frame, smaller. It moves out of the frame\'s way by itself.\n' +
            '• Its buttons, for a finger or the pen: move, up a row, left, right, new row, Pen (tap or hold), pen size, undo, redo, zoom, height (S, M or L), horizontal or vertical, close.\n' +
            '• Pen size: a thick line magnifies the pen with the page. A thin line keeps its real size, so it comes out thinner on the page.\n' +
            '• Undo and redo: for what you do in the zoom window, until you close it or turn the page. NOTE\'s own undo doesn\'t cover that.\n' +
            '• To open it: a MagWrite custom button (Settings tab) or the finger gestures above.'}
        </Text>
      </Fold>
      <Text style={styles.tabHint}>
        {'The zoom window\'s Pen button: tap to switch between the pen and your last tool, hold to choose one. They work on the current layer.\n' +
          '• Lasso: circle handwriting or shapes, then drag them, or tap Copy or Delete. Tap beside them to let go.\n' +
          '• Spot: erases only where you rub.\n' +
          '• Stroke: erases every stroke you touch, whole.\n' +
          '• Region: erases every stroke you circle or touch, whole.\n' +
          '• Spot-region: erases only what\'s inside the circle.\n' +
          'The erasers take handwriting only. The stylus button is always Region, and the pen\'s eraser end works as it does on the page.'}
      </Text>
    </View>
  );
}

/** What a tap or symbol does: the pull-down, with its Quick use switch (gray unless it's a tool). */
function QuickRuleRow({ label, rule, inRow, onChange }: {
  label: string;
  rule: QuickRule;
  inRow?: boolean; // part of a row that has its own line under it
  onChange: (r: QuickRule) => void;
}) {
  const tool = isTool(rule.action), on = tool && !!rule.once;
  return (
    <Dropdown
      label={label}
      noLine={inRow}
      options={QUICK_ACTIONS}
      value={rule.action}
      beside={<QuickUse on={on} disabled={!tool} gray={!tool} onPress={() => onChange({ ...rule, once: !on })} />}
      onChange={(v: QuickAction) => onChange({ ...rule, action: v })}
    />
  );
}

/** A box in the screen's own shape, this much of its height: finger symbols are drawn on the whole page. */
function screenShape(part: number) {
  const { width, height } = Dimensions.get('window');
  return { width: Math.round(width * part), height: Math.round(height * part) };
}
const MATCH_HINT = 'on: each line has to go the way you drew it, left to right or right to left. Off: only the shape counts.';
const ALL_GOOD = 'All three look good.';
const FINGER_BOX = 0.7; // room for three fingers to draw in, and all of it in view at once
const FINGER_SHOWN = 0.16; // each of the three drawings, beside it
const DRAW_BOX = 130; // dp: about 20 mm, big enough to write in comfortably
const NO_LINES: Drawing[] = [[], [], []];

/** Symbols the user draws and saves, each with what it does: Quick Tap's, and the ones drawn on the page with fingers. */
function SymbolList({ symbols, onChange, how, fingers, onDrawing }: {
  symbols: QuickSymbol[];
  onChange: (l: QuickSymbol[]) => void;
  how?: string; // the way to write them, with the pen
  fingers?: boolean; // drawn with three fingers instead, one after the other in a big box
  onDrawing?: (on: boolean) => void; // a symbol is being drawn, or not anymore
}) {
  // The symbol being drawn: a new one (id 0), or a saved one drawn again.
  const [draft, setDraft] = useState<{ id: number; lines: Drawing[]; rule: QuickRule; directed: boolean } | null>(null);
  useEffect(() => {
    const sub = onQuickPad(e => {
      if (!e.name.startsWith('draw')) return;
      const lines = JSON.parse(e.strokes) as Drawing;
      setDraft(d => {
        if (!d) return d;
        const at = e.name === 'drawFingers' ? d.lines.findIndex(l => l.length === 0) : Number(e.name.slice(4));
        return { ...d, lines: d.lines.map((l, i) => (i === at ? lines : l)) };
      });
    });
    return () => sub.remove();
  }, []);
  const drawing = !!draft;
  useEffect(() => {
    onDrawing?.(drawing);
    return () => onDrawing?.(false); // the section was folded meanwhile
  }, [drawing]);
  const change = (id: number, patch: Partial<QuickSymbol>) => onChange(symbols.map(q => (q.id === id ? { ...q, ...patch } : q)));

  const all = draft ? draft.lines.every(l => l.length > 0) : false;
  const small = draft ? draft.lines.some(l => l.length > 0 && tooSmall(l)) : false;
  const others = symbols.filter(q => q.id !== draft?.id);
  const alike = draft && all && !small ? tooAlike(draft.lines, others, draft.directed) : -1;
  const mixed = !!draft && draft.directed && all && !small && !oneDirection(draft.lines);
  const drawn = draft ? draft.lines.filter(l => l.length > 0).length : 0;
  const count = `${drawn} of 3 drawn.`;
  let note = fingers ? count : 'Draw the symbol once in each box.';
  // Three-finger swipes have their own settings: a symbol can't be one.
  const swipes = draft && fingers ? draft.lines.map(l => (l.length > 0 ? standardSwipe(l) : '')) : [];
  const swiped = swipes.filter(w => w).length;
  if (swiped > 0 && swiped === drawn) {
    const way = swipes.find(w => w);
    note = `Error: this symbol is already in the standard swipe settings (swipe ${way}). Set it under Swipes, or clear it and draw another.`;
  } else if (swiped > 0) {
    const i = swipes.findIndex(w => w);
    note = `Error: drawing ${i + 1} is a standard three-finger swipe ${swipes[i]}. Clear it and draw it again.`;
  } else if (small) note = 'One of them is too small to read. Clear it and draw it bigger.';
  else if (draft && all && uneven(draft.lines)) note = 'One looks different. Clear it and draw it again, or save it as it is.';
  else if (mixed) note = 'One was drawn in another direction. Clear it and draw it again.';
  else if (draft && alike >= 0 && draft.directed !== !!others[alike].directed) {
    const n = symbols.indexOf(others[alike]) + 1;
    note = draft.directed
      ? `Looks a lot like symbol ${n}. Drawn in this direction, it counts as this one.`
      : `Looks a lot like symbol ${n}. Drawn in that one's direction, it counts as symbol ${n}.`;
  } else if (alike >= 0) note = `Looks a lot like symbol ${symbols.indexOf(others[alike]) + 1}, so the two could get mixed up. You can still save it.`;
  else if (all) note = ALL_GOOD;
  const save = () => {
    if (!draft) return;
    const samples = draft.lines.map(compact);
    if (draft.id > 0) change(draft.id, { ...draft.rule, directed: draft.directed, samples });
    else onChange([...symbols, { ...draft.rule, directed: draft.directed, id: Math.max(0, ...symbols.map(q => q.id)) + 1, samples }]);
    setDraft(null);
  };
  const button = (label: string, onPress: () => void, disabled = false) => (
    <Pressable style={[styles.testBtn, disabled && { opacity: 0.4 }]} disabled={disabled} onPress={onPress}>
      <Text style={styles.testBtnText}>{label}</Text>
    </Pressable>
  );
  const saveCancel = (
    <>
      {button('Save', save, !all || small || mixed || swiped > 0)}
      {button('Cancel', () => setDraft(null))}
    </>
  );
  // With fingers, how far it is goes under the three drawings; what takes more words, under Save and Cancel.
  const short = note === count || note === ALL_GOOD;
  const editor = draft ? (
    <View style={styles.rowBlock}>
      <Text style={styles.label}>{draft.id > 0 ? `Draw symbol ${symbols.findIndex(q => q.id === draft.id) + 1} again` : 'New symbol'}</Text>
      <Text style={styles.hint}>
        {fingers
          ? 'Draw it three times in the big box, with three fingers held together. Wait for the box to clear after each one. For more lines, start the next one before it clears.'
          : `Draw it the same way in all three boxes, ${how}. It can have more than one line.`}
      </Text>
      {fingers ? (
        <View style={{ flexDirection: 'row', marginTop: 10 }}>
          <View style={[styles.drawBox, drawn === 3 && { opacity: 0.4 }]} pointerEvents={drawn === 3 ? 'none' : 'auto'}>
            <QuickPad mode="fingersDraw" name="drawFingers" style={screenShape(FINGER_BOX)} />
          </View>
          <View style={{ flex: 1, justifyContent: 'space-between' }}>
            {draft.lines.map((l, i) => (
              <View key={i} style={{ alignItems: 'center' }}>
                <View style={styles.drawBox}>
                  <QuickPad mode="show" strokes={JSON.stringify(draft.directed && l.length > 0 ? withArrows(compact(l)) : l)} style={screenShape(FINGER_SHOWN)} />
                </View>
                {button('Clear', () => setDraft({ ...draft, lines: draft.lines.map((x, k) => (k === i ? [] : x)) }), l.length === 0)}
              </View>
            ))}
          </View>
        </View>
      ) : (
        <View style={{ flexDirection: 'row', marginTop: 10 }}>
          {draft.lines.map((l, i) => (
            <View key={i} style={{ marginRight: 16, alignItems: 'center' }}>
              <View style={styles.drawBox}>
                <QuickPad mode="draw" name={`draw${i}`} strokes={JSON.stringify(l)} style={{ width: DRAW_BOX, height: DRAW_BOX }} />
              </View>
              {button('Clear', () => setDraft({ ...draft, lines: draft.lines.map((x, k) => (k === i ? [] : x)) }), l.length === 0)}
            </View>
          ))}
        </View>
      )}
      {fingers ? (
        <View style={{ flexDirection: 'row', alignItems: 'center', marginTop: 6 }}>
          <View style={{ width: screenShape(FINGER_BOX).width, flexDirection: 'row', alignItems: 'center', marginLeft: -4, marginRight: 4 }}>
            {saveCancel}
            <Pressable style={styles.besideSave} onPress={() => setDraft({ ...draft, directed: !draft.directed })}>
              <Text style={[styles.label, { marginRight: 12 }]}>Match direction</Text>
              <View style={[styles.switch, draft.directed && styles.switchOn]}>
                <Text style={[styles.switchText, draft.directed && styles.switchTextOn]}>{draft.directed ? 'On' : 'Off'}</Text>
              </View>
            </Pressable>
          </View>
          <Text style={[styles.label, { flex: 1, textAlign: 'center' }]}>{short ? note : count}</Text>
        </View>
      ) : null}
      {fingers && short ? null : <Text style={[styles.label, { marginTop: 8 }]}>{note}</Text>}
      {fingers ? <Text style={[styles.hint, { marginTop: 8, marginBottom: 10 }]}>{`Match direction ${MATCH_HINT}`}</Text> : null}
      <View style={{ marginHorizontal: -24 }}>
        {fingers ? null : (
          <Toggle
            label="Match direction"
            hint={MATCH_HINT[0].toUpperCase() + MATCH_HINT.slice(1)}
            value={draft.directed}
            onChange={directed => setDraft({ ...draft, directed })}
          />
        )}
        <ColumnHeads />
        <QuickRuleRow label="What it does" rule={draft.rule} onChange={rule => setDraft({ ...draft, rule })} />
      </View>
      {fingers ? null : <View style={{ flexDirection: 'row', marginTop: 10, marginLeft: -4 }}>{saveCancel}</View>}
    </View>
  ) : null;
  return (
    <View>
      {symbols.length === 0 && !draft ? <Text style={styles.tabHint}>None yet. Add one, like a P for a favorite pen.</Text> : null}
      {symbols.length > 0 ? <ColumnHeads aside /> : null}
      {symbols.map((q, i) =>
        draft?.id === q.id ? (
          <View key={q.id}>{editor}</View>
        ) : (
          <View key={q.id} style={{ flexDirection: 'row', alignItems: 'center', paddingLeft: 24, borderBottomWidth: 1, borderColor: '#bbb' }}>
            <View style={[styles.drawBox, { marginVertical: 6 }]}>
              <QuickPad mode="show" strokes={JSON.stringify(q.directed ? withArrows(q.samples[0]) : q.samples[0])} style={{ width: 56, height: 56 }} />
            </View>
            <View style={{ flex: 1, marginRight: -24 }}>
              <QuickRuleRow inRow label={`Symbol ${i + 1}`} rule={{ action: q.action, once: q.once }} onChange={r => change(q.id, r)} />
            </View>
            <View style={{ width: SYMBOL_BTNS + 24, paddingRight: 20, flexDirection: 'row', justifyContent: 'flex-end' }}>
              {button('Redraw', () => setDraft({ id: q.id, lines: NO_LINES, rule: { action: q.action, once: q.once }, directed: !!q.directed }), !!draft)}
              {button('Delete', () => onChange(symbols.filter(x => x.id !== q.id)), !!draft)}
            </View>
          </View>
        ),
      )}
      {draft?.id === 0 ? editor : null}
      {draft ? null : (
        <View style={[styles.testRow, { paddingHorizontal: 20 }]}>
          {button('Add a symbol', () => setDraft({ id: 0, lines: NO_LINES, rule: { action: 'off' }, directed: false }), symbols.length >= MAX_SYMBOLS)}
          <Text style={[styles.hint, { alignSelf: 'center', marginLeft: 8 }]}>{`${symbols.length} of ${MAX_SYMBOLS}`}</Text>
        </View>
      )}
    </View>
  );
}

/** Settings > Quick Tap: what taps and symbols in its button do (src/quicktap.ts). */
function QuickTapTab({ s }: { s: Settings }) {
  const [tried, setTried] = useState('Tap or write in the circle with the pen.');
  useEffect(() => {
    const sub = onQuickPad(e => {
      if (e.name === 'try') {
        const r = readQuick({ taps: e.taps ?? 0, strokes: e.strokes }, getSettings());
        Toolbar.quickTapDone(e.id ?? 0, r.known, 'try');
        setTried(r.known ? `${r.what}: ${ruleWords(r.rule)}` : r.what);
      }
    });
    return () => sub.remove();
  }, []);
  // The button's size on the toolbar (46 dp, times the size chosen).
  const real = 46 * [0.8, 1, 1.25][s.size];
  return (
    <View>
      {quickTapOn(s) ? null : (
        <Text style={[styles.tabHint, { color: '#000', fontWeight: 'bold', paddingBottom: 12 }]}>
          It isn't on yet. Set one of the custom buttons to Quick Tap in the
          Settings tab.
        </Text>
      )}
      <Fold id="quicktap:how" title="How it works">
        <Text style={styles.tabHint}>
        A clear space on the toolbar. Tap it, or write a symbol in it, with the pen to do what you set here. Start each line inside it. A "?" means it couldn't read the symbol.
      </Text>
        <Text style={[styles.tabHint, { paddingBottom: 14 }]}>Quick use: after one use, the pen goes back to the tool before.</Text>
      </Fold>
      <Fold id="quicktap:Taps" title="Taps" sum={`${Object.values(s.quickTaps).filter(r => r.action !== 'off').length} of ${TAP_WORDS.length} set`} open>
        <ColumnHeads />
        {TAP_WORDS.map((w, i) => (
          <QuickRuleRow
            key={w}
            label={w}
            rule={s.quickTaps[i + 1] ?? { action: 'off' }}
            onChange={r => updateSettings({ quickTaps: { ...s.quickTaps, [i + 1]: r } })}
          />
        ))}
        <Stepper
          label="Time between taps"
          hint="The longest time between taps. Shorter also makes single taps react sooner."
          value={s.quickTapMs}
          unit={seconds}
          limits={QUICK_TIMES.tap}
          onChange={v => updateSettings({ quickTapMs: v })}
        />
      </Fold>
      <Fold id="quicktap:Symbols" title="Symbols" sum={`${s.quickSymbols.length} saved`} open>
        <SymbolList symbols={s.quickSymbols} onChange={quickSymbols => updateSettings({ quickSymbols })} how="the way you'd write it on the toolbar" />
        <Stepper
          label="Wait before reading a symbol"
          hint="How long to wait for another line after you lift the pen."
          value={s.quickPauseMs}
          unit={seconds}
          limits={QUICK_TIMES.pause}
          onChange={v => updateSettings({ quickPauseMs: v })}
        />
      </Fold>
      <Fold id="quicktap:Try it" title="Try it">
        <View style={styles.rowBlock}>
          <Text style={styles.hint}>This circle is the button's real size. It shows what it read, without doing it.</Text>
          <View style={{ flexDirection: 'row', alignItems: 'center', marginTop: 12 }}>
            <QuickPad mode="try" name="try" style={{ width: real, height: real }} />
            <Text style={[styles.label, { flex: 1, marginLeft: 24 }]}>{tried}</Text>
          </View>
        </View>
      </Fold>
      <View style={{ height: 40 }} />
    </View>
  );
}

const TABS = [
  ['settings', 'Settings'],
  ['shapes', 'Layouts'],
  ['capture', 'Shortcuts'],
  ['magwrite', 'MagWrite'],
  ['quicktap', 'Quick Tap'],
  ['eraser', 'Eraser'],
  ['clipboard', 'Clipboard'],
] as const;

/** closing: it starts behind a screen that is just closing (the permission questions'), so Settings isn't open. */
function SettingsScreen({ closing }: { closing: boolean }): React.JSX.Element {
  const s = useSettings();
  const [visible, setVisible] = useState(isShown());
  const [uninstallNote, setUninstallNote] = useState('');
  const [resetAsk, setResetAsk] = useState(false);
  const [tab, setTab] = useState<(typeof TABS)[number][0]>('settings');
  // Tell the toolbar this screen is open, so its gear button closes it.
  useEffect(() => {
    // Counting as open blocks the pen on the page, so not when Insert brought the screen up either.
    if (!closing && !insertScreenOn()) setSettingsOpen(true);
    return () => setSettingsOpen(false);
    // Only how it started counts.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const startUninstall = async () => {
              setShown(false);
              setVisible(false);
              try {
                const page = await Toolbar.openPluginPage(PLUGIN_ID);
                if (page === 'detail') {
                  setSettingsOpen(false);
                  PluginManager.closePluginView();
                } else if (page === 'list' || page === 'settings') {
                  setUninstallNote('Opened Settings. Go to Apps → Plugins → Multitool → Uninstall.');
                  setSettingsOpen(false);
                  PluginManager.closePluginView();
                } else {
                  setUninstallNote('Could not open Settings (' + page + '). Use Settings → Apps → Plugins.');
                }
              } catch (e) {
                setUninstallNote('Could not open Settings: ' + String(e));
              }
            };

  const free = s.layout === 'free';
  return (
    <View style={styles.root}>
      <View style={styles.titleBar}>
        <Text style={styles.title}>Multitool</Text>
        <View style={{ flex: 1 }} />
        <Text style={[styles.closeText, { marginRight: 28 }]}>Version {versionName}</Text>
        <Pressable
          style={styles.close}
          onPress={() => {
            setSettingsOpen(false);
            PluginManager.closePluginView();
          }}>
          <Text style={styles.closeText}>Done</Text>
        </Pressable>
      </View>
      <View style={styles.tabBar}>
        {TABS.map(([t, name], i) => (
          <Pressable key={t} style={[styles.tabBtn, i > 0 && styles.tabDivider, tab === t && styles.tabOn]} onPress={() => setTab(t)}>
            <Text style={[styles.tabText, tab === t && styles.tabTextOn]}>
              {name}
            </Text>
          </Pressable>
        ))}
      </View>
      {tab === 'capture' ? (
        <ScrollView {...SCROLL_PROPS}>
          <CaptureTab s={s} askReset={() => setResetAsk(true)} />
        </ScrollView>
      ) : tab === 'magwrite' ? (
        <ScrollView {...SCROLL_PROPS}>
          <MagWriteTab s={s} />
        </ScrollView>
      ) : tab === 'quicktap' ? (
        <ScrollView {...SCROLL_PROPS}>
          <QuickTapTab s={s} />
        </ScrollView>
      ) : tab === 'eraser' ? (
        <ScrollView {...SCROLL_PROPS}>
          <EraserTab s={s} />
        </ScrollView>
      ) : tab === 'clipboard' ? (
        <ScrollView {...SCROLL_PROPS}>
          <ClipboardTab s={s} />
        </ScrollView>
      ) : tab === 'shapes' ? (
        <ScrollView {...SCROLL_PROPS}>
          <WholeHints.Provider value={true}>
            <LayoutsTab s={s} />
          </WholeHints.Provider>
        </ScrollView>
      ) : (
      <ScrollView {...SCROLL_PROPS}>
        <Fold id="settings:Toolbar" title="Toolbar" sum={`${visible ? 'On' : 'Off'}, ${SIZES[s.size].label}`} open>
          <Toggle
            label="Toolbar on"
            value={visible}
            onChange={v => {
              setShown(v);
              setVisible(v);
            }}
          />
          <ToolbarButtons s={s} />
          <Choice label="Toolbar size" options={SIZES} value={s.size} onChange={v => updateSettings({ size: v })} />
          <Toggle
            label="Show toolbar at startup"
            hint="Appears in notes after the tablet starts, without opening the plugin."
            value={s.showAtStartup}
            onChange={v => updateSettings({ showAtStartup: v })}
          />
          <Toggle
            label="Show in PDFs"
            hint="Test feature, not fully implemented. Tools, shortcuts and page buttons also work in PDFs. What only works in notes is gray there."
            value={!!s.docsOn}
            onChange={v => updateSettings({ docsOn: v })}
          />
          <View style={{ flexDirection: 'row' }}>
            <View style={{ flex: 1 }}>
              <Toggle
                label="Three-finger double tap"
                hint="Anywhere: turns the toolbar on or off."
                value={s.threeFingerToggle}
                onChange={v => updateSettings({ threeFingerToggle: v })}
              />
            </View>
            <View style={{ flex: 1 }}>
              <Toggle
                label="Four-finger double tap"
                hint="Anywhere: turns the toolbar on or off."
                value={s.fourFingerToggle}
                onChange={v => updateSettings({ fourFingerToggle: v })}
              />
            </View>
          </View>
        </Fold>
        <Fold id="settings:Moving" title="Moving" sum={`${MOVE_MODES.find(m => m.value === s.moveMode)?.label ?? ''}, Auto rotate ${s.autoRotate ? 'on' : 'off'}, Magnet ${s.magnet ? 'on' : 'off'}`}>
          {free ? (
            <Text style={styles.tabHint}>
              The Freeform layout is in use. Everything here is for its buttons too.
            </Text>
          ) : null}
          <Choice
            label="Moving the toolbar"
            hint="Drag: right away. Long press: after half a second. Locked: it stays put. This is for a finger; the pen drags it by the pull tab."
            options={MOVE_MODES}
            value={s.moveMode}
            onChange={v => updateSettings({ moveMode: v })}
          />

          <Toggle
            label="Auto rotate"
            hint="The buttons turn to fit the closest edge or corner as you drag them. In Freeform this needs Connect buttons, and single buttons don't turn. The Automatic shape always does this."
            value={!!s.autoRotate}
            onChange={v => updateSettings({ autoRotate: v })}
          />

          <Toggle
            label="Magnet"
            hint="The toolbar snaps to an edge or corner of the screen when you let go near it. To snap buttons to each other, use Magnet in Layouts."
            value={s.magnet}
            onChange={v => updateSettings({ magnet: v })}
          />
        </Fold>
        <Fold id="settings:Pull-down menu" title="Pull-down menu" sum={s.topGap ? 'Toolbar stays below it' : 'Off'}>
          <View style={styles.rowBlock}>
            <Hint text="A finger swipe from the top centimeter of the screen opens Supernote's menu, even on the toolbar. With this off, hold the toolbar there for half a second before you drag it." />
          </View>
          <Toggle
            label="Keep below the pull-down menu"
            hint="Keeps the toolbar 1 cm from the top of the screen, right below where a finger swipe opens Supernote's pull-down menu."
            value={s.topGap}
            onChange={v => updateSettings({ topGap: v })}
          />
        </Fold>
        <Fold
          id="settings:Tabs"
          title="Tabs"
          sum={[
            s.pullTab ? (s.tabHover ? 'Pull tab when hovering' : 'Pull tab always') : s.dragTab ? 'Pull tab at the top' : '',
            s.rotateTab ? 'Rotate tab' : '',
          ].filter(Boolean).join(', ') || 'Off'}
        >
          <Section title="Pull tab" />
          <View style={styles.rowBlock}>
            <Hint text="A small round tab to drag the toolbar by, with a finger or the pen. In Freeform, each group or single button has its own. Locked: no tabs." />
          </View>
          <Toggle
            label="Pull tab at the top"
            hint="Shows the tab while the toolbar is at the top edge of the screen. The pen can only drag the toolbar by a tab, and a tab doesn't need the Long press hold."
            value={s.dragTab || !!s.pullTab}
            disabled={!!s.pullTab}
            onChange={v => updateSettings({ dragTab: v })}
          />
          <Toggle
            label="Pull tab always"
            hint="Shows the tab wherever the toolbar is, not only at the top of the screen."
            value={!!s.pullTab}
            onChange={v => updateSettings({ pullTab: v })}
            joined
          />
          <Toggle
            label="Only when hovering"
            hint="The tab only shows while the pen hovers over the toolbar. A finger can't bring it up."
            value={!!s.tabHover}
            disabled={!s.pullTab}
            onChange={v => updateSettings({ tabHover: v })}
            sub
          />
          <Toggle
            label="Pull tab rotate"
            hint="Double tap the pull tab with the pen for a quarter turn. Note: this turns off Double tap pull tab for Settings for the pen; a finger still opens Settings. With Only when hovering on too, it's off completely."
            full
            value={!!s.tabRotate}
            disabled={!s.dragTab && !s.pullTab}
            onChange={v => updateSettings({ tabRotate: v })}
          />
          <Section title="Rotate tab" />
          <Toggle
            label="Rotate tab"
            hint="A small tab beside the pull tab. Tap it for a quarter turn. In Freeform, each group has its own; single buttons don't."
            value={!!s.rotateTab}
            onChange={v => updateSettings({ rotateTab: v })}
            joined
          />
          <Toggle
            label="Only when hovering"
            hint="The rotate tab only shows while the pen hovers over the toolbar. A finger can't bring it up."
            value={!!s.rotateTabHover}
            disabled={!s.rotateTab}
            onChange={v => updateSettings({ rotateTabHover: v })}
            sub
          />
        </Fold>
        <Fold id="settings:Settings screen" title="Settings screen" sum={[s.tabForSettings && tabCanOpenSettings(s) ? 'Double tap pull tab' : '', s.holdForSettings ? 'Hold 2 seconds' : ''].filter(Boolean).join(', ')}>
          <Toggle
            label="Double tap pull tab for Settings"
            hint={
              tabCanOpenSettings(s)
                ? `Double tap the pull tab to open or close this screen.${s.tabRotate ? ' Only with a finger, while Pull tab rotate is on.' : ''}${s.pullTab ? '' : ' With only Pull tab at the top on, it shows while the toolbar is at the top.'}`
                : s.dragTab || s.pullTab
                  ? "Can't be used while Only when hovering and Pull tab rotate are both on, in Tabs."
                  : 'Turn on Pull tab at the top or Pull tab always first, in Tabs.'
            }
            value={s.tabForSettings}
            disabled={!tabCanOpenSettings(s)}
            onChange={v => updateSettings({ tabForSettings: v })}
          />
          <Toggle
            label="Hold 2 seconds to open Settings"
            hint="Hold a finger still on the toolbar for 2 seconds to open this screen."
            value={s.holdForSettings}
            onChange={v => updateSettings({ holdForSettings: v })}
          />
          <Toggle
            label="Hide toolbar while Settings is open"
            hint="Off: the toolbar stays in view, so you can see what your changes do. The gear button opens and closes Settings."
            value={s.hideDuringSettings}
            onChange={v => updateSettings({ hideDuringSettings: v })}
          />
        </Fold>
        <Fold id="settings:Eraser" title="Eraser" sum={DEFAULT_ERASERS.find(m => m.value === s.defaultEraser)?.label}>
          <Choice
            label="Default Eraser"
            hint="The eraser the toolbar starts with each time the plugin starts."
            options={DEFAULT_ERASERS}
            value={s.defaultEraser}
            onChange={v => updateSettings({ defaultEraser: v })}
          />
          <Text style={[styles.tabHint, { paddingTop: 8, paddingBottom: 12 }]}>
              {'Both are in the eraser panel (tap the Eraser again when it\'s on).\n' +
                '• Erase All: NOTE\'s undo brings it back.\n' +
                '• Clear page: takes hidden and off-page items too. NOTE can\'t undo it, but Restore page can, until the plugin restarts.'}
            </Text>
        </Fold>
        <Fold id="settings:Custom buttons" title="Custom buttons" sum={`${s.customButtons.filter(c => c.enabled).length} of 3 on`}>
          <View style={{ flexDirection: 'row' }}>
            {[0, 1, 2].map(i => (
              <View key={i} style={{ flex: 1, minWidth: 0, paddingRight: i < 2 ? 8 : 0 }}>
                <CustomEditor s={s} index={i} />
              </View>
            ))}
          </View>
        </Fold>
        <LogFile s={s} />
        <Fold id="settings:Plugin" title="Plugin" sum={'Uninstall'}>
          <View style={styles.row}>
            <View style={styles.rowText}>
              <Text style={styles.label}>Uninstall plugin</Text>
              <Text style={styles.hint}>Opens this plugin's page in Supernote Settings. Tap Uninstall there.</Text>
              {uninstallNote ? <Text style={styles.hint}>{uninstallNote}</Text> : null}
            </View>
            <Pressable
              style={styles.segBtn}
              onPress={startUninstall}>
              <Text style={styles.segText}>Uninstall…</Text>
            </Pressable>
          </View>
        </Fold>
        <Text style={styles.footer}>
          Uses unofficial Supernote system calls; a firmware update may break them.
        </Text>
      </ScrollView>
      )}
      {resetAsk ? <ResetBox close={() => setResetAsk(false)} /> : null}
    </View>
  );
}

const styles = StyleSheet.create({
  askBack: { backgroundColor: 'rgba(255,255,255,0.7)', alignItems: 'center', justifyContent: 'center', zIndex: 10 },
  askBox: { width: 620, borderWidth: 3, borderColor: '#000', borderRadius: 14, backgroundColor: '#fff', padding: 28 },
  askTitle: { fontSize: 26, fontWeight: 'bold', color: '#000' },
  askText: { fontSize: 19, lineHeight: 27, color: '#000', marginTop: 14 },
  askRow: { flexDirection: 'row', justifyContent: 'flex-end', marginTop: 26 },
  askBtn: { borderWidth: 2, borderColor: '#000', borderRadius: 8, paddingHorizontal: 22, paddingVertical: 12, marginLeft: 16 },
  askBtnText: { fontSize: 20, color: '#000' },
  root: { flex: 1, backgroundColor: '#fff' },
  titleBar: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    paddingHorizontal: 24,
    paddingVertical: 16,
    borderBottomWidth: 1.5,
    borderColor: '#000',
  },
  title: { fontSize: 26, fontWeight: 'bold', color: '#000' },
  close: { borderWidth: 1.5, borderColor: '#000', borderRadius: 8, paddingHorizontal: 18, paddingVertical: 8 },
  closeText: { fontSize: 20, color: '#000' },
  row: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    paddingHorizontal: 24,
    paddingVertical: 12,
    borderBottomWidth: 1,
    borderColor: '#bbb',
  },
  rowText: { flex: 1, paddingRight: 16 },
  label: { fontSize: 21, color: '#000' },
  hint: { fontSize: 16, color: '#444', marginTop: 4 },
  more: { color: '#000', textDecorationLine: 'underline' },
  fold: { flexDirection: 'row', alignItems: 'center', paddingHorizontal: 24, paddingVertical: 15, borderBottomWidth: 1, borderColor: '#8c8c8c' },
  foldOpen: { borderBottomWidth: 1.5, borderColor: '#000', backgroundColor: '#ececec' },
  foldTitle: { fontSize: 21, fontWeight: 'bold', color: '#000' },
  foldSum: { flex: 1, fontSize: 17, color: '#444', textAlign: 'right', marginHorizontal: 18 },
  caret: { width: 14, height: 14, marginRight: 4, borderColor: '#000', borderLeftWidth: 2.5, borderTopWidth: 2.5 },
  caretUp: { marginTop: 8, transform: [{ rotate: '45deg' }] },
  caretDown: { marginTop: -6, transform: [{ rotate: '225deg' }] },
  heads: { flexDirection: 'row', paddingHorizontal: 24, paddingTop: 10, paddingBottom: 6, borderBottomWidth: 1, borderColor: '#bbb' },
  headText: { fontSize: 16, color: '#444' },
  subRow: { flex: 1, flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', marginLeft: 12, paddingLeft: 20, borderLeftWidth: 2, borderColor: '#000' },
  switch: { borderWidth: 1.5, borderColor: '#000', borderRadius: 18, width: 76, paddingVertical: 6, alignItems: 'center' },
  switchOn: { backgroundColor: '#000' },
  switchText: { fontSize: 18, color: '#000' },
  switchTextOn: { color: '#fff' },
  segment: { flexDirection: 'row' },
  tabBar: { flexDirection: 'row', borderBottomWidth: 1.5, borderColor: '#000' },
  tabBtn: { flex: 1, alignItems: 'center', paddingVertical: 12 },
  tabDivider: { borderLeftWidth: 1, borderColor: '#8c8c8c' },
  subBar: { flexDirection: 'row', marginTop: 12, marginHorizontal: 12, borderBottomWidth: 1, borderColor: '#8c8c8c' },
  subBtn: { flex: 1, alignItems: 'center', paddingVertical: 8 },
  subText: { fontSize: 16, color: '#000' },
  subTextOn: { fontWeight: 'bold', textDecorationLine: 'underline' },
  tabOn: { backgroundColor: '#000' },
  tabText: { fontSize: 20, color: '#000' },
  tabTextOn: { color: '#fff', fontWeight: 'bold' },
  stepBtn: { borderWidth: 1.5, borderColor: '#000', borderRadius: 8, width: 56, height: 48, alignItems: 'center', justifyContent: 'center' },
  stepText: { fontSize: 24, color: '#000' },
  stepValue: { fontSize: 20, color: '#000', width: 104, textAlign: 'center' },
  tryBox: { height: 170, maxWidth: 420, borderWidth: 1.5, borderColor: '#000', borderRadius: 8, marginTop: 10, overflow: 'hidden' },
  tryDot: { position: 'absolute', width: TRY_DOT, height: TRY_DOT, borderRadius: TRY_DOT / 2, backgroundColor: '#000' },
  besideSave: { flex: 1, flexDirection: 'row', alignItems: 'center', justifyContent: 'flex-end' },
  drawBox: { borderWidth: 1.5, borderColor: '#000', borderRadius: 8, overflow: 'hidden' },
  tabHint: { fontSize: 16, color: '#444', paddingHorizontal: 24, paddingTop: 16 },
  testRow: { flexDirection: 'row', flexWrap: 'wrap', paddingHorizontal: 12, paddingTop: 8 },
  testBtn: { borderWidth: 1.5, borderColor: '#000', borderRadius: 8, paddingHorizontal: 14, paddingVertical: 8, margin: 4 },
  testBtnText: { fontSize: 16, color: '#000' },
  tiles: { flexDirection: 'row', flexWrap: 'wrap', paddingHorizontal: TILES_SIDE, paddingVertical: 8 },
  tile: { margin: TILE_GAP / 2, padding: TILE_PAD, borderWidth: 1.2, borderColor: '#000', borderRadius: 10, alignItems: 'center' },
  tileOn: { borderWidth: 4 },
  tilePic: { alignItems: 'center', justifyContent: 'center' },
  autoPic: { fontSize: 18, color: '#000', textAlign: 'center' },
  udBtn: { position: 'absolute', borderColor: '#000', borderWidth: 1.2, alignItems: 'center', justifyContent: 'center' },
  udCount: { margin: 4, paddingVertical: 6, paddingHorizontal: 10, borderWidth: 1.2, borderColor: '#000', borderRadius: 8 },
  udCountOn: { borderWidth: 3.5 },
  udX: { position: 'absolute', height: 3, backgroundColor: '#000' },
  udCard: { position: 'absolute', borderWidth: 1.2, borderColor: '#000', borderRadius: 8, backgroundColor: '#fff', padding: 4 },
  udCardText: { fontSize: 13, color: '#000', textAlign: 'center' },
  udCardBtn: { marginHorizontal: 3, marginTop: 3, paddingVertical: 3, paddingHorizontal: 8, borderWidth: 1.2, borderColor: '#000', borderRadius: 6 },
  udCardX: { position: 'absolute', top: 6, right: 6, width: 26, height: 26, borderRadius: 13, borderWidth: 1.2, borderColor: '#000', backgroundColor: '#fff', alignItems: 'center', justifyContent: 'center' },
  cardCorner: { position: 'absolute', bottom: 6, backgroundColor: '#fff', borderWidth: 1.2, borderColor: '#000', borderRadius: 6, paddingHorizontal: 8, paddingVertical: 4 },
  udLasso: { position: 'absolute', borderWidth: 2, borderColor: '#000', borderStyle: 'dashed' },
  udArea: { marginVertical: 8, borderWidth: 1.2, borderColor: '#000', borderRadius: 10, overflow: 'hidden' },
  autoMini: { width: 64, height: 64, margin: 3, alignItems: 'center', justifyContent: 'center', borderWidth: 1, borderColor: '#d0d0d0', borderRadius: 6 },
  autoMiniOn: { borderWidth: 2, borderColor: '#000' },
  tileText: { fontSize: 16, color: '#000', textAlign: 'center', marginTop: 6 },
  rotateBtn: { position: 'absolute', top: 6, right: 6, backgroundColor: '#fff', borderWidth: 1.2, borderColor: '#000', borderRadius: 6, paddingHorizontal: 8, paddingVertical: 4 },
  rotateUnder: { position: 'relative', top: 0, right: 0, marginTop: 6 },
  rotateText: { fontSize: 14, color: '#000' },
  rowBlock: { paddingHorizontal: 24, paddingVertical: 12, borderBottomWidth: 1, borderColor: '#bbb' },
  grid: { flexDirection: 'row', flexWrap: 'wrap', marginTop: 10, marginLeft: -8 },
  gridBtn: { borderWidth: 1.5, borderColor: '#000', paddingHorizontal: 14, paddingVertical: 8, marginLeft: 8, marginTop: 8, borderRadius: 8 },
  segBtn: { borderWidth: 1.5, borderColor: '#000', paddingHorizontal: 16, paddingVertical: 8, marginLeft: 8, borderRadius: 8 },
  segOn: { backgroundColor: '#000' },
  segText: { fontSize: 18, color: '#000' },
  segTextOn: { color: '#fff' },
  dropBox: { flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center', borderWidth: 1.5, borderColor: '#000', borderRadius: 8, paddingHorizontal: 16, paddingVertical: 10, marginTop: 10, maxWidth: 420 },
  dropList: { borderWidth: 1.5, borderColor: '#000', borderRadius: 8, marginTop: 4, maxWidth: 420, overflow: 'hidden' },
  dropItem: { paddingHorizontal: 16, paddingVertical: 12 },
  dropItemLine: { borderTopWidth: 1, borderColor: '#999' },
  dropText: { fontSize: 19, color: '#000' },
  previewRow: { flexDirection: 'row', flexWrap: 'wrap', alignItems: 'center', paddingHorizontal: 16, paddingBottom: 8 },
  previewLabel: { width: 80, fontSize: 16, color: '#000', paddingLeft: 8 },
  previewText: { fontSize: 14, color: '#000', marginTop: 4 },
  previewCell: { margin: 8, padding: 8, borderWidth: 1, borderColor: '#999', borderRadius: 8, alignItems: 'center' },
  previewCellOn: { borderWidth: 3, borderColor: '#000' },
  diagTitle: { fontSize: 18, fontWeight: 'bold', color: '#000', paddingHorizontal: 24, paddingTop: 24 },
  pluginNote: { marginHorizontal: 24, marginVertical: 14, borderWidth: 2, borderColor: '#000', borderRadius: 10, paddingHorizontal: 14, paddingVertical: 10 },
  pluginNoteText: { fontSize: 16, color: '#000' },
  diag: { fontSize: 15, color: '#333', paddingHorizontal: 24, paddingTop: 6 },
  section: { fontSize: 17, fontWeight: 'bold', color: '#000', paddingHorizontal: 24, paddingTop: 22, paddingBottom: 6, borderBottomWidth: 1.5, borderColor: '#000' },
  permText: { fontSize: 20, color: '#000', padding: 24 },
  footer: { fontSize: 15, color: '#555', padding: 24 },
});
