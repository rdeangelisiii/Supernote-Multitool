/**
 * Multitool plugin entry. PluginHost runs this when it loads the plugin.
 * @format
 */
import { AppRegistry, Image } from 'react-native';
import App from './App';
import { name as appName } from './app.json';
import { PluginManager } from 'sn-plugin-lib';
import { canReadNotes, startToolbar, toggleShown } from './src/controller';
import { startCapture } from './src/capture';
import { startFingerSymbols } from './src/fingersymbols';
import { startQuickTap } from './src/quicktap';
import { startMagWrite } from './src/magwrite';
import { startEraserEnd } from './src/eraserend';
import { startNoteClip } from './src/noteclip';

AppRegistry.registerComponent(appName, () => App);

PluginManager.init();

const SIDEBAR = 1; // NOTE's sidebar
const BUTTON_TOGGLE = 1;
const SHOW_NO_UI = 0;

async function start() {
  // Sidebar entry: show or hide the floating toolbar.
  await PluginManager.registerButton(SIDEBAR, ['NOTE'], {
    id: BUTTON_TOGGLE,
    name: 'Multitool',
    icon: Image.resolveAssetSource(require('./assets/toolbar.png')).uri,
    showType: SHOW_NO_UI,
  });
  // Settings stay reachable from the plugin's own settings entry, even with the gear button hidden.
  await PluginManager.registerConfigButton();
  PluginManager.registerButtonListener({
    onButtonPress(event) {
      if (Number(event.id) === BUTTON_TOGGLE) toggleShown();
    },
  });
  await startToolbar();
  startCapture(); // Settings > Shortcuts
  startFingerSymbols(); // ... and its symbols drawn with fingers
  startQuickTap(); // the Quick Tap custom button
  startMagWrite(); // Settings > MagWrite
  startNoteClip(canReadNotes); // Settings > Clipboard
  startEraserEnd(); // Settings > Eraser, what the pen's eraser end does
}

start().catch(e => console.warn('[toolbar] start failed', e));
