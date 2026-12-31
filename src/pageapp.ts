/**
 * Which app the page in front is in: NOTE, or Supernote's Document app (PDFs), and what works there. A document counts only with
 * Settings > Show in PDFs on; the native side (HostApps.java) says so.
 */
import type { CustomAction } from './settings';

let doc = false; // the toolbar is over a document
let text = false; // the Document app's text tool is in use

export const inDoc = () => doc;
export const docText = () => doc && text;

/** Returns whether that's a change. */
export function setInDoc(now: boolean): boolean {
  if (now === doc) return false;
  doc = now;
  return true;
}
export function setDocText(now: boolean): void {
  text = now;
}

/** Whether this file is a note. The plugin reads and changes only those, whatever app is in front. */
export const isNote = (path: unknown) => /\.note$/i.test(String(path ?? ''));
export const NOTES_ONLY = 'This only works in notes, not in PDFs.';

const IN_DOC = new Set<CustomAction>(['eraser', 'favorite', 'quickTap', 'rotate', 'firstPage', 'lastPage', 'nextPage', 'prevPage']);
/** Whether a button with this action does something over a document. */
export const worksInDoc = (action: CustomAction) => IN_DOC.has(action);
