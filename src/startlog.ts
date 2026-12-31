/**
 * The log file someone can send when the plugin doesn't work for them (ToolbarLog.java). Imports nothing of the plugin itself, so it
 * works when the rest doesn't.
 */
import { NativeModules } from 'react-native';
import { PluginManager } from 'sn-plugin-lib';

const native: {
  note(what: string): void;
  trouble(what: string): void;
  ready(): void;
  save(extra: string, problem: boolean): Promise<string>;
} | undefined = NativeModules.ToolbarLog;

const FILE_WRITE = 'plugin.permission.FILE:WRITE';
const allowed = (p: number) => p === 1 || p === 2;

export const startStep = (what: string) => native?.note(what);
export const startReady = () => native?.ready();

/** Something went wrong at the start. It's saved by itself when the plugin may save files. */
export async function startTrouble(where: string, e: unknown): Promise<void> {
  const err = e as { message?: string; stack?: string } | undefined;
  console.warn('[toolbar]', where, e);
  try {
    native?.trouble(`${where}: ${err?.message ?? String(e)}\n${(err?.stack ?? '').split('\n').slice(0, 12).join('\n')}`);
    if (allowed(await PluginManager.hasPermission(FILE_WRITE))) await native?.save('', true);
  } catch (e2) {
    console.warn('[toolbar] no log file', e2);
  }
}

/** Create debug log file was tapped (the plugin's screen is open, so it can ask for the permission). Returns what to show. */
export async function saveLogFile(extra: string): Promise<string> {
  try {
    if (!native) return "This tablet couldn't load the log part of the plugin.";
    if (!allowed(await PluginManager.hasPermission(FILE_WRITE)) && !allowed(await PluginManager.requestPermission(FILE_WRITE, 'To save the debug log file in the EXPORT folder.'))) {
      return 'Not saved: Multitool needs the permission to change files for that.';
    }
    const to = await native.save(extra, false);
    return to.startsWith('error') ? `Not saved (${to.slice(7)}).` : `Done: ${to}. Nothing was sent.`;
  } catch (e) {
    return `Not saved (${String(e)}).`;
  }
}
