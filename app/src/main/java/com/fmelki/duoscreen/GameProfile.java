package com.fmelki.duoscreen;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.util.BitSet;
import java.util.HashMap;
import java.util.Map;

/**
 * Where a game keeps what the panel shows. Golden Sun and The Lost Age share an engine, so the records
 * look the same and only their addresses differ. The Reloaded hacks keep their base game's layout.
 */
final class GameProfile {
    static final int OTHER = 0;
    static final int GOLDEN_SUN = 1;
    static final int LOST_AGE = 2;

    private static final int ABILITY_BYTES = 12;
    private static final int ABILITY_COUNT = 734;
    /** The field-effect numbers of abilities 140-148 (Growth to Reveal), used to recognise the ability table. */
    private static final int[] SIGNATURE = {1, 2, 4, 7, 8, 9, 10, 11, 13};

    final int kind;
    final int pcBase;      // 8 character records
    final int enemyBase;   // up to 5 enemy records
    final int queue;       // action queue, sorted by priority each round
    /** The party in its order, one byte each: the first four fight, the others wait. 0 = not known. */
    int lineup;
    final int battleFlag;  // 1 while a battle is on screen; 0 if this game's flag isn't known

    /**
     * Where the game keeps the address of its menu's data. That's placed wherever there's room, e.g. elsewhere on the
     * world map than in a town. 0 = not known: then CastTask looks for the list itself.
     */
    int menuPointer;
    /** How far into that data the field Psynergy list on screen is (u16 IDs). */
    static final int MENU_LIST = 0x1C4;
    /** The list's address, if it had to be looked for. 0 = not found yet. */
    int menuList;
    /** The Psynergy list's cursor. 0 = not known yet; CastTask finds it. */
    int menuCursor;
    /** The game keeps the cursor in three places while the list is open (+0x00, +0x28 and +0x30). */
    boolean cursorTriple = true;
    /** Ability n's name is string nameBase + n of the ROM's text. */
    int nameBase;
    static final int NO_TEXT = Integer.MIN_VALUE;
    /** The same for items; may be negative. */
    int itemBase = NO_TEXT;
    /** The game's list of enemies, or null. */
    volatile EnemyBook enemyBook;
    /** Ability IDs that work outside battle. */
    BitSet field = new BitSet();
    /** The pictures of those abilities (see PsynergyIcons.get); some have none. Not changed once read. */
    volatile Map<Integer, byte[]> icons = new HashMap<>();
    /** The heroes' pictures; null until the ROM was read. */
    volatile HeroArt heroArt;

    private GameProfile(int kind, int pcBase, int enemyBase, int queue, int battleFlag,
                        int menuPointer, int menuCursor, int nameBase) {
        this.kind = kind;
        this.pcBase = pcBase;
        this.enemyBase = enemyBase;
        this.queue = queue;
        this.battleFlag = battleFlag;
        this.menuPointer = menuPointer;
        this.menuCursor = menuCursor;
        this.nameBase = nameBase;
    }

    boolean supported() {
        return kind != OTHER;
    }

    /** From the four-letter code in the ROM header: AGS_ is Golden Sun, AGF_ is The Lost Age. */
    static GameProfile forCode(String code) {
        if (code != null && code.startsWith("AGF")) {
            GameProfile lostAge = new GameProfile(LOST_AGE, 0x02000520, 0x020308C8, 0x02030338, 0x0300130F,
                    0x030000DC, 0x03007DE4, 679);
            lostAge.lineup = 0x02000458;
            return lostAge;
        }
        if (code != null && code.startsWith("AGS")) {
            return new GameProfile(GOLDEN_SUN, 0x02000500, 0x02030878, 0x02030338, 0, 0, 0, -1);
        }
        return new GameProfile(OTHER, 0, 0, 0, 0, 0, 0, -1);
    }

    /** The ROM header's game code, or null if this doesn't look like a GBA game. */
    static String readCode(File rom) {
        try (RandomAccessFile f = new RandomAccessFile(rom, "r")) {
            if (f.length() < 0xC0) {
                return null;
            }
            byte[] b = new byte[0xC0];
            f.readFully(b);
            if ((b[0xB2] & 0xFF) != 0x96) {
                return null;
            }
            return new String(b, 0xAC, 4, StandardCharsets.US_ASCII);
        } catch (IOException e) {
            return null;
        }
    }

    /** Reads which abilities work in the field from the game's own ability table. */
    void readAbilities(File rom) {
        field = new BitSet();
        icons = new HashMap<>();
        if (!supported()) {
            return;
        }
        try (RandomAccessFile f = new RandomAccessFile(rom, "r")) {
            ByteBuffer b = f.getChannel().map(FileChannel.MapMode.READ_ONLY, 0, f.length()).order(ByteOrder.LITTLE_ENDIAN);
            heroArt = HeroArt.read(b);
            enemyBook = EnemyBook.find(b);
            int table = findAbilities(b);
            if (table < 0) {
                return;
            }
            int[] known = new int[PsynergyIcons.KNOWN_COUNT];
            for (int i = 0; i < known.length; i++) {
                known[i] = b.getShort(table + (PsynergyIcons.FIRST_KNOWN + i) * ABILITY_BYTES + 4) & 0xFFFF;
            }
            PsynergyIcons pictures = PsynergyIcons.find(b, known);
            Map<Integer, byte[]> found = new HashMap<>();
            for (int id = 1; id < ABILITY_COUNT; id++) {
                int at = table + id * ABILITY_BYTES;
                if (at + ABILITY_BYTES > b.limit()) {
                    break;
                }
                // Marked usable outside battle, or has an effect on the map.
                if ((b.get(at + 1) & 0x40) != 0 || b.get(at + 6) != 0) {
                    field.set(id);
                    byte[] icon = pictures == null ? null : pictures.get(b.getShort(at + 4) & 0xFFFF);
                    if (icon != null) {
                        found.put(id, icon);
                    }
                }
            }
            icons = found;
        } catch (IOException e) {
            // Leaves the touch Psynergy list empty.
        }
    }

    private static int findAbilities(ByteBuffer b) {
        int end = Math.min(b.limit(), 0x800000) - (140 + SIGNATURE.length) * ABILITY_BYTES;
        for (int at = 0; at < end; at += 4) {
            int first = at + 140 * ABILITY_BYTES;
            if (b.get(first + 6) != SIGNATURE[0]) {
                continue;
            }
            boolean ok = true;
            for (int i = 0; i < SIGNATURE.length && ok; i++) {
                int r = first + i * ABILITY_BYTES;
                ok = b.get(r + 6) == SIGNATURE[i] && b.get(r + 7) == 0 && (b.get(r + 1) & 0x0F) == 9;
            }
            if (ok) {
                return at;
            }
        }
        return -1;
    }

    interface Texts {
        String get(int index);
    }

    /** Finds where ability names start: Attack, Defend and Quake always sit in a row. */
    void findNames(Texts texts) {
        findItems(texts);
        if (!supported() || isNameBase(texts, nameBase)) {
            return;
        }
        nameBase = -1;
        for (int i = 0; i < 6000; i++) {
            if (isNameBase(texts, i)) {
                nameBase = i;
                return;
            }
        }
    }

    /** Herb is item 180 in both games, and the ones after it are the same too. */
    private void findItems(Texts texts) {
        for (int i = -1024; i < 2000 && supported(); i++) {
            if ("Herb".equals(texts.get(i)) && "Nut".equals(texts.get(i + 1)) && "Vial".equals(texts.get(i + 2))
                    && "Potion".equals(texts.get(i + 3))) {
                itemBase = i - 180;
                return;
            }
        }
    }

    private static boolean isNameBase(Texts texts, int base) {
        return base >= 0 && "Attack".equals(texts.get(base + 1)) && "Defend".equals(texts.get(base + 2))
                && "Quake".equals(texts.get(base + 3));
    }
}
