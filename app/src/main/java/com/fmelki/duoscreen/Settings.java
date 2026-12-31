package com.fmelki.duoscreen;

import android.content.SharedPreferences;
import android.view.KeyEvent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Saved user settings. Controls are stored per physical button: every button on the
 * controller has exactly one function, and several buttons may share a function.
 */
final class Settings {
    // ---------------------------------------------------------------- functions

    static final int F_NONE = 0;
    static final int F_A = 1;
    static final int F_B = 2;
    static final int F_L = 3;
    static final int F_R = 4;
    static final int F_START = 5;
    static final int F_SELECT = 6;
    static final int F_UP = 7;
    static final int F_DOWN = 8;
    static final int F_LEFT = 9;
    static final int F_RIGHT = 10;
    static final int F_TURBO_A = 11;
    static final int F_TURBO_B = 12;
    static final int F_TURBO_L = 13;
    static final int F_TURBO_R = 14;
    static final int F_TURBO_START = 15;
    static final int F_TURBO_SELECT = 16;
    static final int F_FAST_HOLD = 17;
    static final int F_FAST_TOGGLE = 18;
    static final int F_QUICK_SAVE = 19;
    static final int F_QUICK_LOAD = 20;
    static final int F_MENU_PSYNERGY = 21;
    static final int F_MENU_DJINN = 22;
    static final int F_MENU_ITEMS = 23;
    static final int F_MENU_STATUS = 24;
    static final int F_PANEL_TOGGLE = 25;
    static final int F_SWAP_SCREENS = 26;
    static final int FUNCTION_COUNT = 27;

    static final String[] FUNCTION_NAMES = {
        "Nothing", "A", "B", "L", "R", "Start", "Select", "Up", "Down", "Left", "Right",
        "Turbo A", "Turbo B", "Turbo L", "Turbo R", "Turbo Start", "Turbo Select",
        "Fast (hold)", "Fast on/off", "Quick save", "Quick load",
        "Psynergy menu", "Djinn menu", "Items menu", "Status menu",
        "Panel on/off", "Swap screens",
    };

    private static final int[] BITS = {
        0, Emulator.KEY_A, Emulator.KEY_B, Emulator.KEY_L, Emulator.KEY_R, Emulator.KEY_START,
        Emulator.KEY_SELECT, Emulator.KEY_UP, Emulator.KEY_DOWN, Emulator.KEY_LEFT, Emulator.KEY_RIGHT,
        Emulator.KEY_A, Emulator.KEY_B, Emulator.KEY_L, Emulator.KEY_R, Emulator.KEY_START, Emulator.KEY_SELECT,
    };

    /** GBA key held while the button is held, or 0. */
    static int heldBit(int f) {
        return f >= F_A && f <= F_RIGHT ? BITS[f] : 0;
    }

    /** GBA key pressed repeatedly while the button is held, or 0. */
    static int turboBit(int f) {
        return f >= F_TURBO_A && f <= F_TURBO_SELECT ? BITS[f] : 0;
    }

    // ---------------------------------------------------------------- physical buttons

    // Stick directions aren't Android key codes, so they get codes of their own.
    static final int VK_LS_UP = 10001;
    static final int VK_LS_DOWN = 10002;
    static final int VK_LS_LEFT = 10003;
    static final int VK_LS_RIGHT = 10004;
    static final int VK_RS_UP = 10005;
    static final int VK_RS_DOWN = 10006;
    static final int VK_RS_LEFT = 10007;
    static final int VK_RS_RIGHT = 10008;

    /** Buttons listed on the Controls page, in display order. */
    static final int[] STANDARD_BUTTONS = {
        KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B,
        KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y,
        KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1,
        KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R2,
        KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_BUTTON_SELECT,
        KeyEvent.KEYCODE_BUTTON_THUMBL, KeyEvent.KEYCODE_BUTTON_THUMBR,
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
        VK_LS_UP, VK_LS_DOWN, VK_LS_LEFT, VK_LS_RIGHT,
        VK_RS_UP, VK_RS_DOWN, VK_RS_LEFT, VK_RS_RIGHT,
    };

    private static final int[][] DEFAULT_MAP = {
        {KeyEvent.KEYCODE_BUTTON_B, F_A},       // right face button
        {KeyEvent.KEYCODE_BUTTON_A, F_B},       // bottom face button
        {KeyEvent.KEYCODE_BUTTON_L1, F_L},
        {KeyEvent.KEYCODE_BUTTON_R1, F_R},
        {KeyEvent.KEYCODE_BUTTON_R2, F_FAST_HOLD},
        {KeyEvent.KEYCODE_BUTTON_START, F_START},
        {KeyEvent.KEYCODE_BUTTON_SELECT, F_SELECT},
        {KeyEvent.KEYCODE_BUTTON_THUMBL, F_PANEL_TOGGLE},
        {KeyEvent.KEYCODE_BUTTON_THUMBR, F_SWAP_SCREENS},
        {KeyEvent.KEYCODE_DPAD_UP, F_UP},
        {KeyEvent.KEYCODE_DPAD_DOWN, F_DOWN},
        {KeyEvent.KEYCODE_DPAD_LEFT, F_LEFT},
        {KeyEvent.KEYCODE_DPAD_RIGHT, F_RIGHT},
        {VK_LS_UP, F_UP},
        {VK_LS_DOWN, F_DOWN},
        {VK_LS_LEFT, F_LEFT},
        {VK_LS_RIGHT, F_RIGHT},
    };

    // ---------------------------------------------------------------- speeds

    /** Fast-forward speeds; 0 means as fast as the device can go. */
    static final float[] SPEEDS = {1.5f, 2f, 3f, 4f, 6f, 8f, 0f};
    static final String[] SPEED_LABELS = {"1.5×", "2×", "3×", "4×", "6×", "8×", "Max"};
    static final int DEFAULT_SPEED = 3;

    /** Turbo: frames per on/off cycle, and the matching presses per second. */
    static final int[] TURBO_PERIODS = {8, 6, 4, 2};
    static final String[] TURBO_LABELS = {"7.5/s", "10/s", "15/s", "30/s"};
    static final int DEFAULT_TURBO = 1;

    // ---------------------------------------------------------------- screens

    static final int SCREENS_NORMAL = 0;    // game on top, panel on the bottom
    static final int SCREENS_SWAPPED = 1;   // game on the bottom, panel on top
    static final int SCREENS_PANEL_OFF = 2; // game on top, bottom screen free for other apps

    // ---------------------------------------------------------------- game size

    /**
     * Extra columns at each side and rows above and below, for a 16:9 screen. The smaller the game, the more
     * room there is around it. On the Thor's 1080-line top screen these draw each game pixel 6.75, 6, 5 and
     * 4.5 screen pixels wide; 4.5 there is as big as the game looks on the bottom screen.
     */
    static final int[][] VIEWS = {{22, 0}, {40, 10}, {72, 28}, {93, 40}};
    static final String[] SIZE_LABELS = {"Full", "Large", "Medium", "Small"};

    // ---------------------------------------------------------------- state

    private final SharedPreferences prefs;
    private final Map<Integer, Integer> map = new LinkedHashMap<>();
    private final List<Integer> extraButtons = new ArrayList<>();
    volatile int speedIndex;
    volatile int turboIndex;
    volatile boolean enemyInfo;
    volatile int screens;
    volatile boolean wide;       // fill the space around the game's own picture
    volatile int size;           // game size on the top screen, an index into VIEWS
    volatile boolean allNames;   // map: every place name, or only visited places
    volatile boolean noSlowdown; // faster game processor
    final CastLook castLook;     // the touch Psynergy page
    volatile int vibration;      // of the panel's buttons, see Buzzer.LABELS

    Settings(SharedPreferences prefs) {
        this.prefs = prefs;
        castLook = CastLook.load(prefs.getString("castLook", null));
        speedIndex = clamp(prefs.getInt("speed", DEFAULT_SPEED), SPEEDS.length);
        turboIndex = clamp(prefs.getInt("turbo", DEFAULT_TURBO), TURBO_PERIODS.length);
        enemyInfo = prefs.getBoolean("enemyInfo", true);
        wide = prefs.getBoolean("wide", true);
        size = clamp(prefs.getInt("size", 0), VIEWS.length);
        allNames = prefs.getBoolean("allNames", true);
        vibration = clamp(prefs.getInt("vibration", Buzzer.DEFAULT), Buzzer.LABELS.length);
        noSlowdown = prefs.getBoolean("noSlowdown", true);
        screens = clamp(prefs.getInt("screens", SCREENS_NORMAL), 3);
        String saved = prefs.getString("buttonMap", null);
        if (saved == null) {
            loadDefaults();
        } else {
            for (String pair : saved.split(",")) {
                String[] kv = pair.split(":");
                if (kv.length == 2) {
                    try {
                        int code = Integer.parseInt(kv[0]);
                        int f = Integer.parseInt(kv[1]);
                        if (f > F_NONE && f < FUNCTION_COUNT) {
                            map.put(code, f);
                        }
                    } catch (NumberFormatException ignored) {
                        // Skip a damaged entry.
                    }
                }
            }
        }
        String extras = prefs.getString("extraButtons", "");
        for (String s : extras.split(",")) {
            try {
                if (!s.isEmpty()) {
                    extraButtons.add(Integer.parseInt(s));
                }
            } catch (NumberFormatException ignored) {
                // Skip a damaged entry.
            }
        }
    }

    private static int clamp(int v, int n) {
        return Math.max(0, Math.min(n - 1, v));
    }

    private void loadDefaults() {
        map.clear();
        for (int[] kv : DEFAULT_MAP) {
            map.put(kv[0], kv[1]);
        }
    }

    synchronized int functionFor(int code) {
        Integer f = map.get(code);
        return f == null ? F_NONE : f;
    }

    synchronized void assign(int code, int function) {
        if (function == F_NONE) {
            map.remove(code);
        } else {
            map.put(code, function);
        }
        save();
    }

    synchronized void resetControls() {
        loadDefaults();
        extraButtons.clear();
        prefs.edit().remove("extraButtons").apply();
        save();
    }

    /** Adds a button that isn't in the standard list (a back paddle, for example). */
    synchronized boolean addButtonIfNew(int code) {
        for (int b : STANDARD_BUTTONS) {
            if (b == code) {
                return false;
            }
        }
        if (extraButtons.contains(code)) {
            return false;
        }
        extraButtons.add(code);
        StringBuilder sb = new StringBuilder();
        for (int b : extraButtons) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(b);
        }
        prefs.edit().putString("extraButtons", sb.toString()).apply();
        return true;
    }

    synchronized int[] buttons() {
        int[] out = new int[STANDARD_BUTTONS.length + extraButtons.size()];
        System.arraycopy(STANDARD_BUTTONS, 0, out, 0, STANDARD_BUTTONS.length);
        for (int i = 0; i < extraButtons.size(); i++) {
            out[STANDARD_BUTTONS.length + i] = extraButtons.get(i);
        }
        return out;
    }

    /** Names of the buttons set to a function, e.g. "R2" or "R2 and Y". Empty if none. */
    synchronized String buttonsFor(int function) {
        List<String> names = new ArrayList<>();
        for (int b : buttons()) {
            if (functionFor(b) == function) {
                names.add(buttonName(b));
            }
        }
        if (names.isEmpty()) {
            return "";
        }
        if (names.size() == 1) {
            return names.get(0);
        }
        return String.join(", ", names.subList(0, names.size() - 1)) + " and " + names.get(names.size() - 1);
    }

    private void save() {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<Integer, Integer> e : map.entrySet()) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(e.getKey()).append(':').append(e.getValue());
        }
        prefs.edit().putString("buttonMap", sb.toString()).apply();
    }

    void setSpeed(int index) {
        speedIndex = clamp(index, SPEEDS.length);
        prefs.edit().putInt("speed", speedIndex).apply();
    }

    void cycleTurbo() {
        turboIndex = (turboIndex + 1) % TURBO_PERIODS.length;
        prefs.edit().putInt("turbo", turboIndex).apply();
    }

    void setScreens(int mode) {
        screens = clamp(mode, 3);
        prefs.edit().putInt("screens", screens).apply();
    }

    void setEnemyInfo(boolean on) {
        enemyInfo = on;
        prefs.edit().putBoolean("enemyInfo", on).apply();
    }

    void setSize(int index) {
        size = clamp(index, VIEWS.length);
        prefs.edit().putInt("size", size).apply();
    }

    void setAllNames(boolean on) {
        allNames = on;
        prefs.edit().putBoolean("allNames", on).apply();
    }

    void nextVibration() {
        vibration = (vibration + 1) % Buzzer.LABELS.length;
        prefs.edit().putInt("vibration", vibration).apply();
    }

    void saveCastLook() {
        prefs.edit().putString("castLook", castLook.save()).apply();
    }

    void setWide(boolean on) {
        wide = on;
        prefs.edit().putBoolean("wide", on).apply();
    }

    void setNoSlowdown(boolean on) {
        noSlowdown = on;
        prefs.edit().putBoolean("noSlowdown", on).apply();
    }

    static String buttonName(int code) {
        switch (code) {
            case VK_LS_UP: return "Left stick up";
            case VK_LS_DOWN: return "Left stick down";
            case VK_LS_LEFT: return "Left stick left";
            case VK_LS_RIGHT: return "Left stick right";
            case VK_RS_UP: return "Right stick up";
            case VK_RS_DOWN: return "Right stick down";
            case VK_RS_LEFT: return "Right stick left";
            case VK_RS_RIGHT: return "Right stick right";
            case KeyEvent.KEYCODE_DPAD_UP: return "D-pad up";
            case KeyEvent.KEYCODE_DPAD_DOWN: return "D-pad down";
            case KeyEvent.KEYCODE_DPAD_LEFT: return "D-pad left";
            case KeyEvent.KEYCODE_DPAD_RIGHT: return "D-pad right";
            case KeyEvent.KEYCODE_BUTTON_START: return "Start";
            case KeyEvent.KEYCODE_BUTTON_SELECT: return "Select";
            case KeyEvent.KEYCODE_BUTTON_THUMBL: return "L3 (stick click)";
            case KeyEvent.KEYCODE_BUTTON_THUMBR: return "R3 (stick click)";
            case KeyEvent.KEYCODE_BUTTON_MODE: return "Home";
            default:
                break;
        }
        String s = KeyEvent.keyCodeToString(code);
        if (s.startsWith("KEYCODE_")) {
            s = s.substring(8);
        }
        if (s.startsWith("BUTTON_")) {
            s = s.substring(7);
        }
        return s.replace('_', ' ');
    }
}
