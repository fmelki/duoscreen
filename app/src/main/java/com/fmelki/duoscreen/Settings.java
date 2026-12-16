package com.fmelki.duoscreen;

import android.content.SharedPreferences;
import android.view.KeyEvent;

/** Saved user settings: controller mapping, fast-forward speed and display options. */
final class Settings {
    // Actions a controller button can be mapped to
    static final int ACT_A = 0;
    static final int ACT_B = 1;
    static final int ACT_L = 2;
    static final int ACT_R = 3;
    static final int ACT_START = 4;
    static final int ACT_SELECT = 5;
    static final int ACT_UP = 6;
    static final int ACT_DOWN = 7;
    static final int ACT_LEFT = 8;
    static final int ACT_RIGHT = 9;
    static final int ACT_FAST_HOLD = 10;
    static final int ACT_FAST_TOGGLE = 11;
    static final int ACT_QUICK_SAVE = 12;
    static final int ACT_QUICK_LOAD = 13;
    static final int ACTION_COUNT = 14;

    static final String[] ACTION_NAMES = {
        "A", "B", "L", "R", "Start", "Select", "Up", "Down", "Left", "Right",
        "Fast forward (hold)", "Fast forward (toggle)", "Quick save", "Quick load",
    };

    static final int[] GBA_BITS = {
        Emulator.KEY_A, Emulator.KEY_B, Emulator.KEY_L, Emulator.KEY_R, Emulator.KEY_START,
        Emulator.KEY_SELECT, Emulator.KEY_UP, Emulator.KEY_DOWN, Emulator.KEY_LEFT, Emulator.KEY_RIGHT,
        0, 0, 0, 0,
    };

    private static final int NONE = KeyEvent.KEYCODE_UNKNOWN;

    static final int[] DEFAULT_KEYS = {
        KeyEvent.KEYCODE_BUTTON_B,      // right face button -> A
        KeyEvent.KEYCODE_BUTTON_A,      // bottom face button -> B
        KeyEvent.KEYCODE_BUTTON_L1,
        KeyEvent.KEYCODE_BUTTON_R1,
        KeyEvent.KEYCODE_BUTTON_START,
        KeyEvent.KEYCODE_BUTTON_SELECT,
        KeyEvent.KEYCODE_DPAD_UP,
        KeyEvent.KEYCODE_DPAD_DOWN,
        KeyEvent.KEYCODE_DPAD_LEFT,
        KeyEvent.KEYCODE_DPAD_RIGHT,
        KeyEvent.KEYCODE_BUTTON_R2,     // fast forward while held
        NONE,
        NONE,
        NONE,
    };

    /** Fast-forward speeds; 0 means as fast as the device can go. */
    static final float[] SPEEDS = {1.5f, 2f, 3f, 4f, 6f, 8f, 0f};
    static final String[] SPEED_LABELS = {"1.5×", "2×", "3×", "4×", "6×", "8×", "Max"};
    static final int DEFAULT_SPEED = 3;

    private final SharedPreferences prefs;
    final int[] keys = new int[ACTION_COUNT];
    volatile int speedIndex = DEFAULT_SPEED;
    volatile boolean enemyInfo = true;

    Settings(SharedPreferences prefs) {
        this.prefs = prefs;
        for (int a = 0; a < ACTION_COUNT; a++) {
            keys[a] = prefs.getInt("key_" + a, DEFAULT_KEYS[a]);
        }
        speedIndex = Math.max(0, Math.min(SPEEDS.length - 1, prefs.getInt("speed", DEFAULT_SPEED)));
        enemyInfo = prefs.getBoolean("enemyInfo", true);
    }

    /** Returns the action mapped to a key code, or -1. */
    int actionFor(int keyCode) {
        if (keyCode == NONE) {
            return -1;
        }
        for (int a = 0; a < ACTION_COUNT; a++) {
            if (keys[a] == keyCode) {
                return a;
            }
        }
        return -1;
    }

    /** Maps a button to an action. A button can only do one thing, so it's removed from any other action. */
    void bind(int action, int keyCode) {
        SharedPreferences.Editor ed = prefs.edit();
        for (int a = 0; a < ACTION_COUNT; a++) {
            if (a != action && keys[a] == keyCode) {
                keys[a] = NONE;
                ed.putInt("key_" + a, NONE);
            }
        }
        keys[action] = keyCode;
        ed.putInt("key_" + action, keyCode).apply();
    }

    void resetControls() {
        SharedPreferences.Editor ed = prefs.edit();
        for (int a = 0; a < ACTION_COUNT; a++) {
            keys[a] = DEFAULT_KEYS[a];
            ed.remove("key_" + a);
        }
        ed.apply();
    }

    void setSpeed(int index) {
        speedIndex = Math.max(0, Math.min(SPEEDS.length - 1, index));
        prefs.edit().putInt("speed", speedIndex).apply();
    }

    void setEnemyInfo(boolean on) {
        enemyInfo = on;
        prefs.edit().putBoolean("enemyInfo", on).apply();
    }

    String[] keyLabels() {
        String[] out = new String[ACTION_COUNT];
        for (int a = 0; a < ACTION_COUNT; a++) {
            out[a] = keyName(keys[a]);
        }
        return out;
    }

    static String keyName(int keyCode) {
        if (keyCode == NONE) {
            return "Not set";
        }
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP: return "D-pad up";
            case KeyEvent.KEYCODE_DPAD_DOWN: return "D-pad down";
            case KeyEvent.KEYCODE_DPAD_LEFT: return "D-pad left";
            case KeyEvent.KEYCODE_DPAD_RIGHT: return "D-pad right";
            case KeyEvent.KEYCODE_BUTTON_START: return "Start";
            case KeyEvent.KEYCODE_BUTTON_SELECT: return "Select";
            case KeyEvent.KEYCODE_BUTTON_THUMBL: return "Left stick click";
            case KeyEvent.KEYCODE_BUTTON_THUMBR: return "Right stick click";
            case KeyEvent.KEYCODE_BUTTON_MODE: return "Home";
            default:
                break;
        }
        String s = KeyEvent.keyCodeToString(keyCode);
        if (s.startsWith("KEYCODE_")) {
            s = s.substring(8);
        }
        if (s.startsWith("BUTTON_")) {
            s = s.substring(7);
        }
        return s.replace('_', ' ');
    }
}
