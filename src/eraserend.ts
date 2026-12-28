/**
 * Settings > Eraser: what the pen's eraser end does on the page, when NOTE isn't to decide it: the pen service is told
 * another eraser than NOTE told it (EraserCommand.java finds out how). The tablet does the erasing, so NOTE's undo works.
 * MagWrite's zoom window goes by NOTE's own (Settings.stylusEnd), whatever is chosen here.
 */
import { useEffect, useState } from 'react';
import { Toolbar } from './native';
import { getSettings, subscribeSettings, type Settings } from './settings';

export const endDiag = {
  found: null as boolean | null, // the command (null: not looked for yet)
  command: 'not looked for yet',
  a: 'nothing sent yet',
};
const listeners = new Set<() => void>();
const tell = () => listeners.forEach(l => l());

/** The status lines, kept up to date in Settings. */
export function useEndDiag(): typeof endDiag {
  const [, again] = useState(0);
  useEffect(() => {
    const l = () => again(n => n + 1);
    listeners.add(l);
    return () => void listeners.delete(l);
  }, []);
  return endDiag;
}

const NAMES = { spot: 'Spot', stroke: 'Stroke', region: 'Region' } as const;
const TYPES = { spot: 0, stroke: 1, region: 2 } as const; // as in EraserCommand.java
let sent = false; // NOTE's own is to be put back when this is turned off
let looking: Promise<boolean> | null = null;

function find(): Promise<boolean> {
  looking ??= Toolbar.eraserFind()
    .then(r => {
      endDiag.found = r.startsWith('yes');
      endDiag.command = r;
      return endDiag.found;
    })
    .catch(e => {
      endDiag.found = false;
      endDiag.command = `no: ${String(e)}`;
      return false;
    })
    .finally(tell);
  return looking;
}

async function sendA(): Promise<void> {
  if (!(await find())) return;
  const s = getSettings();
  if (!s.endOn) return;
  if (s.endA === 'region' && !endDiag.command.startsWith('yes, with Region')) {
    await giveBack();
    endDiag.a = "NOTE's command for Region wasn't found";
    tell();
    return;
  }
  const ok = await Toolbar.eraserSend(TYPES[s.endA]);
  endDiag.a = ok ? `the tablet took ${NAMES[s.endA]}` : `the tablet refused ${NAMES[s.endA]}`;
  if (ok) sent = true;
  tell();
}

async function giveBack(): Promise<void> {
  if (!sent) return;
  sent = false;
  const own = getSettings().noteEnd ?? 'stroke';
  await Toolbar.eraserSend(TYPES[own]);
  endDiag.a = `NOTE's own (${NAMES[own]}) was put back`;
  tell();
}

/** NOTE just told the pen service its own: ours goes after it. */
export function noteSetEnd(): void {
  if (!getSettings().endOn) return;
  void Toolbar.delay(150).then(sendA);
}

/** NOTE recorded a stroke of the eraser end. */
export function noteUsedEnd(mode: string): void {
  const s = getSettings();
  if (!s.endOn) return;
  endDiag.a = `${endDiag.a.split('; ')[0]}; last used on the page: ${mode === 'stroke' ? 'Stroke' : mode === 'spot' ? 'Spot' : 'Region'}`;
  tell();
}

let was = '';

function apply(s: Settings): void {
  const key = s.endOn ? s.endA : '';
  if (key === was) return;
  was = key;
  void (key ? sendA() : giveBack());
}

/** Called once at plugin start. */
export function startEraserEnd(): void {
  apply(getSettings());
  subscribeSettings(apply);
}
