package com.fmelki.duoscreen;

import java.nio.ByteBuffer;
import java.util.zip.CRC32;

/** Unpacks the small pictures the game shows beside each Psynergy, from the player's own ROM. */
final class PsynergyIcons {
    static final int SIZE = 16;

    // The game's routine for showing one: "ldr r2, =table", then these instructions with the number in r6
    private static final int[] LOADER = {0x00DB, 0x3304, 0x18E9, 0x00B3, 0x58D3, 0x2202, 0x600B};
    // CRC-32 of Move's picture and those of the eight abilities after it. Items have a routine and a
    // table just like these, so this tells which is which: better no picture than a wrong one.
    static final int FIRST_KNOWN = 140;
    private static final int[] KNOWN = {0xBD409119, 0xA8BC9CAC, 0xE91EE39A, 0x97C18BF4, 0xF8B194A0,
            0x8A0FB62F, 0x2E70EB95, 0x78DEE376, 0x22E45069};
    static final int KNOWN_COUNT = KNOWN.length;

    private final ByteBuffer rom; // little endian
    private final int table;

    private PsynergyIcons(ByteBuffer rom, int table) {
        this.rom = rom;
        this.table = table;
    }

    /** Null if this ROM has none where they're expected. known = the picture numbers of the abilities in KNOWN. */
    static PsynergyIcons find(ByteBuffer rom, int[] known) {
        int end = Math.min(rom.limit(), 0x200000) - LOADER.length * 2;
        for (int at = 2; at < end; at += 2) {
            int i = 0;
            while (i < LOADER.length && (rom.getShort(at + i * 2) & 0xFFFF) == LOADER[i]) {
                i++;
            }
            int load = i < LOADER.length ? 0 : rom.getShort(at - 2) & 0xFFFF;
            if (load >> 8 != 0x4A) {
                continue;
            }
            int table = address(rom, ((at + 2) & ~3) + (load & 0xFF) * 4);
            if (table >= 0) {
                PsynergyIcons icons = new PsynergyIcons(rom, table);
                if (icons.matches(known)) {
                    return icons;
                }
            }
        }
        return null;
    }

    private boolean matches(int[] known) {
        int same = 0;
        for (int i = 0; i < KNOWN.length; i++) {
            byte[] picture = get(known[i]);
            if (picture != null) {
                CRC32 crc = new CRC32();
                crc.update(picture, 0, picture.length);
                same += (int) crc.getValue() == KNOWN[i] ? 1 : 0;
            }
        }
        return same >= 3; // a hack may have redrawn some
    }

    /** The place in the ROM a pointer leads to, or -1. */
    private static int address(ByteBuffer rom, int at) {
        if (at < 0 || at + 4 > rom.limit()) {
            return -1;
        }
        int p = rom.getInt(at);
        int to = p & 0x1FFFFFF;
        return p >>> 25 == 4 && to < rom.limit() ? to : -1;
    }

    /** 16x16 colour numbers (0 = see-through), or null if there's no such picture. */
    byte[] get(int number) {
        int from = address(rom, table + number * 4);
        return number <= 0 || from < 0 ? null : unpack(rom, from, SIZE * SIZE); // number 0 stands for "none"
    }

    /** A picture of so many dots as colour numbers, or null if it isn't one. The portraits are packed the same way. */
    static byte[] unpack(ByteBuffer rom, int from, int dots) {
        byte[] out = new byte[dots];
        byte[] recent = new byte[16];
        for (int i = 0; i < 16; i++) {
            recent[i] = (byte) i;
        }
        Bits bits = new Bits(rom, from);
        int n = 0;
        while (true) {
            int k = bits.next();
            if (k < 0) {
                return n == out.length ? out : null;
            }
            if (n == out.length) {
                return null;
            }
            // Each code says how long ago its colour was last used.
            byte color = recent[k];
            System.arraycopy(recent, 0, recent, 1, k);
            recent[0] = color;
            out[n++] = color;
        }
    }

    private static final class Bits {
        private final ByteBuffer rom;
        private long at;

        Bits(ByteBuffer rom, int from) {
            this.rom = rom;
            at = from * 8L;
        }

        private int bit() {
            int i = (int) (at >> 3);
            if (i >= rom.limit()) {
                return 1; // ends in the code for "stop"
            }
            return rom.get(i) >> (at++ & 7) & 1;
        }

        /** The next code: 0-15, or -1 at the end. The shorter ones are for colours used more recently. */
        int next() {
            if (bit() == 0) {
                return 0;
            }
            if (bit() == 0) {
                return bit() == 0 ? 1 : 2 + bit();
            }
            if (bit() == 0) {
                return 4 + bit();
            }
            for (int k = 6; k < 15; k += 3) {
                if (bit() == 0) {
                    return k;
                }
                if (bit() == 0) {
                    return k + 1 + bit();
                }
            }
            return bit() == 0 ? 15 : -1;
        }
    }
}
