package com.fmelki.duoscreen;

import java.util.Arrays;

/**
 * The pictures of the enemies in a battle, unpacked from where the game put them for itself: each fighter on the
 * battlefield leads to its sprite, and that to a list of poses. Used on the emulation thread.
 */
final class EnemyArt {
    static final class Picture {
        final int width;
        final int height;
        final int[] pixels; // ARGB

        Picture(int width, int height, int[] pixels) {
            this.width = width;
            this.height = height;
            this.pixels = pixels;
        }
    }

    interface Memory {
        void read(int address, byte[] out, int length);
    }

    private final Memory memory;
    private final Picture[] pictures = new Picture[GameState.ENEMIES];
    private final Picture[] before = new Picture[GameState.ENEMIES];
    private final int[] keys = new int[GameState.ENEMIES];
    private final byte[] buffer = new byte[64 * 64 + 64];

    EnemyArt(Memory memory) {
        this.memory = memory;
    }

    /** Gives the enemies their pictures, as far as they can be had by now. colors = those shared by all sprites. */
    void update(GameState s, int[] colors) {
        if (!s.inBattle) {
            Arrays.fill(pictures, null);
            Arrays.fill(before, null);
            return;
        }
        for (GameState.Fighter f : s.enemies) {
            int i = f.id - 0x80;
            int key = f.sprite ^ f.number << 16;
            if (key != keys[i]) {
                keys[i] = key;
                pictures[i] = null;
                before[i] = null;
            }
            if (pictures[i] == null && colors != null && f.object != 0) {
                // It may still be loading, so it only counts once it looks the same twice.
                Picture now = read(f.object, colors);
                if (now != null && before[i] != null && Arrays.equals(now.pixels, before[i].pixels)) {
                    pictures[i] = now;
                }
                before[i] = now;
            }
            f.picture = pictures[i];
        }
        for (GameState.Fighter f : s.enemies) {
            for (int i = 0; i < pictures.length && f.picture == null; i++) {
                f.picture = pictures[i] != null && keys[i] >>> 16 == f.number ? pictures[i] : null; // its twin's
            }
        }
    }

    private int word(int address) {
        memory.read(address, buffer, 4);
        return GameState.u32(buffer, 0);
    }

    private static boolean pointer(int p) {
        int area = p >>> 24;
        return area == 2 && (p & 0xFFFFFF) < 0x40000 || area == 3 && (p & 0xFFFFFF) < 0x8000 || area == 8 || area == 9;
    }

    private Picture read(int object, int[] colors) {
        int sprite = word(object + 0x50);
        int halves = word(object + 0x54) & 0xFF; // the biggest enemies are two sprites, side by side
        if (!pointer(sprite) || halves < 1 || halves > 2) {
            return null;
        }
        int[] parts = {sprite, 0};
        if (halves == 2) {
            parts[0] = word(sprite);
            parts[1] = word(sprite + 4);
        }
        int size = 64 * halves;
        int[] all = new int[size * 64];
        for (int i = 0; i < halves; i++) {
            if (!pointer(parts[i]) || !draw(parts[i], colors, all, size)) {
                return null;
            }
        }
        // Without the empty space around it
        int left = size;
        int right = -1;
        int top = 64;
        int bottom = -1;
        for (int y = 0; y < 64; y++) {
            for (int x = 0; x < size; x++) {
                if (all[y * size + x] != 0) {
                    left = Math.min(left, x);
                    right = Math.max(right, x);
                    top = Math.min(top, y);
                    bottom = Math.max(bottom, y);
                }
            }
        }
        if (right < 0) {
            return null;
        }
        int w = right - left + 1;
        int h = bottom - top + 1;
        int[] out = new int[w * h];
        for (int y = 0; y < h; y++) {
            System.arraycopy(all, (top + y) * size + left, out, y * w, w);
        }
        return new Picture(w, h, out);
    }

    private boolean draw(int sprite, int[] colors, int[] all, int size) {
        memory.read(sprite + 0x14, buffer, 4);
        int w = buffer[0] & 0xFF;
        int h = buffer[1] & 0xFF;
        int x0 = size / 2 + (size > 64 ? buffer[2] : 0) - w / 2; // buffer[2]: how far its middle is off
        if (w < 8 || w > 64 || h < 8 || h > 64 || x0 < 0 || x0 + w > size) {
            return false;
        }
        int layer = word(sprite + 0x28);
        if (!pointer(layer)) {
            return false;
        }
        int packing = word(layer + 4) >>> 24;
        int poses = word(layer + 8);
        if (packing == 3 || !pointer(poses)) {
            return false; // 3 = the heroes' way of packing, see HeroArt
        }
        int first = word(poses); // facing the party
        if (!pointer(first)) {
            return false;
        }
        memory.read(first, buffer, buffer.length);
        int n = 0;
        for (int at = 0; n < w * h; at++) {
            int v = at < buffer.length ? buffer[at] & 0xFF : 0;
            if (v == 0) {
                return false;
            }
            if (v > 0xDF) {
                n += v - 0xDF; // that many empty ones
            } else {
                all[(n / w + (64 - h)) * size + x0 + n % w] = colors[v];
                n++;
            }
        }
        return n == w * h;
    }
}
