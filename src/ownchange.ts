/**
 * The plugin tells here when it changes the page itself, so Settings > Clipboard (noteclip.ts) doesn't take that for something NOTE
 * erased. In a file of its own: many use it, and it needs nothing.
 */
let listener: (() => void) | null = null;
let deleteAt = 0;

export function onOwnChange(l: () => void): void {
  listener = l;
}

/** The plugin changed something on the page, or is about to. */
export const ownChange = () => listener?.();

/** For what the plugin takes off the page: told before and after. */
export async function ours<T>(job: () => Promise<T>): Promise<T> {
  ownChange();
  try {
    return await job();
  } finally {
    ownChange();
  }
}

let addedTo: (() => void) | null = null;
export function onOwnWriting(l: () => void): void {
  addedTo = l;
}
/** The plugin added writing to the page, after all that was there. */
export const ownWriting = () => addedTo?.();

/** Just before the plugin has NOTE's lasso delete something: NOTE's log has the same line for it as for the user's Delete. */
export function ownDelete<T>(job: () => Promise<T>): Promise<T> {
  deleteAt = Date.now();
  return ours(job);
}

export const wasOwnDelete = () => Date.now() - deleteAt < 2500;
