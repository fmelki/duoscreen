package com.fmelki.duoscreen;

/** Native bridge to the mGBA-based core. Call only from the emulation thread. */
final class Emulator {
    static {
        System.loadLibrary("duoscreen");
    }

    static final int WIDTH = 240;
    static final int HEIGHT = 160;
    /** The wide view: the same picture with 22 more columns on each side. */
    static final int WIDE_WIDTH = 284;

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
    /** Fills in the wide picture; false while the wide view is off. */
    static native boolean nativeGetWideFrame(int[] argb);
    static native void nativeSetWide(boolean on);
    /** Runs the game's processor this many times faster (1 = the real console), which removes slowdown. */
    static native void nativeSetCpuBoost(int times);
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

    static native boolean nativeSaveState(String path);
    static native boolean nativeLoadState(String path);
}
