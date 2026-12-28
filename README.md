# Multitool for Supernote

A floating toolbar and more for Supernote's NOTE app. Your tools, favorite pens, page buttons, shortcuts, a zoom
window for small writing, and a clipboard for what you erased, all without leaving the page.

Made for the **Supernote Manta** (firmware Chauvet 3.30.45 or later), and only tested there. It may also run on the
Nomad, A5 X and A6 X with firmware that supports plugins.

## What it does

### The toolbar
- **Pen, Lasso, Eraser and Settings buttons** that float over your note. Drag them anywhere. Turn off any you don't need.
- **Tap a button again, or hold the pen on it, for its options.** Slide the pen to an option and lift to choose it.
  - **Pen:** 5 favorite pens, pen type, size and color. "Keep open" leaves the panel on the screen while you write.
  - **Lasso:** Select All, and moving items that ran off the page back onto it.
  - **Eraser:** Spot, Stroke and Region erasers, Erase All, Clear page, Restore page and the Multitool Clipboard.
- **Three custom buttons.** Each can be an eraser, a favorite pen, Insert, MagWrite, Quick Tap, a page button (next,
  previous, first, last, or back to the page you were on), or a button that rotates the toolbar.

### Insert
- **File:** pictures, pages from PDFs and other notes, and text from .txt and .docx files.
- **Shape:** 15 to choose from, such as a circle, square, triangle, star or arrow.
- **Page, Text box and Sticker** (opens Supernote's own Sticker page).
- **Remove last insert,** for when it isn't what you wanted.

### Layouts
- **Shapes:** ready-made toolbar shapes, or Automatic, which changes shape near the edges and corners.
- **User design:** arrange the buttons into your own shape.
- **Freeform:** put each button anywhere on the screen, by itself or joined to others.
- **Extras:** three sizes, save slots, auto rotate, magnets, and small tabs for moving and turning the toolbar with the pen.

### Shortcuts
Switch tools without the toolbar. Choose what each one switches to:
- the **stylus button** (one, two or three presses)
- taps with the **pen tip** or the **eraser end**
- **finger** taps, swipes and pinches
- double taps on the **side bars**
- your own **symbols,** drawn on the page with three fingers

With **Quick use,** the tool from before comes back after you've used the new one once. Shortcuts that are more likely to
get in the way are marked Experimental, and are off until you turn them on.

### Quick Tap
A clear space on the toolbar that reads the pen. Tap it one to four times, or write a symbol in it, to switch tools. For
example, write a P for your favorite pen or an X for the eraser. You can save up to 10 symbols.

### MagWrite
Write big in a zoom window, and it lands small on the page. Move the frame to where you want to write.
- Zoom from 1.5× to 6×, in three window sizes, horizontal or vertical.
- It has its own pen, lasso and erasers, and its own undo and redo.
- Open it with a button, or by spreading three fingers.

### Eraser
Choose what the pen's eraser end does: Spot, Stroke or Region.

### Multitool Clipboard
Keeps up to 100 things you erased, deleted or cut, with a picture of each. **Put back** returns one to the page. It
can't keep everything: headings and links, for example, aren't kept.

## Install

1. Download the `.snplg` file from the [latest release](https://github.com/rdeangelisiii/supernote-multitool/releases/latest)
   and copy it to the **MyStyle** folder on your Supernote.
2. On the Supernote, go to **Settings > Apps > Plugins > Choose Installation Package** and pick the file.
3. Open a note. When asked, allow Multitool to read and change files.

If the toolbar isn't there, tap **Multitool** in NOTE's side bar. That shows and hides it.

Multitool replaces Floating Toolbar, its test version. The two can't be installed side by side.

## Good to know

- **It relies on unofficial parts of Supernote's system.** Supernote's plugin tools can't float a toolbar over a note or
  switch NOTE's tools, so Multitool does that in ways Supernote doesn't document. A firmware update may break some of it.
- **NOTE's undo doesn't cover everything.** It can't bring back Clear page, or what you do in MagWrite's zoom window. Use
  Restore page, MagWrite's own undo or the Multitool Clipboard for those.
- **Other plugins may react to the same gestures.** The Shortcuts tab warns you when it finds one that might.

## Privacy

Multitool doesn't use the internet and doesn't ask for permission to. Your settings and the clipboard stay on your
Supernote. To delete what the clipboard holds, use **Clear all** before you uninstall.

## Build it yourself

You need Node 18 or later, JDK 17 and Android SDK 35 (with `ANDROID_HOME` set).

```sh
npm install
./buildPlugin.sh    # makes build/outputs/Multitool.snplg
```

In the code, the plugin's key and package are still called `FloatingToolbar` and `sntoolbar`. Changing them would make it
a different plugin, and people would lose their settings.

## Credits

- The build script and Android setup come from SnapMark (MIT, see [LICENSE.SnapMark](LICENSE.SnapMark)).
- The codes for Supernote's pen service were worked out by the community; see
  [Notipal](https://github.com/Laumss/sn-plugins).
