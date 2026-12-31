package com.fmelki.duoscreen;

import java.nio.ByteBuffer;

/** Unpacks the heroes' walking pictures and portraits from the player's own ROM, for the touch Psynergy page. */
final class HeroArt {
    static final int HEROES = 8;
    static final int SIZE = 32;

    /** 32x32 ARGB pixels for each hero, null where there's none. */
    final int[][] sprites = new int[HEROES][];
    final int[][] portraits = new int[HEROES][];

    /** The colours all sprites share, by number; null if not found. */
    int[] spriteColors;

    private static final int ANY = -1;
    // "Where is picture number r0?": 20 bytes for each, in the list that the ldr in it (13th) refers to
    private static final int[] FIND_SPRITE = {0xB500, 0x23F0, 0x011B, 0x33FF, 0x1C02, 0x401A, ANY, 0x009B, 0x429A,
            0xD300, 0x2200, 0x0090, ANY, 0x1880, 0x0080, 0x18C0, 0xBD00};
    // "Show the portrait of r5": all are in one file, whose number the ldr in front gets
    private static final int[] FIND_PORTRAIT = {ANY, ANY, ANY, 0x1C2B, 0x2D7F, 0xD900, 0x3B70, 0x005B, 0x5A1B};
    // "Which portrait does r0 have?": looked up in a list of pairs ending with -1, as they aren't in the heroes' order
    private static final int[] FIND_FACE = {0x280F, ANY, ANY, 0x2500, 0x5F53, 0x2501, 0x426D, 0x42AB};
    private static final int SPRITE_BYTES = 20;
    private static final int FACING = 3; // of the five directions in a row, the one towards the player
    private static final int COLORS = 224;

    private final ByteBuffer rom; // little endian

    private HeroArt(ByteBuffer rom) {
        this.rom = rom;
    }

    /** Never null; games that keep these elsewhere just come without. */
    static HeroArt read(ByteBuffer rom) {
        HeroArt art = new HeroArt(rom);
        try {
            art.readSprites();
        } catch (IndexOutOfBoundsException e) {
            // Not laid out as expected.
        }
        try {
            art.readPortraits();
        } catch (IndexOutOfBoundsException e) {
            // Not laid out as expected.
        }
        return art;
    }

    private int half(int at) {
        return rom.getShort(at) & 0xFFFF;
    }

    /** The place in the ROM that a pointer leads to, or -1. */
    private int address(int at) {
        int p = rom.getInt(at);
        int to = p & 0x1FFFFFF;
        return p >>> 25 == 4 && to < rom.limit() ? to : -1;
    }

    /** The place of the number that an "ldr rX, [pc, #n]" gets. */
    private int loadedFrom(int at) {
        return ((at + 4) & ~3) + (half(at) & 0xFF) * 4;
    }

    private int search(int[] code) {
        int end = Math.min(rom.limit(), 0x200000) - code.length * 2;
        for (int at = 0; at < end; at += 2) {
            int i = 0;
            while (i < code.length && (code[i] == ANY || half(at + i * 2) == code[i])) {
                i++;
            }
            if (i == code.length) {
                return at;
            }
        }
        return -1;
    }

    /** The colours all sprites share: behind a routine that only says where they are. */
    private int[] findSpriteColors() {
        int end = Math.min(rom.limit(), 0x200000) - 8;
        for (int at = 0; at < end; at += 4) {
            if (half(at) != 0x4800 || half(at + 2) != 0x4770) {
                continue;
            }
            int from = address(at + 4);
            // It begins with the plain ones: red, yellow, green, cyan...
            if (from >= 0 && from + COLORS * 2 < rom.limit() && half(from + 4) == 0x001F && half(from + 8) == 0x03FF
                    && half(from + 10) == 0x03E0 && half(from + 14) == 0x7FE0) {
                return colors(from, COLORS);
            }
        }
        return null;
    }

    private int[] colors(int from, int count) {
        int[] out = new int[count];
        for (int i = 0; i < count; i++) {
            int c = half(from + i * 2);
            out[i] = 0xFF000000 | (c & 31) * 255 / 31 << 16 | (c >> 5 & 31) * 255 / 31 << 8 | (c >> 10 & 31) * 255 / 31;
        }
        return out;
    }

    private void readSprites() {
        int[] colors = findSpriteColors();
        spriteColors = colors;
        int code = search(FIND_SPRITE);
        if (code < 0 || colors == null || half(code + 24) >> 8 != 0x4B) {
            return;
        }
        int list = address(loadedFrom(code + 24));
        for (int i = 0; i < HEROES && list >= 0; i++) {
            int entry = list + i * SPRITE_BYTES;
            if (rom.get(entry) != SIZE || rom.get(entry + 1) != SIZE) {
                return;
            }
            int poses = address(entry + 12);
            // The first movement is standing still, and begins with the number of its first pose.
            int moves = address(entry + 16);
            int still = moves < 0 ? -1 : address(moves);
            int from = poses < 0 || still < 0 ? -1 : address(poses + ((rom.get(still) & 0xFF) + FACING) * 4);
            byte[] dots = from < 0 ? null : unpackSprite(from, rom.get(entry + 10) != 0);
            if (dots != null) {
                int[] pixels = new int[SIZE * SIZE];
                for (int k = 0; k < pixels.length; k++) {
                    int c = dots[k] & 0xFF;
                    pixels[k] = c == 0 || c >= COLORS ? 0 : colors[c];
                }
                sprites[i] = pixels;
            }
        }
    }

    /** Numbers above 0xDF skip that many dots less 0xDF. Packed ones can also repeat what was said before. */
    private byte[] unpackSprite(int from, boolean mayBePacked) {
        byte[] out = new byte[SIZE * SIZE];
        int n = 0;
        int length = mayBePacked ? half(from) : 0;
        int start = mayBePacked ? from + 2 : from;
        if (length == 0) {
            for (int at = start; n < out.length; at++) {
                int v = rom.get(at) & 0xFF;
                if (v == 0) {
                    break;
                }
                n = put(out, n, v);
            }
            return n >= out.length ? out : null;
        }
        int at = start;
        int more = start + length - 2;
        while (true) {
            int flags = rom.get(more++) & 0xFF | 0x100;
            for (; flags > 1; flags >>= 1) {
                if ((flags & 1) != 0) {
                    n = put(out, n, rom.get(at++) & 0xFF);
                    continue;
                }
                int v = (rom.get(more) & 0xFF) << 8 | rom.get(more + 1) & 0xFF;
                more += 2;
                if (v == 0) {
                    return n >= out.length ? out : null;
                }
                int again = v >> 12 != 0 ? v >> 12 : (rom.get(more++) & 0xFF) + 16;
                int copy = start - (v & 0xFFF);
                for (int i = 0; i < again + 2; i++) {
                    n = put(out, n, rom.get(copy + i) & 0xFF);
                }
            }
        }
    }

    private static int put(byte[] out, int n, int v) {
        if (v > 0xDF) {
            return n + v - 0xDF;
        }
        if (n < out.length) {
            out[n] = (byte) v;
        }
        return n + 1;
    }

    /** The number of a hero's portrait. Piers has 8, while 7 is Alex. */
    private int faceOf(int hero) {
        int code = search(FIND_FACE);
        int list = code < 0 || half(code + 4) >> 8 != 0x4A ? -1 : address(loadedFrom(code + 4));
        for (int at = list; list >= 0 && at < list + 64 && rom.getShort(at) >= 0; at += 4) {
            if (rom.getShort(at) == hero) {
                return rom.getShort(at + 2);
            }
        }
        return hero == 7 ? 8 : hero;
    }

    private void readPortraits() {
        int code = search(FIND_PORTRAIT);
        if (code < 0 || half(code) >> 8 != 0x48 || half(code + 2) >> 11 != 0x1E || half(code + 4) >> 11 != 0x1F) {
            return;
        }
        // The call after it finds a file by its number, in a list.
        int away = ((half(code + 2) & 0x7FF) << 12 | (half(code + 4) & 0x7FF) << 1) << 9 >> 9;
        int finder = code + 6 + away;
        int files = finder >= 0 && half(finder) >> 8 == 0x4B ? address(loadedFrom(finder)) : -1;
        int number = rom.getInt(loadedFrom(code));
        if (files < 0 || number < 0 || number > 0x4000) {
            return;
        }
        int file = address(files + number * 4);
        for (int i = 0; i < HEROES && file >= 0; i++) {
            int face = faceOf(i);
            int offset = face < 0 ? 0 : half(file + face * 2);
            if (offset < HEROES * 2) {
                continue;
            }
            int[] colors = colors(file + offset, 16);
            byte[] dots = PsynergyIcons.unpack(rom, file + offset + 32, SIZE * SIZE);
            if (dots != null) {
                int[] pixels = new int[dots.length];
                for (int k = 0; k < pixels.length; k++) {
                    pixels[k] = colors[dots[k]];
                }
                portraits[i] = pixels;
            }
        }
    }
}
