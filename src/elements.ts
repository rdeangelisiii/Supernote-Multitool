/**
 * Strokes and other items read from a page (or made for one) are kept by the plugin library, outside
 * JavaScript, until they're given back. It has room for about 30 MB: when that's full, NOTE refuses to
 * read a page or make a stroke. So whoever reads or makes items gives them back here when done.
 */
import { PluginCommAPI } from 'sn-plugin-lib';

/** Items the Multitool Clipboard is still reading, by number: how often held, and whether they were given back meanwhile. */
const held = new Map<string, { times: number; back: boolean }>();

/** Give items back (they can't be used afterwards). Their own recycle() isn't there: they're plain objects. */
export function freeElements(list: unknown): void {
  if (!Array.isArray(list)) return;
  for (const e of list) {
    if (typeof e?.uuid !== 'string' || !e.uuid) continue;
    const h = held.get(e.uuid);
    if (h) {
      h.back = true; // once it's let go
      continue;
    }
    try {
      PluginCommAPI.recycleElement(e.uuid);
    } catch {
      // already gone
    }
  }
}

/** Keep items readable, also when they're given back, until letGo(). */
export function holdElements(list: any[]): void {
  for (const e of list) {
    if (typeof e?.uuid !== 'string' || !e.uuid) continue;
    const h = held.get(e.uuid);
    if (h) h.times++;
    else held.set(e.uuid, { times: 1, back: false });
  }
}

export function letGo(list: any[]): void {
  for (const e of list) {
    const h = held.get(e?.uuid);
    if (!h || --h.times > 0) continue;
    held.delete(e.uuid);
    if (h.back) freeElements([e]);
  }
}
