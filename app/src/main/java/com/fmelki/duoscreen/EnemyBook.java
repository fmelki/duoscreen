package com.fmelki.duoscreen;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** What the game's own list of enemies says about each: moves, and what beating them brings. */
final class EnemyBook {
    /** One kind of enemy. */
    static final class Entry {
        final List<String> moves = new ArrayList<>();
        int level;
        int coins;
        int exp;
        String drop;         // null = nothing
        boolean alwaysDrops;
    }

    private static final int BYTES = 0x4C;
    private static final int FIRST = 8;   // the number of the first enemy in the list
    private static final int MOST = 400;
    private static final int STATS = 0x0F; // level, HP, PP, attack, defense, agility, luck, turns

    private final byte[] list;
    private final Map<Integer, Entry> read = new HashMap<>();

    private EnemyBook(byte[] list) {
        this.list = list;
    }

    /** Null if this game has no such list where one can recognise it: names left blank, in even steps. */
    static EnemyBook find(ByteBuffer rom) {
        int end = Math.min(rom.limit(), 0x200000) - 40 * BYTES;
        for (int at = 0; at < end; at += 4) {
            int n = 0;
            while (n < 40 && blank(rom, at + n * BYTES)) {
                n++;
            }
            if (n == 40) {
                byte[] list = new byte[Math.min(MOST * BYTES, rom.limit() - at)];
                for (int i = 0; i < list.length; i++) {
                    list[i] = rom.get(at + i);
                }
                return new EnemyBook(list);
            }
        }
        return null;
    }

    private static boolean blank(ByteBuffer rom, int at) {
        if (rom.getInt(at) != 0x20202020 || rom.get(at + 14) != 0) {
            return false;
        }
        for (int i = 4; i < 14; i++) {
            if (rom.get(at + i) != 0x20) {
                return false;
            }
        }
        return true;
    }

    /**
     * Looks up an enemy by its number. stats = its record in the battle, which begins with the same numbers; if they
     * don't match, this isn't the right entry and there's none. text gets the game's strings.
     */
    Entry get(int number, byte[] record, int o, int moveNames, int itemNames, GameProfile.Texts text) {
        Entry known = read.get(number);
        if (known != null) {
            return known;
        }
        int at = (number - FIRST) * BYTES;
        if (at < 0 || at + BYTES > list.length || moveNames < 0) {
            return null;
        }
        for (int i = 1; i < 5; i++) { // HP and PP; the level can be overwritten
            if (list[at + STATS + i] != record[o + STATS + i]) {
                return null;
            }
        }
        Entry e = new Entry();
        Set<Integer> moves = new LinkedHashSet<>();
        for (int i = 0; i < 8; i++) {
            moves.add(GameState.u16(list, at + 0x2E + 2 * i));
        }
        for (int id : moves) {
            String name = id == 0 ? null : text.get(moveNames + id);
            if (name != null && !e.moves.contains(name.trim())) {
                e.moves.add(name.trim());
            }
        }
        e.level = list[at + STATS] & 0xFF;
        e.coins = GameState.u16(list, at + 0x42);
        e.exp = GameState.u16(list, at + 0x48);
        int rate = GameState.u16(list, at + 0x46);
        e.drop = rate == 0 ? null : itemName(GameState.u16(list, at + 0x44), itemNames, text);
        e.alwaysDrops = rate == 1;
        read.put(number, e);
        return e;
    }

    static String itemName(int id, int itemNames, GameProfile.Texts text) {
        id &= 0x1FF;
        if (id == 0 || itemNames == GameProfile.NO_TEXT) {
            return null;
        }
        String s = text.get(itemNames + id);
        return s == null || s.trim().isEmpty() ? null : s.trim();
    }

    /** What a fighter still carries, e.g. "Nut, Potion x2". */
    static String carried(byte[] record, int o, int itemNames, GameProfile.Texts text) {
        Map<String, Integer> count = new LinkedHashMap<>();
        for (int i = 0; i < 15; i++) {
            int v = GameState.u16(record, o + 0xD8 + 2 * i);
            String name = itemName(v, itemNames, text);
            if (name != null) {
                count.merge(name, 1 + (v >> 11), Integer::sum); // the top bits count further ones
            }
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Integer> e : count.entrySet()) {
            sb.append(sb.length() > 0 ? ", " : "").append(e.getKey()).append(e.getValue() > 1 ? " x" + e.getValue() : "");
        }
        return sb.toString();
    }
}
