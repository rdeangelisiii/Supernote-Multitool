// The note under "Multitool shortcuts": which other plugins get the touches on the page too, so one
// gesture may set off both (found by OtherPlugins.java). Only a warning: nothing is blocked or changed.
import { Toolbar } from './native';

export type OtherPlugins = {
  read: boolean; // Supernote's list of who gets them could be read
  listening: string[]; // the others in it
  how: string; // to look into problems
};

const NONE: OtherPlugins = { read: false, listening: [], how: 'not checked yet' };

export async function otherPlugins(): Promise<OtherPlugins> {
  try {
    return { ...NONE, ...JSON.parse(await Toolbar.otherPlugins()) };
  } catch (e) {
    return { ...NONE, how: `couldn't be checked: ${String(e)}` };
  }
}

const list = (names: string[]) => (names.length < 2 ? names.join('') : `${names.slice(0, -1).join(', ')} and ${names[names.length - 1]}`);

/** The note's text, or '' when there's nothing to warn about. */
export function pluginWarning({ read, listening }: OtherPlugins): string {
  if (!read) return "Couldn't check whether other plugins notice touches on the page too.";
  if (!listening.length) return '';
  return (
    `${list(listening)} also ${listening.length > 1 ? 'notice' : 'notices'} touches on the page. ` +
    "One gesture may set off more than one plugin. If that happens, turn that gesture off in one of them, or turn off the other plugin in Supernote's plugin settings."
  );
}
