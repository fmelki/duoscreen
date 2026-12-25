package com.fmelki.duoscreen;

/** Native bridge to the mGBA-based core. Call only from the emulation thread. */
final class Emulator {
    static {
        System.loadLibrary("duoscreen");
    }

    static final int WIDTH = 240;
    static final int HEIGHT = 160;
    /** The biggest picture nativeSetView can make. */
    static final int MAX_WIDTH = 432;
    static final int MAX_HEIGHT = 240;

    // GBA key bits
    static final int KEY_A = 1;
    static final int KEY_B = 1 << 1;
    static final int KEY_SELECT = 1 << 2;
    static final int KEY_START = 1 << 3;
    static final int KEY_RIGHT = 1 << 4;
    static final int KEY_LEFT = 1 << 5;
    static final int KEY_UP = 1 << 6;
    static final int KEY_DOWN = 1 << 7;
    static final int KEY_R = 1 << 8;
    static final int KEY_L = 1 << 9;

    private Emulator() {}

    static native boolean nativeOpen(String romPath, String savePath);
    static native void nativeClose();
    static native void nativeRunFrame(int keys);
    static native void nativeGetFrame(int[] argb);
    /** Adds columns at each side and rows above and below the picture. 0, 0 = just the original. */
    static native void nativeSetView(int side, int tall);
    /** Skips drawing those extras for frames that won't be shown. */
    static native void nativeSkipView(boolean skip);
    /** Fills in the bigger picture, (240 + 2 side) x (160 + 2 tall); false while it's off. */
    static native boolean nativeGetViewFrame(int[] argb);
    /** True on screens with no scenery to extend, like the intro: the game itself can be shown bigger. */
    static native boolean nativeViewPlain();
    /** Runs the game's processor this many times faster (1 = the real console), which removes slowdown. */
    static native void nativeSetCpuBoost(int times);
    /** While the world map is on screen: x, y (in map pixels, 0-8191) and a number that changes with the map. */
    static native boolean nativeWorldState(int[] out);
    /** Draws row 0-31 of the whole world into a 1024x1024 picture. */
    static native boolean nativeWorldRow(int row, int[] argb);
    /** Draws part of the world in detail, taking every step-th pixel. At most 512x512. */
    static native boolean nativeWorldView(int x, int y, int step, int width, int height, int[] argb);
    static native int nativeAudioRate();
    /** Resamples game audio to the device's own output rate. */
    static native void nativeSetOutputRate(int rate);
    /** Nudges the sound so it stays in step with display-paced frames (1.0 = exact). */
    static native void nativeSetRateAdjust(double factor);
    static native int nativeReadAudio(short[] interleavedStereo);
    static native void nativeReadMem(int address, byte[] out, int length);
    /** Writes the current battery save (raw, same format as RetroArch's .srm). */
    static native boolean nativeExportSave(String path);

    // Link cable to a second game (Golden Sun 1 for the clear-data transfer)
    static native boolean nativeLinkOpen(String romPath, String savePath, boolean peerFirst);
    static native void nativeLinkClose();
    static native void nativeLinkSetKeys(int keys);
    static native boolean nativeGetLinkFrame(int[] argb);

    /** Opens the text decoder over the ROM file, for reading names such as Psynergy. */
    static native boolean nativeTextOpen(String romPath);
    /** Decodes one string from the ROM, or null. */
    static native String nativeTextGet(int index);
    /** The game's own lettering, read from the open ROM (see gs_text.h), or null. */
    static native byte[] nativeTextFont();

    static native boolean nativeSaveState(String path);
    static native boolean nativeLoadState(String path);
}
