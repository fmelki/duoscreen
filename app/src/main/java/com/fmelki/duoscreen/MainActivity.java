package com.fmelki.duoscreen;

import android.app.Activity;
import android.app.ActivityOptions;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.hardware.display.DisplayManager;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.net.Uri;
import android.os.Bundle;
import android.os.Process;
import android.view.Display;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.ConcurrentLinkedQueue;

/** Top screen: runs the game and handles controller input. */
public final class MainActivity extends Activity implements CompanionView.Listener {
    static volatile MainActivity instance;

    private static final int REQ_ROM = 41;
    private static final int REQ_SAVE = 42;
    private static final int REQ_GS1_ROM = 43;
    private static final int REQ_GS1_SAVE = 44;
    private static final int REQ_EXPORT = 45;
    private static final int CMD_IMPORT = 3;
    private static final int CMD_LINK_OPEN = 4;
    private static final int CMD_LINK_CLOSE = 5;
    private static final int CMD_EXPORT = 6;
    private static final int CMD_SAVE = 1;
    private static final int CMD_LOAD = 2;
    private static final double GBA_FPS = 59.7275;

    private File romFile;
    private File saveFile;
    private Settings settings;

    private volatile GameView gameView;
    private Display secondDisplay;

    // Clear-data transfer: a second game linked by a virtual cable
    private volatile boolean linkMode;
    private volatile boolean controlPeer;
    private volatile boolean peerFirst;
    private volatile GameView peerView;
    private TransferScreen transferScreen;
    private File gs1Rom;
    private File gs1Save;
    private volatile Uri pendingExport;
    private CompanionView companion;
    private CompanionPresentation presentation;
    private EmuThread emu;
    private RenderThread render;
    private VsyncClock vsync;
    private final MacroPlayer macro = new MacroPlayer();
    private final ConcurrentLinkedQueue<int[]> commands = new ConcurrentLinkedQueue<>();

    // Shared frame between the emulation and drawing threads
    private final Object frameLock = new Object();
    private final int[] sharedPixels = new int[Emulator.WIDTH * Emulator.HEIGHT];
    private final int[] sharedPeerPixels = new int[Emulator.WIDTH * Emulator.HEIGHT];
    private boolean frameReady;
    private boolean peerReady;

    private volatile int padKeys;
    private volatile int turboKeys;
    private volatile boolean fastToggle;
    private volatile boolean fastHeld;
    private volatile boolean speedChanged;
    private volatile GameState latest;
    private volatile int[] castRequest; // {party member id, ability id} for the touch Psynergy list

    // Main-thread-only state
    private final java.util.HashMap<Integer, Integer> held = new java.util.HashMap<>(); // button -> function
    private int selectedButton = CompanionView.NO_BUTTON;
    private boolean sawKeyL2;
    private boolean sawKeyR2;
    private boolean sawDpadKey;
    private boolean axisL2;
    private boolean axisR2;
    private final boolean[] stickState = new boolean[12]; // LS x4, RS x4, hat x4
    private long lastBack;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        instance = this;
        settings = new Settings(getSharedPreferences("duoscreen", MODE_PRIVATE));
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        romFile = new File(getFilesDir(), "game.gba");
        saveFile = new File(getFilesDir(), "game.sav");
        gs1Rom = new File(getFilesDir(), "gs1.gba");
        gs1Save = new File(getFilesDir(), "gs1.sav");

        if (romFile.exists()) {
            startGame();
        } else {
            Toast.makeText(this, "Choose your .gba file", Toast.LENGTH_LONG).show();
            Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            pick.addCategory(Intent.CATEGORY_OPENABLE);
            pick.setType("*/*");
            startActivityForResult(pick, REQ_ROM);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_GS1_ROM) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null && copyTo(data.getData(), gs1Rom)) {
                Toast.makeText(this, "Now choose Golden Sun 1's save file with your clear data (.srm or .sav)",
                        Toast.LENGTH_LONG).show();
                pickFile(REQ_GS1_SAVE);
            }
            return;
        }
        if (requestCode == REQ_GS1_SAVE) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null && copyTo(data.getData(), gs1Save)
                    && gs1Save.length() > 0 && gs1Save.length() <= 512 * 1024) {
                peerFirst = false;
                commands.add(new int[] {CMD_LINK_OPEN, 0});
            } else if (resultCode == RESULT_OK) {
                toast("That doesn't look like a GBA save file");
            }
            return;
        }
        if (requestCode == REQ_EXPORT) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                pendingExport = data.getData();
                commands.add(new int[] {CMD_EXPORT, 0});
            }
            return;
        }
        if (requestCode == REQ_SAVE) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                File staged = new File(getCacheDir(), "import.sav");
                if (copyTo(data.getData(), staged) && staged.length() > 0 && staged.length() <= 512 * 1024) {
                    commands.add(new int[] {CMD_IMPORT, 0});
                } else {
                    staged.delete();
                    toast("That doesn't look like a GBA save file");
                }
            }
            return;
        }
        if (requestCode != REQ_ROM) {
            return;
        }
        if (resultCode == RESULT_OK && data != null && data.getData() != null && copyRom(data.getData())) {
            startGame();
        } else {
            Toast.makeText(this, "DuoScreen needs a .gba file to start", Toast.LENGTH_LONG).show();
            finish();
        }
    }

    private boolean copyRom(Uri uri) {
        // Remember the file's name so exported saves can match it (RetroArch pairs saves by name).
        try (android.database.Cursor c = getContentResolver().query(uri,
                new String[] {android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                getSharedPreferences("duoscreen", MODE_PRIVATE).edit().putString("romName", c.getString(0)).apply();
            }
        } catch (RuntimeException ignored) {
            // The name is only a convenience.
        }
        return copyTo(uri, romFile);
    }

    private void pickFile(int request) {
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        pick.addCategory(Intent.CATEGORY_OPENABLE);
        pick.setType("*/*");
        startActivityForResult(pick, request);
    }

    private void exportSave() {
        String name = getSharedPreferences("duoscreen", MODE_PRIVATE).getString("romName", "DuoScreen.gba");
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("application/octet-stream");
        i.putExtra(Intent.EXTRA_TITLE, base + ".srm");
        startActivityForResult(i, REQ_EXPORT);
    }

    private boolean copyTo(Uri uri, File dest) {
        try (InputStream in = getContentResolver().openInputStream(uri);
             OutputStream out = new FileOutputStream(dest)) {
            if (in == null) {
                return false;
            }
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return true;
        } catch (Exception e) {
            dest.delete();
            return false;
        }
    }

    private void startGame() {
        secondDisplay = findSecondDisplay();
        applyScreens(settings.screens, false);
        hideSystemBars();
        vsync = new VsyncClock();
        vsync.start();
        render = new RenderThread();
        render.start();
        emu = new EmuThread();
        emu.start();
    }

    /** Puts the game and the panel on the right screens. UI thread. */
    private void applyScreens(int mode, boolean announce) {
        if (linkMode) {
            if (announce) {
                toast("Finish the Golden Sun 1 transfer first");
            }
            return;
        }
        releaseAll();
        if (presentation != null) {
            presentation.dismiss();
            presentation = null;
        }
        CompanionActivity other = CompanionActivity.current;
        if (other != null) {
            other.finish();
        }
        companion = null;

        if (secondDisplay == null) {
            if (announce && mode != Settings.SCREENS_NORMAL) {
                toast("This device has one screen, so the game and panel stay side by side");
            }
            showSideBySide();
            settings.setScreens(Settings.SCREENS_NORMAL);
            return;
        }
        switch (mode) {
            case Settings.SCREENS_SWAPPED: {
                CompanionView panel = new CompanionView(this);
                setContentView(panel);
                attachCompanion(panel);
                try {
                    presentation = new CompanionPresentation(this, secondDisplay, CompanionPresentation.KIND_GAME);
                    presentation.show();
                } catch (RuntimeException e) {
                    presentation = null;
                    toast("This device won't let DuoScreen put the game on the bottom screen");
                    applyScreens(Settings.SCREENS_NORMAL, false);
                    return;
                }
                break;
            }
            case Settings.SCREENS_PANEL_OFF: {
                GameView view = new GameView(this);
                setContentView(view);
                attachGameView(view);
                if (announce) {
                    String buttons = settings.buttonsFor(Settings.F_PANEL_TOGGLE);
                    toast("Panel off. Press " + (buttons.isEmpty() ? "Back" : buttons + " or Back")
                            + " to bring it back.");
                }
                break;
            }
            default: {
                GameView view = new GameView(this);
                setContentView(view);
                attachGameView(view);
                if (!showPanelOnSecondDisplay()) {
                    showSideBySide();
                }
                break;
            }
        }
        settings.setScreens(mode);
        refreshCompanion();
    }

    private void showSideBySide() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.HORIZONTAL);
        GameView view = new GameView(this);
        CompanionView panel = new CompanionView(this);
        root.addView(view, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 3f));
        root.addView(panel, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 2f));
        setContentView(root);
        attachGameView(view);
        attachCompanion(panel);
    }

    private void togglePanel() {
        applyScreens(settings.screens == Settings.SCREENS_PANEL_OFF
                ? Settings.SCREENS_NORMAL : Settings.SCREENS_PANEL_OFF, true);
    }

    private void swapScreens() {
        applyScreens(settings.screens == Settings.SCREENS_SWAPPED
                ? Settings.SCREENS_NORMAL : Settings.SCREENS_SWAPPED, true);
    }

    private Display findSecondDisplay() {
        DisplayManager dm = (DisplayManager) getSystemService(DISPLAY_SERVICE);
        for (Display d : dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)) {
            if (d.getDisplayId() != Display.DEFAULT_DISPLAY) {
                return d;
            }
        }
        for (Display d : dm.getDisplays()) {
            if (d.getDisplayId() != Display.DEFAULT_DISPLAY) {
                return d;
            }
        }
        return null;
    }

    private boolean showPanelOnSecondDisplay() {
        try {
            presentation = new CompanionPresentation(this, secondDisplay, CompanionPresentation.KIND_PANEL);
            presentation.show();
            return true;
        } catch (RuntimeException e) {
            presentation = null;
        }
        try {
            Intent i = new Intent(this, CompanionActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
            ActivityOptions opts = ActivityOptions.makeBasic().setLaunchDisplayId(secondDisplay.getDisplayId());
            startActivity(i, opts.toBundle());
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    void attachGameView(GameView view) {
        gameView = view;
    }

    // ---------------------------------------------------------------- clear-data transfer

    void attachTransferScreen(TransferScreen screen) {
        transferScreen = screen;
        peerView = screen.game;
        screen.setControllingPeer(controlPeer);
    }

    /** Game on the main screen, linked first game on the other. UI thread. */
    private void showTransferScreens() {
        releaseAll();
        if (presentation != null) {
            presentation.dismiss();
            presentation = null;
        }
        CompanionActivity other = CompanionActivity.current;
        if (other != null) {
            other.finish();
        }
        companion = null;
        controlPeer = false;

        GameView main = new GameView(this);
        main.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                setControlPeer(false);
            }
            return true;
        });
        boolean placed = false;
        if (secondDisplay != null) {
            setContentView(main);
            attachGameView(main);
            try {
                presentation = new CompanionPresentation(this, secondDisplay, CompanionPresentation.KIND_TRANSFER);
                presentation.show();
                placed = true;
            } catch (RuntimeException e) {
                presentation = null;
            }
        }
        if (!placed) {
            LinearLayout root = new LinearLayout(this);
            root.setOrientation(LinearLayout.HORIZONTAL);
            TransferScreen screen = new TransferScreen(this, this);
            root.addView(main, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));
            root.addView(screen, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));
            setContentView(root);
            attachGameView(main);
            attachTransferScreen(screen);
        }
    }

    void setControlPeer(boolean peer) {
        if (!linkMode || controlPeer == peer) {
            return;
        }
        releaseAll();
        controlPeer = peer;
        TransferScreen screen = transferScreen;
        if (screen != null) {
            screen.setControllingPeer(peer);
        }
    }

    void flipTransferCable() {
        peerFirst = !peerFirst;
        commands.add(new int[] {CMD_LINK_OPEN, 0});
        toast("Cable flipped. Golden Sun 1 restarted: open Send again.");
    }

    void endTransfer() {
        commands.add(new int[] {CMD_LINK_CLOSE, 0});
    }

    private void leaveTransferScreens() {
        transferScreen = null;
        peerView = null;
        controlPeer = false;
        applyScreens(settings.screens, false);
    }

    void attachCompanion(CompanionView view) {
        companion = view;
        view.setListener(this);
        refreshCompanion();
        refreshSlots();
        if (latest != null) {
            view.setState(latest);
        }
    }

    private void refreshCompanion() {
        CompanionView view = companion;
        if (view == null) {
            return;
        }
        view.setToggles(fastToggle, settings.enemyInfo);
        view.setSpeedIndex(settings.speedIndex);
        int[] codes = settings.buttons();
        String[] names = new String[codes.length];
        int[] funcs = new int[codes.length];
        for (int i = 0; i < codes.length; i++) {
            names[i] = Settings.buttonName(codes[i]);
            funcs[i] = settings.functionFor(codes[i]);
        }
        view.setControls(codes, names, funcs, selectedButton, Settings.TURBO_LABELS[settings.turboIndex],
                settings.buttonsFor(Settings.F_FAST_HOLD), settings.buttonsFor(Settings.F_FAST_TOGGLE));
        view.setScreens(settings.screens == Settings.SCREENS_SWAPPED,
                settings.buttonsFor(Settings.F_PANEL_TOGGLE), settings.buttonsFor(Settings.F_SWAP_SCREENS));
    }

    // ---------------------------------------------------------------- save states

    private File slotFile(int slot) {
        return new File(getFilesDir(), slot == 0 ? "quick.ss" : "slot" + slot + ".ss");
    }

    private File thumbFile(int slot) {
        return new File(getFilesDir(), slot == 0 ? "quick.png" : "slot" + slot + ".png");
    }

    private static String slotName(int slot) {
        return slot == 0 ? "quick save" : "slot " + slot;
    }

    /** Reads slot files and thumbnails. UI thread. */
    void refreshSlots() {
        CompanionView view = companion;
        if (view == null) {
            return;
        }
        CompanionView.Slot[] slots = new CompanionView.Slot[CompanionView.SLOTS];
        for (int i = 0; i < slots.length; i++) {
            CompanionView.Slot s = new CompanionView.Slot();
            File f = slotFile(i);
            s.exists = f.exists();
            if (s.exists) {
                s.time = f.lastModified();
                File t = thumbFile(i);
                if (t.exists()) {
                    s.thumb = BitmapFactory.decodeFile(t.getAbsolutePath());
                }
            }
            slots[i] = s;
        }
        view.setSlots(slots);
    }

    // ---------------------------------------------------------------- lifecycle

    private void hideSystemBars() {
        WindowInsetsController c = getWindow().getInsetsController();
        if (c != null) {
            c.hide(WindowInsets.Type.systemBars());
            c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            hideSystemBars();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (emu != null) {
            emu.paused = false;
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (emu != null) {
            emu.paused = true;
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (!linkMode && settings != null && settings.screens == Settings.SCREENS_PANEL_OFF && secondDisplay != null) {
            applyScreens(Settings.SCREENS_NORMAL, false);
            return;
        }
        if (selectedButton != CompanionView.NO_BUTTON) {
            selectedButton = CompanionView.NO_BUTTON;
            refreshCompanion();
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastBack < 2000) {
            super.onBackPressed();
        } else {
            lastBack = now;
            Toast.makeText(this, "Press back again to exit", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onDestroy() {
        if (emu != null) {
            emu.shutdown();
        }
        if (render != null) {
            render.shutdown();
        }
        if (vsync != null) {
            vsync.stop();
        }
        if (presentation != null) {
            presentation.dismiss();
        }
        if (instance == this) {
            instance = null;
        }
        super.onDestroy();
    }

    // ---------------------------------------------------------------- input

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        return handleKey(event) || super.dispatchKeyEvent(event);
    }

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent event) {
        return handleMotion(event) || super.dispatchGenericMotionEvent(event);
    }

    boolean handleKey(KeyEvent e) {
        int code = e.getKeyCode();
        switch (code) {
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_HOME:
            case KeyEvent.KEYCODE_BUTTON_MODE:
            case KeyEvent.KEYCODE_VOLUME_UP:
            case KeyEvent.KEYCODE_VOLUME_DOWN:
            case KeyEvent.KEYCODE_VOLUME_MUTE:
            case KeyEvent.KEYCODE_POWER:
            case KeyEvent.KEYCODE_APP_SWITCH:
                return false;
            case KeyEvent.KEYCODE_BUTTON_L2:
                sawKeyL2 = true;
                break;
            case KeyEvent.KEYCODE_BUTTON_R2:
                sawKeyR2 = true;
                break;
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                sawDpadKey = true;
                break;
            default:
                break;
        }
        int action = e.getAction();
        if (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP) {
            return false;
        }
        boolean handled = onButton(code, action == KeyEvent.ACTION_DOWN, e.getRepeatCount());
        // Always keep controller buttons away from the system (an unused B would otherwise act as Back).
        return handled || KeyEvent.isGamepadButton(code);
    }

    private boolean controlsPageOpen() {
        CompanionView view = companion;
        return view != null && view.page() == CompanionView.PAGE_CONTROLS;
    }

    /** A physical button (or stick direction) went down or up. */
    private boolean onButton(int code, boolean down, int repeat) {
        if (controlsPageOpen()) {
            if (down && repeat == 0) {
                settings.addButtonIfNew(code);
                selectedButton = code;
                refreshCompanion();
            }
            return true;
        }
        int f = settings.functionFor(code);
        if (down) {
            held.put(code, f);
        } else {
            held.remove(code);
        }
        recomputeHeld();
        if (down && repeat == 0) {
            switch (f) {
                case Settings.F_FAST_TOGGLE:
                    fastToggle = !fastToggle;
                    refreshCompanion();
                    break;
                case Settings.F_QUICK_SAVE:
                    if (linkMode) {
                        toast("Finish the Golden Sun 1 transfer first");
                    } else {
                        commands.add(new int[] {CMD_SAVE, 0});
                    }
                    break;
                case Settings.F_QUICK_LOAD:
                    quickLoad();
                    break;
                case Settings.F_MENU_PSYNERGY:
                case Settings.F_MENU_DJINN:
                case Settings.F_MENU_ITEMS:
                case Settings.F_MENU_STATUS:
                    openMenu(f);
                    break;
                case Settings.F_PANEL_TOGGLE:
                    togglePanel();
                    break;
                case Settings.F_SWAP_SCREENS:
                    swapScreens();
                    break;
                default:
                    break;
            }
        }
        return f != Settings.F_NONE;
    }

    private void recomputeHeld() {
        int keys = 0;
        int turbo = 0;
        boolean fast = false;
        for (int f : held.values()) {
            keys |= Settings.heldBit(f);
            turbo |= Settings.turboBit(f);
            fast |= f == Settings.F_FAST_HOLD;
        }
        padKeys = keys;
        turboKeys = turbo;
        fastHeld = fast;
    }

    private void releaseAll() {
        held.clear();
        recomputeHeld();
    }

    boolean handleMotion(MotionEvent e) {
        if ((e.getSource() & InputDevice.SOURCE_JOYSTICK) != InputDevice.SOURCE_JOYSTICK
                || e.getAction() != MotionEvent.ACTION_MOVE) {
            return false;
        }
        // Left stick
        stick(0, e.getAxisValue(MotionEvent.AXIS_X), e.getAxisValue(MotionEvent.AXIS_Y),
                Settings.VK_LS_UP, Settings.VK_LS_DOWN, Settings.VK_LS_LEFT, Settings.VK_LS_RIGHT);
        // Right stick: usually Z/RZ, some controllers use RX/RY
        InputDevice dev = e.getDevice();
        boolean zAxes = dev == null || dev.getMotionRange(MotionEvent.AXIS_Z) != null;
        float rx = e.getAxisValue(zAxes ? MotionEvent.AXIS_Z : MotionEvent.AXIS_RX);
        float ry = e.getAxisValue(zAxes ? MotionEvent.AXIS_RZ : MotionEvent.AXIS_RY);
        stick(4, rx, ry, Settings.VK_RS_UP, Settings.VK_RS_DOWN, Settings.VK_RS_LEFT, Settings.VK_RS_RIGHT);
        // D-pad reported as a hat, unless it also sends d-pad buttons
        if (!sawDpadKey) {
            stick(8, e.getAxisValue(MotionEvent.AXIS_HAT_X), e.getAxisValue(MotionEvent.AXIS_HAT_Y),
                    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT);
        }
        // Analog triggers become L2/R2 presses, unless the device already sends them as buttons.
        if (!sawKeyL2) {
            boolean l2 = Math.max(e.getAxisValue(MotionEvent.AXIS_LTRIGGER), e.getAxisValue(MotionEvent.AXIS_BRAKE)) > 0.5f;
            if (l2 != axisL2) {
                axisL2 = l2;
                onButton(KeyEvent.KEYCODE_BUTTON_L2, l2, 0);
            }
        }
        if (!sawKeyR2) {
            boolean r2 = Math.max(e.getAxisValue(MotionEvent.AXIS_RTRIGGER), e.getAxisValue(MotionEvent.AXIS_GAS)) > 0.5f;
            if (r2 != axisR2) {
                axisR2 = r2;
                onButton(KeyEvent.KEYCODE_BUTTON_R2, r2, 0);
            }
        }
        return true;
    }

    /** Turns a stick or hat into four direction buttons, firing presses and releases on change. */
    private void stick(int base, float x, float y, int up, int down, int left, int right) {
        edge(base, y < -0.5f, up);
        edge(base + 1, y > 0.5f, down);
        edge(base + 2, x < -0.5f, left);
        edge(base + 3, x > 0.5f, right);
    }

    private void edge(int index, boolean pressedNow, int code) {
        if (stickState[index] != pressedNow) {
            stickState[index] = pressedNow;
            onButton(code, pressedNow, 0);
        }
    }

    // ---------------------------------------------------------------- touch

    @Override
    public void onAction(int action, int arg) {
        switch (action) {
            case CompanionView.A_PSYNERGY:
                openMenu(Settings.F_MENU_PSYNERGY);
                break;
            case CompanionView.A_DJINN:
                openMenu(Settings.F_MENU_DJINN);
                break;
            case CompanionView.A_ITEMS:
                openMenu(Settings.F_MENU_ITEMS);
                break;
            case CompanionView.A_STATUS:
                openMenu(Settings.F_MENU_STATUS);
                break;
            case CompanionView.A_L:
                macro.hold(Emulator.KEY_L, 6);
                break;
            case CompanionView.A_R:
                macro.hold(Emulator.KEY_R, 6);
                break;
            case CompanionView.A_FAST:
                fastToggle = !fastToggle;
                break;
            case CompanionView.A_QUICK_SAVE:
                if (linkMode) {
                    toast("Finish the Golden Sun 1 transfer first");
                } else {
                    commands.add(new int[] {CMD_SAVE, 0});
                }
                break;
            case CompanionView.A_QUICK_LOAD:
                quickLoad();
                break;
            case CompanionView.A_SLOT_SAVE:
                if (linkMode) {
                    toast("Finish the Golden Sun 1 transfer first");
                } else {
                    commands.add(new int[] {CMD_SAVE, arg});
                }
                break;
            case CompanionView.A_SLOT_LOAD:
                if (linkMode) {
                    toast("Finish the Golden Sun 1 transfer first");
                } else if (slotFile(arg).exists()) {
                    commands.add(new int[] {CMD_LOAD, arg});
                }
                break;
            case CompanionView.A_ENEMY_INFO:
                settings.setEnemyInfo(!settings.enemyInfo);
                break;
            case CompanionView.A_SELECT_BUTTON:
                selectedButton = arg;
                break;
            case CompanionView.A_ASSIGN:
                if (selectedButton != CompanionView.NO_BUTTON) {
                    settings.assign(selectedButton, arg);
                }
                selectedButton = CompanionView.NO_BUTTON;
                break;
            case CompanionView.A_PICKER_DONE:
                selectedButton = CompanionView.NO_BUTTON;
                break;
            case CompanionView.A_TURBO:
                settings.cycleTurbo();
                break;
            case CompanionView.A_SWAP:
                swapScreens();
                return;
            case CompanionView.A_PANEL_OFF:
                applyScreens(Settings.SCREENS_PANEL_OFF, true);
                return;
            case CompanionView.A_IMPORT_SAVE:
                pickFile(REQ_SAVE);
                break;
            case CompanionView.A_EXPORT_SAVE:
                exportSave();
                break;
            case CompanionView.A_CAST: {
                GameState st = latest;
                if (st == null || st.inBattle) {
                    toast("Field Psynergy works outside battle");
                } else if (macro.busy() || castRequest != null) {
                    toast("Just a moment");
                } else {
                    castRequest = new int[] {arg >>> 16, arg & 0xFFFF};
                    // Go back to the main panel so the game screen is in view while it casts.
                    CompanionView view = companion;
                    if (view != null) {
                        view.post(view::showMain);
                    }
                }
                break;
            }
            case CompanionView.A_TRANSFER:
                Toast.makeText(this, "Choose your Golden Sun 1 .gba file", Toast.LENGTH_LONG).show();
                pickFile(REQ_GS1_ROM);
                break;
            case CompanionView.A_RESET_CONTROLS:
                selectedButton = CompanionView.NO_BUTTON;
                settings.resetControls();
                toast("Controls reset");
                break;
            case CompanionView.A_SPEED:
                settings.setSpeed(arg);
                speedChanged = true;
                break;
            case CompanionView.A_PAGE:
                selectedButton = CompanionView.NO_BUTTON;
                if (arg == CompanionView.PAGE_CONTROLS) {
                    releaseAll(); // the controller picks buttons on this page, so stop any held input
                }
                if (arg == CompanionView.PAGE_STATES) {
                    refreshSlots();
                }
                break;
            default:
                break;
        }
        refreshCompanion();
    }

    /** Opens one of the game's field menus by pressing the buttons for you. */
    private void openMenu(int f) {
        GameState s = latest;
        boolean battle = s != null && s.inBattle;
        if (f == Settings.F_MENU_DJINN && s != null && !s.anyDjinn) {
            toast("No Djinn yet");
            return;
        }
        if (!fieldMacroAllowed(battle)) {
            return;
        }
        switch (f) {
            case Settings.F_MENU_PSYNERGY:
                macro.press(Emulator.KEY_SELECT, 20).press(Emulator.KEY_A, 30);
                break;
            case Settings.F_MENU_DJINN:
                macro.press(Emulator.KEY_SELECT, 20).press(Emulator.KEY_RIGHT, 8).press(Emulator.KEY_A, 30);
                break;
            case Settings.F_MENU_ITEMS:
                macro.press(Emulator.KEY_SELECT, 20).press(Emulator.KEY_LEFT, 8)
                        .press(Emulator.KEY_LEFT, 8).press(Emulator.KEY_A, 30);
                break;
            case Settings.F_MENU_STATUS:
                macro.press(Emulator.KEY_SELECT, 20).press(Emulator.KEY_LEFT, 8).press(Emulator.KEY_A, 30);
                break;
            default:
                break;
        }
    }

    private void quickLoad() {
        if (linkMode) {
            toast("Finish the Golden Sun 1 transfer first");
        } else if (slotFile(0).exists()) {
            commands.add(new int[] {CMD_LOAD, 0});
        } else {
            toast("No quick save yet");
        }
    }

    private boolean fieldMacroAllowed(boolean battle) {
        if (battle) {
            toast("Menus open from the field, not in battle");
            return false;
        }
        return !macro.busy();
    }

    private void toast(String msg) {
        runOnUiThread(() -> Toast.makeText(this, msg, Toast.LENGTH_SHORT).show());
    }

    // ---------------------------------------------------------------- drawing thread

    /** Draws the newest frame on the top screen, so waiting for the display never slows the game. */
    private final class RenderThread extends Thread {
        private volatile boolean running = true;

        RenderThread() {
            super("duoscreen-render");
        }

        void shutdown() {
            running = false;
            synchronized (frameLock) {
                frameLock.notifyAll();
            }
            try {
                join(1000);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }

        @Override
        public void run() {
            Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY);
            int[] pixels = new int[Emulator.WIDTH * Emulator.HEIGHT];
            int[] peerPixels = new int[Emulator.WIDTH * Emulator.HEIGHT];
            Bitmap frame = Bitmap.createBitmap(Emulator.WIDTH, Emulator.HEIGHT, Bitmap.Config.ARGB_8888);
            Bitmap peerFrame = Bitmap.createBitmap(Emulator.WIDTH, Emulator.HEIGHT, Bitmap.Config.ARGB_8888);
            while (running) {
                boolean gotMain;
                boolean gotPeer;
                synchronized (frameLock) {
                    while (!frameReady && !peerReady && running) {
                        try {
                            frameLock.wait(100);
                        } catch (InterruptedException e) {
                            return;
                        }
                    }
                    if (!running) {
                        return;
                    }
                    gotMain = frameReady;
                    gotPeer = peerReady;
                    if (gotMain) {
                        System.arraycopy(sharedPixels, 0, pixels, 0, pixels.length);
                    }
                    if (gotPeer) {
                        System.arraycopy(sharedPeerPixels, 0, peerPixels, 0, peerPixels.length);
                    }
                    frameReady = false;
                    peerReady = false;
                }
                if (gotMain) {
                    frame.setPixels(pixels, 0, Emulator.WIDTH, 0, 0, Emulator.WIDTH, Emulator.HEIGHT);
                    GameView view = gameView;
                    if (view != null) {
                        view.drawFrame(frame);
                    }
                }
                if (gotPeer) {
                    peerFrame.setPixels(peerPixels, 0, Emulator.WIDTH, 0, 0, Emulator.WIDTH, Emulator.HEIGHT);
                    GameView view = peerView;
                    if (view != null) {
                        view.drawFrame(peerFrame);
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------- emulation thread

    private final class EmuThread extends Thread {
        volatile boolean running = true;
        volatile boolean paused;

        private final int[] pixels = new int[Emulator.WIDTH * Emulator.HEIGHT];
        private final int[] peerPixels = new int[Emulator.WIDTH * Emulator.HEIGHT];
        private final short[] audio = new short[8192];
        private final GameState.Raw raw = new GameState.Raw();
        private final GameState.Tracker tracker = new GameState.Tracker();
        private AudioTrack track;
        private int outputRate;
        private int written;        // audio frames handed to the track
        private int targetQueue;    // audio frames we aim to keep queued
        private double fpsScale = 1.0;
        private long seenTick;
        private long halfTick;
        private long clockNext;
        private long frames;
        private long lastRead;

        EmuThread() {
            super("duoscreen-emu");
        }

        void shutdown() {
            running = false;
            try {
                join(2000);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }

        @Override
        public void run() {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
            if (!Emulator.nativeOpen(romFile.getAbsolutePath(), saveFile.getAbsolutePath())) {
                romFile.delete();
                toast("Couldn't open that file. Restart DuoScreen and pick your .gba again.");
                return;
            }
            outputRate = deviceSampleRate();
            Emulator.nativeSetOutputRate(outputRate);
            loadPsynergyNames();
            track = createTrack(outputRate);

            final double frameNs = 1e9 / GBA_FPS;
            long timerNext = System.nanoTime();
            boolean wasFast = false;
            long ffStart = 0;
            long ffFrames = 0;
            long meterStart = System.nanoTime();
            long meterFrames = 0;

            while (running) {
                if (paused) {
                    if (track != null && track.getPlayState() == AudioTrack.PLAYSTATE_PLAYING) {
                        track.pause();
                    }
                    wasFast = false;
                    sleepQuietly(30);
                    timerNext = System.nanoTime();
                    meterStart = timerNext;
                    meterFrames = 0;
                    continue;
                }
                int[] cmd;
                while ((cmd = commands.poll()) != null) {
                    runCommand(cmd[0], cmd[1]);
                }

                if (castRequest != null || cast != null) {
                    // Run the menu steps unthrottled (no sound) so a cast takes a blink.
                    int guard = 0;
                    do {
                        stepFrame(false);
                        meterFrames++;
                    } while ((castRequest != null || cast != null) && ++guard < 1200);
                    publishFrame();
                    maybeReadState();
                    continue;
                }
                boolean fast = fastToggle || fastHeld;
                if (fast) {
                    if (track != null && track.getPlayState() == AudioTrack.PLAYSTATE_PLAYING) {
                        track.pause();
                        track.flush();
                        written = 0;
                    }
                    long now = System.nanoTime();
                    if (!wasFast || speedChanged) {
                        speedChanged = false;
                        ffStart = now;
                        ffFrames = 0;
                    }
                    float speed = Settings.SPEEDS[settings.speedIndex];
                    if (speed > 0) {
                        double perNs = GBA_FPS * speed / 1e9;
                        long target = (long) ((now - ffStart) * perNs) + 1;
                        if (target - ffFrames > 30) {
                            ffFrames = target - 30; // the device can't keep up: don't try to catch up
                        }
                        int ran = 0;
                        while (ffFrames < target && ran < 30) {
                            stepFrame(false);
                            ffFrames++;
                            ran++;
                        }
                        meterFrames += ran;
                        publishFrame();
                        long nextDue = ffStart + (long) (ffFrames / perNs);
                        sleepUntil(nextDue);
                    } else {
                        long end = now + 12_000_000L;
                        do {
                            stepFrame(false);
                            meterFrames++;
                        } while (System.nanoTime() < end);
                        publishFrame();
                    }
                    wasFast = true;
                    timerNext = System.nanoTime();
                } else {
                    if (wasFast) {
                        wasFast = false;
                        timerNext = System.nanoTime();
                    }
                    if (track != null && track.getPlayState() != AudioTrack.PLAYSTATE_PLAYING) {
                        track.play();
                    }
                    // One game frame per screen refresh keeps motion even; sound is nudged to match.
                    long tick = vsync.await(seenTick, 25);
                    boolean timedOut = tick == seenTick;
                    seenTick = tick;
                    int n = framesForRefresh(timedOut, frameNs);
                    for (int i = 0; i < n; i++) {
                        stepFrame(true);
                        meterFrames++;
                    }
                    if (n > 0) {
                        publishFrame();
                    }
                }

                maybeReadState();

                long now = System.nanoTime();
                if (now - meterStart >= 1_000_000_000L) {
                    int percent = (int) Math.round(meterFrames / ((now - meterStart) / 1e9) / GBA_FPS * 100);
                    meterStart = now;
                    meterFrames = 0;
                    CompanionView view = companion;
                    if (view != null) {
                        view.post(() -> view.setSpeedPercent(percent));
                    }
                }
            }
            if (track != null) {
                track.release();
            }
            Emulator.nativeClose();
        }

        private CastTask cast;

        /** Reads the field Psynergy names out of the user's ROM. */
        private void loadPsynergyNames() {
            if (!Emulator.nativeTextOpen(romFile.getAbsolutePath())) {
                return;
            }
            for (int id = GameState.FIELD_PSYNERGY.nextSetBit(0); id >= 0; id = GameState.FIELD_PSYNERGY.nextSetBit(id + 1)) {
                String name = Emulator.nativeTextGet(GameState.ABILITY_NAME_BASE + id);
                if (name != null && !name.trim().isEmpty()) {
                    GameState.PSY_NAMES.put(id, name.trim());
                }
            }
        }

        /**
         * Casts one field Psynergy through the game's own menu: open it, pick a character, switch with R
         * until the right character's list is showing, move down to the ability, and press A.
         * It reads the menu's list from memory between steps, so it adapts to the party.
         */
        private final class CastTask {
            final int member;
            final int ability;
            int phase;
            int wait;
            int hold;
            int holdKeys;
            int tries;
            int downs;
            int polls;
            int[] previous = new int[0];
            int target;
            int listLength;
            int lastCursor;
            int presses;
            int aPresses;
            int[] castList = new int[0];
            boolean done;
            private final byte[] list = new byte[64];
            private final byte[] cursorBytes = new byte[0x34];

            CastTask(int member, int ability) {
                this.member = member;
                this.ability = ability;
            }

            private void press(int keys, int gap) {
                holdKeys = keys;
                hold = 3;
                wait = gap;
            }

            int next() {
                if (hold > 0) {
                    hold--;
                    return holdKeys;
                }
                if (wait > 0) {
                    wait--;
                    return 0;
                }
                switch (phase) {
                    case 0:
                        previous = readMenuList();
                        press(Emulator.KEY_SELECT, 16);
                        phase = 1;
                        break;
                    case 1:
                        press(Emulator.KEY_A, 20);
                        phase = 2;
                        break;
                    case 2:
                        press(Emulator.KEY_A, 0);
                        polls = 0;
                        phase = 3;
                        break;
                    case 3: {
                        // Wait until the game shows a character's list (or a new one after pressing R).
                        int[] shown = readMenuList();
                        boolean fresh = shown.length > 0 && (tries == 0 ? polls >= 10 || !java.util.Arrays.equals(shown, previous)
                                : !java.util.Arrays.equals(shown, previous));
                        if (!fresh && polls++ < 120) {
                            return 0;
                        }
                        int index = indexOf(shown, ability);
                        int partySize = Math.max(1, latest != null ? latest.party.size() : 1);
                        if (index >= 0 && (matchesMember(shown) || tries >= partySize)) {
                            target = index;
                            listLength = shown.length;
                            castList = shown;
                            presses = 0;
                            polls = 0;
                            phase = 4;
                            // The list shows up a few frames before the menu takes input: let it settle.
                            wait = 8;
                            return 0;
                        }
                        if (shown.length > 0 && tries < partySize * 2) {
                            tries++;
                            previous = shown;
                            polls = 0;
                            press(Emulator.KEY_R, 8);
                        } else {
                            phase = 9; // couldn't find it: back out
                            downs = 4;
                            toast("Couldn't find that Psynergy in the menu");
                            return next();
                        }
                        break;
                    }
                    case 4: {
                        // Move the menu cursor onto the ability, watching where it really is.
                        int cursor = readCursor(listLength);
                        if (cursor < 0) {
                            // The cursor isn't readable while the menu is still opening: wait for it.
                            if (polls++ < 60) {
                                return 0;
                            }
                            // Still can't see it: give the menu time to settle, then count presses.
                            downs = target;
                            wait = 24;
                            phase = 7;
                            return 0;
                        }
                        polls = 0;
                        if (cursor == target) {
                            wait = 2;
                            phase = 8;
                            return 0;
                        }
                        if (++presses > 60) {
                            phase = 9;
                            downs = 4;
                            toast("Couldn't reach that Psynergy in the menu");
                            return next();
                        }
                        lastCursor = cursor;
                        polls = 0;
                        press(cursor < target ? Emulator.KEY_DOWN : Emulator.KEY_UP, 0);
                        phase = 6;
                        break;
                    }
                    case 6: {
                        // Wait for the cursor to move; if the menu ignored the press, press again.
                        int cursor = readCursor(listLength);
                        if (cursor != lastCursor || polls++ >= 30) {
                            phase = 4;
                            return next();
                        }
                        return 0;
                    }
                    case 7:
                        if (downs > 0) {
                            downs--;
                            press(Emulator.KEY_DOWN, 8);
                        } else {
                            phase = 8;
                            return next();
                        }
                        break;
                    case 8:
                        press(Emulator.KEY_A, 0);
                        aPresses++;
                        polls = 0;
                        phase = 10;
                        break;
                    case 10: {
                        // Confirm the menu took the A: the game clears its list when the Psynergy starts
                        // (or when it asks who to heal). If the list is still up, press A again.
                        int[] shown = readMenuList();
                        if (!java.util.Arrays.equals(shown, castList)) {
                            done = true;
                            return 0;
                        }
                        if (polls++ < 12) {
                            return 0;
                        }
                        if (aPresses < 4) {
                            phase = 8;
                            return next();
                        }
                        done = true;
                        return 0;
                    }
                    case 9:
                        if (downs > 0) {
                            downs--;
                            press(Emulator.KEY_B, 15);
                        } else {
                            done = true;
                        }
                        break;
                    default:
                        done = true;
                        break;
                }
                if (hold > 0) {
                    hold--;
                    return holdKeys;
                }
                return 0;
            }

            /**
             * The menu cursor's position in the list, or -1 if it can't be read. The game keeps it in three
             * places while the list is open; trust it only when they agree.
             */
            private int readCursor(int length) {
                Emulator.nativeReadMem(GameState.MENU_CURSOR, cursorBytes, cursorBytes.length);
                int a = cursorBytes[0] & 0xFF;
                int b = cursorBytes[0x28] & 0xFF;
                int c = cursorBytes[0x30] & 0xFF;
                int value = a == b || a == c ? a : (b == c ? b : -1);
                return value >= 0 && value < Math.max(1, length) ? value : -1;
            }

            /** The game's on-screen Psynergy list, as ability IDs (flag bits removed). Empty if not showing. */
            private int[] readMenuList() {
                Emulator.nativeReadMem(GameState.MENU_PSY_LIST, list, list.length);
                int[] out = new int[32];
                int n = 0;
                for (int k = 0; k < 32; k++) {
                    int v = GameState.u16(list, 2 * k) & 0x3FF;
                    if (v == 0) {
                        break;
                    }
                    if (!GameState.FIELD_PSYNERGY.get(v)) {
                        return new int[0]; // not a field Psynergy list (stale or unrelated data)
                    }
                    out[n++] = v;
                }
                return java.util.Arrays.copyOf(out, n);
            }

            private boolean matchesMember(int[] shown) {
                GameState s = latest;
                if (s == null) {
                    return true;
                }
                for (GameState.Fighter f : s.party) {
                    if (f.id == member) {
                        return java.util.Arrays.equals(f.fieldPsynergy, shown);
                    }
                }
                return true;
            }
        }

        private static int indexOf(int[] a, int v) {
            for (int i = 0; i < a.length; i++) {
                if (a[i] == v) {
                    return i;
                }
            }
            return -1;
        }

        /** How many game frames to run for this display refresh. */
        private int framesForRefresh(boolean timedOut, double frameNs) {
            long now = System.nanoTime();
            double p = vsync.periodNs();
            if (!timedOut && Math.abs(p - 1e9 / 60) < 800_000) {
                fpsScale = (1e9 / p) / GBA_FPS;
                clockNext = 0;
                return 1;
            }
            if (!timedOut && Math.abs(p - 1e9 / 120) < 500_000) {
                fpsScale = (1e9 / (2 * p)) / GBA_FPS;
                clockNext = 0;
                return (++halfTick & 1) == 0 ? 1 : 0;
            }
            // Other refresh rates, or no refresh signal: run by the clock at the GBA's own rate.
            fpsScale = 1.0;
            if (clockNext == 0 || now - clockNext > 100_000_000L) {
                clockNext = now;
            }
            int frames = 0;
            while (clockNext <= now && frames < 3) {
                clockNext += (long) frameNs;
                frames++;
            }
            return frames;
        }

        /** Runs one game frame and queues its sound, keeping the sound queue at a steady level. */
        private void stepFrame(boolean withSound) {
            int period = Settings.TURBO_PERIODS[settings.turboIndex];
            boolean turboOn = (frames % period) < period / 2;
            int pad = padKeys | (turboOn ? turboKeys : 0);
            int[] req = castRequest;
            if (req != null && cast == null) {
                cast = new CastTask(req[0], req[1]);
            }
            int castKeys = 0;
            if (cast != null) {
                castKeys = cast.next();
                if (cast.done) {
                    cast = null;
                    castRequest = null;
                }
            }
            int keys;
            if (linkMode) {
                boolean peer = controlPeer;
                Emulator.nativeLinkSetKeys(peer ? pad : 0);
                keys = (peer ? 0 : pad) | macro.next();
            } else {
                keys = pad | macro.next() | castKeys;
            }
            Emulator.nativeRunFrame(keys);
            frames++;
            int n = Emulator.nativeReadAudio(audio);
            if (withSound && track != null && n > 0) {
                int head = track.getPlaybackHeadPosition();
                int queued = written - head;
                if (queued < 0) {
                    queued = 0;
                    written = head;
                }
                if (queued < targetQueue * 4) {
                    int w = track.write(audio, 0, n * 2, AudioTrack.WRITE_NON_BLOCKING);
                    if (w > 0) {
                        written += w / 2;
                    }
                }
                // Slightly more sound per frame when the queue runs low, slightly less when it's high.
                double err = Math.max(-1.0, Math.min(1.0, (targetQueue - queued) / (double) targetQueue));
                double ratio = 1.0 + err * 0.005;
                Emulator.nativeSetRateAdjust(fpsScale / ratio);
            }
        }

        private void publishFrame() {
            Emulator.nativeGetFrame(pixels);
            boolean peer = linkMode && Emulator.nativeGetLinkFrame(peerPixels);
            synchronized (frameLock) {
                System.arraycopy(pixels, 0, sharedPixels, 0, pixels.length);
                frameReady = true;
                if (peer) {
                    System.arraycopy(peerPixels, 0, sharedPeerPixels, 0, peerPixels.length);
                    peerReady = true;
                }
                frameLock.notifyAll();
            }
        }

        private void maybeReadState() {
            if (frames - lastRead < 6) {
                return;
            }
            lastRead = frames;
            raw.read();
            GameState s = GameState.parse(raw, tracker);
            latest = s;
            CompanionView view = companion;
            if (view != null) {
                view.post(() -> view.setState(s));
            }
        }

        private void runCommand(int cmd, int slot) {
            File state = slotFile(slot);
            if (cmd == CMD_SAVE) {
                boolean ok = Emulator.nativeSaveState(state.getAbsolutePath());
                if (ok) {
                    Emulator.nativeGetFrame(pixels);
                    Bitmap thumb = Bitmap.createBitmap(pixels, Emulator.WIDTH, Emulator.HEIGHT, Bitmap.Config.ARGB_8888);
                    try (FileOutputStream out = new FileOutputStream(thumbFile(slot))) {
                        thumb.compress(Bitmap.CompressFormat.PNG, 100, out);
                    } catch (Exception ignored) {
                        // The thumbnail is optional.
                    }
                    runOnUiThread(MainActivity.this::refreshSlots);
                }
                toast(ok ? "Saved to " + slotName(slot) : "Couldn't save");
            } else if (cmd == CMD_IMPORT) {
                if (linkMode) {
                    toast("Finish the Golden Sun 1 transfer first");
                } else {
                    importSave();
                }
            } else if (cmd == CMD_LINK_OPEN) {
                boolean ok = gs1Rom.exists() && gs1Save.exists() && Emulator.nativeLinkOpen(
                        gs1Rom.getAbsolutePath(), gs1Save.getAbsolutePath(), peerFirst);
                boolean wasLinked = linkMode;
                linkMode = ok;
                if (ok && !wasLinked) {
                    runOnUiThread(MainActivity.this::showTransferScreens);
                } else if (!ok) {
                    toast("Couldn't start Golden Sun 1 from that file");
                    if (wasLinked) {
                        runOnUiThread(MainActivity.this::leaveTransferScreens);
                    }
                }
            } else if (cmd == CMD_LINK_CLOSE) {
                Emulator.nativeLinkClose();
                linkMode = false;
                runOnUiThread(MainActivity.this::leaveTransferScreens);
                toast("Golden Sun 1 closed");
            } else if (cmd == CMD_EXPORT) {
                exportTo(pendingExport);
            } else if (cmd == CMD_LOAD) {
                boolean ok = state.exists() && Emulator.nativeLoadState(state.getAbsolutePath());
                tracker.reset();
                lastRead = 0;
                toast(ok ? "Loaded " + slotName(slot) : "Couldn't load " + slotName(slot));
            }
        }

        private void exportTo(Uri uri) {
            if (uri == null) {
                return;
            }
            File tmp = new File(getCacheDir(), "export.srm");
            boolean ok = Emulator.nativeExportSave(tmp.getAbsolutePath());
            if (ok) {
                try (InputStream in = new java.io.FileInputStream(tmp);
                     OutputStream out = getContentResolver().openOutputStream(uri, "w")) {
                    byte[] buf = new byte[1 << 16];
                    int n;
                    while (out != null && (n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                    }
                    ok = out != null;
                } catch (Exception e) {
                    ok = false;
                }
            }
            tmp.delete();
            toast(ok ? "Save exported" : "Couldn't export the save. Save in the game first.");
        }

        /** Swaps in an imported battery save: close the game, replace the save, start again. */
        private void importSave() {
            File staged = new File(getCacheDir(), "import.sav");
            if (!staged.exists()) {
                return;
            }
            Emulator.nativeClose();
            boolean ok = true;
            if (saveFile.exists()) {
                ok = copyFile(saveFile, new File(getFilesDir(), "game.sav.bak"));
            }
            ok = ok && copyFile(staged, saveFile);
            staged.delete();
            if (!Emulator.nativeOpen(romFile.getAbsolutePath(), saveFile.getAbsolutePath())) {
                toast("Couldn't restart the game");
                running = false;
                return;
            }
            Emulator.nativeSetOutputRate(outputRate);
            tracker.reset();
            lastRead = 0;
            toast(ok ? "Save imported. The game has restarted, so pick Continue."
                    : "Couldn't import that save");
        }

        private int deviceSampleRate() {
            try {
                AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
                String r = am.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE);
                if (r != null) {
                    int v = Integer.parseInt(r);
                    if (v >= 8000 && v <= 192000) {
                        return v;
                    }
                }
            } catch (RuntimeException ignored) {
                // Fall through to the common default.
            }
            return 48000;
        }

        private AudioTrack createTrack(int rate) {
            try {
                int min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
                targetQueue = Math.max(min / 4, rate / 20); // ~50 ms of sound
                return new AudioTrack.Builder()
                        .setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_GAME)
                                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                                .build())
                        .setAudioFormat(new AudioFormat.Builder()
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setSampleRate(rate)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                                .build())
                        .setBufferSizeInBytes(Math.max(min * 4, rate / 4 * 4))
                        .setTransferMode(AudioTrack.MODE_STREAM)
                        .build();
            } catch (RuntimeException e) {
                return null;
            }
        }
    }

    private static boolean copyFile(File from, File to) {
        try (InputStream in = new java.io.FileInputStream(from);
             OutputStream out = new FileOutputStream(to)) {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static void sleepUntil(long deadlineNs) {
        long wait = deadlineNs - System.nanoTime();
        if (wait <= 0) {
            return;
        }
        try {
            Thread.sleep(wait / 1_000_000L, (int) (wait % 1_000_000L));
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }
}
