package com.sntoolbar;

import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;

import androidx.annotation.NonNull;

import com.facebook.react.bridge.Arguments;
import com.facebook.react.bridge.Promise;
import com.facebook.react.bridge.ReactApplicationContext;
import com.facebook.react.bridge.ReactContextBaseJavaModule;
import com.facebook.react.bridge.ReactMethod;
import com.facebook.react.bridge.ReadableMap;
import com.facebook.react.bridge.ReadableArray;
import com.facebook.react.bridge.WritableArray;
import com.facebook.react.bridge.WritableMap;
import com.facebook.react.modules.core.DeviceEventManagerModule;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * JS bridge for the floating toolbar ("FloatingToolbar" in NativeModules).
 *
 * The toolbar is a system overlay window (PluginHost may draw over other apps). It is shown only
 * while NOTE is the app in front, and only when JS has enabled it.
 *
 * Events to JS: ftTap {button}, ftMoved {x, y}, ftOption {id}, ftMenuClosed, ftVisible {visible, pkg, activity}.
 */
public class ToolbarModule extends ReactContextBaseJavaModule {
    private static final String TAG = "FloatingToolbar";
    private static final String PREFS = "floating_toolbar";
    private static final long WATCH_MS = 700;
    private static final float[] SCALES = {0.8f, 1.0f, 1.25f};

    private final Handler main = new Handler(Looper.getMainLooper());
    /** One thread for all pen-service calls, so they reach the service in order. */
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    /** No-ink area updates get their own lane, so they never wait behind pen or tool requests. */
    private final ExecutorService areas = Executors.newSingleThreadExecutor();

    private ToolbarView toolbar;
    private boolean toolbarAttached;
    private WindowManager.LayoutParams toolbarParams;

    /** The Freeform layout (each button on its own) takes the toolbar's place while freeJson isn't empty. */
    private FreeToolbar free;
    private String freeJson = "";

    private OptionMenu menu;
    private WindowManager.LayoutParams menuParams;

    private boolean enabled;
    private volatile boolean noteInFront;
    private volatile boolean docInFront; // the Document app, with Show in PDFs on

    /** A page the toolbar and the shortcuts are for is in front: NOTE's, or a document's with Show in PDFs on. */
    private boolean pageInFront() {
        return noteInFront || docInFront;
    }
    private int sizeLevel = 1;
    private boolean showSettings = true;
    private String tools = "pen,lasso,eraser"; // which of them are on the toolbar
    private int moveMode = ToolbarView.MOVE_DRAG;
    private boolean holdSettings = true;
    private boolean tabSettings = false; // a double tap on the pull tab opens and closes Settings
    /** Automatic shape changes near edges: 1 when released, 2 while dragging. */
    /** A shape chosen in Settings (ToolbarView.shapeOf(family, turn)), or -1 for Automatic. */
    private int fixedShape = -1;
    private boolean autoRotate = false; // a fixed shape turns to fit the edge or corner it's near
    private int rotatedShape = -1; // Auto rotate: the turn the fixed shape has now
    private boolean mirrored = false; // ... and whether the User design is mirrored now
    private boolean turnedByHand = false; // ... chosen with Rotate: it stays until the next drag

    /** The shape to show: Automatic's, the fixed one, or the fixed one as Auto rotate turned it. */
    private int shownShape() {
        if (fixedShape < 0) return shape;
        if (autoRotate && rotatedShape >= 0 && rotatedShape / 4 == fixedShape / 4) return rotatedShape;
        return fixedShape;
    }

    private boolean shownMirror() {
        return autoRotate && mirrored && shownShape() == rotatedShape && rotatedShape / 4 == ToolbarView.FAM_USER;
    }

    /** Automatic uses the alternate shapes: wide diamond, Tetris and L/J instead of diamond, line and corner. */
    private boolean autoAlt = false;
    private int autoTurn = 0; // Automatic: the middle shape's quarter turns
    /** The custom buttons as JS describes them (JSON list, see ToolbarView.setCustoms). */
    private String customsJson = "[]";
    /** The user's own shapes (JSON, see ToolbarView.setUserDesign). */
    private String userDesignJson = "{}";
    /** Magnet: a toolbar released near an edge or corner clicks against it. */
    private boolean magnet = false;
    private int topLine = 0; // nothing of ours goes above this (0: up to the top edge): Supernote's pull-down menu starts there
    private boolean dragTabOn = true; // a pull tab under the toolbar while it sits at the top
    private boolean pullTabAlways = false; // the pull tab everywhere, not only at the top
    private boolean rotateTab = false, rotateTabHover = false; // a small handle that turns the toolbar
    private boolean pullTabRotate = false;     // ... a double tap on it with the pen turns the toolbar
    private boolean pullTabHover = false;  // ... but only when the pen hovers over the toolbar
    /** The toolbar's current Automatic shape (ToolbarView.shapeOf), remembered with its position. */
    private int shape = ToolbarView.SHAPE_DIAMOND;
    /** Toolbar size when the drag started: the zones are judged by this box under the finger. */
    private int dragW, dragH;
    private int[] dragTab = new int[4]; // the part of that for a pull tab that doesn't show
    private boolean penOverToolbar = false;
    private boolean penOverMenu = false;
    private final Rect menuRect = new Rect();
    private int menuDragX, menuDragY; // where the panel was when its grip drag started
    private String lastAreas = null; // what was last sent, to skip repeat binder calls
    private boolean penDragInkBlock = false; // the pen is dragging the toolbar from its tab
    private boolean penOnTabBlock = false;   // the pen is over the drag tab (hovering or touching)
    private boolean previewShown = false;    // Back's page preview covers the screen
    private boolean settingsInkBlock = false; // the Settings screen is open: no ink on the note under it
    private String penLabel = "";
    private int penType = ToolbarView.PEN_NEEDLE;
    private int penColor = 0;
    private String activeTool;
    private String eraserKind = "";
    /** Saved window position; UNSET until the toolbar has been placed (then the default spot). */
    private static final int UNSET = Integer.MIN_VALUE;
    private int posX = UNSET, posY = UNSET;

    private Thread watcher;
    private volatile boolean watching;

    public ToolbarModule(ReactApplicationContext ctx) {
        super(ctx);
    }

    @NonNull
    @Override
    public String getName() {
        return "FloatingToolbar";
    }

    private Context ctx() {
        return getReactApplicationContext();
    }

    private WindowManager wm() {
        return (WindowManager) ctx().getSystemService(Context.WINDOW_SERVICE);
    }

    private void emit(String event, WritableMap data) {
        try {
            getReactApplicationContext()
                    .getJSModule(DeviceEventManagerModule.RCTDeviceEventEmitter.class)
                    .emit(event, data);
        } catch (Exception e) {
            Log.w(TAG, "emit " + event + " failed: " + e);
        }
    }

    private int[] screenSize() {
        DisplayMetrics m = new DisplayMetrics();
        wm().getDefaultDisplay().getRealMetrics(m);
        return new int[]{m.widthPixels, m.heightPixels};
    }

    // ------------------------------------------------------------------ JS API

    /** Required by NativeEventEmitter. */
    @ReactMethod
    public void addListener(String eventName) {}

    @ReactMethod
    public void removeListeners(double count) {}

    /** size: 0 small, 1 medium, 2 large. x/y: saved position or -1 for the default spot. */
    @ReactMethod
    public void configure(ReadableMap cfg) {
        sizeLevel = cfg.hasKey("size") ? cfg.getInt("size") : sizeLevel;
        showSettings = !cfg.hasKey("showSettings") || cfg.getBoolean("showSettings");
        if (cfg.hasKey("tools")) tools = cfg.getString("tools");
        if (cfg.hasKey("moveMode")) moveMode = cfg.getInt("moveMode");
        if (cfg.hasKey("holdSettings")) holdSettings = cfg.getBoolean("holdSettings");
        if (cfg.hasKey("tabSettings")) tabSettings = cfg.getBoolean("tabSettings");
        if (cfg.hasKey("fixedShape")) fixedShape = cfg.getInt("fixedShape");
        if (cfg.hasKey("autoAlt")) autoAlt = cfg.getBoolean("autoAlt");
        if (cfg.hasKey("autoRotate")) autoRotate = cfg.getBoolean("autoRotate");
        if (cfg.hasKey("autoTurn")) autoTurn = cfg.getInt("autoTurn") & 3;
        if (cfg.hasKey("customs")) customsJson = cfg.getString("customs");
        if (cfg.hasKey("userDesign")) userDesignJson = cfg.getString("userDesign");
        if (cfg.hasKey("free")) freeJson = cfg.getString("free");
        if (cfg.hasKey("magnet")) magnet = cfg.getBoolean("magnet");
        if (cfg.hasKey("topLine")) topLine = cfg.getInt("topLine");
        if (cfg.hasKey("dragTab")) dragTabOn = cfg.getBoolean("dragTab");
        if (cfg.hasKey("pullTab")) pullTabAlways = cfg.getBoolean("pullTab");
        if (cfg.hasKey("rotateTab")) rotateTab = cfg.getBoolean("rotateTab");
        if (cfg.hasKey("rotateTabHover")) rotateTabHover = cfg.getBoolean("rotateTabHover");
        if (cfg.hasKey("tabRotate")) pullTabRotate = cfg.getBoolean("tabRotate");
        if (cfg.hasKey("tabHover")) pullTabHover = cfg.getBoolean("tabHover");
        if (cfg.hasKey("shape")) shape = cfg.getInt("shape");
        penLabel = cfg.hasKey("penLabel") ? cfg.getString("penLabel") : penLabel;
        if (cfg.hasKey("penType")) penType = cfg.getInt("penType");
        if (cfg.hasKey("penColor")) penColor = cfg.getInt("penColor");
        if (cfg.hasKey("x")) posX = cfg.getInt("x");
        if (cfg.hasKey("y")) posY = cfg.getInt("y");
        // JS sends -1/-1 for "never moved". Any other value, negative ones too (a toolbar flush
        // with the left or top edge sits a few pixels past it), is a real position.
        if (posX == -1 && posY == -1) posX = posY = UNSET;
        main.post(this::applyConfig);
    }

    private HostLog hostLog;
    private final Runnable docAreasAgain = () -> {
        lastAreas = null;
        updateDisabledAreas();
    };

    /** The Document app's own tool bar: no ink under it either, see there. */
    private final DocBar docBar = new DocBar(main, this::screenSize, () -> {
        if (!docInFront) return;
        lastAreas = null;
        updateDisabledAreas();
    });

    /** Nothing of ours needs blocking any more. After updates sent before. */
    private void letGo() {
        final List<Rect> rects = docInFront ? docBar.rects() : new ArrayList<>();
        areas.execute(() -> HostPen.setDisabledAreas(rects));
    }

    /** Settings > Show in PDFs. */
    @ReactMethod
    public void setDocs(boolean on) {
        main.post(() -> {
            if (HostApps.docs == on) return;
            HostApps.docs = on;
            front(HostApps.docLast && frontPkg.equals(HostApps.DOC));
            syncVisibility();
        });
    }

    /** doc: the Document app is in front. (HostApps.docLast stays while a screen of ours, or Supernote's, is over it.) */
    private void front(boolean doc) {
        docInFront = doc && HostApps.docs;
        if (docInFront) docBar.look();
        lastAreas = null; // the areas have the app's name on them
    }

        /** Resolves after ms milliseconds (JS timers don't run while the plugin is in the background). */
    @ReactMethod
    public void delay(double ms, Promise p) {
        main.postDelayed(() -> p.resolve(null), (long) ms);
    }

    /**
     * Start following NOTE's tool changes from the system log. Emits ftHostTool
     * {kind: "pen" | "eraser" | "lasso", type?, size?, color?, line}.
     */
    @ReactMethod
    public void watchHostTool() {
        if (hostLog != null) return;
        hostLog = new HostLog((kind, type, size, color, line) -> {
            WritableMap m = Arguments.createMap();
            m.putString("kind", kind);
            if (type != null) m.putInt("type", type);
            if (size != null) m.putInt("size", size);
            if (color != null) m.putInt("color", color);
            m.putString("line", line);
            if (HostLog.doc) m.putBoolean("doc", true);
            if (HostLog.doc && HostLog.docPicked) m.putBoolean("picked", true);
            int[] bar = HostLog.doc ? null : HostLog.bar;
            if (bar != null) {
                WritableArray at = Arguments.createArray();
                for (int v : bar) at.pushInt(v);
                m.putArray("bar", at);
            }
            emit("ftHostTool", m);
        });
        // The Document app opened its page to the pen: our no-ink areas go out again, once at once and once when it's done.
        HostLog.docAreas = () -> main.post(() -> {
            if (!docInFront) return;
            main.removeCallbacks(docAreasAgain);
            main.postDelayed(docAreasAgain, 30);
            main.postDelayed(docAreasAgain, 150);
            docBar.look();
        });
        hostLog.start();
        Thread others = new Thread(OtherPlugins::readLog, "toolbar-other-plugins"); // who asked for touches: see there
        others.setDaemon(true);
        others.start();
    }

    /** Which button gets the thick "in use" ring: "pen", "lasso", "eraser" or "" for none. */
    @ReactMethod
    public void setActiveTool(String tool) {
        activeTool = tool == null || tool.isEmpty() ? null : tool;
        main.post(() -> {
            if (toolbar != null) toolbar.setActiveTool(activeTool);
            if (free != null) free.setActiveTool(activeTool);
            if (menu != null) updateDisabledAreas(); // see listBlocks
        });
    }

    /** Size label, pen type and pen color shown on the Pen button. */
    @ReactMethod
    public void setPenDisplay(String label, double type, double color) {
        penLabel = label == null ? "" : label;
        penType = (int) type;
        penColor = (int) color;
        main.post(() -> {
            if (toolbar != null) {
                toolbar.setPenType(penType);
                toolbar.setPenColor(penColor);
                toolbar.setHoldForSettings(holdSettings);
                toolbar.setTabSettings(tabSettings);
        toolbar.setTabOnHover(pullTabAlways && pullTabHover);
        toolbar.setTabRotate(pullTabRotate);
        toolbar.setRotateTab(rotateTab, rotateTabHover);
                toolbar.setUserDesign(userDesignJson);
                toolbar.setTools(tools);
                toolbar.setCustoms(customsJson);
                toolbar.setMirror(shownMirror());
        toolbar.setShape(shownShape());
                toolbar.configure(sizeLevel, showSettings, moveMode, penLabel);
            }
            if (freeShown()) configureFree();
        });
    }

    /** The eraser that the Eraser button selects, and names: spot, stroke or region. */
    @ReactMethod
    public void setEraserKind(String kind) {
        eraserKind = kind == null ? "" : kind;
        main.post(() -> {
            if (toolbar != null) toolbar.setEraserKind(eraserKind);
            if (free != null) free.setEraserKind(eraserKind);
        });
    }

    /** Whether the toolbar should show while NOTE is in front. */
    @ReactMethod
    public void setEnabled(boolean on) {
        enabled = on;
        if (on) startWatching();
        main.post(this::syncVisibility);
    }

    /**
     * Open Supernote's own page for this plugin (Settings → Apps → Plugins → this plugin),
     * which has the Uninstall button. Unofficial: the Settings app's screen names are not
     * documented, so fall back to the Plugins list, then to Settings itself.
     * Resolves with which page was opened: "detail", "list", "settings" or "failed: …".
     */
    @ReactMethod
    public void openPluginPage(String pluginId, Promise p) {
        String[][] tries = {
                {"detail", "com.ratta.settings.application.PluginDetailFragment"},
                {"list", "com.ratta.settings.application.PluginManagerFragment"},
        };
        String error = "";
        for (String[] t : tries) {
            try {
                Intent i = new Intent(t[1]);
                i.setComponent(new ComponentName("com.ratta.settings", "com.ratta.settings.SettingsActivity"));
                i.putExtra("pluginId", pluginId);
                i.putExtra("fromAPP", pluginId);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                ctx().startActivity(i);
                p.resolve(t[0]);
                return;
            } catch (Exception e) {
                error = e.toString();
                Log.w(TAG, "openPluginPage " + t[0] + " failed: " + e);
            }
        }
        try {
            Intent i = new Intent(Settings.ACTION_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx().startActivity(i);
            p.resolve("settings");
        } catch (Exception e) {
            p.resolve("failed: " + error);
        }
    }

    @ReactMethod
    public void isEnabled(Promise p) {
        p.resolve(enabled);
    }

    @ReactMethod
    public void canDrawOverlays(Promise p) {
        p.resolve(Settings.canDrawOverlays(ctx()));
    }

    /** Switch NOTE's tool through the system pen service (unofficial). */
    @ReactMethod
    public void setPen(double type, double width, double color, Promise p) {
        io.execute(() -> p.resolve(HostPen.setPen((int) type, (int) width, (int) color)));
    }

    /** Options panel beside the toolbar. json: see OptionMenu. */
    @ReactMethod
    public void showMenu(String json) {
        main.post(() -> openMenu(json));
    }

    @ReactMethod
    public void hideMenu() {
        main.post(this::closeMenu);
    }

    @ReactMethod
    public void getPrefs(Promise p) {
        p.resolve(prefs().getString("json", null));
    }

    @ReactMethod
    public void setPrefs(String json) {
        prefs().edit().putString("json", json).apply();
    }

    // ------------------------------------------------------------------ Rotate

    /**
     * The Rotate custom button on Automatic. Middle of the screen: resolves "middle" (JS turns the
     * shape). Along an edge: jumps to the opposite edge. In a corner: to the other corner on the
     * same (top or bottom) edge. The shape follows the new spot as if dropped there.
     */
    @ReactMethod
    public void autoRotate(Promise p) {
        main.post(() -> {
            if (!toolbarAttached || toolbar == null) {
                p.resolve("hidden");
                return;
            }
            int[] s = screenSize();
            int zone = mm(EDGE_ZONE_MM);
            Rect r = withoutTab(toolbarRect());
            boolean left = r.left < zone, right = s[0] - r.right < zone;
            boolean top = r.top < topLine + zone, bottom = s[1] - r.bottom < zone;
            boolean side = left || right, end = top || bottom;
            if (!side && !end) {
                p.resolve("middle");
                return;
            }
            int x = r.left, y = r.top;
            if (side) x = s[0] - r.right;          // corner or side edge: mirror left <-> right
            else y = topLine + s[1] - r.bottom;    // top or bottom edge: mirror top <-> bottom
            turnTo(new Rect(x, y, x + r.width(), y + r.height()));
            p.resolve("moved");
        });
    }

    /** Rotate with Auto rotate on: a quarter turn where it is, until it's dragged again. */
    @ReactMethod
    public void turnToolbar() {
        main.post(() -> {
            if (!toolbarAttached || toolbar == null || fixedShape < 0 || !autoRotate) return;
            rotatedShape = ToolbarView.shapeOf(fixedShape / 4, toolbar.shape() + (shownMirror() ? 3 : 1)); // clockwise
            turnedByHand = true;
            turnTo(withoutTab(toolbarRect()));
        });
    }

    private void turnTo(Rect r) {
        closeMenu();
        reshape(r, true);
        try {
            wm().updateViewLayout(toolbar, toolbarParams);
        } catch (Exception e) {
            Log.w(TAG, "rotate move: " + e);
        }
        posX = toolbarParams.x;
        posY = toolbarParams.y;
        updateDisabledAreas();
        WritableMap m = Arguments.createMap();
        m.putInt("x", posX);
        m.putInt("y", posY);
        m.putInt("shape", shape);
        emit("ftMoved", m);
    }


    // ------------------------------------------------------------------ Capture (Settings > Shortcuts)
    // A screen-wide input monitor for gestures (see CaptureMonitor). Runs while Capture is on.

    private boolean captureOn = false;
    private CaptureMonitor capture;
    private SideBarWatcher sideBar;
    private PenLog penLog;
    private java.util.Set<String> captureEnabled = new java.util.HashSet<>();

    /** on: Capture on or off. enabled: comma-separated gesture ids set to do something. */
    @ReactMethod
    public void captureConfig(boolean on, String enabled) {
        main.post(() -> {
            captureOn = on;
            captureEnabled = new java.util.HashSet<>(java.util.Arrays.asList(enabled.split(",")));
            if (on) startWatching(); // knows when NOTE is in front, even with the toolbar off
            updateMonitor();
            if (capture != null) capture.enabled = captureEnabled;
            if (on && sideBar == null) {
                sideBar = new SideBarWatcher((g, words) -> {
                    if (!captureOn || !pageInFront()) return;
                    WritableMap m = Arguments.createMap();
                    m.putString("gesture", g);
                    m.putString("words", words);
                    emit("ftCapture", m);
                });
                sideBar.start();
            } else if (!on && sideBar != null) {
                sideBar.stop();
                sideBar = null;
            }
            if (sideBar != null) sideBar.enabled = captureEnabled;
            updatePenLog();
        });
    }

    /** The pen coming near and leaving, for the shortcuts and for the buttons' no-ink areas (PenGuard). */
    private void updatePenLog() {
        boolean want = captureOn || enabled;
        if (want && penLog == null) {
            penLog = new PenLog(new PenLog.Listener() {
                @Override
                public void onPenKey(String key, boolean down, long at) {
                    CaptureMonitor c = capture;
                    if (captureOn && c != null) c.penKey(key, down, at);
                    if (!"BTN_STYLUS".equals(key)) main.post(() -> guard.pen(down));
                }

                @Override
                public void onPlace(int axis, int value) {
                    main.post(() -> guard.place(axis, value));
                }

                @Override
                public void onNoteArea(int index, int l, int t, int w, int h, long at) {
                    main.post(() -> {
                        lastAreas = null; // it replaced ours
                        int[] sz = screenSize();
                        boolean none = w >= NOTE_FORGETS, full = !none && w >= sz[0] && h >= sz[1];
                        guard.noteSent(index, new Rect(l, t, l + w, t + h), full, none, at);
                    });
                }

                @Override
                public void onDrawn() {
                    main.post(guard::drewOnPage);
                }

                @Override
                public void onStopped() {
                    main.post(guard::stop);
                }
            });
            penLog.start();
        } else if (!want && penLog != null) {
            penLog.stop();
            penLog = null;
            guard.stop();
        }
    }

    private long areasSentAt = 0; // when a list of ours went out last
    private static final int NEAR_BUTTON = 90; // the pen moves this much, in pixels, between being sensed and landing
    private static final float PEN_UNIT = 1920f / 16224f; // the pen reader counts 16224 x 21632 on the 1920 x 2560 screen

    private final PenGuard guard = new PenGuard(new PenGuard.Host() {
        @Override
        public void later(Runnable r, long ms) {
            main.postDelayed(r, ms);
        }

        @Override
        public void cancel(Runnable r) {
            main.removeCallbacks(r);
        }

        @Override
        public long now() {
            return System.currentTimeMillis();
        }

        @Override
        public long sentAt() {
            return areasSentAt;
        }

        @Override
        public int atButtons(int x, int y) {
            int[] sz = screenSize();
            if (sz[0] != 1920 || sz[1] != 2560 || wm().getDefaultDisplay().getRotation() != 0) return -1;
            int px = Math.round(x * PEN_UNIT), py = Math.round(y * PEN_UNIT);
            for (Rect r : ownRects(true)) {
                r.inset(-NEAR_BUTTON, -NEAR_BUTTON);
                if (r.contains(px, py)) return 1;
            }
            return 0;
        }

        @Override
        public void changed(boolean again) {
            if (again) lastAreas = null;
            updateDisabledAreas();
        }

        @Override
        public void blockPage() {
            int[] sz = screenSize();
            lastAreas = null;
            areasSentAt = System.currentTimeMillis();
            areas.execute(() -> HostPen.setDisabledAreas(java.util.Collections.singletonList(new Rect(0, 0, sz[0], sz[1]))));
        }
    });

    /** The buttons, their tabs and an open list: those the pen is at, or all of them. */
    private List<Rect> ownRects(boolean all) {
        List<Rect> rects = new ArrayList<>();
        if (toolbarAttached && (all || penOverToolbar)) {
            // One square per button (NOTE takes rectangles only), plus its small tabs, so
            // the empty parts of the toolbar's window stay writable.
            for (Rect r : toolbar.noInkRects()) {
                r.offset(toolbarParams.x, toolbarParams.y);
                rects.add(r);
            }
        }
        if (freeShown()) rects.addAll(free.noInkRects(all));
        if (menu != null && (all || penOverMenu)) rects.add(new Rect(menuRect));
        return rects;
    }

    // With the lasso, a tap on an empty spot makes NOTE paste. One that only closes a list of ours must not get to it.
    private static final long LIST_TAP_MS = 400;
    private boolean listTap = false; // that tap may still be going on
    private final Runnable listTapOver = () -> {
        listTap = false;
        updateDisabledAreas();
    };

    private boolean listBlocks() {
        return listTap || (menu != null && !menu.keepOpen && "lasso".equals(activeTool));
    }

    // ------------------------------------------------------------------ the pen's eraser end (Settings > Eraser)

    private final EraserCommand eraserCommand = new EraserCommand();

    private NoteChanges noteChanges;

    /** Settings > Clipboard on or off: tell what changes on NOTE's page. */
    @ReactMethod
    public void noteChanges(boolean on) {
        main.post(() -> {
            if (on == (noteChanges != null)) return;
            if (!on) {
                noteChanges.stop();
                noteChanges = null;
                return;
            }
            noteChanges = new NoteChanges((kind, type) -> {
                WritableMap m = Arguments.createMap();
                m.putString("kind", kind);
                m.putInt("type", type);
                emit("ftNoteChange", m);
            });
            noteChanges.start();
        });
    }


    /** Settings > Eraser: look for the command in NOTE's app (once). Answers what was found: "yes" or "no", then words. */
    @ReactMethod
    public void eraserFind(Promise p) {
        Thread t = new Thread(() -> {
            synchronized (eraserCommand) {
                if ("not looked up yet".equals(eraserCommand.words)) eraserCommand.look(ctx(), HostApps.NOTE);
            }
            DexRun.Message[] m = eraserCommand.found;
            p.resolve((m == null ? "no " : m[2] != null ? "yes, with Region " : "yes ") + eraserCommand.words);
        }, "toolbar-eraser");
        t.setDaemon(true);
        t.start();
    }

    /** Settings > Eraser: tell the pen service what the eraser end is (0 spot, 1 stroke), in the way NOTE does. */
    @ReactMethod
    public void eraserSend(double type, Promise p) {
        DexRun.Message[] m = eraserCommand.found;
        areas.execute(() -> p.resolve(m != null && HostPen.setEraserEnd(m[(int) type])));
    }

    // ------------------------------------------------------------------ the Multitool Clipboard (src/undoclip.ts)

    private final ExecutorService clipWork = Executors.newSingleThreadExecutor();
    private ClipStore clipStore;

    private interface ClipJob { Object run(ClipStore s) throws Exception; }

    private java.io.File clipDir() { return new java.io.File(ctx().getFilesDir(), "floating_toolbar_undo"); }

    private void clip(Promise p, ClipJob job) {
        clipWork.execute(() -> {
            try {
                if (clipStore == null) clipStore = new ClipStore(clipDir());
                p.resolve(job.run(clipStore));
            } catch (Throwable t) {
                p.reject("clipboard", String.valueOf(t.getMessage()));
            }
        });
    }

    @ReactMethod
    public void clipNext(Promise p) { clip(p, ClipStore::next); }

    @ReactMethod
    public void clipFile(String id, double no, String from, Promise p) { clip(p, s -> s.addFile(id, (int) no, from)); }

    @ReactMethod
    public void clipSave(String id, String info, String data, String picture, Promise p) {
        clip(p, s -> {
            byte[] png = null;
            try {
                Bitmap b = ClipPicture.draw(picture, clipDir());
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                b.compress(Bitmap.CompressFormat.PNG, 100, out);
                b.recycle();
                png = out.toByteArray();
            } catch (Throwable t) {
                Log.w(TAG, "clipboard picture: " + t); // the item counts without it too
            }
            s.save(id, info, data, png);
            return null;
        });
    }

    @ReactMethod
    public void clipList(Promise p) { clip(p, ClipStore::list); }

    @ReactMethod
    public void clipData(String id, Promise p) { clip(p, s -> s.data(id)); }

    @ReactMethod
    public void clipPicture(String id, Promise p) {
        clip(p, s -> android.util.Base64.encodeToString(s.picture(id), android.util.Base64.NO_WRAP));
    }

    /** An item drawn large, as a PNG: what clipSave gets as its picture, to fit in w x h pixels. Nothing is kept. */
    @ReactMethod
    public void clipDraw(String picture, double w, double h, Promise p) {
        clip(p, s -> {
            Bitmap b = ClipPicture.draw(picture, clipDir(), Math.max(100, Math.min(3000, (int) w)), Math.max(100, Math.min(3000, (int) h)), 4);
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            b.compress(Bitmap.CompressFormat.PNG, 100, out);
            b.recycle();
            return android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP);
        });
    }

    @ReactMethod
    public void clipFileOut(String name, String to, Promise p) {
        clip(p, s -> {
            try {
                s.copyOut(name, new java.io.File(to));
                return true;
            } catch (java.io.IOException e) {
                return false;
            }
        });
    }

    @ReactMethod
    public void clipFileDone(String path) {
        java.io.File f = new java.io.File(path);
        if (f.getName().matches("undo-[0-9]+-[0-9]+\\.[a-z0-9]+")) clipWork.execute(f::delete);
    }

    @ReactMethod
    public void clipDelete(String id, Promise p) {
        clip(p, s -> {
            s.delete(id);
            return null;
        });
    }

    @ReactMethod
    public void clipClear(Promise p) {
        clip(p, s -> {
            s.clear();
            return null;
        });
    }


    /** Which other plugins get the touches on the page too (OtherPlugins.java), as JSON. */
    @ReactMethod
    public void otherPlugins(Promise p) {
        Thread t = new Thread(() -> {
            try {
                p.resolve(OtherPlugins.look(ctx()));
            } catch (Throwable e) {
                p.reject("OTHER_PLUGINS", String.valueOf(e));
            }
        }, "toolbar-other-plugins");
        t.setPriority(Thread.MIN_PRIORITY);
        t.setDaemon(true);
        t.start();
    }

    /** Insert > Sticker: open Supernote's Sticker page (StickerPage.java); answers with JSON. */
    @ReactMethod
    public void openSticker(Promise p) {
        Thread t = new Thread(() -> {
            try {
                p.resolve(StickerPage.open(ctx()));
            } catch (Throwable e) {
                p.reject("STICKER", String.valueOf(e));
            }
        }, "toolbar-sticker");
        t.setDaemon(true);
        t.start();
    }

    /** The lines that look like these outlines: {width, lines}, or null. */
    @ReactMethod
    public void centerLines(com.facebook.react.bridge.ReadableArray parts, double wide, Promise p) {
        java.util.List<float[]> list = new java.util.ArrayList<>();
        for (int i = 0; i < parts.size(); i++) {
            com.facebook.react.bridge.ReadableArray a = parts.getArray(i);
            float[] q = new float[a.size()];
            for (int k = 0; k < q.length; k++) q[k] = (float) a.getDouble(k);
            list.add(q);
        }
        lineWork.execute(() -> {
            try {
                CenterLine.Result r = CenterLine.of(list, (float) wide);
                if (r == null) {
                    p.resolve(null);
                    return;
                }
                com.facebook.react.bridge.WritableArray lines = com.facebook.react.bridge.Arguments.createArray();
                for (float[] l : r.lines) {
                    com.facebook.react.bridge.WritableArray one = com.facebook.react.bridge.Arguments.createArray();
                    for (float v : l) one.pushDouble(v);
                    lines.pushArray(one);
                }
                com.facebook.react.bridge.WritableMap out = com.facebook.react.bridge.Arguments.createMap();
                out.putDouble("width", r.width);
                out.putArray("lines", lines);
                p.resolve(out);
            } catch (Throwable t) {
                Log.w(TAG, "center lines: " + t);
                p.resolve(null);
            }
        });
    }

    private final ExecutorService lineWork = Executors.newSingleThreadExecutor();

    /** Cut a part (in pixels of a page of w x h) out of an image of the page. */
    @ReactMethod
    public void cutPicture(String image, double w, double h, com.facebook.react.bridge.ReadableMap part, String dst, Promise p) {
        lineWork.execute(() -> {
            Bitmap cut = null;
            try {
                android.graphics.BitmapRegionDecoder d = android.graphics.BitmapRegionDecoder.newInstance(image, false);
                double k = d.getWidth() / w;
                // Turned another way than the page: not this one.
                if (Math.abs(d.getHeight() / h - k) > 0.02 * k) {
                    d.recycle();
                    p.resolve(false);
                    return;
                }
                android.graphics.Rect r = new android.graphics.Rect((int) Math.round(part.getDouble("left") * k), (int) Math.round(part.getDouble("top") * k), (int) Math.round(part.getDouble("right") * k), (int) Math.round(part.getDouble("bottom") * k));
                cut = r.intersect(0, 0, d.getWidth(), d.getHeight()) ? d.decodeRegion(r, null) : null;
                d.recycle();
                p.resolve(cut != null && !savePng(cut, dst).isEmpty());
            } catch (Throwable t) {
                Log.w(TAG, "cut picture: " + t);
                p.resolve(false);
            } finally {
                if (cut != null) cut.recycle();
            }
        });
    }

    /** To look into problems: is there a file, or at least its folder? Without names. */
    @ReactMethod
    public void whatIsAt(String path, Promise p) {
        java.io.File f = new java.io.File(path), dir = f.getParentFile();
        if (path.isEmpty()) p.resolve("no file named");
        else if (f.exists()) p.resolve(f.length() + " bytes" + (f.canRead() ? "" : ", not readable"));
        else if (dir == null || !dir.isDirectory()) p.resolve("not there, nor its folder");
        else {
            String[] in = dir.list();
            p.resolve("not there; its folder " + (in == null ? "can't be looked into" : "has " + in.length + " files"));
        }
    }

    /** Copies that weren't deleted when they should have been (the plugin was restarted). */
    @ReactMethod
    public void clipSweep(com.facebook.react.bridge.ReadableArray dirs, double before) {
        java.util.List<String> list = new java.util.ArrayList<>();
        for (int i = 0; i < dirs.size(); i++) list.add(dirs.getString(i));
        clipWork.execute(() -> {
            for (String dir : list) {
                java.io.File[] all = new java.io.File(dir).listFiles();
                if (all == null) continue;
                for (java.io.File f : all) if (f.getName().matches("undo-[0-9]+-[0-9]+\\.[a-z0-9]+") && f.lastModified() < before) f.delete();
            }
        });
    }


    /**
     * How close together pen tip taps are to count as a double or triple tap (ms, touch to touch; screen pixels),
     * and how long the eraser end is held close to count as brought close (ms).
     */
    @ReactMethod
    public void captureTaps(double gapMs, double nearPx, double eraserMs) {
        CaptureMonitor.eraserMs = (long) eraserMs;
        CaptureMonitor.tapGap = (long) gapMs;
        CaptureMonitor.tapNear = (float) nearPx;
    }

    /** Symbols drawn with three fingers: on (and some are saved), and the wait for another line (ms): on the note, and for a new one. */
    @ReactMethod
    public void fingerSymbols(boolean on, double pauseMs, double drawMs) {
        FingerSymbols.fingers = on ? FingerSymbols.THREE : 0;
        FingerSymbols.drawMs = (int) drawMs;
        FingerSymbols.pauseMs = (int) pauseMs;
    }

    /**
     * Auto-erase tap spots: the pen strokes NOTE has made since its count was `before` (-1: its log
     * hasn't told of any stroke, so not known; -2: the pen has touched the screen again since the taps).
     */
    @ReactMethod
    public void captureMarks(double before, Promise p) {
        CaptureMonitor c = capture;
        if (c == null || c.touchedSince) p.resolve(-2);
        else p.resolve(HostLog.trailsSeen ? HostLog.inks - (int) before : -1);
    }

    /** Quick use: report the next stroke on the page once it's finished (ftCapture, gesture "used"). */
    @ReactMethod
    public void captureQuick(boolean on) {
        main.post(() -> {
            if (capture == null) return;
            final CaptureMonitor c = capture;
            HostLog.trailsToo = on ? type -> c.strokeMade() : null;
            c.setQuick(on);
        });
    }

    // ------------------------------------------------------------------ Quick Tap

    /** Quick Tap is set to go back after one use somewhere: the input monitor has to run for that. */
    private boolean quickTapWatch = false;

    /** watch: see quickTapWatch. The times (ms) and the most taps that do something: see QuickTapPad. */
    @ReactMethod
    public void quickTapConfig(boolean watch, int tapMs, int pauseMs, int topTaps) {
        QuickTapPad.tapMs = tapMs;
        QuickTapPad.pauseMs = pauseMs;
        QuickTapPad.topTaps = topTaps;
        main.post(() -> {
            if (quickTapWatch == watch) return;
            quickTapWatch = watch;
            if (watch) startWatching(); // knows when NOTE is in front
            updateMonitor();
        });
    }

    /** What Quick Tap read has been dealt with: clear it (known), or show "?" first. where: "toolbar" or "try". */
    @ReactMethod
    public void quickTapDone(int id, boolean known, String where) {
        main.post(() -> {
            if ("try".equals(where)) {
                if (QuickPadView.trying != null) QuickPadView.trying.answered(id, known);
            } else {
                if (toolbar != null) toolbar.quickDone(id, known);
                if (free != null) free.quickDone(id, known);
            }
        });
    }

    // ------------------------------------------------------------------ Back's page preview
    // While Back opens another note, a picture of that page covers the screen at once, so the switch
    // feels instant; it goes when NOTE shows the page (JS calls previewHide), or after 5 s.

    private View previewView;

    @ReactMethod
    public void previewShow(String path, Promise p) {
        main.post(() -> {
            try {
                final android.graphics.Bitmap bmp = android.graphics.BitmapFactory.decodeFile(path);
                if (bmp == null) {
                    p.resolve("no picture");
                    return;
                }
                previewHideNow();
                final float dp = ctx().getResources().getDisplayMetrics().density;
                View v = new View(ctx()) {
                    @Override
                    protected void onDraw(android.graphics.Canvas c) {
                        c.drawColor(0xFFFFFFFF);
                        float s = getWidth() / (float) bmp.getWidth();
                        c.save();
                        c.scale(s, s);
                        c.drawBitmap(bmp, 0, 0, new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG));
                        c.restore();
                        android.graphics.Paint t = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
                        t.setTextSize(14 * dp);
                        String label = "Loading\u2026";
                        float w = t.measureText(label), pad = 8 * dp;
                        float x = getWidth() - w - 3 * pad, y = getHeight() - 3 * pad;
                        t.setColor(0xFFFFFFFF);
                        c.drawRoundRect(x - pad, y - 14 * dp - pad / 2, x + w + pad, y + pad, 6 * dp, 6 * dp, t);
                        t.setColor(0xFF000000);
                        t.setStyle(android.graphics.Paint.Style.STROKE);
                        t.setStrokeWidth(dp);
                        c.drawRoundRect(x - pad, y - 14 * dp - pad / 2, x + w + pad, y + pad, 6 * dp, 6 * dp, t);
                        t.setStyle(android.graphics.Paint.Style.FILL);
                        c.drawText(label, x, y, t);
                    }

                    @Override
                    public boolean onTouchEvent(MotionEvent ev) {
                        return true; // nothing reaches the loading page underneath
                    }
                };
                int type = Build.VERSION.SDK_INT >= 26
                        ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                        : WindowManager.LayoutParams.TYPE_PHONE;
                WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                        WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, type,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                        PixelFormat.OPAQUE);
                lp.gravity = Gravity.TOP | Gravity.START;
                wm().addView(v, lp);
                previewView = v;
                previewShown = true;
                lastAreas = null;
                updateDisabledAreas();
                main.removeCallbacks(previewTimeout);
                main.postDelayed(previewTimeout, 5000);
                p.resolve(true);
            } catch (Exception e) {
                p.resolve("preview failed: " + e);
            }
        });
    }

    private final Runnable previewTimeout = this::previewHideNow;

    @ReactMethod
    public void previewHide() {
        main.post(this::previewHideNow);
    }

    private void previewHideNow() {
        main.removeCallbacks(previewTimeout);
        if (previewView != null) {
            try {
                wm().removeView(previewView);
            } catch (Exception ignored) {
            }
            previewView = null;
        }
        if (previewShown) {
            previewShown = false;
            lastAreas = null;
            if (areasInUse()) updateDisabledAreas();
            else letGo();
        }
    }

    private void showMagAgain() {
        if (magWin != null) magWin.setHidden(false);
    }

    private final Runnable magBack = this::showMagAgain;

    /** Settings open: block ink on the whole screen (NOTE's own block can be replaced by ours). */
    @ReactMethod
    public void setSettingsInkBlock(boolean on) {
        main.post(() -> {
            if (settingsInkBlock == on) return;
            settingsInkBlock = on;
            // MagWrite's windows would show over Settings. They come back once it has closed.
            main.removeCallbacks(magBack);
            if (on) {
                if (magWin != null) magWin.setHidden(true);
            } else main.postDelayed(magBack, 400);
            lastAreas = null;
            if (areasInUse()) updateDisabledAreas();
            else letGo();
        });
    }

    // ------------------------------------------------------------------ MagWrite
    // The box itself is MagWriteWindow; the page picture and page changes are in src/magwrite.ts.

    private volatile MagWriteWindow magWin; // read on the capture thread too
    private boolean magLeaving = false; // a stroke in MagWrite's box is going past its edge
    private boolean magFrameBlock = false; // the pen is over MagWrite's frame or the box's move button (hovering or touching)
    private volatile Rect magRect = null; // MagWrite's writing box: no ink there while it's open

    // Where the box was just before it moved, changed size or closed: no ink there yet either. A button that does that is tapped with
    // the pen, which is over the page the moment the box is gone: the end of the tap, or a quick second one, would leave a mark.
    private static final long MAG_OLD_MS = 700;
    private volatile Rect magOld = null;
    private final Runnable magOldGone = () -> {
        magOld = null;
        lastAreas = null;
        if (areasInUse()) updateDisabledAreas();
        else letGo();
    };

    // Supernote keeps one list of no-ink areas, and whoever sent one last replaces it. NOTE sends its own now and then (after an
    // erase, or for its side bar), and MagWrite's box would then be open to the pen: a tap on a button writes through it.
    // So while the box is open, ours goes out again after each of NOTE's, with NOTE's areas in it, and when the pen comes near.
    private final List<Rect> noteAreas = new ArrayList<>(); // what NOTE last sent (main thread)
    private final Runnable areasAgain = this::sendAreasAgain;

    private void sendAreasAgain() {
        if (magRect == null) return;
        lastAreas = null;
        updateDisabledAreas();
    }

    private static final int NOTE_FORGETS = 18888; // the size of its "forget my areas"

    private void noteSentArea(int index, int l, int t, int w, int h) {
        if (index == 0) noteAreas.clear();
        int[] sz = screenSize();
        boolean all = w >= sz[0] && h >= sz[1];
        if (w > 0 && h > 0 && !all) noteAreas.add(new Rect(l, t, l + w, t + h));
        main.removeCallbacks(areasAgain);
        if (all && w != NOTE_FORGETS) return; // NOTE lets the pen write nowhere for a moment: the box is covered too
        main.postDelayed(areasAgain, 30); // NOTE logs it just before it sends it
    }

    /** The box is now here (null: closed). */
    private void setMagRect(Rect now) {
        Rect was = magRect;
        magRect = now;
        if (was != null && (now == null || !now.contains(was))) {
            Rect old = new Rect(was);
            if (magOld != null) old.union(magOld);
            magOld = old;
            main.removeCallbacks(magOldGone);
            main.postDelayed(magOldGone, MAG_OLD_MS);
        }
        lastAreas = null;
    }

    // ------------------------------------------------------------------ Insert
    // Pictures for Insert: any image Android can read (PNG, JPG, WEBP, BMP, GIF's first frame,
    // HEIC where supported) is shrunk to fit and saved as a PNG; PDF pages are drawn with
    // Android's PDF renderer. The page chooser is PagePickerWindow.

    private PagePickerWindow picker;
    private boolean pickerShown = false;

    private static Bitmap fitBitmap(Bitmap b, int maxW, int maxH) {
        float s = Math.min(1f, Math.min(maxW / (float) b.getWidth(), maxH / (float) b.getHeight()));
        if (s >= 1f) return b;
        Bitmap out = Bitmap.createScaledBitmap(b, Math.max(1, Math.round(b.getWidth() * s)), Math.max(1, Math.round(b.getHeight() * s)), true);
        if (out != b) b.recycle();
        return out;
    }

    private static String savePng(Bitmap b, String dst) throws java.io.IOException {
        java.io.File f = new java.io.File(dst);
        java.io.File dir = f.getParentFile();
        if (dir != null && !dir.isDirectory()) dir.mkdirs();
        // White behind see-through parts, so they don't print black on the page.
        Bitmap flat = Bitmap.createBitmap(b.getWidth(), b.getHeight(), Bitmap.Config.ARGB_8888);
        android.graphics.Canvas c = new android.graphics.Canvas(flat);
        c.drawColor(0xFFFFFFFF);
        c.drawBitmap(b, 0, 0, null);
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(f)) {
            flat.compress(Bitmap.CompressFormat.PNG, 100, out);
        } finally {
            flat.recycle();
        }
        return f.getAbsolutePath();
    }

    /**
     * A finger double-tap at (x, y) on the screen, to open a new text box for typing (NOTE opens a
     * box on a double-tap). Unofficial: tries the system's test instrumentation, then the "input"
     * shell command. Resolves "ok: …" or "refused: …" with what each try said.
     */
    @ReactMethod
    public void injectDoubleTap(double x, double y, Promise p) {
        new Thread(() -> {
            StringBuilder why = new StringBuilder();
            try {
                android.app.Instrumentation in = new android.app.Instrumentation();
                for (int i = 0; i < 2; i++) {
                    long t = android.os.SystemClock.uptimeMillis();
                    android.view.MotionEvent down = android.view.MotionEvent.obtain(t, t, android.view.MotionEvent.ACTION_DOWN, (float) x, (float) y, 0);
                    down.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
                    in.sendPointerSync(down);
                    android.view.MotionEvent up = android.view.MotionEvent.obtain(t, t + 40, android.view.MotionEvent.ACTION_UP, (float) x, (float) y, 0);
                    up.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
                    in.sendPointerSync(up);
                    down.recycle();
                    up.recycle();
                    if (i == 0) Thread.sleep(90);
                }
                p.resolve("ok: instrumentation");
                return;
            } catch (Throwable e) {
                why.append("instrumentation: ").append(e.getClass().getSimpleName()).append(' ').append(e.getMessage());
            }
            try {
                int code = 0;
                for (int i = 0; i < 2 && code == 0; i++) {
                    Process pr = Runtime.getRuntime().exec(new String[]{"input", "tap", String.valueOf((int) x), String.valueOf((int) y)});
                    code = pr.waitFor();
                    if (i == 0) Thread.sleep(60);
                }
                if (code == 0) {
                    p.resolve("ok: input command (" + why + ")");
                    return;
                }
                why.append("; input command: exit ").append(code);
            } catch (Throwable e) {
                why.append("; input command: ").append(e.getClass().getSimpleName()).append(' ').append(e.getMessage());
            }
            p.resolve("refused: " + why);
        }).start();
    }

    /** How long the last prepareImage took, step by step (for Diagnostics). */
    private static volatile String prepTiming = "not used yet";

    /** Whether prepareImage may save photos as JPEG (turned off if NOTE refuses one). */
    private static volatile boolean jpegOk = true;

    @ReactMethod
    public void setPrepareJpeg(boolean ok) {
        jpegOk = ok;
    }

    @ReactMethod
    public void prepareTiming(Promise p) {
        p.resolve(prepTiming);
    }

    /**
     * An image file, shrunk to fit maxW x maxH, saved at dst. Decoded straight to its final size;
     * a photo (no see-through parts) is saved as JPEG (much faster than PNG) next to dst with a .jpg
     * name. Resolves the saved path or "error: …".
     */
    @ReactMethod
    public void prepareImage(String src, String dst, double maxW, double maxH, Promise p) {
        new Thread(() -> {
            try {
                long t0 = System.currentTimeMillis();
                Bitmap b = null;
                if (Build.VERSION.SDK_INT >= 28) {
                    try {
                        b = PictureDecoder.decode(src, maxW, maxH); // in a class of its own: see there
                    } catch (Throwable e) {
                        b = null;
                    }
                }
                if (b == null) {
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inJustDecodeBounds = true;
                    BitmapFactory.decodeFile(src, o);
                    int sample = 1;
                    while (o.outWidth / (sample * 2) >= maxW && o.outHeight / (sample * 2) >= maxH) sample *= 2;
                    o = new BitmapFactory.Options();
                    o.inSampleSize = sample;
                    b = BitmapFactory.decodeFile(src, o);
                }
                if (b == null) {
                    p.resolve("error: this picture can't be read");
                    return;
                }
                long t1 = System.currentTimeMillis();
                b = fitBitmap(b, (int) maxW, (int) maxH);
                long t2 = System.currentTimeMillis();
                String out;
                String kind;
                if (jpegOk && !b.hasAlpha()) {
                    try {
                        out = saveJpeg(b, dst.replaceAll("\\.png$", "") + ".jpg");
                        kind = "JPEG";
                    } catch (Throwable e) {
                        out = savePng(b, dst);
                        kind = "PNG (JPEG failed: " + e.getMessage() + ")";
                    }
                } else {
                    out = savePng(b, dst);
                    kind = "PNG (see-through)";
                }
                long t3 = System.currentTimeMillis();
                prepTiming = "decode " + (t1 - t0) + " ms, fit " + (t2 - t1) + " ms, save " + kind + " " + (t3 - t2) + " ms, " + b.getWidth() + "x" + b.getHeight();
                b.recycle();
                p.resolve(out);
            } catch (Throwable e) {
                p.resolve("error: " + e.getMessage());
            }
        }).start();
    }

    private static String saveJpeg(Bitmap b, String dst) throws java.io.IOException {
        java.io.File f = new java.io.File(dst);
        java.io.File dir = f.getParentFile();
        if (dir != null && !dir.isDirectory()) dir.mkdirs();
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(f)) {
            if (!b.compress(Bitmap.CompressFormat.JPEG, 92, out)) throw new java.io.IOException("compress refused");
        }
        return f.getAbsolutePath();
    }

    /** How many pages a PDF has (0 if it can't be opened). */
    @ReactMethod
    public void pdfPageCount(String path, Promise p) {
        try (android.os.ParcelFileDescriptor fd = android.os.ParcelFileDescriptor.open(new java.io.File(path), android.os.ParcelFileDescriptor.MODE_READ_ONLY);
             android.graphics.pdf.PdfRenderer r = new android.graphics.pdf.PdfRenderer(fd)) {
            p.resolve(r.getPageCount());
        } catch (Throwable e) {
            p.resolve(0);
        }
    }

    /** Draw a PDF page to fit maxW x maxH, saved as PNG at dst. Resolves dst or "error: …". */
    @ReactMethod
    public void renderPdfPage(String path, double page, String dst, double maxW, double maxH, Promise p) {
        new Thread(() -> {
            try (android.os.ParcelFileDescriptor fd = android.os.ParcelFileDescriptor.open(new java.io.File(path), android.os.ParcelFileDescriptor.MODE_READ_ONLY);
                 android.graphics.pdf.PdfRenderer r = new android.graphics.pdf.PdfRenderer(fd)) {
                try (android.graphics.pdf.PdfRenderer.Page pg = r.openPage((int) page)) {
                    float s = (float) Math.min(maxW / pg.getWidth(), maxH / pg.getHeight());
                    Bitmap b = Bitmap.createBitmap(Math.max(1, Math.round(pg.getWidth() * s)), Math.max(1, Math.round(pg.getHeight() * s)), Bitmap.Config.ARGB_8888);
                    b.eraseColor(0xFFFFFFFF);
                    pg.render(b, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                    p.resolve(savePng(b, dst));
                    b.recycle();
                }
            } catch (Throwable e) {
                p.resolve("error: " + e.getMessage());
            }
        }).start();
    }

    /**
     * Split text into page-sized parts: each part fills a box widthPx wide and at most heightPx
     * tall, laid out with the given font file and size (as NOTE lays out its text boxes). At most
     * maxParts parts; the last one may hold the rest when the text is longer.
     */
    @ReactMethod
    public void splitText(String text, String fontPath, double sizePx, double widthPx, double heightPx, double maxParts, Promise p) {
        try {
            android.text.TextPaint paint = new android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            try {
                java.io.File f = new java.io.File(fontPath);
                if (f.exists()) paint.setTypeface(android.graphics.Typeface.createFromFile(f));
            } catch (Throwable ignored) {
                // the default font
            }
            paint.setTextSize((float) sizePx);
            int width = Math.max(10, (int) widthPx);
            com.facebook.react.bridge.WritableArray out = Arguments.createArray();
            String rest = text;
            int parts = 0;
            while (!rest.isEmpty() && parts < (int) maxParts) {
                // Only the next piece is measured (more than any page holds), not all that's left.
                int look = Math.min(rest.length(), 16000);
                android.text.StaticLayout lay = android.text.StaticLayout.Builder
                        .obtain(rest, 0, look, paint, width)
                        .setIncludePad(true)
                        .build();
                int lines = lay.getLineCount();
                int fit = 0;
                while (fit < lines && lay.getLineBottom(fit) <= heightPx) fit++;
                if (fit <= 0) fit = 1;
                int end = fit >= lines ? look : lay.getLineEnd(fit - 1);
                String part = rest.substring(0, end).replaceAll("\\s+$", "");
                rest = rest.substring(end).replaceAll("^\\n+", "");
                if (part.isEmpty()) continue; // nothing but blank lines
                out.pushString(part);
                parts++;
            }
            p.resolve(out);
        } catch (Throwable e) {
            p.reject("split", String.valueOf(e.getMessage()));
        }
    }

    /** The words of a .txt or .docx file, at most max characters. */
    @ReactMethod
    public void readDocText(String path, double max, Promise p) {
        new Thread(() -> {
            try {
                p.resolve(DocText.read(path, (int) max));
            } catch (Throwable e) {
                p.reject("read", String.valueOf(e.getMessage()));
            }
        }).start();
    }

    private InsertBox insertBox;

    /** Insert's box for a text file: the question (yes and no: its buttons), or the progress (yes: ""; no: "" when it can't be stopped). */
    @ReactMethod
    public void insertBoxShow(String title, String body, String yes, String no) {
        main.post(() -> {
            if (insertBox == null) {
                insertBox = new InsertBox(ctx(), new InsertBox.Listener() {
                    private void send(String kind) {
                        WritableMap m = Arguments.createMap();
                        m.putString("kind", kind);
                        m.putInt("page", -1);
                        emit("pkEvent", m);
                    }
                    @Override public void onYes() { send("boxYes"); }
                    @Override public void onCancel() { send("boxCancel"); }
                    @Override public void onGone() { pickerUnblock(); }
                });
            }
            try {
                insertBox.show(title, body, yes, no);
                if (pickerShown) return;
                pickerShown = true;
                lastAreas = null;
                updateDisabledAreas();
            } catch (Exception e) {
                if (yes.isEmpty()) return; // the insert goes on without its box
                WritableMap m = Arguments.createMap();
                m.putString("kind", "boxCancel");
                m.putInt("page", -1);
                emit("pkEvent", m);
            }
        });
    }

    @ReactMethod
    public void insertBoxClose() {
        main.post(() -> {
            if (insertBox != null) insertBox.close();
            pickerUnblock();
        });
    }

    /** The page chooser or Insert's box is gone: the pen may write again. */
    private void pickerUnblock() {
        if (!pickerShown) return;
        pickerShown = false;
        lastAreas = null;
        if (areasInUse()) updateDisabledAreas();
        else letGo();
    }

    @ReactMethod
    public void pickerOpen(String title, double count, double start, boolean inkToo) {
        main.post(() -> {
            if (picker == null) {
                picker = new PagePickerWindow(ctx(), new PagePickerWindow.Listener() {
                    private void send(String kind, int page) {
                        WritableMap m = Arguments.createMap();
                        m.putString("kind", kind);
                        m.putInt("page", page);
                        emit("pkEvent", m);
                    }
                    @Override public void onWantPage(int page) { send("page", page); }
                    @Override public void onPick(int page, boolean handwriting) { send(handwriting ? "pickInk" : "pick", page); }
                    @Override public void onCancel() { send("cancel", -1); }
                });
            }
            try {
                picker.open(title, (int) count, (int) start, inkToo);
                pickerShown = true;
                lastAreas = null;
                updateDisabledAreas();
            } catch (Exception e) {
                WritableMap m = Arguments.createMap();
                m.putString("kind", "cancel");
                m.putInt("page", -1);
                emit("pkEvent", m);
            }
        });
    }

    @ReactMethod
    public void pickerSetPicture(double page, String path) {
        main.post(() -> {
            if (picker != null && picker.isOpen()) picker.setPicture((int) page, path);
        });
    }

    @ReactMethod
    public void pickerClose() {
        main.post(() -> {
            if (picker != null) picker.close();
            pickerUnblock();
        });
    }

    /** Copy a file (Erase All's backup of a note). Resolves true when done. */
    @ReactMethod
    public void copyFile(String src, String dst, Promise p) {
        new Thread(() -> {
            try (java.io.InputStream in = new java.io.FileInputStream(src);
                 java.io.OutputStream out = new java.io.FileOutputStream(dst)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                p.resolve(true);
            } catch (Exception e) {
                p.resolve(false);
            }
        }).start();
    }

    @ReactMethod
    public void fileExists(String path, Promise p) {
        p.resolve(new java.io.File(path).isFile());
    }

    /** Make folder dir if needed and give the full path of file name in it ("" if it can't be made). */
    @ReactMethod
    public void picturePath(String dir, String name, Promise p) {
        try {
            java.io.File d = new java.io.File(dir);
            if (!d.isDirectory()) d.mkdirs();
            p.resolve(d.isDirectory() ? new java.io.File(d, name).getAbsolutePath() : "");
        } catch (Exception e) {
            p.resolve("");
        }
    }

    @ReactMethod
    public void magOpen(double height, double zoom, double x, double y, boolean realPen, boolean vertical, Promise p) {
        main.post(() -> {
            try {
                if (magWin == null) magWin = new MagWriteWindow(ctx(), magListener);
                magWin.setHidden(settingsInkBlock);
                magWin.open((int) height, (float) zoom, (float) x, (float) y, realPen, vertical);
                HostLog.noteAreas = (index, l, t, w, h) -> main.post(() -> noteSentArea(index, l, t, w, h));
                HostLog.trails = type -> main.post(() -> {
                    if (magWin != null) magWin.pageTrail(type);
                });
                HostLog.redraws = (asOf, wait) -> main.postDelayed(() -> {
                    if (magWin != null) magWin.noteRedrew(asOf);
                }, wait);
                updateMonitor(); // follows the pen on the page
                p.resolve(true);
            } catch (Exception e) {
                p.resolve("could not show the boxes: " + e);
            }
        });
    }

    @ReactMethod
    public void magClose() {
        main.post(() -> closeMag(null));
    }

    @ReactMethod
    public void magIsOpen(Promise p) {
        main.post(() -> p.resolve(magWin != null && magWin.isOpen()));
    }

    /** Whether the touch that began at this time (its downTime) was on one of our own windows. */
    @ReactMethod
    public void ownTouch(double downTime, Promise p) {
        p.resolve(OwnTouches.has((long) downTime));
    }



    @ReactMethod
    public void magSetPen(double mm, double color, boolean marker) {
        main.post(() -> {
            if (magWin != null) magWin.setPen((float) mm, PenIcon.argbOf((int) color), marker);
        });
    }

    private volatile boolean magGestures = false, magTwo = false, magThree = false;

    /** Which finger gestures MagWrite answers to (spread and pinch, with two or three fingers). */
    @ReactMethod
    public void magGestureConfig(boolean on, boolean two, boolean three) {
        main.post(() -> {
            magTwo = two;
            magThree = three;
            magGestures = on && (two || three);
            if (!on && magWin != null && magWin.isOpen()) closeMag("turned off");
            updateMonitor();
        });
    }

    /** MagWrite's height, zoom or shape was changed in Settings while it's open. */
    @ReactMethod
    public void magConfigure(double height, double zoom, boolean vertical) {
        main.post(() -> {
            if (magWin != null) magWin.configure((int) height, (float) zoom, vertical);
        });
    }

    /** Which eraser (0 spot, 1 stroke, 2 region) the stylus button and the pen's eraser end are in the box. */
    @ReactMethod
    public void magSetErasers(double button, double end) {
        main.post(() -> {
            if (magWin != null) magWin.setErasers((int) button, (int) end);
        });
    }

    /** What the pen's tip does on the page: 0 writes, 10 / 11 / 12 erases (spot, stroke, region), -1 neither. */
    @ReactMethod
    public void magSetPageTool(double tool) {
        main.post(() -> {
            if (magWin != null) magWin.setPageTool((int) tool);
        });
    }

    /** A picture of the whole page for the box; strokes numbered up to upTo are in it, and what was written on the page before asOf. */
    @ReactMethod
    public void magSetPage(String path, double upTo, double asOf) {
        main.post(() -> {
            if (magWin != null && magWin.isOpen()) magWin.setPage(path, (int) upTo, (long) asOf);
        });
    }

    /** Another page shows now: drop the old picture and strokes up to upTo. */
    @ReactMethod
    public void magNewPage(double upTo) {
        main.post(() -> {
            if (magWin != null && magWin.isOpen()) magWin.newPage((int) upTo);
        });
    }

    @ReactMethod
    public void magMessage(String m) {
        main.post(() -> {
            if (magWin != null && magWin.isOpen()) magWin.setMessage(m);
        });
    }

    /** Strokes just erased: [[width, x, y, x, y, …], …] in screen pixels, painted out of the box. */
    @ReactMethod
    public void magErased(ReadableArray strokes) {
        java.util.List<float[]> list = new java.util.ArrayList<>();
        for (int i = 0; i < strokes.size(); i++) {
            ReadableArray a = strokes.getArray(i);
            if (a == null) continue;
            float[] f = new float[a.size()];
            for (int j = 0; j < f.length; j++) f[j] = (float) a.getDouble(j);
            list.add(f);
        }
        main.post(() -> {
            if (magWin != null && magWin.isOpen()) magWin.erased(list);
        });
    }

    private static float[] floats(ReadableArray a) {
        float[] f = new float[a == null ? 0 : a.size()];
        for (int j = 0; j < f.length; j++) f[j] = (float) a.getDouble(j);
        return f;
    }

    private static java.util.List<float[]> lists(ReadableArray a) {
        java.util.List<float[]> list = new java.util.ArrayList<>();
        for (int i = 0; a != null && i < a.size(); i++) if (a.getArray(i) != null) list.add(floats(a.getArray(i)));
        return list;
    }

    /** What lasso loop no holds: its box [l, t, r, b], and its strokes [{width, color, marker, points}, …], in screen pixels. An empty box: nothing. */
    @ReactMethod
    public void magSelect(double no, ReadableArray box, ReadableArray strokes) {
        float[] b = floats(box);
        int n = strokes.size();
        java.util.List<float[]> pts = new java.util.ArrayList<>();
        float[] widths = new float[n];
        int[] argb = new int[n];
        boolean[] marker = new boolean[n];
        for (int i = 0; i < n; i++) {
            com.facebook.react.bridge.ReadableMap m = strokes.getMap(i);
            pts.add(floats(m.getArray("points")));
            widths[i] = (float) m.getDouble("width");
            argb[i] = PenIcon.argbOf((int) m.getDouble("color"));
            marker[i] = m.getBoolean("marker");
        }
        main.post(() -> {
            if (magWin != null && magWin.isOpen()) magWin.select((int) no, b.length < 4 ? null : new android.graphics.RectF(b[0], b[1], b[2], b[3]), pts, widths, argb, marker);
        });
    }

    /** Whether the box's Undo and Redo have something to do. */
    @ReactMethod
    public void magSetSteps(boolean undo, boolean redo) {
        main.post(() -> {
            if (magWin != null) magWin.setSteps(undo, redo);
        });
    }

    /** Undo took these off the page: [[id, width, x, y, x, y, …], …] in screen pixels. */
    @ReactMethod
    public void magTakeBack(ReadableArray strokes) {
        java.util.List<float[]> list = lists(strokes);
        main.post(() -> {
            if (magWin != null && magWin.isOpen()) magWin.takeBack(list);
        });
    }

    /** Undo put these on the page again: [{id, width, color, marker, points, parts}, …] in screen pixels. */
    @ReactMethod
    public void magShow(ReadableArray strokes) {
        java.util.List<Runnable> show = new java.util.ArrayList<>();
        for (int i = 0; i < strokes.size(); i++) {
            com.facebook.react.bridge.ReadableMap m = strokes.getMap(i);
            if (m == null) continue;
            int id = (int) m.getDouble("id"), argb = PenIcon.argbOf((int) m.getDouble("color"));
            float width = (float) m.getDouble("width");
            boolean marker = m.getBoolean("marker");
            float[] pts = floats(m.getArray("points"));
            java.util.List<float[]> parts = lists(m.getArray("parts"));
            show.add(() -> magWin.show(id, pts, width, argb, marker, parts));
        }
        main.post(() -> {
            if (magWin != null && magWin.isOpen()) for (Runnable r : show) r.run();
        });
    }

    @ReactMethod
    public void magNotice(String m) {
        main.post(() -> {
            if (magWin != null && magWin.isOpen()) magWin.setNotice(m);
        });
    }

    /** The real shape of a line in the box: [[x, y, x, y, …], …] in screen pixels (id: the stroke's number; below 0: written on the page). */
    @ReactMethod
    public void magOutline(double id, ReadableArray parts) {
        java.util.List<float[]> list = new java.util.ArrayList<>();
        for (int i = 0; i < parts.size(); i++) {
            ReadableArray a = parts.getArray(i);
            if (a == null) continue;
            float[] f = new float[a.size()];
            for (int j = 0; j < f.length; j++) f[j] = (float) a.getDouble(j);
            list.add(f);
        }
        main.post(() -> {
            if (magWin != null && magWin.isOpen()) magWin.outline((int) id, list);
        });
    }

    private void closeMag(String why) {
        boolean was = magWin != null && magWin.isOpen();
        if (magWin != null) magWin.close();
        setMagRect(null);
        magFrameBlock = false;
        magLeaving = false;
        HostLog.noteAreas = null;
        noteAreas.clear();
        HostLog.trails = null;
        HostLog.redraws = null;
        updateMonitor();
        lastAreas = null;
        if (areasInUse()) updateDisabledAreas();
        else letGo();
        if (was) {
            WritableMap m = Arguments.createMap();
            m.putString("kind", "closed");
            m.putString("why", why == null ? "" : why);
            emit("magEvent", m);
        }
    }

    private static com.facebook.react.bridge.WritableArray arr(float[] v) {
        com.facebook.react.bridge.WritableArray a = Arguments.createArray();
        for (float f : v) a.pushDouble(f);
        return a;
    }

    private final MagWriteWindow.Listener magListener = new MagWriteWindow.Listener() {
        @Override
        public void onStroke(float[] xyp, float thin) {
            WritableMap m = Arguments.createMap();
            m.putDouble("thin", thin);
            m.putString("kind", "stroke");
            m.putArray("points", arr(xyp));
            emit("magEvent", m);
        }

        @Override
        public void onEraser() {
            WritableMap m = Arguments.createMap();
            m.putString("kind", "eraser");
            emit("magEvent", m);
        }

        @Override
        public void onLoop(int no, float[] xy) {
            WritableMap m = Arguments.createMap();
            m.putString("kind", "loop");
            m.putInt("no", no);
            m.putArray("points", arr(xy));
            emit("magEvent", m);
        }

        @Override
        public void onSelectionPut(int no, boolean copy, float dx, float dy) {
            WritableMap m = Arguments.createMap();
            m.putString("kind", "put");
            m.putInt("no", no);
            m.putBoolean("copy", copy);
            m.putDouble("dx", dx);
            m.putDouble("dy", dy);
            emit("magEvent", m);
        }

        @Override
        public void onSelectionDelete(int no) {
            WritableMap m = Arguments.createMap();
            m.putString("kind", "remove");
            m.putInt("no", no);
            emit("magEvent", m);
        }

        @Override
        public void onUndo(boolean redo) {
            WritableMap m = Arguments.createMap();
            m.putString("kind", redo ? "redo" : "undo");
            emit("magEvent", m);
        }

        @Override
        public void onRub(float[] xy, int mode) {
            WritableMap m = Arguments.createMap();
            m.putInt("mode", mode);
            m.putString("kind", "rub");
            m.putArray("points", arr(xy));
            m.putDouble("at", System.currentTimeMillis());
            emit("magEvent", m);
        }

        @Override
        public void onLasso() {
            WritableMap m = Arguments.createMap();
            m.putString("kind", "lasso");
            emit("magEvent", m);
        }

        @Override
        public void onErase(float[] xy, int mode) {
            WritableMap m = Arguments.createMap();
            m.putInt("mode", mode);
            m.putString("kind", "erase");
            m.putArray("points", arr(xy));
            emit("magEvent", m);
        }

        @Override
        public void onCloseTapped() {
            closeMag("closed");
        }

        @Override
        public void onPrefs(float zoom, boolean realPen, int height, boolean vertical) {
            WritableMap m = Arguments.createMap();
            m.putInt("size", height);
            m.putBoolean("vertical", vertical);
            m.putBoolean("realPen", realPen);
            m.putString("kind", "prefs");
            m.putDouble("zoom", zoom);
            emit("magEvent", m);
        }

        @Override
        public void onRect(Rect box) {
            setMagRect(new Rect(box));
            updateDisabledAreas();
        }

        @Override
        public void onFramePen(boolean on) {
            magFrameBlock = on;
            updateDisabledAreas();
        }

        @Override
        public void onPlaced() {
            WritableMap m = Arguments.createMap();
            m.putString("kind", "placed");
            emit("magEvent", m);
        }

        @Override
        public void onLeaving(boolean on) {
            if (magLeaving == on) return;
            magLeaving = on;
            updateDisabledAreas();
        }

        @Override
        public boolean boxWas(int x, int y) {
            Rect old = magOld;
            return old != null && old.contains(x, y);
        }

        @Override
        public boolean inkBlocked() {
            return (toolbarAttached && penOnTabBlock) || (freeShown() && free.penOnQuick()) || penDragInkBlock || penSlideBlock || previewShown || settingsInkBlock || pickerShown || magFrameBlock;
        }

        @Override
        public void onPageStroke(int id, float[] xy, long began) {
            WritableMap m = Arguments.createMap();
            m.putString("kind", "pageStroke");
            m.putInt("id", id);
            m.putDouble("began", began);
            m.putArray("points", arr(xy));
            emit("magEvent", m);
        }

        @Override
        public void onPageErase(float[] xy, int mode, long began) {
            WritableMap m = Arguments.createMap();
            m.putString("kind", "pageErase");
            m.putInt("mode", mode);
            m.putDouble("began", began);
            m.putArray("points", arr(xy));
            emit("magEvent", m);
        }

        @Override
        public void onPenNear(boolean near) {
            if (near) sendAreasAgain(); // in case the log didn't tell that NOTE sent its own
            WritableMap m = Arguments.createMap();
            m.putString("kind", "pen");
            m.putBoolean("near", near);
            emit("magEvent", m);
        }
    };

    @ReactMethod
    public void captureStats(Promise p) {
        main.post(() -> p.resolve((capture != null ? capture.stats() : "Input monitor: off")
                + "\nSide bar: " + (sideBar != null ? sideBar.status : "off")
                + "\nStylus button: " + (penLog != null ? penLog.status() : "off")
                + "\nButtons kept free of ink: " + guard.words()
                + "\nPDFs: " + HostApps.words()
                + "\nThe PDF app's tool bar: " + docBar.words()
                + "\nToolbar touch area: " + ToolbarView.touchRegionStatus));
    }

    private void updateMonitor() {
        boolean want = captureOn || quickTapWatch || magGestures || (magWin != null && magWin.isOpen());
        if (want && capture == null) {
            capture = new CaptureMonitor(ctx(), new CaptureMonitor.Listener() {
                @Override
                public void onGesture(String gesture, String words) {
                    // Two fingers taking connected Freeform buttons apart: not a pinch on the page.
                    FreeToolbar own = free;
                    if (own != null && gesture.startsWith("f") && own.takingOut()) return;
                    if (gesture.endsWith("Spread") || gesture.endsWith("Pinch")) {
                        if (settingsInkBlock) return; // fingers on Settings, not on the note
                        boolean two = gesture.startsWith("f2"), three = gesture.startsWith("f3");
                        if (magGestures && (two ? magTwo : three && magThree)) {
                            if (!noteInFront) return; // MagWrite only works in notes
                            WritableMap g = Arguments.createMap();
                            g.putString("gesture", gesture.endsWith("Spread") ? "open" : "close");
                            String[] xy = words.split(",");
                            g.putInt("x", xy.length == 2 ? Integer.parseInt(xy[0]) : -1);
                            g.putInt("y", xy.length == 2 ? Integer.parseInt(xy[1]) : -1);
                            emit("magGesture", g);
                            return;
                        }
                        // MagWrite doesn't use it: a shortcut (Settings > Shortcuts > Fingers), except with two fingers.
                        CaptureMonitor from = capture;
                        if (two || from == null || OwnTouches.has(from.fingersBegan())) return;
                        words = (three ? "Three" : "Four") + (gesture.endsWith("Spread") ? "-finger pinch out" : "-finger pinch in");
                    }
                    if (settingsInkBlock && gesture.matches("f[34](Left|Right|Up|Down)")) return; // on Settings, not on the note
                    if (!captureOn && !(quickTapWatch && "used".equals(gesture))) return;
                    WritableMap m = Arguments.createMap();
                    m.putString("gesture", gesture);
                    m.putString("words", words);
                    emit("ftCapture", m);
                }

                @Override
                public void onTaps(String gesture, String words, String taps) {
                    if (!captureOn) return;
                    WritableMap m = Arguments.createMap();
                    m.putString("gesture", gesture);
                    m.putString("words", words);
                    m.putString("taps", taps);
                    emit("ftCapture", m);
                }

                @Override
                public void onSymbol(String strokes, String swipe, String words) {
                    if (!captureOn || settingsInkBlock) return;
                    WritableMap m = Arguments.createMap();
                    m.putString("strokes", strokes);
                    m.putString("gesture", swipe == null ? "" : swipe);
                    m.putString("words", swipe == null ? "" : words);
                    emit("ftFingerSymbol", m);
                }

                @Override
                public boolean noteInFront() {
                    return pageInFront();
                }

                @Override
                public void onPenTouch(android.view.MotionEvent ev, int action, int tool) {
                    MagWriteWindow w = magWin;
                    if (w != null) w.pagePen(ev, action, tool);
                }
            });
        }
        if (capture == null) return;
        capture.enabled = captureEnabled;
        if (want && !capture.isRunning()) capture.start();
        else if (!want && capture.isRunning()) capture.stop();
    }

    @ReactMethod
    public void deviceInfo(Promise p) {
        WritableMap m = Arguments.createMap();
        m.putString("model", Build.MODEL);
        m.putString("board", Build.BOARD);
        m.putDouble("density", ctx().getResources().getDisplayMetrics().density);
        int[] s = screenSize();
        m.putInt("width", s[0]);
        m.putInt("height", s[1]);
        p.resolve(m);
    }

    private SharedPreferences prefs() {
        return ctx().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ------------------------------------------------------------------ foreground watch

    private void startWatching() {
        if (watching) return;
        watching = true;
        watcher = new Thread(() -> {
            String lastPkg = null, lastAct = null;
            while (watching) {
                String pkg = "", act = "";
                try {
                    ActivityManager am = (ActivityManager) ctx().getSystemService(Context.ACTIVITY_SERVICE);
                    @SuppressWarnings("deprecation")
                    List<ActivityManager.RunningTaskInfo> tasks = am.getRunningTasks(1);
                    if (!tasks.isEmpty() && tasks.get(0).topActivity != null) {
                        pkg = tasks.get(0).topActivity.getPackageName();
                        act = tasks.get(0).topActivity.getClassName();
                    }
                } catch (Exception e) {
                    Log.w(TAG, "getRunningTasks: " + e);
                }
                if (!pkg.equals(lastPkg) || !act.equals(lastAct)) {
                    lastPkg = pkg;
                    lastAct = act;
                    final boolean note = HostApps.NOTE.equals(pkg), doc = HostApps.DOC.equals(pkg);
                    final String fp = pkg, fa = act;
                    Log.i(TAG, "front: " + pkg + "/" + act);
                    main.post(() -> {
                        noteInFront = note;
                        if (note || doc) HostApps.docLast = doc;
                        front(doc);
                        if (!note && magWin != null && magWin.isOpen()) closeMag("left NOTE");
                        frontPkg = fp;
                        frontActivity = fa;
                        syncVisibility();
                    });
                }
                try {
                    Thread.sleep(WATCH_MS);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "toolbar-watch");
        watcher.setDaemon(true);
        watcher.start();
    }

    // ------------------------------------------------------------------ toolbar window (main thread)

    private String frontPkg = "", frontActivity = "";

    private void syncVisibility() {
        boolean want = enabled && pageInFront();
        boolean one = freeJson.isEmpty();
        updatePenLog();
        if (want && barShown()) updateDisabledAreas(); // from a note to a document, or back, it stays
        if (toolbarAttached && !(want && one)) detachToolbar();
        if (freeShown() && !(want && !one)) hideFree();
        if (want && one && !toolbarAttached) attachToolbar();
        else if (want && !one && !freeShown()) showFree();
        WritableMap m = Arguments.createMap();
        m.putBoolean("visible", barShown());
        m.putBoolean("doc", HostApps.toDoc());
        m.putString("pkg", frontPkg);
        m.putString("activity", frontActivity);
        emit("ftVisible", m);
    }

    /** The shape settings last applied, to notice a turn or a switch of the Automatic rules. */
    private int appliedFixed = -2;
    private boolean appliedAlt = false;
    private int appliedLine = 0;
    private int appliedTurn = 0;

    private boolean freeShown() {
        return free != null && free.isUp();
    }

    /** The toolbar is on the screen, in one piece or as separate buttons. */
    private boolean barShown() {
        return toolbarAttached || freeShown();
    }

    private void configureFree() {
        FreeToolbar.Look l = new FreeToolbar.Look();
        l.size = sizeLevel;
        l.moveMode = moveMode;
        l.penType = penType;
        l.penColor = penColor;
        l.penLabel = penLabel;
        l.customs = customsJson;
        l.activeTool = activeTool;
        l.eraserKind = eraserKind;
        l.holdSettings = holdSettings;
        l.tabAtTop = dragTabOn;
        l.tabAlways = pullTabAlways;
        l.tabOnHover = pullTabAlways && pullTabHover;
        l.tabSettings = tabSettings;
        l.tabRotate = pullTabRotate;
        l.rotateTab = rotateTab;
        l.rotateOnHover = rotateTabHover;
        l.edgeZone = mm(EDGE_ZONE_MM);
        l.topLine = topLine;
        List<String> ids = new ArrayList<>(java.util.Arrays.asList(tools.split(",")));
        ids.remove("");
        if (showSettings) ids.add(ToolbarView.SETTINGS);
        try {
            org.json.JSONArray a = new org.json.JSONArray(customsJson);
            for (int i = 0; i < a.length(); i++) ids.add(a.getJSONObject(i).getString("id"));
        } catch (Exception e) {
            Log.w(TAG, "custom buttons: " + e);
        }
        free.configure(ids, freeJson, l);
        updateDisabledAreas();
    }

    private void showFree() {
        if (free == null) {
            free = new FreeToolbar(ctx(), wm(), new FreeToolbar.Listener() {
                @Override
                public void onTap(String button) {
                    WritableMap m = Arguments.createMap();
                    m.putString("button", button);
                    emit("ftTap", m);
                }

                @Override
                public void onList(String button) {
                    onTap(button + "List");
                }

                @Override
                public void onHoldSettings() {
                    onTap("settingsHold");
                }

                @Override
                public void onQuickTap(int id, int taps, List<int[]> strokes) {
                    WritableMap m = Arguments.createMap();
                    m.putInt("id", id);
                    m.putInt("taps", taps);
                    m.putString("strokes", QuickPadView.json(strokes));
                    emit("ftQuickTap", m);
                }

                @Override
                public void onPenHold(String button) {
                    penHeldOn(button);
                }

                @Override
                public void onPenSlide(int phase, float rawX, float rawY) {
                    slideOverMenu(phase, rawX, rawY);
                }

                @Override
                public void onPen() {
                    updateDisabledAreas();
                }

                @Override
                public void onDragStart() {
                    closeMenu();
                    emit("ftMenuClosed", Arguments.createMap());
                }

                @Override
                public void onMoved(String key, String group, int x, int y, int w, int h) {
                    WritableMap m = Arguments.createMap();
                    m.putString("group", group);
                    m.putString("button", key);
                    m.putInt("x", x);
                    m.putInt("y", y);
                    m.putInt("w", w);
                    m.putInt("h", h);
                    emit("ftFreeMoved", m);
                }

                @Override
                public void onPlaced(String group, float[] places, int turn, int w, int h) {
                    WritableMap m = Arguments.createMap();
                    WritableArray at = Arguments.createArray();
                    for (float v : places) at.pushDouble(v);
                    m.putString("group", group);
                    m.putArray("places", at);
                    m.putInt("turn", turn);
                    m.putInt("w", w);
                    m.putInt("h", h);
                    emit("ftFreePlaced", m);
                }

                @Override
                public void onTurn(String group, int w, int h) {
                    closeMenu();
                    WritableMap m = Arguments.createMap();
                    m.putString("group", group);
                    m.putInt("w", w);
                    m.putInt("h", h);
                    emit("ftFreeTurn", m);
                }
            });
        }
        configureFree();
        free.show();
        updateDisabledAreas();
    }

    private void hideFree() {
        closeMenu();
        free.hide();
        lastAreas = null;
        if (areasInUse()) updateDisabledAreas();
        else letGo();
    }

    private void applyConfig() {
        if (freeJson.isEmpty() ? freeShown() : toolbarAttached) syncVisibility(); // the other kind of layout
        if (freeShown()) configureFree();
        if (toolbar == null) return;
        Rect before = toolbarAttached ? toolbarRect() : null, box = before == null ? null : withoutTab(before);
        int oldShape = toolbar.shape();
        boolean shapeSettingsChanged = fixedShape != appliedFixed || autoAlt != appliedAlt || topLine != appliedLine || autoTurn != appliedTurn;
        if (shapeSettingsChanged) turnedByHand = false;
        appliedFixed = fixedShape;
        appliedAlt = autoAlt;
        appliedLine = topLine;
        appliedTurn = autoTurn;
        toolbar.setPenType(penType);
        toolbar.setPenColor(penColor);
        toolbar.setHoldForSettings(holdSettings);
        toolbar.setTabSettings(tabSettings);
        toolbar.setTabOnHover(pullTabAlways && pullTabHover);
        toolbar.setTabRotate(pullTabRotate);
        toolbar.setRotateTab(rotateTab, rotateTabHover);
        toolbar.setUserDesign(userDesignJson);
        toolbar.setTools(tools);
        toolbar.setCustoms(customsJson);
        if (fixedShape >= 0) toolbar.setTailUp(false);
        toolbar.setMirror(shownMirror());
        toolbar.setShape(shownShape());
        toolbar.configure(sizeLevel, showSettings, moveMode, penLabel);
        if (!toolbarAttached) return;
        applyTab(withoutTab(new Rect(toolbarParams.x, toolbarParams.y,
                toolbarParams.x + toolbar.viewWidth(), toolbarParams.y + toolbar.viewHeight())));
        boolean resized = before.width() != toolbar.viewWidth() || before.height() != toolbar.viewHeight();
        if (posX != UNSET && (shapeSettingsChanged || resized || oldShape != toolbar.shape())) {
            // Turned, switched rules or changed size: choose the shape again for where it sits,
            // keeping the side against an edge (or its center), and save the new spot.
            reshape(box, true);
            if (toolbarParams.x != posX || toolbarParams.y != posY || shape != oldShape) {
                posX = toolbarParams.x;
                posY = toolbarParams.y;
                WritableMap m = Arguments.createMap();
                m.putInt("x", posX);
                m.putInt("y", posY);
                m.putInt("shape", shape);
                emit("ftMoved", m);
            }
        } else {
            placeToolbar(posX, posY);
        }
        wm().updateViewLayout(toolbar, toolbarParams);
        updateDisabledAreas();
    }

    @SuppressWarnings("deprecation")
    private void attachToolbar() {
        if (!Settings.canDrawOverlays(ctx())) {
            Log.w(TAG, "no permission to draw over other apps");
        }
        if (toolbar == null) {
            toolbar = new ToolbarView(ctx(), new ToolbarView.Listener() {
                @Override
                public void onButtonTap(String button) {
                    WritableMap m = Arguments.createMap();
                    m.putString("button", button);
                    emit("ftTap", m);
                }

                @Override
                public void onButtonList(String button) {
                    onButtonTap(button + "List");
                }

                @Override
                public void onQuickTap(int id, int taps, java.util.List<int[]> strokes) {
                    WritableMap m = Arguments.createMap();
                    m.putInt("id", id);
                    m.putInt("taps", taps);
                    m.putString("strokes", QuickPadView.json(strokes));
                    emit("ftQuickTap", m);
                }

                @Override
                public void onDragStart() {
                    closeMenu();
                    dragW = toolbar.viewWidth();
                    dragH = toolbar.viewHeight();
                    dragTab = toolbar.tabOver(true);
                    turnedByHand = false;
                    toolbarDragX = toolbarParams.x;
                    toolbarDragY = toolbarParams.y;
                    beginDrag();
                    // Dragged by the pen (from the tab): no ink anywhere until it's lifted.
                    penDragInkBlock = toolbar.penDragging();
                    if (penDragInkBlock) updateDisabledAreas();
                }

                @Override
                public void onDragMove(int x, int y) {
                    toolbarDragX = x;
                    toolbarDragY = y;
                    queueDragMove();
                }

                @Override
                public void onPenHold(String button) {
                    penHeldOn(button);
                }

                @Override
                public void onPenSlide(int phase, float rawX, float rawY) {
                    slideOverMenu(phase, rawX, rawY);
                }

                @Override
                public void onPenOnTab(boolean on) {
                    penOnTabBlock = on;
                    updateDisabledAreas();
                }

                @Override
                public void onPenNear(boolean near) {
                    penOverToolbar = near;
                    updateDisabledAreas();
                }

                @Override
                public void onHoldSettings() {
                    WritableMap m = Arguments.createMap();
                    m.putString("button", "settingsHold");
                    emit("ftTap", m);
                }

                @Override
                public void onDragEnd() {
                    // On release: the shape for where it was dropped, and the magnet if it's on.
                    reshape(dragBox(toolbarDragX, toolbarDragY), true);
                    endDrag();
                    penDragInkBlock = false;
                    posX = toolbarParams.x;
                    posY = toolbarParams.y;
                    updateDisabledAreas();
                    WritableMap m = Arguments.createMap();
                    m.putInt("x", posX);
                    m.putInt("y", posY);
                    m.putInt("shape", shape);
                    emit("ftMoved", m);
                }
            });
        }
        toolbar.setPenType(penType);
        toolbar.setPenColor(penColor);
        toolbar.setEraserKind(eraserKind);
        toolbar.setActiveTool(activeTool);
        toolbar.setHoldForSettings(holdSettings);
        toolbar.setTabSettings(tabSettings);
        toolbar.setTabOnHover(pullTabAlways && pullTabHover);
        toolbar.setTabRotate(pullTabRotate);
        toolbar.setRotateTab(rotateTab, rotateTabHover);
        toolbar.setUserDesign(userDesignJson);
        toolbar.setTools(tools);
        toolbar.setCustoms(customsJson);
        toolbar.setMirror(shownMirror());
        toolbar.setShape(shownShape());
        toolbar.configure(sizeLevel, showSettings, moveMode, penLabel);
        int type = Build.VERSION.SDK_INT >= 26
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
        toolbarParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, // may sit flush with the edge
                PixelFormat.TRANSLUCENT);
        toolbarParams.gravity = Gravity.TOP | Gravity.START;
        if (posX != UNSET && posY != UNSET) {
            applyTab(withoutTab(new Rect(posX, posY, posX + toolbar.viewWidth(), posY + toolbar.viewHeight())));
        } else {
            toolbar.setTab(pullTabAlways ? ToolbarView.TAB_SIDE : ToolbarView.TAB_OFF, false, -1, 0);
        }
        toolbar.setTailUp(false); // the middle shape keeps its own direction (no flip between halves)
        if (posX != UNSET && posY != UNSET && autoRotate && fixedShape >= 0 && (rotatedShape < 0 || rotatedShape / 4 != fixedShape / 4)) {
            placeToolbar(posX, posY);
            reshape(withoutTab(toolbarRect()), true); // just started: the turn it had there
        }
        placeToolbar(posX, posY);
        try {
            wm().addView(toolbar, toolbarParams);
            toolbarAttached = true;
            updateDisabledAreas();
            Log.i(TAG, "toolbar shown at " + toolbarParams.x + "," + toolbarParams.y);
        } catch (Exception e) {
            Log.e(TAG, "could not show toolbar: " + e);
            toolbarAttached = false;
        }
    }

    private void detachToolbar() {
        endDrag(); // a drag cut off by hiding the toolbar must not leave fast mode on
        closeMenu();
        toolbar.quickReset();
        try {
            wm().removeView(toolbar);
        } catch (Exception e) {
            Log.w(TAG, "remove toolbar: " + e);
        }
        toolbarAttached = false;
        penOverToolbar = false;
        lastAreas = new ArrayList<Rect>().toString(); // the clear below leaves no areas
        letGo(); // same lane as updates, so it always comes last
        if (areasInUse()) {
            lastAreas = null;
            updateDisabledAreas(); // what still needs blocking (Settings open, the box, a preview)
        }
    }

    // ------------------------------------------------------------------ shape near edges
    // Within EDGE_ZONE_MM of the left or right edge the toolbar becomes a column, of the top or
    // bottom edge a row, and of two edges at once a corner elbow; elsewhere it's the diamond. The
    // zones are judged by the box the finger is dragging (the size the toolbar had when the drag
    // started), so a shape change mid-drag can't flip back and forth. The new shape keeps the side
    // that is near an edge where it was (or its center, away from edges). With the magnet on, a
    // release in a zone moves it flush against the edge(s): its outline touches the screen edge, or at
    // the top the line where the pull-down menu starts (topLine).

    private static final float EDGE_ZONE_MM = 15f;
    private int toolbarDragX, toolbarDragY;

    private int mm(float v) {
        return Math.round(v / 25.4f * ctx().getResources().getDisplayMetrics().xdpi);
    }

    /** The dragged box at x/y, kept on screen (without a pull tab that doesn't show). */
    private Rect dragBox(int x, int y) {
        int[] s = screenSize(), o = dragTab;
        x = Math.max(-o[0], Math.min(s[0] - dragW + o[2], x));
        y = Math.max(Math.max(0, topLine - toolbar.underLine()) - o[1], Math.min(s[1] - dragH + o[3], y));
        return new Rect(x + o[0], y + o[1], x + dragW - o[2], y + dragH - o[3]);
    }

    /** The toolbar's window without the room it has for a pull tab that doesn't show now. */
    private Rect withoutTab(Rect r) {
        int[] o = toolbar.tabOver(true);
        return new Rect(r.left + o[0], r.top + o[1], r.right - o[2], r.bottom - o[3]);
    }

    /** Pick the shape for box r, switch to it and place it. snap: apply the magnet (release only). */
    private void reshape(Rect r, boolean snap) {
        int[] s = screenSize();
        int zone = mm(EDGE_ZONE_MM);
        boolean left = r.left < zone, right = s[0] - r.right < zone;
        boolean top = r.top < topLine + zone, bottom = s[1] - r.bottom < zone;
        int next = autoShape(left, right, top, bottom, s[1] >= s[0]);
        if (fixedShape >= 0) {
            // A shape chosen in Settings keeps its family. With Auto rotate, near an edge or corner
            // it turns to fit it; in the middle it has the turn chosen in Settings.
            boolean[] e = EdgeTurn.edges(r, s, topLine, zone); // in the middle: whichever edge or corner is closest
            next = autoRotate ? rotatedFixed(e[0], e[1], e[2], e[3], s[1] >= s[0]) : fixedShape;
            if (autoRotate && turnedByHand && rotatedShape / 4 == fixedShape / 4) next = rotatedShape;
            else if (autoRotate && fixedShape / 4 == ToolbarView.FAM_USER) next = turnOrMirror(next, r);
            rotatedShape = autoRotate ? next : -1;
        } else {
            shape = next;
        }
        // A compact shape's tail of extra buttons points toward the middle of the screen (set on
        // release only, so it doesn't flip while dragging).
        toolbar.setTailUp(false); // never flips between the upper and lower half
        // The pull tab: decided on release, so it stays under the finger that is dragging it.
        int[] o = toolbar.tabOver(true);
        float keepCx = r.left - o[0] + toolbar.buttonsCenterX(), keepCy = r.top - o[1] + toolbar.buttonsCenterY();
        if (snap) applyTab(r);
        toolbar.setMirror(shownMirror());
        toolbar.setShape(next);
        int w = toolbar.viewWidth(), h = toolbar.viewHeight();
        o = toolbar.tabOver(true); // r is without this
        // Away from the edges, keep the buttons' middle where it was (the tab may have moved sides).
        int x = left ? r.left - o[0] : right ? r.right - w + o[2] : snap ? Math.round(keepCx - toolbar.buttonsCenterX()) : r.centerX() - (w - o[0] - o[2]) / 2 - o[0];
        int y = top ? r.top - o[1] : bottom ? r.bottom - h + o[3] : snap ? Math.round(keepCy - toolbar.buttonsCenterY()) : r.centerY() - (h - o[1] - o[3]) / 2 - o[1];
        if (snap && magnet) {
            int in = toolbar.edgeInset() - toolbar.edgeGap(); // the outline comes up to the edge, with a small gap
            if (left) x = -in - o[0];
            else if (right) x = s[0] - w + in + o[2];
            if (top) y = highest() - o[1];
            else if (bottom) y = s[1] - h + in + o[3];
        }
        placeToolbar(x, y);
    }

    /**
     * Automatic's shape for the zones the toolbar is in. Normal: diamond in the middle, a row or
     * column along an edge, a Full corner in a corner. Alternate: wide diamond in the middle,
     * Tetris along an edge (long row against it), and in a corner the L or J whose long arm runs
     * along the screen's longer edge.
     */
    private int autoShape(boolean left, boolean right, boolean top, boolean bottom, boolean portrait) {
        if ((left || right) && (top || bottom)) {
            if (!autoAlt) return ToolbarView.shapeOf(ToolbarView.FAM_CORNER, top ? (left ? 0 : 1) : (left ? 3 : 2));
            boolean tl = top && left, tr = top && right, bl = bottom && left;
            if (portrait) {
                if (bl) return ToolbarView.shapeOf(ToolbarView.FAM_L, 0);
                if (tr) return ToolbarView.shapeOf(ToolbarView.FAM_L, 2);
                return ToolbarView.shapeOf(ToolbarView.FAM_J, tl ? 2 : 0);
            }
            if (tl) return ToolbarView.shapeOf(ToolbarView.FAM_L, 1);
            if (bl) return ToolbarView.shapeOf(ToolbarView.FAM_J, 1);
            if (tr) return ToolbarView.shapeOf(ToolbarView.FAM_J, 3);
            return ToolbarView.shapeOf(ToolbarView.FAM_L, 3);
        }
        if (left || right) {
            return autoAlt ? ToolbarView.shapeOf(ToolbarView.FAM_TETRIS, left ? 1 : 3)
                    : ToolbarView.shapeOf(ToolbarView.FAM_LINE, 1);
        }
        if (top || bottom) {
            return autoAlt ? ToolbarView.shapeOf(ToolbarView.FAM_TETRIS, top ? 2 : 0)
                    : ToolbarView.shapeOf(ToolbarView.FAM_LINE, 0);
        }
        return ToolbarView.shapeOf(autoAlt ? ToolbarView.FAM_WIDE : ToolbarView.FAM_DIAMOND, autoTurn);
    }

    /**
     * Auto rotate: the turn of the fixed shape's family that fits the zone. Along an edge, the turn
     * with the most buttons in a line against it (then the longest side along it). In a corner, the
     * turn with the most buttons against its two edges, favoring the screen's longer edge (so an L
     * or J has its long arm along it). The User design goes by its length instead: see alongEdge.
     */
    private int rotatedFixed(boolean left, boolean right, boolean top, boolean bottom, boolean portrait) {
        if (!(left || right || top || bottom)) return fixedShape;
        int fam = fixedShape / 4;
        int best = fixedShape;
        float bestScore = -Float.MAX_VALUE;
        for (int t = 0; t < 4; t++) {
            int cand = ToolbarView.shapeOf(fam, (fixedShape + t) & 3); // the Settings turn first (wins ties)
            android.graphics.PointF[] c = toolbar.centersFor(cand);
            if (c.length == 0) continue;
            float minX = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, minY = Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
            for (android.graphics.PointF p : c) {
                minX = Math.min(minX, p.x); maxX = Math.max(maxX, p.x);
                minY = Math.min(minY, p.y); maxY = Math.max(maxY, p.y);
            }
            // Half the smallest distance between two buttons: "in line" means within it.
            float step = Float.MAX_VALUE;
            for (int i = 0; i < c.length; i++)
                for (int j = i + 1; j < c.length; j++) step = Math.min(step, (float) Math.hypot(c[i].x - c[j].x, c[i].y - c[j].y));
            float tol = (step == Float.MAX_VALUE ? 1 : step) * 0.45f;
            int onL = 0, onR = 0, onT = 0, onB = 0;
            for (android.graphics.PointF p : c) {
                if (p.x - minX < tol) onL++;
                if (maxX - p.x < tol) onR++;
                if (p.y - minY < tol) onT++;
                if (maxY - p.y < tol) onB++;
            }
            int vert = left ? onL : right ? onR : 0; // against a side edge
            int horiz = top ? onT : bottom ? onB : 0; // against the top or bottom
            float score;
            if (fam == ToolbarView.FAM_USER) {
                score = fits[cand & 3] = alongEdge(c, step, left, right, top, bottom, portrait);
            } else if ((left || right) && (top || bottom)) {
                score = (vert + horiz) * 100 + (portrait ? vert : horiz) * 10;
            } else if (left || right) {
                score = vert * 1000 + (maxY - minY) / Math.max(1f, maxX - minX + maxY - minY) * 100;
            } else {
                score = horiz * 1000 + (maxX - minX) / Math.max(1f, maxX - minX + maxY - minY) * 100;
            }
            if (score > bestScore + 0.01f) {
                bestScore = score;
                best = cand;
            }
        }
        return best;
    }

    private final float[] fits = new float[4]; // the User design: how well each turn fits (alongEdge)
    private boolean fitUpright = false; // ... to one of the sides, not the top or bottom

    /**
     * The User design where two opposite sides are equally long: a half turn would change nothing but where the tools are.
     * So on the right side of the screen it's mirrored instead, and each tool stays as far from the edge as on the left. With all
     * four sides the same (a square) it isn't turned at all, only mirrored on the right half of the screen.
     */
    private int turnOrMirror(int next, Rect r) {
        float half = screenSize()[0] / 2f, past = 12 * ctx().getResources().getDisplayMetrics().density;
        boolean onRight = r.centerX() - half > (mirrored ? -past : past);
        int t = next & 3;
        boolean square = true;
        for (float f : fits) square &= Math.abs(f - fits[t]) < 0.02f;
        mirrored = onRight && (square || (fitUpright && Math.abs(fits[t] - fits[(t + 2) & 3]) < 0.02f));
        return square ? fixedShape : next;
    }

    /** How well the User design, turned like this, lies along the edge it's near: see EdgeTurn. */
    private float alongEdge(android.graphics.PointF[] c, float step, boolean left, boolean right, boolean top, boolean bottom, boolean portrait) {
        fitUpright = EdgeTurn.upright(left, right, top, bottom, portrait);
        return EdgeTurn.along(c, step, left, right, top, bottom, portrait);
    }

    /** The window's highest place: its outline at the top edge, or right against the line of the pull-down menu. */
    private int highest() {
        return topLine > 0 ? topLine - toolbar.underLine() : toolbar.edgeGap() - toolbar.edgeInset();
    }

    /** Position the window at x/y (or the default spot), kept fully on screen. */
    private void placeToolbar(int x, int y) {
        int[] s = screenSize();
        int w = toolbar.viewWidth(), h = toolbar.viewHeight();
        float dp = ctx().getResources().getDisplayMetrics().density;
        if (x == UNSET || y == UNSET) {
            x = s[0] - w - Math.round(24 * dp);
            y = Math.round(s[1] * 0.4f);
        }
        // The window may hang over the screen edge by its clear border, less a small gap, so the
        // outline comes right up to the edge without any of it going past.
        int in = toolbar.edgeInset() - toolbar.edgeGap();
        int[] o = toolbar.tabOver(true); // a pull tab that doesn't show may hang over too
        x = Math.max(-in - o[0], Math.min(s[0] - w + in + o[2], x));
        y = Math.max(highest() - o[1], Math.min(s[1] - h + in + o[3], y));
        toolbarParams.x = x;
        toolbarParams.y = y;
        toolbar.setWindowPosition(x, y);
    }

    /** The pull tab for a toolbar in box r (screen): see ToolbarView.placeTab. */
    private void applyTab(Rect r) {
        int in = toolbar.edgeInset(), s[] = screenSize();
        toolbar.placeTab(r.left + in, r.top + in - topLine, r.right - in, r.bottom - in - topLine, new int[]{s[0], s[1] - topLine}, mm(EDGE_ZONE_MM), dragTabOn, pullTabAlways);
    }

    // ------------------------------------------------------------------ dragging (main thread)
    // While a finger drags the toolbar, the screen runs in its fast refresh mode so the toolbar
    // keeps up with the finger. Moves are coalesced: only the latest position is drawn, so a busy
    // screen skips stale positions instead of catching up on them. Fast mode switches off on
    // release, when the toolbar is removed, or FAST_SAFETY_MS after the last move.

    private static final long FAST_SAFETY_MS = 3000;
    private boolean dragMoveQueued = false;
    private long dragMovedAt = 0;
    private final Runnable fastSafetyOff = () -> {
        if (!EinkFast.magNeeds) EinkFast.set(ctx(), false);
    };

    private final Runnable applyDragMove = () -> {
        dragMoveQueued = false;
        dragMovedAt = SystemClock.uptimeMillis();
        if (!toolbarAttached) return;
        if (fixedShape < 0 || autoRotate) reshape(dragBox(toolbarDragX, toolbarDragY), false); // changes as it goes
        else placeToolbar(toolbarDragX, toolbarDragY);
        try {
            wm().updateViewLayout(toolbar, toolbarParams);
        } catch (Exception e) {
            Log.w(TAG, "drag move: " + e);
        }
    };

    private void queueDragMove() {
        main.removeCallbacks(fastSafetyOff);
        main.postDelayed(fastSafetyOff, FAST_SAFETY_MS);
        EinkFast.keep(ctx());
        // At once if the last one was long enough ago: what's posted waits behind the pen's own moves.
        long wait = toolbar.penDragging() ? dragMovedAt + ToolbarView.PEN_DRAG_MS - SystemClock.uptimeMillis() : 0;
        if (wait <= 0) {
            dragMoveQueued = false;
            main.removeCallbacks(applyDragMove);
            applyDragMove.run();
            return;
        }
        if (dragMoveQueued) return;
        dragMoveQueued = true;
        main.postDelayed(applyDragMove, wait);
    }

    private void beginDrag() {
        dragMovedAt = 0;
        EinkFast.set(ctx(), true);
        main.removeCallbacks(fastSafetyOff);
        main.postDelayed(fastSafetyOff, FAST_SAFETY_MS);
    }

    private void endDrag() {
        main.removeCallbacks(applyDragMove);
        dragMoveQueued = false;
        main.removeCallbacks(fastSafetyOff);
        if (toolbarAttached && toolbar != null) {
            try {
                wm().updateViewLayout(toolbar, toolbarParams); // the final position, if still queued
            } catch (Exception e) {
                Log.w(TAG, "place toolbar: " + e);
            }
        }
        fastSafetyOff.run();
    }

    private Rect toolbarRect() {
        return new Rect(toolbarParams.x, toolbarParams.y,
                toolbarParams.x + toolbar.viewWidth(), toolbarParams.y + toolbar.viewHeight());
    }

    /** Something of ours is on the screen that blocks ink somewhere, or will when the pen comes to it. */
    private boolean areasInUse() {
        return barShown() || magRect != null || magOld != null || previewShown || settingsInkBlock || pickerShown;
    }

    /** Tell NOTE not to ink under the toolbar (and the open menu). */
    private void updateDisabledAreas() {
        if (!areasInUse()) return;
        final List<Rect> rects = new ArrayList<>();
        if (magRect != null) rects.add(new Rect(magRect)); // MagWrite's writing box, with the narrow strips around it
        if (magOld != null) rects.add(new Rect(magOld));
        if (magRect != null) for (Rect r : noteAreas) rects.add(new Rect(r));
        if ((toolbarAttached && penOnTabBlock) || (freeShown() && free.penOnQuick()) || penDragInkBlock || penSlideBlock || previewShown || settingsInkBlock || pickerShown || magFrameBlock || magLeaving || listBlocks()) {
            int[] sz = screenSize();
            rects.add(new Rect(0, 0, sz[0], sz[1])); // pen dragging the toolbar, or a page preview showing
        }
        // Only a stroke that starts on the toolbar or a panel is stopped: each area turns on while
        // the pen hovers over it, so a line drawn from the page keeps inking underneath.
        // While the pen is away they are all on: see PenGuard.
        rects.addAll(ownRects(guard.on()));
        if (docInFront) rects.addAll(docBar.rects());
        if (magRect == null) {
            if (rects.isEmpty() && guard.noteIsLast()) { // nothing of ours is there to take back
                lastAreas = null;
                return;
            }
            for (Rect r : guard.noteAreas()) rects.add(new Rect(r));
        }
        String key = rects.toString();
        if (key.equals(lastAreas)) return;
        lastAreas = key;
        areasSentAt = System.currentTimeMillis();
        areas.execute(() -> {
            boolean ok = HostPen.setDisabledAreas(rects);
            if (!ok) Log.w(TAG, "could not set no-ink areas");
        });
    }

    // ------------------------------------------------------------------ menu window (main thread)

    @SuppressWarnings("deprecation")
    private void openMenu(String json) {
        if (menu != null && menuBeside() != null) {
            // A panel is already open: swap its contents in place instead of closing and
            // reopening the window, which made the panel blink on e-ink.
            menu.setEntries(json);
            placeMenu();
            try {
                wm().updateViewLayout(menu, menuParams);
            } catch (Exception e) {
                Log.w(TAG, "update menu: " + e);
            }
            menu.post(this::updateDisabledAreas);
            return;
        }
        closeMenu(false);
        if (menuBeside() == null) return;
        float scale = SCALES[Math.max(0, Math.min(2, sizeLevel))];
        menu = new OptionMenu(ctx(), scale, json, new OptionMenu.Listener() {
            @Override
            public void onOption(String id) {
                WritableMap m = Arguments.createMap();
                m.putString("id", id);
                m.putBoolean("slid", menu != null && menu.picking);
                emit("ftOption", m);
            }

            @Override
            public void onPenNear(boolean near) {
                penOverMenu = near;
                updateDisabledAreas();
            }

            @Override
            public void onDrag(int phase, float dx, float dy) {
                if (menu == null) return;
                if (phase == 0) {
                    menuDragX = menuParams.x;
                    menuDragY = menuParams.y;
                    EinkFast.keep(ctx());
                    // No ink anywhere while the panel is dragged (the pen would draw under it).
                    penDragInkBlock = true;
                    updateDisabledAreas();
                    return;
                }
                main.removeCallbacks(fastSafetyOff);
                main.postDelayed(fastSafetyOff, phase == 1 ? FAST_SAFETY_MS : 300);
                EinkFast.keep(ctx());
                int[] sz = screenSize();
                int w = menu.getWidth(), h = menu.getHeight();
                int x = Math.max(0, Math.min(sz[0] - w, menuDragX + Math.round(dx)));
                int y = Math.max(0, Math.min(sz[1] - h, menuDragY + Math.round(dy)));
                if (x == menuParams.x && y == menuParams.y && phase == 1) return;
                menuParams.x = x;
                menuParams.y = y;
                menuRect.set(x, y, x + w, y + h);
                try {
                    wm().updateViewLayout(menu, menuParams);
                } catch (Exception e) {
                    Log.w(TAG, "drag menu: " + e);
                }
                if (phase == 2) {
                    prefs().edit().putInt("penPanelX", x).putInt("penPanelY", y).apply();
                    // Let the pen lift before the page takes ink again.
                    new Handler(Looper.getMainLooper()).postDelayed(() -> {
                        penDragInkBlock = false;
                        updateDisabledAreas();
                    }, 250);
                    updateDisabledAreas();
                }
            }

            @Override
            public void onOutsideTouch(float x, float y) {
                // A touch on the toolbar is handled by its tap (JS decides); anything else closes.
                int sx = Math.round(x) + menuParams.x, sy = Math.round(y) + menuParams.y;
                if (toolbarAttached && toolbarRect().contains(sx, sy)) return;
                if (freeShown() && free.contains(sx, sy)) return;
                if (menu != null && menu.keepOpen) return; // Keep open: only ✕ or the button closes it
                if ("lasso".equals(activeTool)) {
                    listTap = true;
                    main.removeCallbacks(listTapOver);
                    main.postDelayed(listTapOver, LIST_TAP_MS);
                }
                closeMenu();
                emit("ftMenuClosed", Arguments.createMap());
            }
        });
        int type = Build.VERSION.SDK_INT >= 26
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
        menuParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
                PixelFormat.TRANSLUCENT);
        menuParams.gravity = Gravity.TOP | Gravity.START;
        placeMenu();
        penOverMenu = false;
        try {
            wm().addView(menu, menuParams);
            menu.post(this::updateDisabledAreas);
        } catch (Exception e) {
            Log.e(TAG, "could not show menu: " + e);
            menu = null;
        }
    }

    // The pen held on a toolbar button opens its panel, and slides on to an option without lifting.
    private boolean penSlideBlock = false; // no ink anywhere: it would draw a line on its way
    private final Runnable slideOver = () -> {
        penSlideBlock = false;
        updateDisabledAreas();
    };

    private void penHeldOn(String button) {
        WritableMap m = Arguments.createMap();
        m.putString("button", button);
        emit("ftPenHold", m);
    }

    private void slideOverMenu(int phase, float rawX, float rawY) {
        if (phase == ToolbarView.SLIDE_START) {
            main.removeCallbacks(slideOver);
            penSlideBlock = true;
            updateDisabledAreas();
            return;
        }
        if (menu != null) {
            int[] at = new int[2];
            menu.getLocationOnScreen(at);
            float x = rawX - at[0], y = rawY - at[1];
            if (phase == ToolbarView.SLIDE_MOVE) {
                EinkFast.keep(ctx()); // the ring keeps up with the pen
                menu.penOver(x, y);
            } else if (phase == ToolbarView.SLIDE_END) menu.penGone();
            else if (!menu.penLifted(x, y) && menu != null && !menu.keepOpen) {
                // Lifted somewhere else: nothing is picked, and the panel goes.
                closeMenu();
                emit("ftMenuClosed", Arguments.createMap());
            }
        }
        if (phase == ToolbarView.SLIDE_MOVE) return;
        if (!EinkFast.magNeeds) EinkFast.set(ctx(), false);
        // Lifted away from the button: a moment more, until the pen is really off the page.
        main.removeCallbacks(slideOver);
        if (phase == ToolbarView.SLIDE_END) slideOver.run();
        else main.postDelayed(slideOver, 250);
    }

    /** Panels and messages open beside the toolbar. */
    private Rect menuBeside() {
        Rect f = freeShown() ? free.rect() : null;
        return toolbarAttached ? toolbarRect() : f;
    }

    /** Size the panel to its contents and put it beside the toolbar, fully on screen. */
    private void placeMenu() {
        menu.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        int mw = menu.getMeasuredWidth(), mh = menu.getMeasuredHeight();
        int[] s = screenSize();
        float dp = ctx().getResources().getDisplayMetrics().density;
        int gap = Math.round(8 * dp);
        Rect t = menuBeside();
        int x, y;
        SharedPreferences pp = prefs();
        if (menu.hasGrip() && pp.contains("penPanelX")) {
            // The pen panel with Keep open: where it was dragged to last.
            x = Math.max(0, Math.min(s[0] - mw, pp.getInt("penPanelX", 0)));
            y = Math.max(0, Math.min(s[1] - mh, pp.getInt("penPanelY", 0)));
            menuParams.x = x;
            menuParams.y = y;
            menuRect.set(x, y, x + mw, y + mh);
            return;
        }
        if (t.width() > t.height() * 3 / 2) {
            // A wide toolbar (usually along the top or bottom edge): the panel opens below or above.
            x = Math.max(0, Math.min(s[0] - mw, t.left));
            y = t.centerY() < s[1] / 2 ? t.bottom + gap : t.top - gap - mh;
        } else {
            // Beside it, on the side with room (away from a left or right edge).
            x = t.right + gap;
            if (x + mw > s[0]) x = t.left - gap - mw;
            x = Math.max(0, Math.min(s[0] - mw, x));
            y = t.top;
        }
        y = Math.max(0, Math.min(s[1] - mh, y));
        menuParams.x = x;
        menuParams.y = y;
        menuRect.set(x, y, x + mw, y + mh);
    }

    private void closeMenu() {
        closeMenu(true);
    }

    /**
     * Remove the options panel. The pen is let back into its area first (so writing there works
     * the moment the panel goes), then the window is removed. unblock=false when the panel is only
     * being replaced by a new one, which sends its own area.
     */
    private void closeMenu(boolean unblock) {
        if (menu == null) return;
        OptionMenu closing = menu;
        menu = null;
        closing.forgetPen();
        penOverMenu = false;
        if (unblock) updateDisabledAreas();
        try {
            wm().removeView(closing);
        } catch (Exception e) {
            Log.w(TAG, "remove menu: " + e);
        }
    }

    @Override
    public void invalidate() {
        watching = false;
        main.post(() -> {
            docBar.stop();
            if (capture != null) capture.stop();
            if (sideBar != null) sideBar.stop();
            if (penLog != null) penLog.stop();
            if (noteChanges != null) noteChanges.stop();
        });
        if (hostLog != null) hostLog.stop();
        main.post(() -> {
            if (toolbarAttached) detachToolbar();
            if (freeShown()) hideFree();
            if (magWin != null) magWin.close();
        });
        super.invalidate();
    }
}
