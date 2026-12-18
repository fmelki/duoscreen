package com.fmelki.duoscreen;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Reads party, enemy and turn-order data out of the running game's memory.
 * Addresses were mapped and checked against the user's own ROM in a test harness.
 */
final class GameState {
    // Memory map
    static final int FLAGS = 0x02000040;        // bit n set = character n is in the party
    static final int BATTLE_FLAG = 0x0300130F;  // 1 while a battle is on screen, 0 otherwise
    static final int PC_BASE = 0x02000520;      // 8 character records
    static final int ENEMY_BASE = 0x020308C8;   // up to 5 enemy records, cleared after battle
    static final int QUEUE = 0x02030338;        // action queue, sorted by priority each round
    static final int REC = 0x14C;               // record size (party and enemies share a layout)
    static final int PCS = 8;
    static final int ENEMIES = 5;
    static final int QUEUE_ENTRIES = 13;
    static final int QUEUE_STRIDE = 16;
    static final int EMPTY_ID = 0xFF;
    static final int EMPTY_PRIO = 0x8000;

    // Offsets inside a record
    static final int R_LEVEL = 0x0F;
    static final int R_ELEMENTS = 0x24;  // 4 x (power u16, resistance u16): earth, water, fire, wind
    static final int R_MAX_HP = 0x34;
    static final int R_MAX_PP = 0x36;
    static final int R_HP = 0x38;
    static final int R_PP = 0x3A;
    static final int R_ATK = 0x3C;
    static final int R_DEF = 0x3E;
    static final int R_AGL = 0x40;
    static final int R_DJINN_OWNED = 0xF8; // 4 x u32 bitfields
    static final int R_DJINN_SET = 0x108;  // 4 x u32 bitfields
    static final int R_PSYNERGY = 0x58;    // 32 x u32: ability ID in the low bits (0x8000 = from the class)
    static final int PSY_SLOTS = 32;

    /** Field menu list the game builds when you pick a character's Psynergy (u16 IDs, 0-terminated). */
    static final int MENU_PSY_LIST = 0x03002944;
    /** Start of the Psynergy list's cursor position (copies at +0x00, +0x28 and +0x30). */
    static final int MENU_CURSOR = 0x03007DE4;
    /** Where ability names start among the ROM's strings (ability n's name is string base + n). */
    static final int ABILITY_NAME_BASE = 679;

    /** Ability IDs the game lets you use outside battle (found by probing its own field menu). */
    static final BitSet FIELD_PSYNERGY = new BitSet();
    static {
        int[] ids = {12, 18, 19, 20, 24, 33, 78, 84, 85, 86, 87, 88, 89, 90, 91, 92, 93, 94, 95, 96, 97, 98, 99,
            101, 131, 133, 134, 135, 136, 137, 138, 139, 140, 141, 142, 143, 144, 145, 146, 147, 148, 149, 150,
            151, 152, 153, 154, 155, 156, 157, 185, 250, 251, 252, 253, 254, 255, 256, 258, 259, 260, 261, 262,
            263, 264, 265, 266, 270, 731, 734};
        for (int id : ids) {
            FIELD_PSYNERGY.set(id);
        }
    }

    /** Ability names read from the ROM, filled in on the emulation thread. */
    static final Map<Integer, String> PSY_NAMES = new ConcurrentHashMap<>();

    static String psynergyName(int id) {
        String name = PSY_NAMES.get(id);
        return name != null ? name : "Psynergy " + id;
    }

    static final String[] ELEMENTS = {"earth", "water", "fire", "wind"};

    static final class Fighter {
        int id;
        boolean enemy;
        String name = "";
        int level, hp, maxHp, pp, maxPp, atk, def, agl;
        final int[] djinnSet = new int[4];
        final int[] djinnStandby = new int[4];
        int[] fieldPsynergy = new int[0]; // field-usable ability IDs, in the order the game lists them
        int weakElement = -1;
        int turn;        // 1-based place in this round, 0 = not acting
        boolean acted;
        boolean current;

        boolean down() {
            return hp <= 0;
        }
    }

    /** Raw memory copied on the emulation thread. */
    static final class Raw {
        final byte[] flags = new byte[1];
        final byte[] battle = new byte[1];
        final byte[] pcs = new byte[PCS * REC];
        final byte[] enemies = new byte[ENEMIES * REC];
        final byte[] queue = new byte[QUEUE_ENTRIES * QUEUE_STRIDE];

        void read() {
            Emulator.nativeReadMem(FLAGS, flags, flags.length);
            Emulator.nativeReadMem(BATTLE_FLAG, battle, battle.length);
            Emulator.nativeReadMem(PC_BASE, pcs, pcs.length);
            Emulator.nativeReadMem(ENEMY_BASE, enemies, enemies.length);
            Emulator.nativeReadMem(QUEUE, queue, queue.length);
        }
    }

    /** Remembers battle details between reads (the game wipes IDs as fighters act). */
    static final class Tracker {
        boolean wasLocked;
        int[] roundIds = new int[0];
        int[] roundPrios = new int[0];
        final Set<Integer> battleParty = new LinkedHashSet<>();

        void reset() {
            wasLocked = false;
            roundIds = new int[0];
            roundPrios = new int[0];
            battleParty.clear();
        }
    }

    final List<Fighter> party = new ArrayList<>();
    final List<Fighter> enemies = new ArrayList<>();
    boolean inBattle;
    boolean locked;
    boolean anyDjinn;

    static GameState parse(Raw raw, Tracker t) {
        GameState s = new GameState();
        int mask = raw.flags[0] & 0xFF;

        Fighter[] pcs = new Fighter[PCS];
        List<Fighter> members = new ArrayList<>();
        for (int i = 0; i < PCS; i++) {
            pcs[i] = readFighter(raw.pcs, i * REC, i, false);
            if ((mask & (1 << i)) != 0) {
                members.add(pcs[i]);
                for (int e = 0; e < 4; e++) {
                    if (pcs[i].djinnSet[e] + pcs[i].djinnStandby[e] > 0) {
                        s.anyDjinn = true;
                    }
                }
            }
        }

        // Outside battle the game reuses the enemy area for other things, so only read it in battle,
        // and even then only trust records that look like real enemies.
        Fighter[] foes = new Fighter[ENEMIES];
        if (raw.battle[0] != 0) {
            for (int k = 0; k < ENEMIES; k++) {
                Fighter f = readFighter(raw.enemies, k * REC, 0x80 + k, true);
                if (plausibleEnemy(f)) {
                    foes[k] = f;
                    s.enemies.add(f);
                }
            }
        }
        s.inBattle = !s.enemies.isEmpty();

        if (!s.inBattle) {
            t.reset();
            s.party.addAll(members);
            return s;
        }

        // Read the action queue.
        List<int[]> entries = new ArrayList<>(); // {id, prio}
        for (int e = 0; e < QUEUE_ENTRIES; e++) {
            int o = e * QUEUE_STRIDE;
            int id = raw.queue[o] & 0xFF;
            int prio = u16(raw.queue, o + 4);
            if (prio == EMPTY_PRIO || (id == 0 && prio == 0)) {
                continue;
            }
            entries.add(new int[] {id, prio});
        }
        s.locked = !entries.isEmpty();

        if (s.locked) {
            int[] prios = new int[entries.size()];
            for (int i = 0; i < prios.length; i++) {
                prios[i] = entries.get(i)[1];
            }
            boolean newRound = !t.wasLocked || !java.util.Arrays.equals(prios, t.roundPrios);
            if (newRound) {
                t.roundPrios = prios;
                t.roundIds = new int[prios.length];
                for (int i = 0; i < prios.length; i++) {
                    int id = entries.get(i)[0];
                    t.roundIds[i] = id == EMPTY_ID ? -1 : id;
                    if (id < 0x80) {
                        t.battleParty.add(id);
                    }
                }
            }
            boolean currentSet = false;
            for (int i = 0; i < entries.size() && i < t.roundIds.length; i++) {
                Fighter f = lookup(t.roundIds[i], pcs, foes);
                if (f == null) {
                    continue;
                }
                f.turn = i + 1;
                f.acted = entries.get(i)[0] == EMPTY_ID;
                if (!f.acted && !currentSet) {
                    f.current = true;
                    currentSet = true;
                }
            }
        }

        // Who is fighting for the party.
        List<Fighter> battlers = new ArrayList<>();
        if (!t.battleParty.isEmpty()) {
            for (int id : t.battleParty) {
                if (id >= 0 && id < PCS) {
                    battlers.add(pcs[id]);
                }
            }
        } else {
            for (Fighter f : members) {
                if (battlers.size() < 4) {
                    battlers.add(f);
                }
            }
        }
        s.party.addAll(battlers);

        if (!s.locked) {
            // Predicted order: highest agility first among everyone still standing.
            List<Fighter> all = new ArrayList<>();
            for (Fighter f : battlers) {
                if (!f.down()) {
                    all.add(f);
                }
            }
            for (Fighter f : s.enemies) {
                if (!f.down()) {
                    all.add(f);
                }
            }
            Collections.sort(all, (a, b) -> Integer.compare(b.agl, a.agl));
            for (int i = 0; i < all.size(); i++) {
                all.get(i).turn = i + 1;
            }
        }
        t.wasLocked = s.locked;
        return s;
    }

    private static boolean plausibleEnemy(Fighter f) {
        return !f.name.isEmpty() && Character.isLetter(f.name.charAt(0))
                && f.level >= 1 && f.level <= 99
                && f.maxHp > 0 && f.hp <= f.maxHp
                && f.agl < 10000;
    }

    private static Fighter lookup(int id, Fighter[] pcs, Fighter[] foes) {
        if (id >= 0 && id < PCS) {
            return pcs[id];
        }
        if (id >= 0x80 && id < 0x80 + ENEMIES) {
            return foes[id - 0x80];
        }
        return null;
    }

    private static Fighter readFighter(byte[] b, int o, int id, boolean enemy) {
        Fighter f = new Fighter();
        f.id = id;
        f.enemy = enemy;
        StringBuilder name = new StringBuilder();
        for (int i = 0; i < 15; i++) {
            int c = b[o + i] & 0xFF;
            if (c == 0) {
                break;
            }
            if (c >= 32 && c < 127) {
                name.append((char) c);
            }
        }
        f.name = name.toString().trim();
        f.level = b[o + R_LEVEL] & 0xFF;
        f.maxHp = u16(b, o + R_MAX_HP);
        f.maxPp = u16(b, o + R_MAX_PP);
        f.hp = u16(b, o + R_HP);
        f.pp = u16(b, o + R_PP);
        f.atk = u16(b, o + R_ATK);
        f.def = u16(b, o + R_DEF);
        f.agl = u16(b, o + R_AGL);
        for (int e = 0; e < 4; e++) {
            int owned = u32(b, o + R_DJINN_OWNED + 4 * e);
            int set = u32(b, o + R_DJINN_SET + 4 * e);
            f.djinnSet[e] = Integer.bitCount(set & owned);
            f.djinnStandby[e] = Integer.bitCount(owned & ~set);
        }
        if (!enemy) {
            int[] tmp = new int[PSY_SLOTS];
            int count = 0;
            for (int k = 0; k < PSY_SLOTS; k++) {
                int ability = u32(b, o + R_PSYNERGY + 4 * k) & 0x3FF;
                if (ability != 0 && FIELD_PSYNERGY.get(ability)) {
                    tmp[count++] = ability;
                }
            }
            f.fieldPsynergy = java.util.Arrays.copyOf(tmp, count);
        }
        if (enemy) {
            int[] res = new int[4];
            int min = Integer.MAX_VALUE;
            int minIdx = -1;
            for (int e = 0; e < 4; e++) {
                res[e] = u16(b, o + R_ELEMENTS + 4 * e + 2);
                if (res[e] < min) {
                    min = res[e];
                    minIdx = e;
                }
            }
            int second = Integer.MAX_VALUE;
            for (int e = 0; e < 4; e++) {
                if (e != minIdx && res[e] < second) {
                    second = res[e];
                }
            }
            if (minIdx >= 0 && second - min >= 15) {
                f.weakElement = minIdx;
            }
        }
        return f;
    }

    static int u16(byte[] b, int o) {
        return (b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8);
    }

    static int u32(byte[] b, int o) {
        return (b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8) | ((b[o + 2] & 0xFF) << 16) | ((b[o + 3] & 0xFF) << 24);
    }
}
