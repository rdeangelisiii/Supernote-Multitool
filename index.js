/**
 * Multitool plugin entry. PluginHost runs this when it loads the plugin.
 * @format
 */
import { AppRegistry, Image, NativeModules } from 'react-native';
import { name as appName } from './app.json';
import { PluginManager } from 'sn-plugin-lib';
import Problem from './src/problem';
import { startReady, startStep, startTrouble } from './src/startlog';

startStep('scripts running');

// Loaded here and not imported, so that something wrong in them still leaves a screen and a log file (src/startlog.ts).
let parts = null;
let wrong = null;
try {
  if (!NativeModules.FloatingToolbar) throw new Error("the toolbar's Android side isn't there");
  parts = {
    App: require('./App').default,
    ...require('./src/controller'),
    ...require('./src/capture'),
    ...require('./src/fingersymbols'),
    ...require('./src/quicktap'),
    ...require('./src/magwrite'),
    ...require('./src/noteclip'),
    ...require('./src/eraserend'),
  };
} catch (e) {
  wrong = e;
}

const Screen = parts ? parts.App : Problem;
AppRegistry.registerComponent(appName, () => Screen);

PluginManager.init();

const SIDEBAR = 1; // NOTE's sidebar
const BUTTON_TOGGLE = 1;
const SHOW_NO_UI = 0;

let allWell = true;
/** One part that fails doesn't keep the others from starting. */
async function part(what, job) {
  try {
    await job();
    startStep(what);
  } catch (e) {
    allWell = false;
    await startTrouble(what, e);
  }
}

async function start() {
  // Sidebar entry: show or hide the floating toolbar.
  if (parts) {
    await part('side bar button', () =>
      PluginManager.registerButton(SIDEBAR, ['NOTE'], {
        id: BUTTON_TOGGLE,
        name: 'Multitool',
        icon: Image.resolveAssetSource(require('./assets/toolbar.png')).uri,
        showType: SHOW_NO_UI,
      }),
    );
  }
  // Settings stay reachable from the plugin's own settings entry, even with the gear button hidden.
  await part('settings entry', () => PluginManager.registerConfigButton());
  if (!parts) {
    await startTrouble('loading the plugin', wrong);
    return;
  }
  await part('side bar button heard', () =>
    PluginManager.registerButtonListener({
      onButtonPress(event) {
        if (Number(event.id) === BUTTON_TOGGLE) parts.toggleShown();
      },
    }),
  );
  await part('toolbar', () => parts.startToolbar());
  await part('shortcuts', () => parts.startCapture()); // Settings > Shortcuts
  await part('finger symbols', () => parts.startFingerSymbols()); // ... and its symbols drawn with fingers
  await part('Quick Tap', () => parts.startQuickTap()); // the Quick Tap custom button
  await part('MagWrite', () => parts.startMagWrite()); // Settings > MagWrite
  await part('clipboard', () => parts.startNoteClip(parts.canReadNotes)); // Settings > Clipboard
  await part('eraser end', () => parts.startEraserEnd()); // Settings > Eraser, what the pen's eraser end does
  if (allWell) startReady();
}

start().catch(e => startTrouble('start', e));
