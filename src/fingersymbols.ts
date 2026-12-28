// Settings > Shortcuts > Fingers > Symbols: symbols the user draws on the page with three
// fingers, each with its own tool or action. They are saved with three fingers too, in a box in Settings. The native side (FingerSymbols.java, in CaptureMonitor)
// gathers the lines and hands them over once the fingers have been up for a moment. Three-finger swipes
// come this way too while it's on: a saved symbol goes first, else it's the swipe.
import { onGesture, say, sectionOn, switchTo } from './capture';
import { quickAction, quickToolReady } from './controller';
import { onFingerSymbol, Toolbar } from './native';
import type { Drawing } from './quickmatch';
import { isTool, readSymbol, ruleWords, type QuickRead } from './quicktap';
import { getSettings, subscribeSettings, type Settings } from './settings';

/** One line that goes nearly straight, like a swipe: how far it is from end to end, of its whole length. */
function straight(d: Drawing): boolean {
  if (d.length !== 1) return false;
  const l = d[0], n = l.length;
  let along = 0;
  for (let i = 2; i + 1 < n; i += 2) along += Math.hypot(l[i] - l[i - 2], l[i + 1] - l[i - 1]);
  return along > 0 && Math.hypot(l[n - 2] - l[0], l[n - 1] - l[1]) / along > 0.93;
}

/**
 * The three-finger swipe this drawing is ('': none), by the same rule as CaptureMonitor.swipeEvent: one straight
 * line, clearly more to the side than up or down, or the other way around. Slanted lines are no swipe.
 */
export function standardSwipe(d: Drawing): '' | 'left' | 'right' | 'up' | 'down' {
  if (!straight(d)) return '';
  const l = d[0], dx = l[l.length - 2] - l[0], dy = l[l.length - 1] - l[1], x = Math.abs(dx), y = Math.abs(dy);
  if (Math.max(x, y) < 1.7 * Math.min(x, y)) return '';
  return x > y ? (dx < 0 ? 'left' : 'right') : dy < 0 ? 'up' : 'down';
}

/** A straight line is only ever a symbol that is one too: a wobbly swipe isn't taken for a V. */
export function readFingerSymbol(strokes: string, s: Settings): QuickRead {
  const d = JSON.parse(strokes) as Drawing, r = readSymbol(d, s.fingerSymbols);
  if (!r.known || !straight(d) || s.fingerSymbols.some(q => q === r.rule && q.samples.some(straight))) return r;
  return { known: false, what: 'A straight line, not a symbol' };
}

export const fingerSymbolsUsed = (s: Settings) => !!s.captureOn && sectionOn(s, 'fingers') && !!s.fingerSymbolsOn && s.fingerSymbols.length > 0;

/** The wait for another line: none when every saved symbol is a single line. */
export const fingerPause = (s: Settings) => (s.fingerSymbols.some(q => q.samples.some(d => d.length > 1)) ? s.fingerPauseMs : 0);

async function onSymbol(e: { strokes: string; gesture: string; words: string }): Promise<void> {
  const s = getSettings();
  if (!fingerSymbolsUsed(s)) return;
  const r = readFingerSymbol(e.strokes, s);
  if (!r.known) {
    if (e.gesture) await onGesture(e);
    else say(`Finger symbol: ${r.what}`);
    return;
  }
  const words = `Finger symbol: ${r.what}`, a = r.rule?.action;
  if (!a || a === 'off') {
    say(`${words} (no action set)`);
  } else if (a !== 'previous' && !isTool(a)) {
    say(`${words} → ${ruleWords(r.rule)}`);
    await quickAction(a);
  } else if (quickToolReady(a)) {
    await switchTo(a, a !== 'previous' && !!r.rule?.once, words);
  }
}

let told = '';
function configure(s: Settings) {
  const on = fingerSymbolsUsed(s), pause = fingerPause(s);
  const key = [on, pause, s.fingerPauseMs].join();
  if (told === key) return; // settings change often
  told = key;
  Toolbar.fingerSymbols(on, pause, s.fingerPauseMs);
}

let started = false;
/** Called once at plugin start. */
export function startFingerSymbols() {
  if (started) return;
  started = true;
  onFingerSymbol(e => {
    onSymbol(e).catch(err => say(`Error: ${String(err)}`));
  });
  configure(getSettings());
  subscribeSettings(configure);
}
