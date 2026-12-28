/**
 * The Multitool Clipboard's screen, over Settings while it's open (like the Insert screen). It counts as Settings being
 * open: the pen is off on the page, and the toolbar's gear closes it.
 */
import React, { useCallback, useEffect, useRef, useState } from 'react';
import { Dimensions, Image, PanResponder, PixelRatio, Pressable, StyleSheet, Text, View } from 'react-native';
import { PluginManager } from 'sn-plugin-lib';
import { Toolbar } from './native';
import { getSettings } from './settings';
import { clipChanges, clips, largePicture, type Clip } from './undoclip';

type Hooks = { opened: (open: boolean) => void; putBack: (c: Clip) => void };

let on = false;
let hooks: Hooks | null = null;
let fromSettings = false; // opened with Settings > Clipboard's button: Close goes back there
const listeners = new Set<(on: boolean) => void>();

function set(v: boolean) {
  if (v === on) return;
  on = v;
  listeners.forEach(l => l(v));
}

export const clipScreenOn = () => on;

export function onClipScreen(l: (on: boolean) => void): () => void {
  listeners.add(l);
  return () => {
    listeners.delete(l);
  };
}

/** Open it from the toolbar. */
export async function openClipScreen(h: Hooks): Promise<void> {
  hooks = h;
  fromSettings = false;
  set(true);
  h.opened(true);
  await PluginManager.showPluginView();
}

/** Open it from Settings > Clipboard, over Settings. */
export function openClipOverSettings(h: Hooks): void {
  hooks = h;
  fromSettings = true;
  set(true);
}

/** Settings is being opened or closed: it always shows then, never this screen. */
export function dropClipScreen(): void {
  set(false);
}

/** Back to the note. It changes back to Settings only once it's out of sight. */
async function close(): Promise<void> {
  hooks?.opened(false);
  try {
    await PluginManager.closePluginView();
  } catch {
    // not open
  }
  await Toolbar.delay(300);
  set(false);
}

const two = (n: number) => String(n).padStart(2, '0');
const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];

export function whenText(at: number): string {
  const d = new Date(at), h = d.getHours();
  return `${MONTHS[d.getMonth()]} ${d.getDate()}, ${h % 12 || 12}:${two(d.getMinutes())} ${h < 12 ? 'AM' : 'PM'}`;
}

function notes(c: Clip): string {
  const out: string[] = [];
  if (c.left) out.push(`${c.left} more couldn't be kept`);
  if (c.whole) out.push(`${c.whole} item${c.whole === 1 ? '' : 's'} had been cut by Supernote's Spot Eraser and may come back whole`);
  if (c.drawn) out.push(`${c.drawn} piece${c.drawn === 1 ? '' : 's'} left by Supernote's Spot Eraser ${c.drawn === 1 ? 'is' : 'are'} drawn from the outline`);
  return out.join('; ');
}

function Btn({ label, onPress, off, dark }: { label: string; onPress: () => void; off?: boolean; dark?: boolean }) {
  return (
    <Pressable disabled={off} onPress={onPress} style={[st.btn, dark && st.dark, off && { borderColor: '#aaa' }]}>
      <Text style={[st.btnText, dark && { color: '#fff' }, off && { color: '#aaa' }]}>{label}</Text>
    </Pressable>
  );
}

// The large picture's window: this much smaller than the screen, whatever is in it, with the screen's title above it.
const LARGE_IN = 40, LARGE_DOWN = 80, LARGE_TOP = 72, LARGE_PAD = 14;

/** One item's picture in a window over the list. Close, or a tap anywhere, closes it. */
function Large({ c, close }: { c: Clip; close: () => void }) {
  const { width, height } = Dimensions.get('window');
  const w = width - 2 * LARGE_IN - 2 * LARGE_PAD, h = height - LARGE_IN - LARGE_DOWN - LARGE_TOP - 2 * LARGE_PAD;
  const [pic, setPic] = useState('');
  const [none, setNone] = useState(false);
  useEffect(() => {
    let live = true;
    const px = PixelRatio.get();
    largePicture(c, w * px, h * px)
      .catch(() => Toolbar.clipPicture(c.id)) // the small one is better than nothing
      .then(p => live && setPic(p), () => live && setNone(true));
    return () => {
      live = false;
    };
  }, [c, w, h]);
  return (
    <Pressable testID="large" style={[StyleSheet.absoluteFill, { padding: LARGE_IN, paddingTop: LARGE_DOWN }]} onPress={close}>
      <View style={st.large}>
        <View style={st.largeTop}>
          <View style={{ flex: 1, paddingRight: 16 }}>
            <Text style={st.how} numberOfLines={1}>
              {c.how}, {c.items} item{c.items === 1 ? '' : 's'}
            </Text>
            <Text style={st.small} numberOfLines={1}>
              {c.note}, page {c.page + 1}, {whenText(c.at)}
            </Text>
          </View>
          <Btn label="Close" onPress={close} />
        </View>
        <View style={{ flex: 1, padding: LARGE_PAD }}>
          {pic ? (
            <Image source={{ uri: `data:image/png;base64,${pic}` }} style={{ flex: 1 }} resizeMode="contain" />
          ) : (
            <Text style={st.none}>{none ? "The picture couldn't be read." : 'Opening…'}</Text>
          )}
        </View>
      </View>
    </Pressable>
  );
}

type CardProps = { c: Clip; sure: boolean; ask: () => void; putBack: () => void; remove: () => void; open: () => void };
function Card({ c, sure, ask, putBack, remove, open }: CardProps) {
  const [pic, setPic] = useState('');
  useEffect(() => {
    let live = true;
    Toolbar.clipPicture(c.id).then(p => live && setPic(p), () => {});
    return () => {
      live = false;
    };
  }, [c.id]);
  const more = notes(c);
  return (
    <View style={st.card}>
      <Pressable testID="pic" onPress={open} style={st.pic}>
        {pic ? <Image source={{ uri: `data:image/png;base64,${pic}` }} style={{ flex: 1 }} resizeMode="contain" /> : null}
      </Pressable>
      <Text style={st.how} numberOfLines={1}>
        {c.how}, {c.items} item{c.items === 1 ? '' : 's'}
      </Text>
      <Text style={st.small} numberOfLines={1}>
        {c.note}, page {c.page + 1}
      </Text>
      <Text style={st.small} numberOfLines={2}>
        {whenText(c.at)}
        {more ? `. ${more}.` : ''}
      </Text>
      <View style={{ flexDirection: 'row', marginTop: 8 }}>
        <Btn label="Put back" onPress={putBack} />
        <View style={{ flex: 1 }} />
        <Btn label={sure ? 'Tap to delete' : 'Delete'} dark={sure} onPress={sure ? remove : ask} />
      </View>
    </View>
  );
}

/** What the clipboard holds, and taking things out of it. */
function useClips() {
  const [list, setList] = useState<Clip[] | null>(null);
  const [error, setError] = useState('');
  const [page, setPage] = useState(0);
  const [sure, setSure] = useState(''); // what a second tap deletes: an item's id, or 'all'
  const load = useCallback(async () => {
    try {
      setList(await clips());
    } catch (e) {
      setList([]);
      setError(`The clipboard couldn't be read: ${String(e)}`);
    }
  }, []);
  useEffect(() => {
    // Supernote only hides Settings when it closes, so this list may still be here from before: read it again when something
    // was added. The timer stands still while it's hidden, so nothing is read then.
    let had = clipChanges();
    void load();
    const t = setInterval(() => {
      if (had === clipChanges()) return;
      had = clipChanges();
      void load();
    }, 500);
    return () => clearInterval(t);
  }, [load]);
  const remove = async (id: string) => {
    setSure('');
    try {
      await (id === 'all' ? Toolbar.clipClear() : Toolbar.clipDelete(id));
    } catch (e) {
      setError(`It couldn't be deleted: ${String(e)}`);
    }
    await load();
  };
  const all = list ?? [], mb = all.reduce((n, c) => n + c.bytes, 0) / (1 << 20);
  const amount = list ? `${all.length} of 100 items, ${mb < 0.1 ? 'less than 0.1' : mb.toFixed(1)} MB. ` : '';
  return { list, all, error, page, setPage, sure, setSure, remove, amount };
}
type ClipsOf = ReturnType<typeof useClips>;

const ClearAll = ({ u }: { u: ClipsOf }) => (
  <Btn label={u.sure === 'all' ? 'Tap to delete all' : 'Clear all'} dark={u.sure === 'all'} off={!u.all.length} onPress={() => (u.sure === 'all' ? void u.remove('all') : u.setSure('all'))} />
);

const MANY = 3; // from this many pages: buttons for the first and the last one, and the slider
const KNOB = 34;

/**
 * Goes to any page: drag the knob, or tap the line. The page changes when it's let go, not at every step on the way (each has its
 * pictures to read, and the screen to redraw); onOver tells which one it would be meanwhile (null: let go).
 */
function PageSlider({ at, pages, onOver, onPick }: { at: number; pages: number; onOver: (n: number | null) => void; onPick: (n: number) => void }) {
  const [wide, setWide] = useState(0);
  const [over, setOver] = useState<number | null>(null);
  const start = useRef(0);
  const step = Math.max(0, wide - KNOB) / (pages - 1);
  const pageAt = (x: number) => (step ? Math.max(0, Math.min(pages - 1, Math.round((x - KNOB / 2) / step))) : at);
  const show = (n: number | null) => {
    setOver(n);
    onOver(n);
  };
  // Made once, so it reads what's there now through this.
  const now = useRef({ pageAt, show, onPick });
  now.current = { pageAt, show, onPick };
  const drag = useRef(
    PanResponder.create({
      onStartShouldSetPanResponder: () => true,
      onPanResponderTerminationRequest: () => false,
      onPanResponderGrant: e => {
        start.current = e.nativeEvent.locationX;
        now.current.show(now.current.pageAt(start.current));
      },
      onPanResponderMove: (_e, g) => now.current.show(now.current.pageAt(start.current + g.dx)),
      onPanResponderRelease: (_e, g) => {
        now.current.show(null);
        now.current.onPick(now.current.pageAt(start.current + g.dx));
      },
      onPanResponderTerminate: () => now.current.show(null),
    }),
  ).current;
  return (
    <View testID="pages" style={st.slider} onLayout={e => setWide(e.nativeEvent.layout.width)} {...drag.panHandlers}>
      {wide ? (
        <View pointerEvents="none" style={StyleSheet.absoluteFill}>
          <View style={[st.track, { left: KNOB / 2, width: wide - KNOB }]} />
          {Array.from({ length: pages }, (_, i) => (
            <View key={i} style={[st.tick, { left: KNOB / 2 + i * step - 1 }]} />
          ))}
          <View testID="knob" style={[st.knob, { left: (over ?? at) * step }]} />
        </View>
      ) : null}
    </View>
  );
}

const SWIPE = 60; // how far sideways turns the page

/** One page of the items, with buttons for the others; a swipe sideways turns it too, as in a book: to the left for older ones. */
function Cards({ u, cols, rows, putBack, open }: { u: ClipsOf; cols: number; rows: number; putBack: (c: Clip) => void; open: (c: Clip) => void }) {
  const each = cols * rows, pages = Math.max(1, Math.ceil(u.all.length / each)), at = Math.min(u.page, pages - 1);
  const shown = u.all.slice(at * each, (at + 1) * each);
  const [over, setOver] = useState<number | null>(null); // the slider is being held, over this page
  const go = (n: number) => {
    u.setSure('');
    u.setPage(n);
  };
  const turn = (by: number) => go(at + by);
  // Made once, so it reads what's there now through this.
  const swiped = useRef((_by: number) => {});
  swiped.current = by => {
    if (at + by >= 0 && at + by < pages) turn(by);
  };
  const swipe = useRef(
    PanResponder.create({
      // Only once it clearly goes sideways: taps still reach the buttons, and up and down still scrolls.
      onMoveShouldSetPanResponderCapture: (_e, g) => g.numberActiveTouches === 1 && Math.abs(g.dx) > 20 && Math.abs(g.dx) > 2 * Math.abs(g.dy),
      onPanResponderTerminationRequest: () => false,
      onPanResponderRelease: (_e, g) => {
        if (Math.abs(g.dx) >= SWIPE) swiped.current(g.dx < 0 ? 1 : -1);
      },
    }),
  ).current;
  return (
    <>
      <View style={{ paddingHorizontal: 16, flex: 1 }} {...swipe.panHandlers}>
        {!u.list ? (
          <Text style={st.none}>Reading…</Text>
        ) : !u.all.length ? (
          <Text style={st.none}>Nothing here yet.</Text>
        ) : (
          Array.from({ length: rows }, (_, r) => (
            <View key={r} style={{ flexDirection: 'row', flex: 1 }}>
              {Array.from({ length: cols }, (_c, i) => {
                const c = shown[r * cols + i];
                return (
                  <View key={i} style={{ flex: 1, padding: 8 }}>
                    {c ? (
                      <Card key={c.id} c={c} sure={u.sure === c.id} ask={() => u.setSure(c.id)} remove={() => void u.remove(c.id)} putBack={() => putBack(c)} open={() => open(c)} />
                    ) : null}
                  </View>
                );
              })}
            </View>
          ))
        )}
      </View>
      {pages > 1 ? (
        <View style={st.foot}>
          {pages >= MANY ? <Btn label="First page" off={at === 0} onPress={() => go(0)} /> : null}
          {pages >= MANY ? <View style={{ width: 14 }} /> : null}
          <Btn label="Newer" off={at === 0} onPress={() => turn(-1)} />
          <Text style={st.pageText}>
            Page {(over ?? at) + 1} of {pages}
          </Text>
          <Btn label="Older" off={at === pages - 1} onPress={() => turn(1)} />
          {pages >= MANY ? <View style={{ width: 14 }} /> : null}
          {pages >= MANY ? <Btn label="Last page" off={at === pages - 1} onPress={() => go(pages - 1)} /> : null}
        </View>
      ) : null}
      {pages >= MANY ? <PageSlider at={at} pages={pages} onOver={setOver} onPick={go} /> : null}
    </>
  );
}

export function ClipScreen(): React.JSX.Element {
  const { width, height } = Dimensions.get('window');
  const u = useClips();
  const [large, setLarge] = useState<Clip | null>(null);
  return (
    <View style={[st.root, StyleSheet.absoluteFill]}>
      <View style={st.bar}>
        <Text style={st.title}>Multitool Clipboard</Text>
        <View style={{ flex: 1 }} />
        <ClearAll u={u} />
        <View style={{ width: 28 }} />
        <Btn label="Close" onPress={() => (fromSettings ? set(false) : void close())} />
      </View>
      <Text style={st.hint}>
        {u.amount}Newest first. Tap a picture to see it larger. Put back places it where it was, on the page you have open.{' '}
        {getSettings().clipNote
          ? ''
          : "It's turned off in Settings > Clipboard, so nothing new is kept. "}
        It all stays on this tablet; clear it before you uninstall the plugin.
      </Text>
      {u.error ? <Text style={[st.hint, { color: '#000', fontWeight: 'bold' }]}>{u.error}</Text> : null}
      <Cards u={u} cols={width > height ? 3 : 2} rows={width > height ? 3 : 4} putBack={c => void close().then(() => hooks?.putBack(c))} open={c => (u.setSure(''), setLarge(c))} />
      {large ? <Large c={large} close={() => setLarge(null)} /> : null}
    </View>
  );
}

const st = StyleSheet.create({
  root: { flex: 1, backgroundColor: '#fff' },
  bar: { flexDirection: 'row', alignItems: 'center', paddingHorizontal: 24, paddingVertical: 14, borderBottomWidth: 2, borderColor: '#000' },
  title: { fontSize: 28, fontWeight: 'bold', color: '#000' },
  hint: { fontSize: 16, color: '#444', paddingHorizontal: 24, paddingTop: 12, paddingBottom: 6 },
  none: { fontSize: 21, color: '#000', padding: 24 },
  card: { flex: 1, borderWidth: 1.5, borderColor: '#000', borderRadius: 10, padding: 10 },
  pic: { flex: 1, minHeight: 40, marginBottom: 6 },
  large: { flex: 1, backgroundColor: '#fff', borderWidth: 3, borderColor: '#000', borderRadius: 14 },
  largeTop: { height: LARGE_TOP, flexDirection: 'row', alignItems: 'center', paddingHorizontal: 18, borderBottomWidth: 1.5, borderColor: '#000' },
  how: { fontSize: 19, fontWeight: 'bold', color: '#000' },
  small: { fontSize: 16, color: '#333' },
  btn: { borderWidth: 1.5, borderColor: '#000', borderRadius: 8, paddingHorizontal: 16, paddingVertical: 7 },
  dark: { backgroundColor: '#000' },
  btnText: { fontSize: 19, color: '#000' },
  foot: { flexDirection: 'row', alignItems: 'center', justifyContent: 'center', padding: 12 },
  slider: { height: 52, marginHorizontal: 40, marginBottom: 12 },
  track: { position: 'absolute', top: 25, height: 2, backgroundColor: '#000' },
  tick: { position: 'absolute', top: 19, width: 2, height: 14, backgroundColor: '#000' },
  knob: { position: 'absolute', top: (52 - KNOB) / 2, width: KNOB, height: KNOB, borderRadius: KNOB / 2, backgroundColor: '#000', borderWidth: 3, borderColor: '#fff' },
  pageText: { fontSize: 19, color: '#000', width: 160, textAlign: 'center' }, // always as wide, so the buttons stay put
});
