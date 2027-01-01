package com.fmelki.duoscreen;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Collections;
import java.util.List;

/**
 * Reads party, enemy and turn-order data out of the running game's memory.
 * Addresses that differ between the two games come from {@link GameProfile}.
 */
final class GameState {
    // Memory map
    static final int FLAGS = 0x02000040;        // bit n set = character n is in the party
    static final int DISPCNT = 0x04000000;      // screen mode: battles use mode 1, the field modes 0 and 2
    static final int REC = 0x14C;               // record size (party and enemies share a layout)
    static final int PCS = 8;
    static final int FIGHTING = 4;              // of the party at a time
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
    static final int R_BASE = 0x18;        // attack, defense, agility before anything that changes them
    static final int R_ELEMENTS_NOW = 0x48; // as R_ELEMENTS, with what changes them in the battle
    static final int R_LUCK = 0x42;
    static final int R_TURNS = 0x43;       // per round
    static final int R_HP_BACK = 0x44;     // recovered each round
    static final int R_PP_BACK = 0x45;
    static final int R_NUMBER = 0x14A;     // which hero or enemy this is
    // Everything that wears off holds the number of rounds left.
    static final int R_DEFENDING = 0x12B;
    static final int R_POISON = 0x131;     // 2 = deadly
    static final int R_ATTACK_TIME = 0x132;
    static final int R_DEFENSE_TIME = 0x134;
    static final int R_RESIST_TIME = 0x136;
    static final int R_DELUSION = 0x138;
    static final int R_CONFUSION = 0x139;
    static final int R_CHARM = 0x13A;
    static final int R_STUN = 0x13B;
    static final int R_SLEEP = 0x13C;
    static final int R_SEAL = 0x13D;
    static final int R_REGENERATION = 0x13E;
    static final int R_HAUNTED = 0x140;
    static final int R_DEATH = 0x141;      // the Spirit of Death takes them when it runs out
    static final int R_COUNTER = 0x143;
    static final int R_AGILITY_TIME = 0x146;

    // The battlefield, in the battle's own data: where each fighter stands
    static final int BATTLE_DATA = -0x338; // from the action queue
    static final int FIELD_ENEMIES = 0x230;
    static final int FIELD_BYTES = 0x2C;

    static final int R_DJINN_OWNED = 0xF8; // 4 x u32 bitfields
    static final int R_DJINN_SET = 0x108;  // 4 x u32 bitfields
    static final int R_PSYNERGY = 0x58;    // 32 x u32: ability ID in the low bits (0x8000 = from the class)
    static final int PSY_SLOTS = 32;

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
        boolean reserve; // in the party, but not among those fighting

        // Only for enemies
        int number;                       // which kind
        int object;                       // address of its figure on the battlefield, 0 = none
        int sprite;
        float across;                     // where it stands: more is further left
        final int[] power = new int[4];   // by element, as they are now
        final int[] resist = new int[4];
        int resistChange;
        int baseAtk, baseDef, baseAgl, luck, turns, hpBack, ppBack;
        final List<Effect> effects = new ArrayList<>();
        String carries = "";
        EnemyBook.Entry book;             // null = not known
        EnemyArt.Picture picture;         // null = none (yet)

        boolean down() {
            return hp <= 0;
        }
    }

    /** Something at work on a fighter. */
    static final class Effect {
        final String label;
        final boolean good; // for the one who has it
        final int rounds;   // left at most, 0 = until cured

        Effect(String label, boolean good, int rounds) {
            this.label = label;
            this.good = good;
            this.rounds = rounds;
        }
    }

    /** Raw memory copied on the emulation thread. */
    static final class Raw {
        final byte[] flags = new byte[1];
        final GameProfile game;
        final byte[] battle = new byte[1];
        final byte[] lineup = new byte[PCS];
        final byte[] pcs = new byte[PCS * REC];
        final byte[] enemies = new byte[ENEMIES * REC];
        final byte[] queue = new byte[QUEUE_ENTRIES * QUEUE_STRIDE];
        final byte[] places = new byte[ENEMIES * FIELD_BYTES];

        Raw(GameProfile game) {
            this.game = game;
        }

        void read() {
            if (!game.supported()) {
                return;
            }
            Emulator.nativeReadMem(FLAGS, flags, flags.length);
            Emulator.nativeReadMem(game.battleFlag != 0 ? game.battleFlag : DISPCNT, battle, battle.length);
            if (game.lineup != 0) {
                Emulator.nativeReadMem(game.lineup, lineup, lineup.length);
            }
            Emulator.nativeReadMem(game.pcBase, pcs, pcs.length);
            Emulator.nativeReadMem(game.enemyBase, enemies, enemies.length);
            Emulator.nativeReadMem(game.queue, queue, queue.length);
            Emulator.nativeReadMem(game.queue + BATTLE_DATA + FIELD_ENEMIES, places, places.length);
        }
    }

    /** Remembers battle details between reads (the game wipes IDs as fighters act). */
    static final class Tracker {
        boolean wasLocked;
        int[] roundIds = new int[0];
        int[] roundPrios = new int[0];
        // For games without a known battle flag
        boolean battle;
        int streak;

        void reset() {
            battle = false;
            streak = 0;
            endBattle();
        }

        void endBattle() {
            wasLocked = false;
            roundIds = new int[0];
            roundPrios = new int[0];
        }
    }

    final List<Fighter> party = new ArrayList<>();
    final List<Fighter> enemies = new ArrayList<>();
    boolean inBattle;
    boolean locked;
    boolean anyDjinn;
    boolean supported;

    static GameState parse(Raw raw, Tracker t) {
        GameState s = new GameState();
        s.supported = raw.game.supported();
        if (!s.supported) {
            return s;
        }
        int mask = raw.flags[0] & 0xFF;

        Fighter[] pcs = new Fighter[PCS];
        List<Fighter> members = new ArrayList<>();
        for (int i = 0; i < PCS; i++) {
            pcs[i] = readFighter(raw.pcs, i * REC, i, false, raw.game.field);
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
        boolean flagged = raw.game.battleFlag != 0;
        boolean battleScreen = flagged ? raw.battle[0] != 0 : (raw.battle[0] & 7) == 1;
        if (battleScreen || t.battle) {
            for (int k = 0; k < ENEMIES; k++) {
                Fighter f = readFighter(raw.enemies, k * REC, 0x80 + k, true, raw.game.field);
                if (plausibleEnemy(f, flagged)) {
                    readEnemy(f, raw, k);
                    foes[k] = f;
                    s.enemies.add(f);
                }
            }
        }
        if (!flagged) {
            // No flag to go by: take a battle screen with believable enemies on it, twice in a row, as the
            // start, and wait for the battle screen to stay away for about a second before calling it over.
            boolean looksLikeBattle = battleScreen && !s.enemies.isEmpty();
            if (looksLikeBattle == t.battle) {
                t.streak = 0;
            } else if (++t.streak >= (t.battle && !s.enemies.isEmpty() ? 10 : 2)) {
                t.battle = looksLikeBattle;
                t.streak = 0;
            }
            if (!t.battle) {
                s.enemies.clear();
            }
        }
        s.inBattle = !s.enemies.isEmpty();
        tellApart(s.enemies);
        leftToRight(s.enemies);

        if (!s.inBattle) {
            t.endBattle();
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
        List<Fighter> lineup = lineup(raw, mask, pcs, members);
        List<Fighter> battlers = new ArrayList<>(lineup.subList(0, Math.min(FIGHTING, lineup.size())));
        for (int i = battlers.size(); i < lineup.size(); i++) {
            lineup.get(i).reserve = true;
        }
        s.party.addAll(lineup);
        s.locked = roundSet(entries, battlers);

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

    /** The whole party, those who fight first. */
    private static List<Fighter> lineup(Raw raw, int mask, Fighter[] pcs, List<Fighter> members) {
        List<Fighter> all = new ArrayList<>();
        if (raw.game.lineup != 0) {
            for (byte b : raw.lineup) {
                int id = b & 0xFF;
                if (id < PCS && (mask & (1 << id)) != 0 && !all.contains(pcs[id])) {
                    all.add(pcs[id]);
                }
            }
        }
        for (Fighter f : members) {
            if (!all.contains(f)) {
                all.add(f);
            }
        }
        return all;
    }

    /** False while moves are still being chosen: the queue then holds only the heroes who have one already. */
    private static boolean roundSet(List<int[]> queue, List<Fighter> battlers) {
        BitSet chosen = new BitSet();
        for (int[] entry : queue) {
            if (entry[0] >= 0x80) {
                return true; // an enemy's turn, or one that's over
            }
            chosen.set(entry[0]);
        }
        for (Fighter f : battlers) {
            if (!f.down() && !chosen.get(f.id)) {
                return false;
            }
        }
        return !queue.isEmpty();
    }

    private static void readEnemy(Fighter f, Raw raw, int k) {
        byte[] b = raw.enemies;
        int o = k * REC;
        for (int e = 0; e < 4; e++) {
            f.power[e] = u16(b, o + R_ELEMENTS_NOW + 4 * e);
            f.resist[e] = u16(b, o + R_ELEMENTS_NOW + 4 * e + 2);
        }
        f.resistChange = f.resist[0] - u16(b, o + R_ELEMENTS + 2);
        f.baseAtk = u16(b, o + R_BASE);
        f.baseDef = u16(b, o + R_BASE + 2);
        f.baseAgl = u16(b, o + R_BASE + 4);
        f.luck = b[o + R_LUCK] & 0xFF;
        f.turns = b[o + R_TURNS] & 0xFF;
        f.hpBack = b[o + R_HP_BACK] & 0xFF;
        f.ppBack = b[o + R_PP_BACK] & 0xFF;
        f.number = u16(b, o + R_NUMBER);
        addEffects(f, b, o);
        GameProfile g = raw.game;
        if (g.enemyBook != null) {
            f.book = g.enemyBook.get(f.number, b, o, g.nameBase, g.itemBase, Emulator::nativeTextGet);
            if (f.level == 0 && f.book != null) {
                f.level = f.book.level;
            }
        }
        f.carries = EnemyBook.carried(b, o, g.itemBase, Emulator::nativeTextGet);

        int p = k * FIELD_BYTES;
        int object = u32(raw.places, p);
        int across = u32(raw.places, p + 0x10);
        if (object >>> 24 == 2 && (object & 0xFFFFFF) < 0x40000 && Math.abs(across >> 16) < 256) {
            f.object = object;
            f.sprite = u32(raw.places, p + 4);
            f.across = across / 65536f;
        }
    }

    /** Numbers enemies that the game left with the same name, in the order it numbers others. */
    private static void tellApart(List<Fighter> enemies) {
        java.util.Map<String, Integer> count = new java.util.HashMap<>();
        for (Fighter f : enemies) {
            count.merge(f.name, 1, Integer::sum);
        }
        java.util.Map<String, Integer> next = new java.util.HashMap<>();
        for (Fighter f : enemies) {
            if (count.get(f.name) > 1) {
                f.name += next.merge(f.name, 1, Integer::sum);
            }
        }
    }

    /** Lists them as they stand on the screen. In a game that keeps places elsewhere, their own order stays. */
    private static void leftToRight(List<Fighter> enemies) {
        for (Fighter f : enemies) {
            if (f.object == 0) {
                return;
            }
        }
        Collections.sort(enemies, (a, b) -> Float.compare(b.across, a.across));
    }

    private static void addEffects(Fighter f, byte[] b, int o) {
        if (b[o + R_POISON] != 0) {
            f.effects.add(new Effect(b[o + R_POISON] == 1 ? "Poisoned" : "Deadly poison", false, 0));
        }
        lasting(f, "Asleep", false, b, o + R_SLEEP);
        lasting(f, "Stunned", false, b, o + R_STUN);
        lasting(f, "Confused", false, b, o + R_CONFUSION);
        lasting(f, "Charmed", false, b, o + R_CHARM);
        lasting(f, "Deluded", false, b, o + R_DELUSION);
        lasting(f, "Psynergy sealed", false, b, o + R_SEAL);
        if (b[o + R_HAUNTED] != 0) {
            f.effects.add(new Effect("Haunted", false, 0));
        }
        lasting(f, "Spirit of Death", false, b, o + R_DEATH);
        change(f, "Attack", b, o + R_ATTACK_TIME);
        change(f, "Defense", b, o + R_DEFENSE_TIME);
        change(f, "Agility", b, o + R_AGILITY_TIME);
        change(f, "Resistance", b, o + R_RESIST_TIME);
        lasting(f, "Regenerating", true, b, o + R_REGENERATION);
        if (b[o + R_DEFENDING] != 0) {
            f.effects.add(new Effect("Defending", true, 0));
        }
        if (b[o + R_COUNTER] != 0) {
            f.effects.add(new Effect("Ready to counter", true, 0));
        }
    }

    private static void lasting(Fighter f, String label, boolean good, byte[] b, int at) {
        if (b[at] > 0) {
            f.effects.add(new Effect(label, good, b[at]));
        }
    }

    /** Rounds left, then how much by. */
    private static void change(Fighter f, String what, byte[] b, int at) {
        if (b[at] > 0 && b[at + 1] != 0) {
            f.effects.add(new Effect(what + (b[at + 1] > 0 ? " up" : " down"), b[at + 1] > 0, b[at]));
        }
    }

    private static boolean plausibleEnemy(Fighter f, boolean surelyBattle) {
        return !f.name.isEmpty() && Character.isLetter(f.name.charAt(0))
                // The number the game puts behind a name of 14 letters runs over the level, leaving 0.
                && f.level <= 99 && (f.level > 0 || surelyBattle || f.name.length() >= 14)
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

    private static Fighter readFighter(byte[] b, int o, int id, boolean enemy, BitSet field) {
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
                if (ability != 0 && field.get(ability)) {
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
